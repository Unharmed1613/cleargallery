package eu.cleargallery.app.core.clean

import java.io.RandomAccessFile

private const val VIDEO_ENTRY = 78
private const val COMPRESSOR_NAME = 42
private const val COMPRESSOR_NAME_SIZE = 32
private const val AUDIO_ENTRY = 28

private val metadata = setOf("udta", "meta", "uuid")
private val topLevel = setOf("ftyp", "moov", "mdat")

/**
 * Empties the metadata of MP4, MOV and 3GP in place. The size of the file and all positions stay,
 * only what is no box at its end is cut off. Bytes in `mdat` that no table names stay as they are,
 * and so does what the camera wrote into the picture and sound data itself.
 */
internal fun cleanMp4(file: RandomAccessFile, checkActive: () -> Unit) {
    val boxes = BoxFile(file, checkActive)
    val top = boxes.topLevel("moov", "mdat")
    val movie = top.single("moov")
    boxes.blankOthers(top, topLevel)
    cleanMovie(boxes, movie, MediaData(top.filter { it.type == "mdat" }), setOf("vide", "soun"), setOf("tkhd", "edts", "mdia"))
}

/** Cleans [movie] and removes all tracks but those of the [handlers], with their samples. */
internal fun cleanMovie(boxes: BoxFile, movie: Box, media: MediaData, handlers: Set<String>, inTrack: Set<String>) {
    val children = boxes.children(movie.payload, movie.end)
    if (children.any { it.type == "mvex" || it.type == "cmov" }) throw NotCleanable("fragments or a compressed header")
    boxes.blankOthers(children, setOf("mvhd", "trak"))
    boxes.clearTimes(children.single("mvhd"))
    var kept = 0
    for (track in children) {
        if (track.type != "trak") continue
        val parts = boxes.children(track.payload, track.end)
        val inMedia = parts.single("mdia").let { boxes.children(it.payload, it.end) }
        val inInformation = inMedia.single("minf").let { boxes.children(it.payload, it.end) }
        val table = inInformation.single("stbl").let { boxes.children(it.payload, it.end) }
        val handlerBox = inMedia.single("hdlr")
        val handler = boxes.fields(handlerBox, 8).text(4)
        if (handler !in handlers) {
            boxes.zeroSamples(table, media)
            boxes.blank(track)
            continue
        }
        kept++
        boxes.blankOthers(parts, inTrack)
        boxes.blankOthers(inMedia, setOf("mdhd", "hdlr", "minf"))
        boxes.clearTimes(parts.single("tkhd"))
        boxes.clearTimes(inMedia.single("mdhd"))
        boxes.clearHandlerName(handlerBox)
        (inInformation + table).forEach { if (it.type in metadata) boxes.blank(it) }
        boxes.clearEntries(table.single("stsd"), sound = handler == "soun")
        val chunks = ChunkOffsets(boxes, table)
        repeat(chunks.count) { if (!media.holds(chunks.next(), 0)) throw NotCleanable("samples in an unknown place") }
    }
    if (kept == 0) throw NotCleanable("no track that stays")
}

/** When it was made and changed, in `mvhd`, `tkhd` and `mdhd`. */
private fun BoxFile.clearTimes(box: Box) {
    val size = when (fields(box).number(1)) {
        0L -> 8
        1L -> 16
        else -> throw NotCleanable("unknown version")
    }
    val from = box.payload + 4
    if (from + size > box.end) throw NotCleanable("a box is too short")
    zero(from, from + size)
}

/** The name in plain text behind the type of the handler. */
internal fun BoxFile.clearHandlerName(box: Box) = zero(box.payload + 24, box.end)

