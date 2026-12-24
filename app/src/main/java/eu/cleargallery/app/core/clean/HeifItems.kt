package eu.cleargallery.app.core.clean

import java.io.InputStream
import java.io.OutputStream

/** Properties that say how to decode or show a picture. */
private val pictureProperties = setOf(
    // Setup of the decoder and which layers to decode
    "hvcC", "lhvC", "av1C", "a1op", "a1lx", "lsel", "tols", "oinf",
    // Size, layout and what an additional picture is for
    "ispe", "pixi", "pasp", "clap", "irot", "imir", "iscl", "rloc", "auxC", "rrtp",
    // The cameras of a picture in 3D
    "cmin", "cmex",
    // Color and brightness
    "colr", "clli", "mdcv", "cclv", "amve", "ndwt", "reve",
)

/**
 * Empties the properties in `iprp` that do not belong to the picture. They keep their type and place,
 * as `ipma` counts them. If a picture that [stays] cannot do without one of them, it is refused.
 */
internal fun BoxFile.cleanProperties(properties: Box, stays: (Long) -> Boolean) {
    val children = children(properties)
    blankOthers(children, setOf("ipco", "ipma"))
    val all = children(children.single("ipco"))
    all.forEach { if (it.type !in pictureProperties) zero(it.payload, it.end) }
    for (association in children) {
        if (association.type != "ipma") continue
        val fields = fields(association)
        val wideItem = fields.number(1) > 0
        val wideIndex = fields.number(3) and 1 == 1L
        val essential = if (wideIndex) 0x8000 else 0x80
        for (entry in 0 until fields.number(4)) {
            val kept = stays(fields.number(if (wideItem) 4 else 2))
            repeat(fields.number(1).toInt()) {
                val value = fields.number(if (wideIndex) 2 else 1).toInt()
                val index = value and essential - 1
                if (index > all.size) throw NotCleanable("no such property")
                if (kept && index > 0 && value and essential != 0 && all[index - 1].type !in pictureProperties) {
                    throw NotCleanable("needs an unknown property")
                }
            }
        }
    }
}

/** What stays must only refer to items that are [known], or the picture would lack something. */
internal fun BoxFile.checkReferences(references: Box, stays: (Long) -> Boolean, known: (Long) -> Boolean) {
    val size = if (fields(references).number(1) == 0L) 2 else 4
    for (reference in children(references.payload + 4, references.end)) {
        val fields = fields(reference)
        if (!stays(fields.number(size))) continue
        repeat(fields.number(2).toInt()) { if (!known(fields.number(size))) throw NotCleanable("needs an unknown item") }
    }
}

/** Refuses a JPEG in [extents] that is not the same after cleaning. */
internal fun BoxFile.checkJpeg(extents: List<Extent>) {
    val same = ItemData(this, extents)
    val compare = object : OutputStream() {
        override fun write(b: Int) {
            if (same.read() != b and 0xFF) throw NotCleanable("a JPEG with metadata")
        }
    }
    cleanJpeg(ItemData(this, extents), compare) {}
    if (same.read() >= 0) throw NotCleanable("data behind a JPEG")
}

/** The data of an item, one extent after the other. Reading calls checkActive in [BoxFile]. */
private class ItemData(private val file: BoxFile, private val extents: List<Extent>) : InputStream() {
    private var next = 0
    private var fields: BoxFile.Fields? = null

    override fun read(): Int {
        while (fields?.atEnd() != false) {
            val extent = extents.getOrNull(next++) ?: return -1
            fields = file.Fields(extent.from, extent.to)
        }
        return fields!!.number(1).toInt()
    }
}
