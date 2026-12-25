package eu.cleargallery.app.core.clean

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

enum class Format(val extension: String) { JPEG("jpg"), PNG("png"), WEBP("webp"), GIF("gif"), HEIF("heic"), AVIF("avif"), MP4("mp4") }

private const val START = 12

private val heifBrands = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")
private val avifBrands = setOf("avif", "avis")

/** The format by the content, from the first 12 bytes; null if unknown. */
fun formatOf(start: ByteArray): Format? {
    fun at(offset: Int, text: String) =
        offset + text.length <= start.size && text.indices.all { start[offset + it] == text[it].code.toByte() }
    return when {
        at(0, "\u00FF\u00D8\u00FF") -> Format.JPEG
        at(0, "\u0089PNG\r\n\u001A\n") -> Format.PNG
        at(0, "RIFF") && at(8, "WEBP") -> Format.WEBP
        at(0, "GIF87a") || at(0, "GIF89a") -> Format.GIF
        at(4, "ftyp") && start.size >= START -> when (String(start, 8, 4, Charsets.ISO_8859_1)) {
            // Canon CR3, a raw picture.
            "crx " -> null
            in heifBrands -> Format.HEIF
            in avifBrands -> Format.AVIF
            else -> Format.MP4
        }
        else -> null
    }
}

/** The file cannot be cleaned: it is broken or holds something this app does not know. */
class NotCleanable(reason: String) : IOException(reason) // the reason never names the file

/**
 * Writes [source] without the metadata about where, when and with what it was made. The picture
 * itself is not encoded again. The color profile stays as it is, and it can name the maker of a
 * device. In videos, HEIC and AVIF, what the encoder wrote into the coded pictures and sound stays:
 * some cameras put the time or the place there, and some encoders their settings. The language, the
 * lengths and the setup of the decoders stay as well (with `wave` of QuickTime and all of `apac`, the
 * spatial sound of the iPhone), and so does the lens data of pictures and videos in 3D. HEIC keeps
 * the small preview inside it and its auxiliary images, such as a depth map, whose type can tell that
 * an Apple device was used. If it fails, [target] does not exist afterwards.
 */
fun clean(source: InputStream, target: File, checkActive: () -> Unit = {}) {
    var done = false
    try {
        checkActive()
        val input = BufferedInputStream(source)
        input.mark(START)
        val start = ByteArray(START)
        var length = 0
        while (length < START) {
            val read = input.read(start, length, START - length)
            if (read < 0) break
            length += read
        }
        input.reset()
        fun write(cleaner: (InputStream, OutputStream, () -> Unit) -> Unit) =
            FileOutputStream(target).buffered().use { cleaner(input, it, checkActive) }
        when (formatOf(start.copyOf(length))) {
            Format.JPEG -> write(::cleanJpeg)
            Format.PNG -> write(::cleanPng)
            Format.GIF -> write(::cleanGif)
            Format.WEBP -> RandomAccessFile(target, "rw").use { cleanWebp(input, it, checkActive) }
            Format.HEIF, Format.AVIF -> copyAndClean(input, target, checkActive, ::cleanHeif)
            Format.MP4 -> copyAndClean(input, target, checkActive, ::cleanMp4)
            null -> throw NotCleanable("unknown format")
        }
        done = true
    } finally {
        if (!done) target.delete()
    }
}

/** These formats name positions in the file, so it is copied whole and then emptied in place. */
private fun copyAndClean(source: InputStream, target: File, checkActive: () -> Unit, cleaner: (RandomAccessFile, () -> Unit) -> Unit) {
    FileOutputStream(target).use { output ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            checkActive()
            val read = source.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
        }
    }
    RandomAccessFile(target, "rw").use { cleaner(it, checkActive) }
}

/** A single segment or block other than image data is never larger than this. */
internal const val MAX_BLOCK = 16 * 1024 * 1024

