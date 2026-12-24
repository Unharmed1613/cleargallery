package eu.cleargallery.app.core.clean

import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val VP8X_SIZE = 10
private const val FRAME_HEADER = 16
private const val ANIM_SIZE = 6

/** The flags of VP8X that stay: color profile, transparency and animation. EXIF and XMP go. */
private const val KEPT_FLAGS = 0x20 or 0x10 or 0x02
private const val EXIF_FLAG = 0x08

private val frameData = setOf("ALPH", "VP8 ", "VP8L")
private val pictureData = setOf("VP8 ", "VP8L")

private class Chunk(val type: String, val size: Long)

// The size and the flags at the start are only known at the end, so this one goes back.
internal fun cleanWebp(source: InputStream, target: RandomAccessFile, checkActive: () -> Unit) {
    val input = Source(source, checkActive)
    val riff = input.chunk()
    if (riff.type != "RIFF" || String(input.bytes(4), Charsets.ISO_8859_1) != "WEBP") throw NotCleanable("no WebP")
    target.setLength(0)
    // The same place in the file as that of [target]. Not through its channel: only so Android says why a
    // write failed, which is how a full storage is told. Closing [target] closes it.
    val output = FileOutputStream(target.fd)
    output.chunk("RIFF", 0)
    output.name("WEBP")

    // What is left of the file as the RIFF size tells it.
    var left = riff.size - 4
    var flagsAt = -1L
    var flags = 0
    var exifSeen = false
    var orientation: Int? = null
    var first = true
    var pictured = false
    while (left >= 8) {
        // Some encoders count 8 bytes too many.
        if (left == 8L && pictured && input.atEnd()) break
        checkActive()
        val chunk = input.chunk()
        left -= 8
        if (chunk.size > left) throw NotCleanable("chunk too large")
        // The padding of the last chunk is sometimes missing; it is written anew anyway.
        val padding = minOf(chunk.size and 1, left - chunk.size)
        left -= chunk.size + padding
        when (chunk.type) {
            "VP8X" -> {
                if (!first || chunk.size < VP8X_SIZE) throw NotCleanable("unexpected header")
                val data = input.block(chunk.size)
                flags = data[0].toInt() and KEPT_FLAGS
                output.chunk("VP8X", VP8X_SIZE.toLong())
                flagsAt = target.filePointer
                output.write(flags)
                output.write(ByteArray(3))
                output.write(data, 4, VP8X_SIZE - 4)
            }
            "VP8 ", "VP8L", "ALPH" -> {
                output.chunk(chunk.type, chunk.size)
                input.copy(chunk.size, output)
                output.pad(chunk.size)
                if (chunk.type in pictureData) pictured = true
            }
            "ANIM" -> {
                if (chunk.size < ANIM_SIZE) throw NotCleanable("animation header too short")
                output.chunk("ANIM", ANIM_SIZE.toLong())
                output.write(input.bytes(ANIM_SIZE))
                input.copy(chunk.size - ANIM_SIZE, null)
            }
            "ICCP" -> {
                val data = input.block(chunk.size)
                output.chunk(chunk.type, chunk.size)
                output.write(data)
                output.pad(chunk.size)
            }
            "ANMF" -> if (copyFrame(input, chunk.size, target, output, checkActive)) pictured = true
            "EXIF" -> if (!exifSeen) {
                exifSeen = true
                orientation = exifOrientation(input.block(chunk.size))
            } else {
                input.copy(chunk.size, null)
            }
            else -> input.copy(chunk.size, null)
        }
        input.copy(padding, null)
        first = false
    }

    if (!pictured) throw NotCleanable("no picture")

    // A file without VP8X has no place for EXIF, and decoders do not look for it there.
    val rotation = orientation
    if (rotation != null && flagsAt >= 0) {
        val exif = orientationExif(rotation)
        output.chunk("EXIF", exif.size.toLong())
        output.write(exif)
        output.pad(exif.size.toLong())
        val end = target.filePointer
        target.seek(flagsAt)
        target.write(flags or EXIF_FLAG)
        target.seek(end)
    }
    target.patchSize(4, target.filePointer - 8)
}

/**
 * A frame of an animation holds chunks of its own, of which only the picture stays. Returns whether
 * there was one.
 */
private fun copyFrame(input: Source, size: Long, target: RandomAccessFile, output: OutputStream, checkActive: () -> Unit): Boolean {
    if (size < FRAME_HEADER) throw NotCleanable("frame too short")
    val sizeAt = target.filePointer + 4
    output.chunk("ANMF", 0)
    output.write(input.bytes(FRAME_HEADER))
    var left = size - FRAME_HEADER
    var pictured = false
    while (left >= 8) {
        checkActive()
        val chunk = input.chunk()
        left -= 8
        if (chunk.size > left) throw NotCleanable("chunk too large")
        val padding = minOf(chunk.size and 1, left - chunk.size)
        left -= chunk.size + padding
        if (chunk.type in pictureData) pictured = true
        if (chunk.type in frameData) {
            output.chunk(chunk.type, chunk.size)
            input.copy(chunk.size, output)
            output.pad(chunk.size)
        } else {
            input.copy(chunk.size, null)
        }
        input.copy(padding, null)
    }
    input.copy(left, null)
    val end = target.filePointer
    target.patchSize(sizeAt, end - sizeAt - 4)
    target.seek(end)
    return pictured
}

private fun Source.chunk(): Chunk {
    val header = ByteBuffer.wrap(bytes(8)).order(ByteOrder.LITTLE_ENDIAN)
    val type = String(header.array(), 0, 4, Charsets.ISO_8859_1)
    return Chunk(type, header.getInt(4).toLong() and 0xFFFFFFFFL)
}

private fun Source.block(size: Long): ByteArray {
    if (size > MAX_BLOCK) throw NotCleanable("block too large")
    return bytes(size.toInt())
}

private fun littleEndian(value: Long) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt()).array()

private fun OutputStream.name(type: String) = write(type.toByteArray(Charsets.ISO_8859_1))

private fun OutputStream.chunk(type: String, size: Long) {
    name(type)
    write(littleEndian(size))
}

private fun OutputStream.pad(size: Long) {
    if (size and 1 == 1L) write(0)
}

private fun RandomAccessFile.patchSize(at: Long, size: Long) {
    seek(at)
    write(littleEndian(size))
}