/** The name of the encoder and metadata in the descriptions of the samples. */
private fun BoxFile.clearEntries(descriptions: Box, sound: Boolean) {
    val start = fields(descriptions)
    val version = start.number(1)
    start.skip(3)
    val count = start.number(4)
    val entries = children(start.position, descriptions.end)
    if (entries.size.toLong() != count) throw NotCleanable("another number of entries")
    for (entry in entries) {
        var fixed = if (sound) AUDIO_ENTRY else VIDEO_ENTRY
        if (entry.payload + fixed > entry.end) throw NotCleanable("a box is too short")
        if (!sound) {
            val name = entry.payload + COMPRESSOR_NAME
            zero(name, name + COMPRESSOR_NAME_SIZE)
        } else if (version == 0L) {
            // Longer descriptions of QuickTime.
            fixed += when (fields(entry, 8).number(2)) {
                1L -> 16
                2L -> 36
                else -> 0
            }
        }
        var at = entry.payload + fixed
        // Fewer than 8 bytes at the end are the four zeros that end a list in QuickTime.
        while (entry.end - at >= 8) {
            val box = next(at, entry.end) ?: throw NotCleanable("a box does not fit")
            if (box.type in metadata) blank(box)
            at = box.end
        }
        zero(at, entry.end)
    }
}

/** Empties everything the tables in [table] name. */
private fun BoxFile.zeroSamples(table: List<Box>, media: MediaData) {
    val sizes = SampleSizes(this, table)
    val chunks = ChunkOffsets(this, table)
    // Each run names its first chunk, the samples in each of its chunks, and their description.
    val runs = fields(table.single("stsc"), 4)
    var runsLeft = runs.number(4)
    var nextRun = if (runsLeft > 0) runs.number(4) else 0
    var samples = 0L
    for (chunk in 1..chunks.count) {
        if (runsLeft > 0 && chunk.toLong() == nextRun) {
            samples = runs.number(4)
            runs.skip(4)
            runsLeft--
            if (runsLeft > 0) nextRun = runs.number(4)
        }
        if (samples == 0L) throw NotCleanable("a chunk without samples")
        val from = chunks.next()
        val size = sizes.next(samples)
        media.take(from, size)
        zero(from, from + size)
    }
    if (runsLeft > 0 || sizes.left > 0) throw NotCleanable("samples without a chunk")
}

/** Reads `stsz` or `stz2`. */
private class SampleSizes(boxes: BoxFile, table: List<Box>) {
    private val fields: BoxFile.Fields

    /** The size of all samples; 0 if each has its own. */
    private val common: Long
    private val bits: Int
    private var half = -1L
    var left: Long
        private set

    init {
        val box = table.filter { it.type == "stsz" || it.type == "stz2" }.singleOrNull() ?: throw NotCleanable("no single table of sizes")
        fields = boxes.fields(box, 4)
        val first = fields.number(4)
        if (box.type == "stsz") {
            common = first
            bits = 32
        } else {
            common = 0
            bits = (first and 0xFF).toInt()
            if (bits != 4 && bits != 8 && bits != 16) throw NotCleanable("unknown size of the sizes")
        }
        left = fields.number(4)
    }

    /** The next [count] samples together. */
    fun next(count: Long): Long {
        if (count > left) throw NotCleanable("more samples than sizes")
        left -= count
        if (common > 0) {
            if (count > Long.MAX_VALUE / common) throw NotCleanable("samples too large")
            return count * common
        }
        var sum = 0L
        for (index in 0 until count) sum += if (bits == 4) nibble() else fields.number(bits / 8)
        return sum
    }

    private fun nibble(): Long {
        if (half >= 0) return half.also { half = -1 }
        val both = fields.number(1)
        half = both and 0xF
        return both shr 4
    }
}

/** Reads `stco` or `co64`. */
private class ChunkOffsets(boxes: BoxFile, table: List<Box>) {
    private val box = table.filter { it.type == "stco" || it.type == "co64" }.singleOrNull() ?: throw NotCleanable("no single table of chunks")
    private val fields = boxes.fields(box, 4)
    private val width = if (box.type == "co64") 8 else 4
    val count = fields.number(4).also {
        if (it > Int.MAX_VALUE || it * width > box.end - fields.position) throw NotCleanable("a box is too short")
    }.toInt()

    fun next() = fields.number(width)
}
