package eu.cleargallery.app.core.clean

import java.io.InputStream
import java.io.OutputStream

private const val SOI = 0xD8
private const val EOI = 0xD9
private const val SOS = 0xDA
private const val DNL = 0xDC
private const val APP0 = 0xE0
private const val APP1 = 0xE1
private const val APP2 = 0xE2
private const val APP14 = 0xEE

/** The start of frame markers; the gaps are DHT, JPG and DAC. */
private val frames = (0xC0..0xCF).toSet() - setOf(0xC4, 0xC8, 0xCC)

/** Needed to decode the picture: DHT, DAC, DQT and DRI. */
private val tables = setOf(0xC4, 0xCC, 0xDB, 0xDD)

private val jfifName = "JFIF\u0000".toByteArray(Charsets.ISO_8859_1)
private val profileName = "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1)
private val adobeName = "Adobe".toByteArray(Charsets.ISO_8859_1)

internal fun cleanJpeg(source: InputStream, target: OutputStream, checkActive: () -> Unit) {
    val input = Source(source, checkActive)
    if (input.read() != 0xFF || input.read() != SOI) throw NotCleanable("no JPEG")
    target.marker(SOI)
    var exifSeen = false
    var framed = false
    var lines = 0
    var scanned = false
    // The marker that ended the image data, if that was read last.
    var next: Int? = null
    while (true) {
        checkActive()
        val marker = next ?: nextMarker(input)
        next = null
        if (marker == EOI) {
            if (!scanned) throw NotCleanable("no picture")
            target.marker(EOI)
            return
        }
        // Stuffed bytes, restarts, a second start and reserved codes have no place here. TEM has no length.
        if (marker < 0xC0 || marker in 0xD0..SOI) throw NotCleanable("unexpected marker")
        val length = input.byte() shl 8 or input.byte()
        if (length < 2) throw NotCleanable("segment too short")
        val payload = input.bytes(length - 2)
        when (marker) {
            APP0 -> if (payload.startsWith(jfifName) && payload.size >= 14) {
                // Without the thumbnail: its size is 0 x 0.
                target.segment(APP0, payload.copyOf(14).also { it.fill(0, 12) })
            }
            APP1 -> if (!exifSeen && payload.startsWith(exifName)) {
                exifSeen = true
                exifOrientation(payload)?.let { target.segment(APP1, exifName + orientationExif(it)) }
            }
            APP2 -> if (payload.startsWith(profileName)) target.segment(APP2, payload)
            APP14 -> if (payload.startsWith(adobeName)) target.segment(APP14, payload.copyOf(minOf(payload.size, 12)))
            // The line count is dropped, so the frame has to name it itself.
            DNL -> if (lines == 0) throw NotCleanable("line count after the picture")
            in tables -> target.segment(marker, payload)
            in frames -> {
                if (framed || payload.size < 6) throw NotCleanable("unexpected frame")
                framed = true
                lines = payload[1].toInt() and 0xFF shl 8 or (payload[2].toInt() and 0xFF)
                target.segment(marker, payload)
            }
            SOS -> {
                if (!framed) throw NotCleanable("no frame")
                scanned = true
                target.segment(SOS, payload)
                // A picture that is cut off here stays as far as it goes.
                next = copyScan(input, target) ?: return
            }
        }
    }
}

/** The code of the next marker. Like decoders, this passes over anything else between two segments. */
private fun nextMarker(input: Source): Int {
    var byte = input.byte()
    while (byte != 0xFF) byte = input.byte()
    while (byte == 0xFF) byte = input.byte()
    return byte
}

/** Copies the image data of a scan. Returns the marker that ends it, or null if the file ends first. */
private fun copyScan(input: Source, target: OutputStream): Int? {
    while (true) {
        var byte = input.read()
        if (byte < 0) return null
        if (byte != 0xFF) {
            target.write(byte)
            continue
        }
        // Further FF before a marker only fill up.
        while (byte == 0xFF) byte = input.read()
        if (byte < 0) return null
        // A stuffed FF or a restart marker is part of the data.
        if (byte != 0 && byte !in 0xD0..0xD7) return byte
        target.marker(byte)
    }
}

private fun OutputStream.marker(code: Int) {
    write(0xFF)
    write(code)
}

private fun OutputStream.segment(marker: Int, payload: ByteArray) {
    marker(marker)
    write(payload.size + 2 shr 8)
    write(payload.size + 2)
    write(payload)
}
