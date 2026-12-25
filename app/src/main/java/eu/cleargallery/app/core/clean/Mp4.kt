package eu.cleargallery.app.core.clean

import java.io.RandomAccessFile

private val topLevel = setOf("ftyp", "moov", "mdat")
private val inInformation = setOf("vmhd", "smhd", "nmhd", "gmhd", "hdlr", "dinf", "stbl")
private val inTable = setOf(
    "stsd", "stts", "ctts", "cslg", "stss", "stps", "stsc", "stsz", "stz2", "stco", "co64",
    "sgpd", "sbgp", "sdtp", "stsh", "stdp", "padb", "subs",
)

/**
 * Empties the metadata of MP4, MOV and 3GP in place, with everything in `mdat` that is no picture or
 * sound. The size of the file and all positions stay, only what is no box at its end is cut off.
 */
internal fun cleanMp4(file: RandomAccessFile, checkActive: () -> Unit) {
    val boxes = BoxFile(file, checkActive)
    val top = boxes.topLevel("moov", "mdat", cutSecond = false)
    val movie = top.single("moov")
    val media = MediaData(top.filter { it.type == "mdat" })
    boxes.blankOthers(top, topLevel)
    boxes.cleanBrands(top.first(), "isom")
    cleanMovie(boxes, movie, media, setOf("vide", "soun"), setOf("tkhd", "edts", "mdia"))
    media.clear(boxes)
}

/** Cleans [movie] and removes all tracks but those of the [handlers]. [media] learns which samples stay. */
internal fun cleanMovie(boxes: BoxFile, movie: Box, media: MediaData, handlers: Set<String>, inTrack: Set<String>) {
    val children = boxes.children(movie)
    if (children.any { it.type == "mvex" || it.type == "cmov" }) throw NotCleanable("fragments or a compressed header")
    boxes.blankOthers(children, setOf("mvhd", "trak"))
    boxes.clearTimes(children.single("mvhd"))
    var kept = 0
    for (track in children) {
        if (track.type != "trak") continue
        val parts = boxes.children(track)
        val inMedia = boxes.children(parts.single("mdia"))
        val information = boxes.children(inMedia.single("minf"))
        val table = boxes.children(information.single("stbl"))
        val handler = boxes.fields(inMedia.single("hdlr"), 8).text(4)
        if (handler !in handlers) {
            boxes.forEachChunk(table, { _, _, named -> named }, media::remove)
            boxes.blank(track)
            continue
        }
        kept++
        // It names more data outside of the samples, for decryption.
        if (table.any { it.type == "saio" }) throw NotCleanable("encrypted")
        boxes.blankOthers(parts, inTrack)
        boxes.blankOthers(inMedia, setOf("mdhd", "hdlr", "minf"))
        boxes.blankOthers(information, inInformation)
        boxes.blankOthers(table, inTable)
        boxes.clearTimes(parts.single("tkhd"))
        boxes.clearTimes(inMedia.single("mdhd"))
        (inMedia + information).forEach { if (it.type == "hdlr") boxes.clearHandler(it) }
        information.forEach { if (it.type == "dinf") boxes.cleanDataReferences(it) }
        val rule = boxes.cleanEntries(table.single("stsd"), sound = handler == "soun")
        boxes.forEachChunk(table, rule, media::keep)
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

/** The maker and the name in plain text behind the type of the handler. */
internal fun BoxFile.clearHandler(box: Box) = zero(box.payload + 12, box.end)

/** Data in other files, or a path to this one, is refused. */
internal fun BoxFile.cleanDataReferences(information: Box) {
    val children = children(information)
    blankOthers(children, setOf("dref"))
    for (references in children) {
        if (references.type != "dref") continue
        for (entry in entries(references)) {
            val fields = fields(entry)
            if (fields.number(4) and 1 == 0L) throw NotCleanable("data in another file")
            while (!fields.atEnd()) if (fields.number(1) != 0L) throw NotCleanable("a path")
        }
    }
}
