package eu.cleargallery.app.core.clean

private const val VENDOR = 12
private const val VIDEO_ENTRY = 78
private const val COMPRESSOR_NAME = 42
private const val COMPRESSOR_NAME_SIZE = 32
private const val AUDIO_ENTRY = 28

/** Boxes in the description of samples that a player may need: setup of the decoder, color, layout. */
private val inEntry = setOf(
    // Video
    "avcC", "hvcC", "lhvC", "mvcC", "vvcC", "evcC", "av1C", "vpcC", "dvcC", "dvvC", "dvwC", "avcE", "hvcE", "apvC",
    "d263", "bitr", "glbl", "SMI ", "jp2h", "colr", "pasp", "clap", "clli", "mdcv", "cclv", "amve", "cuvv", "SmDm", "CoLL", "fiel", "gama",
    "btrt", "ccst", "auxi", "st3d", "sv3d", "vexu", "hfov",
    // Sound
    "esds", "wave", "chan", "chnl", "pcmC", "srat", "damr", "dac3", "dec3", "dac4", "dOps", "dfLa", "alac", "ddts", "udts", "dmlp",
    "mhaC", "mhaP", "iacb", "SA3D",
    // Encryption
    "sinf",
)

/**
 * The codecs whose setup is in one of these boxes, or that need none. In others an unknown box could
 * be the setup, without which nobody can play the track.
 */
private val knownCodecs = setOf(
    // Video
    "avc1", "avc2", "avc3", "avc4", "dva1", "dvav", "hvc1", "hev1", "dvh1", "dvhe", "lhv1", "lhe1", "vvc1", "vvi1", "evc1",
    "av01", "dav1", "vp08", "vp09", "apv1", "mp4v", "s263", "mjp2",
    // Sound
    "mp4a", "ac-3", "ec-3", "ac-4", "Opus", "fLaC", "alac", "samr", "sawb", "sawp", "dtsc", "dtse", "dtsh", "dtsl", "dtsx",
    "mlpa", "mha1", "mha2", "mhm1", "mhm2", "iamf",
    "ulaw", "alaw", "in24", "in32", "fl32", "fl64", "raw ", "NONE", "sowt", "twos", "lpcm", "ipcm", "fpcm",
)

/** Spatial sound of the iPhone, next to AAC. Its boxes are not published, so they stay. */
private const val SPATIAL = "apac"

private val metadata = setOf("udta", "meta", "uuid")
private val droppable = setOf("udta", "meta", "free", "skip", "wide")

/** Videos made of photos in a format that can hold metadata in each of them. */
private val photoEntries = setOf("jpeg", "mjpa", "mjpb", "mjpg", "dmb1", "AVDJ", "AVRn", "png ", "tiff", "gif ")

/** The codes in `esds` for JPEG, PNG and JPEG 2000. */
private val photoCodes = 0x6CL..0x6EL

/** The bytes of a sample of these; the others go by the number of bits. */
private val widths = mapOf("ulaw" to 1L, "alaw" to 1L, "in24" to 3L, "in32" to 4L, "fl32" to 4L, "fl64" to 8L)
private val uncompressed = widths.keys + setOf("raw ", "NONE", "sowt", "twos", "lpcm", "ipcm", "fpcm")

/** Every [samples] samples of a sound have [bytes] bytes. */
private data class Frames(val samples: Long, val bytes: Long, val uncompressed: Boolean)

/**
 * Empties the names of the encoder and unknown boxes in `stsd`. Returns how to tell the size of the
 * samples: for sound, QuickTime often counts bytes there that are none.
 */
internal fun BoxFile.cleanEntries(descriptions: Box, sound: Boolean): SampleRule {
    val version = fields(descriptions).number(1)
    val entries = entries(descriptions)
    val frames = entries.map { entry ->
        if (entry.payload + (if (sound) AUDIO_ENTRY else VIDEO_ENTRY) > entry.end) throw NotCleanable("a box is too short")
        zero(entry.payload + VENDOR, entry.payload + VENDOR + 4)
        if (sound) cleanSoundEntry(entry, version) else null.also { cleanVideoEntry(entry) }
    }.distinct()
    if (frames.size > 1) throw NotCleanable("sound of several kinds")
    return if (sound) soundRule(frames.firstOrNull()) else pictureRule
}

private val pictureRule = SampleRule { _, common, named ->
    if (common == 1L) throw NotCleanable("pictures of one byte")
    named
}