/** Buffered reading for the cleaners. The file ending where more has to follow is [NotCleanable]. */
internal class Source(private val stream: InputStream, private val checkActive: () -> Unit) {
    private val buffer = ByteArray(64 * 1024)
    private var position = 0
    private var limit = 0

    private fun fill(): Boolean {
        if (position < limit) return true
        checkActive()
        var read = 0
        while (read == 0) read = stream.read(buffer)
        position = 0
        limit = maxOf(read, 0)
        return read > 0
    }

    fun atEnd() = !fill()

    /** The next byte, or -1 at the end. */
    fun read(): Int = if (fill()) buffer[position++].toInt() and 0xFF else -1

    fun byte(): Int = read().also { if (it < 0) cutOff() }

    fun bytes(count: Int): ByteArray {
        if (count !in 0..MAX_BLOCK) throw NotCleanable("block too large")
        val bytes = ByteArray(count)
        var done = 0
        while (done < count) {
            if (!fill()) cutOff()
            val step = minOf(count - done, limit - position)
            buffer.copyInto(bytes, done, position, position + step)
            position += step
            done += step
        }
        return bytes
    }

    /** Passes the next [count] bytes on to [target], or drops them. */
    fun copy(count: Long, target: OutputStream?) {
        var left = count
        while (left > 0) {
            if (!fill()) cutOff()
            val step = minOf(left, (limit - position).toLong()).toInt()
            target?.write(buffer, position, step)
            position += step
            left -= step
        }
    }

    /** Passes everything before the next [end] on to [target] and reads past that. */
    fun copyUntil(end: Byte, target: OutputStream) {
        while (true) {
            if (!fill()) cutOff()
            // Image data is long, so nothing but the comparison is done for each byte.
            val bytes = buffer
            val from = position
            val to = limit
            var at = from
            while (at < to && bytes[at] != end) at++
            target.write(bytes, from, at - from)
            position = at
            if (at < to) {
                position++
                return
            }
        }
    }

    private fun cutOff(): Nothing = throw NotCleanable("cut off")
}

internal val exifName = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

internal fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

/** The rotation in EXIF data, with or without its name in front, if it is one of 2 to 8; else null. */
internal fun exifOrientation(exif: ByteArray): Int? {
    val tiff = if (exif.startsWith(exifName)) exifName.size else 0
    val little = when {
        exif.size - tiff < 8 -> return null
        exif[tiff] == 'I'.code.toByte() && exif[tiff + 1] == 'I'.code.toByte() -> true
        exif[tiff] == 'M'.code.toByte() && exif[tiff + 1] == 'M'.code.toByte() -> false
        else -> return null
    }

    // An unsigned number of [size] bytes at [offset] in the TIFF data; null if it is not all there.
    fun number(offset: Long, size: Int): Long? {
        if (offset < 0 || offset + size > exif.size - tiff) return null
        var value = 0L
        for (index in 0 until size) {
            val byte = exif[tiff + offset.toInt() + if (little) size - 1 - index else index]
            value = value shl 8 or (byte.toLong() and 0xFF)
        }
        return value
    }
    if (number(2, 2) != 42L) return null
    val directory = number(4, 4) ?: return null
    val count = number(directory, 2) ?: return null
    for (index in 0 until count) {
        val entry = directory + 2 + index * 12
        if ((number(entry, 2) ?: return null) != 0x0112L) continue
        // One SHORT.
        if (number(entry + 2, 2) != 3L || number(entry + 4, 4) != 1L) return null
        return number(entry + 8, 2)?.toInt()?.takeIf { it in 2..8 }
    }
    return null
}

/** New EXIF data that holds the rotation and nothing else. */
internal fun orientationExif(orientation: Int) = byteArrayOf(
    'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, // big endian, one directory at 8
    0, 1, // one entry
    0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, // Orientation, one SHORT
    0, 0, 0, 0, // no further directory
)
