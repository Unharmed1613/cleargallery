package eu.cleargallery.app.core.clean

import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

private val signature = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)

private val kept = setOf(
    "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "cHRM", "gAMA", "iCCP", "sBIT", "sRGB", "cICP", "mDCV", "cLLI", "bKGD", "pHYs",
    "acTL", "fcTL", "fdAT",
)
private val imageData = setOf("IDAT", "fdAT")

/** Kept chunks that only come in one size; another one would have room for something else. */
private val sizes = mapOf(
    "IHDR" to 13, "gAMA" to 4, "sRGB" to 1, "pHYs" to 9, "cHRM" to 32, "cICP" to 4, "mDCV" to 24, "cLLI" to 8,
    "acTL" to 8, "fcTL" to 26,
)

internal fun cleanPng(source: InputStream, target: OutputStream, checkActive: () -> Unit) {
    val input = Source(source, checkActive)
    if (!input.bytes(signature.size).contentEquals(signature)) throw NotCleanable("no PNG")
    target.write(signature)
    var first = true
    var exifSeen = false
    var pictured = false
    var orientation: Int? = null
    while (true) {
        checkActive()
        val header = input.bytes(8)
        val length = ByteBuffer.wrap(header).int
        val type = String(header, 4, 4, Charsets.ISO_8859_1)
        if (length < 0 || !type.all { it in 'a'..'z' || it in 'A'..'Z' }) throw NotCleanable("broken chunk")
        if (first != (type == "IHDR")) throw NotCleanable("no header or a second one")
        first = false
        if (length != (sizes[type] ?: length)) throw NotCleanable("chunk of the wrong size")
        if (type == "IDAT") pictured = true
        if (type !in imageData && length > MAX_BLOCK) throw NotCleanable("block too large")
        // Data and checksum.
        val rest = length + 4L
        when {
            type == "IEND" -> {
                if (!pictured) throw NotCleanable("no picture")
                // The rotation may follow the image data, so it is only written here.
                orientation?.let { target.chunk("eXIf", orientationExif(it)) }
                target.chunk("IEND", ByteArray(0))
                return
            }
            type == "eXIf" && !exifSeen -> {
                exifSeen = true
                orientation = exifOrientation(input.bytes(length))
                input.copy(4, null)
            }
            type in kept -> {
                target.write(header)
                input.copy(rest, target)
            }
            // An upper case first letter: the picture cannot be shown without it.
            type[0] in 'A'..'Z' -> throw NotCleanable("unknown critical chunk")
            else -> input.copy(rest, null)
        }
    }
}

private fun OutputStream.chunk(type: String, data: ByteArray) {
    val name = type.toByteArray(Charsets.ISO_8859_1)
    val crc = CRC32()
    crc.update(name)
    crc.update(data)
    write(ByteBuffer.allocate(4).putInt(data.size).array())
    write(name)
    write(data)
    write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
}