/** Blanks the boxes in [entry] that nobody needs to play it. */
private fun BoxFile.cleanEntryBoxes(entry: Box, children: List<Box>) {
    if (entry.type == SPATIAL) {
        children.forEach { if (it.type in metadata) blank(it) }
        return
    }
    if (entry.type !in knownCodecs && children.any { it.type !in inEntry && it.type !in droppable }) throw NotCleanable("unknown codec")
    blankOthers(children, inEntry)
}

private fun BoxFile.cleanVideoEntry(entry: Box) {
    if (entry.type in photoEntries) throw NotCleanable("a video made of photos")
    val name = entry.payload + COMPRESSOR_NAME
    zero(name, name + COMPRESSOR_NAME_SIZE)
    val children = children(entry.payload + VIDEO_ENTRY, entry.end)
    cleanEntryBoxes(entry, children)
    for (box in children) {
        if (entry.type == "mp4v" && box.type == "esds" && objectType(box) in photoCodes) throw NotCleanable("a video made of photos")
        // The name of the tool that made a video of 360 degrees.
        if (box.type == "sv3d") children(box).forEach { if (it.type == "svhd") zero(it.payload + 4, it.end) }
    }
}

/** The code of the format in `esds`, or -1 if it does not name any. */
private fun BoxFile.objectType(box: Box): Long {
    val fields = fields(box, 4)
    fun skipLength() {
        var count = 1
        while (fields.number(1) and 0x80 != 0L) if (++count > 4) throw NotCleanable("length too long")
    }
    if (fields.number(1) == 3L) {
        skipLength()
        fields.skip(2)
        val flags = fields.number(1).toInt()
        if (flags and 0x80 != 0) fields.skip(2)
        if (flags and 0x40 != 0) fields.skip(fields.number(1).toInt())
        if (flags and 0x20 != 0) fields.skip(2)
    } else {
        fields.skip(2)
    }
    if (fields.number(1) != 4L) return -1
    skipLength()
    return fields.number(1)
}

private fun BoxFile.cleanSoundEntry(entry: Box, descriptionVersion: Long): Frames? {
    val fields = fields(entry, 8)
    // Only QuickTime has longer entries; in MP4 the description has version 1 if the entry has.
    val version = fields.number(2).let { if (descriptionVersion == 0L) it else 0 }
    fields.skip(6)
    val channels = fields.number(2)
    val bits = fields.number(2)
    fields.skip(8)
    var samples = 0L
    var bytes = 0L
    when (version) {
        0L -> Unit
        1L -> {
            samples = fields.number(4)
            fields.skip(4)
            bytes = fields.number(4)
            fields.skip(4)
        }
        2L -> {
            fields.skip(28)
            bytes = fields.number(4)
            samples = fields.number(4)
        }
        else -> throw NotCleanable("unknown version")
    }
    val children = children(fields.position, entry.end)
    cleanEntryBoxes(entry, children)

    val packed = if (samples > 0 && bytes > 0) Frames(samples, bytes, entry.type in uncompressed) else null
    if (entry.type !in uncompressed) return packed
    if (version == 2L) return packed ?: throw NotCleanable("sound of unknown size")
    // In MP4 the real number of bits is in pcmC; the entry itself often says 16.
    val realBits = if (children.any { it.type == "pcmC" }) fields(children.single("pcmC"), 5).number(1) else bits
    val width = widths[entry.type] ?: if (realBits % 8 == 0L) realBits / 8 else 0
    val frame = width * channels
    if (frame == 0L || packed != null && packed.bytes != times(frame, packed.samples)) throw NotCleanable("sound of unknown size")
    return Frames(1, frame, true)
}

private fun soundRule(frames: Frames?) = SampleRule { count, common, named ->
    when {
        // Each sample has its own size. A frame of uncompressed sound is never cut.
        common == 0L -> if (frames != null && frames.uncompressed && (named % frames.bytes != 0L || named < times(count, frames.bytes))) {
            throw NotCleanable("sound of unknown size")
        } else {
            named
        }
        frames == null && common > 1 || common == frames?.bytes -> named
        // One byte for each, whatever its size is.
        frames != null && common == 1L && count % frames.samples == 0L -> times(count / frames.samples, frames.bytes)
        else -> throw NotCleanable("sound of unknown size")
    }
}
