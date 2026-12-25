package eu.cleargallery.app.core.clean

import java.io.RandomAccessFile

private const val MAX_EXTENTS = 100_000

private val topLevel = setOf("ftyp", "meta", "mdat", "moov")
private val inMeta = setOf("hdlr", "pitm", "iinf", "iloc", "iprp", "iref", "idat", "dinf", "grpl")

/** The items that make up the picture. */
private val pictureItems = setOf("hvc1", "hev1", "av01", "jpeg", "grid", "iden", "iovl", "tmap")

/** Known to be metadata. Everything else goes too, but the picture must not need it. */
private val metadataItems = setOf("Exif", "mime", "uri ")

/** Where the TIFF data starts, and that without any entry. */
private val emptyExif = byteArrayOf(0, 0, 0, 0, 'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, 0, 0, 0, 0, 0, 0)

internal class Extent(val item: Long, val from: Long, val to: Long)

/**
 * Empties the metadata of HEIC and AVIF in place, with everything in `mdat` and `idat` that is no
 * picture. The rotation is a property in `iprp` and stays. What is no box at the end, or a further
 * file, such as the video of a moving photo, is cut off.
 */
internal fun cleanHeif(file: RandomAccessFile, checkActive: () -> Unit) {
    val boxes = BoxFile(file, checkActive)
    val top = boxes.topLevel("meta", cutSecond = true)
    val meta = top.single("meta")
    boxes.blankOthers(top, topLevel)
    boxes.cleanBrands(top.first(), "mif1")
    val children = boxes.children(meta.payload + 4, meta.end)
    boxes.blankOthers(children, inMeta)
    for (box in children) {
        if (box.type == "hdlr") boxes.clearHandler(box)
        if (box.type == "dinf") boxes.cleanDataReferences(box)
    }
    val data = children.filter { it.type == "idat" }
    if (data.size > 1) throw NotCleanable("more than one idat")
    val media = MediaData((top.filter { it.type == "mdat" } + data).sortedBy { it.start })

    if (top.any { it.type == "moov" }) {
        // Sequences: the pictures and their transparency are tracks, and tref ties the two together.
        cleanMovie(boxes, top.single("moov"), media, setOf("pict", "auxv", "vide", "soun"), setOf("tkhd", "edts", "mdia", "tref"))
    }

    val types = boxes.itemTypes(children.single("iinf"))
    fun stays(item: Long) = types[item] in pictureItems
    val primary = boxes.fields(children.single("pitm")).run {
        val version = number(1)
        skip(3)
        number(if (version == 0L) 2 else 4)
    }
    if (!stays(primary)) throw NotCleanable("unknown kind of picture")
    for (box in children) {
        if (box.type == "iprp") boxes.cleanProperties(box, ::stays)
        if (box.type == "iref") boxes.checkReferences(box, ::stays) { stays(it) || types[it] in metadataItems }
    }

    val extents = boxes.extents(children.single("iloc"), data.firstOrNull(), top.last().end)
    for (extent in extents) {
        val size = extent.to - extent.from
        if (stays(extent.item)) media.keep(extent.from, size) else media.remove(extent.from, size)
    }
    val items = extents.groupBy { it.item }
    for ((item, parts) in items) if (types[item] == "jpeg") boxes.checkJpeg(parts)
    media.clear(boxes)
    for ((item, parts) in items) if (types[item] == "Exif") boxes.writeEmptyExif(parts)
}

/** The types of the items by their number. Names and content types are emptied on the way. */
private fun BoxFile.itemTypes(information: Box): Map<Long, String> {
    val version = fields(information).number(1)
    val types = HashMap<Long, String>()
    for (entry in entries(information, countSize = if (version == 0L) 2 else 4)) {
        if (entry.type != "infe") throw NotCleanable("unknown entry")
        val fields = fields(entry)
        val entryVersion = fields.number(1)
        if (entryVersion != 2L && entryVersion != 3L) throw NotCleanable("unknown version")
        fields.skip(3)
        val item = fields.number(if (entryVersion == 2L) 2 else 4)
        fields.skip(2)
        if (types.put(item, fields.text(4)) != null) throw NotCleanable("an item twice")
        zero(fields.position, entry.end)
    }
    return types
}

/** Where the data of the items is. A length of 0 reaches to the end of the file or of [data]. */
private fun BoxFile.extents(locations: Box, data: Box?, fileEnd: Long): List<Extent> {
    val fields = fields(locations)
    val version = fields.number(1).toInt()
    if (version > 2) throw NotCleanable("unknown version")
    fields.skip(3)
    val widths = fields.number(2).toInt()
    fun width(shift: Int) = (widths shr shift and 0xF).also { if (it != 0 && it != 4 && it != 8) throw NotCleanable("unknown width") }
    val offsetWidth = width(12)
    val lengthWidth = width(8)
    val baseWidth = width(4)
    val indexWidth = if (version == 0) 0 else width(0)
    val wide = if (version == 2) 4 else 2

    val extents = mutableListOf<Extent>()
    val seen = HashSet<Long>()
    for (index in 0 until fields.number(wide)) {
        val item = fields.number(wide)
        if (!seen.add(item)) throw NotCleanable("an item twice")
        val method = if (version == 0) 0 else fields.number(2).toInt() and 0xF
        val elsewhere = fields.number(2) != 0L
        val base = fields.number(baseWidth)
        val count = fields.number(2).toInt()
        if (count == 0) continue
        if (elsewhere || method > 1) throw NotCleanable("data in an unknown place")
        val (start, end) = when {
            method == 0 -> 0L to fileEnd
            data != null -> data.payload to data.end
            else -> throw NotCleanable("no idat")
        }
        if (extents.size + count > MAX_EXTENTS) throw NotCleanable("too many extents")
        repeat(count) {
            fields.skip(indexWidth)
            val offset = fields.number(offsetWidth)
            val length = fields.number(lengthWidth)
            // One after the other, so that no sum can be too large.
            val room = end - start
            if (base > room || offset > room - base || length > room - base - offset) throw NotCleanable("data in an unknown place")
            val from = start + base + offset
            extents += Extent(item, from, if (length == 0L) end else from + length)
        }
    }
    return extents
}

/** Some apps refuse a picture whose Exif item cannot be read. */
private fun BoxFile.writeEmptyExif(extents: List<Extent>) {
    if (extents.sumOf { it.to - it.from } < emptyExif.size) return
    var done = 0
    for (extent in extents) {
        val step = minOf(extent.to - extent.from, (emptyExif.size - done).toLong()).toInt()
        write(extent.from, emptyExif.copyOfRange(done, done + step))
        done += step
    }
}
