package eu.cleargallery.app.core.clean

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/** Put into everything that has to go, so a test can look for it. */
const val SECRET = "SECRET-PLACE"

fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)
fun join(vararg parts: ByteArray) = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()

fun be16(value: Int) = bytes(value shr 8, value)
fun be32(value: Int) = bytes(value shr 24, value shr 16, value shr 8, value)
fun le16(value: Int) = bytes(value, value shr 8)
fun le32(value: Int) = bytes(value, value shr 8, value shr 16, value shr 24)

fun ByteArray.indexOf(part: ByteArray, from: Int = 0): Int =
    (from..size - part.size).firstOrNull { at -> part.indices.all { this[at + it] == part[it] } } ?: -1

operator fun ByteArray.contains(text: String) = indexOf(ascii(text)) >= 0

/** Runs one of the cleaners on [file]. */
fun cleaned(file: ByteArray, cleaner: (java.io.InputStream, java.io.OutputStream, () -> Unit) -> Unit): ByteArray =
    ByteArrayOutputStream().also { cleaner(ByteArrayInputStream(file), it) {} }.toByteArray()

// EXIF

/** TIFF data with one IFD: the orientation, if any, between a make and a pointer to GPS data. */
fun tiff(orientation: Int?, little: Boolean = false): ByteArray {
    fun u16(value: Int) = if (little) le16(value) else be16(value)
    fun u32(value: Int) = if (little) le32(value) else be32(value)
    val count = if (orientation == null) 2 else 3
    val data = 8 + 2 + count * 12 + 4
    return join(
        ascii(if (little) "II" else "MM"), u16(42), u32(8), u16(count),
        u16(0x010F), u16(2), u32(SECRET.length), u32(data),
        if (orientation == null) ByteArray(0) else join(u16(0x0112), u16(3), u32(1), u16(orientation), u16(0)),
        u16(0x8825), u16(4), u32(1), u32(data),
        u32(0),
        ascii("$SECRET make model 2026:12:24 gps thumbnail"),
    )
}

/** The TIFF data a cleaner writes: only the orientation. */
fun onlyOrientation(orientation: Int) = join(
    ascii("MM"), be16(42), be32(8), be16(1), be16(0x0112), be16(3), be32(1), be16(orientation), be16(0), be32(0),
)

// JPEG

val SOI = bytes(0xFF, 0xD8)
val EOI = bytes(0xFF, 0xD9)

fun segment(marker: Int, payload: ByteArray) = join(bytes(0xFF, marker), be16(payload.size + 2), payload)
fun exifSegment(tiff: ByteArray) = segment(0xE1, join(ascii("Exif\u0000\u0000"), tiff))
fun jfif(width: Int = 0, height: Int = 0, thumbnail: ByteArray = ByteArray(0)) =
    segment(0xE0, join(ascii("JFIF\u0000"), bytes(1, 2, 1, 0, 72, 0, 72, width, height), thumbnail))
fun icc(number: Int, count: Int, data: String) = segment(0xE2, join(ascii("ICC_PROFILE\u0000"), bytes(number, count), ascii(data)))

val DQT = segment(0xDB, ByteArray(65) { it.toByte() })
val SOF = segment(0xC0, bytes(8, 0, 16, 0, 16, 1, 1, 0x11, 0))
// One table with a code of 2 bits and two of 3 bits.
val DHT = segment(0xC4, join(bytes(0, 0, 1, 2), ByteArray(13), bytes(5, 6, 7)))
val SOS = segment(0xDA, bytes(1, 1, 0, 0, 63, 0))

/** Entropy coded data with a stuffed FF and two restart markers. */
val SCAN = bytes(1, 2, 0xFF, 0x00, 3, 0xFF, 0xD0, 4, 5, 0xFF, 0xD1, 0xFF, 0x00)

fun jpeg(vararg before: ByteArray) = join(SOI, *before, DQT, SOF, DHT, SOS, SCAN, EOI)

// PNG

val PNG_SIGNATURE = bytes(0x89, 'P'.code, 'N'.code, 'G'.code, 13, 10, 26, 10)

fun chunk(type: String, data: ByteArray = ByteArray(0)): ByteArray {
    val crc = CRC32().apply {
        update(ascii(type))
        update(data)
    }
    return join(be32(data.size), ascii(type), data, be32(crc.value.toInt()))
}

val IHDR = chunk("IHDR", join(be32(16), be32(16), bytes(8, 2, 0, 0, 0)))
val IDAT = chunk("IDAT", ByteArray(100) { (it * 7).toByte() })
val IEND = chunk("IEND")

fun png(vararg chunks: ByteArray) = join(PNG_SIGNATURE, *chunks)

// WebP

fun riffChunk(type: String, data: ByteArray) = join(ascii(type), le32(data.size), data, ByteArray(data.size and 1))

fun webp(vararg chunks: ByteArray): ByteArray {
    val body = join(ascii("WEBP"), *chunks)
    return join(ascii("RIFF"), le32(body.size), body)
}

fun vp8x(flags: Int) = riffChunk("VP8X", join(bytes(flags, 0, 0, 0), bytes(15, 0, 0), bytes(15, 0, 0)))

// GIF

fun subBlocks(vararg blocks: ByteArray) = join(*blocks.map { join(bytes(it.size), it) }.toTypedArray(), bytes(0))
fun extension(label: Int, vararg blocks: ByteArray) = join(bytes(0x21, label), subBlocks(*blocks))

// Boxes: MP4 and HEIF

fun be64(value: Long) = join(be32((value shr 32).toInt()), be32(value.toInt()))

fun box(type: String, vararg parts: ByteArray) = join(*parts).let { join(be32(it.size + 8), ascii(type), it) }

/** The same with a size of 64 bits. */
fun largeBox(type: String, vararg parts: ByteArray) = join(*parts).let { join(be32(1), ascii(type), be64(it.size + 16L), it) }

fun fullBox(type: String, version: Int, vararg parts: ByteArray) = box(type, bytes(version, 0, 0, 0), *parts)

fun ftyp(brand: String) = ftyp(brand, 0, brand)
fun ftyp(brand: String, minor: Int, vararg compatible: String) =
    box("ftyp", ascii(brand), be32(minor), *compatible.map(::ascii).toTypedArray())

/** A handler with a name, in `mdia` and `meta`. */
fun hdlr(type: String, name: String) = fullBox("hdlr", 0, be32(0), ascii(type), ByteArray(12), ascii(name), bytes(0))

fun isZero(bytes: ByteArray) = bytes.all { it == 0.toByte() }

/** Runs [cleaner] on [data] in [file] and returns what is in the file afterwards. */
fun cleanedInPlace(file: java.io.File, data: ByteArray, cleaner: (java.io.RandomAccessFile, () -> Unit) -> Unit): ByteArray {
    file.writeBytes(data)
    java.io.RandomAccessFile(file, "rw").use { cleaner(it) {} }
    return file.readBytes()
}
