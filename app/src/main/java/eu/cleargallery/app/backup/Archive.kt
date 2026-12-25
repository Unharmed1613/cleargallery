package eu.cleargallery.app.backup

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val DATA = "backup.json"

/** Far more than any real one takes, so that a wrong file does not fill the memory. */
private const val LARGEST_DATA = 64 * 1024 * 1024

/** The app's own field of an entry: the size and the date, known before the content is read. */
private const val FIELD: Short = 0x4743
private const val FIELD_BYTES = 16

/** Tells a photo in the archive apart. [modifiedAt] is in seconds since 1970. */
data class MediaEntry(val path: MediaPath, val size: Long, val modifiedAt: Long)

/** Writes a backup as one ZIP file: the data of the app first, then any photos as they are. */
class ArchiveWriter(output: OutputStream) : Closeable {
    private val zip = ZipOutputStream(output.buffered(BUFFER))

    fun data(data: AppData) {
        zip.putNextEntry(ZipEntry(DATA))
        zip.write(encode(data).toByteArray())
        zip.closeEntry()
        // Photos and videos are compressed already.
        zip.setLevel(Deflater.NO_COMPRESSION)
    }

    /** [write] puts out the content. If it breaks off, the size tells whoever reads it. */
    fun media(entry: MediaEntry, write: (OutputStream) -> Unit) {
        zip.putNextEntry(
            ZipEntry(entry.path.toString()).apply {
                time = entry.modifiedAt * 1000
                extra = ByteBuffer.allocate(4 + FIELD_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort(FIELD).putShort(FIELD_BYTES.toShort())
                    .putLong(entry.size).putLong(entry.modifiedAt).array()
            },
        )
        try {
            write(zip)
        } finally {
            zip.closeEntry()
        }
    }

    override fun close() = zip.close()

    private companion object {
        const val BUFFER = 256 * 1024
    }
}

/** Reads a backup file from its start to its end: a ZIP file, or the data of the app alone. */
class ArchiveReader(input: InputStream) : Closeable {
    private val input = BufferedInputStream(input, 256 * 1024)

    /** Hands out the data first, then each photo. Of a photo as much is read as [onMedia] reads. */
    fun read(onData: (AppData) -> Unit, onMedia: (MediaEntry, InputStream) -> Unit) {
        input.mark(1)
        val first = input.read()
        input.reset()
        if (first == '{'.code) return onData(decode(text(input)))
        val zip = ZipInputStream(input)
        val start = zip.nextEntry
        if (start?.name != DATA) throw NotABackup()
        onData(decode(text(zip)))
        while (true) {
            val next = zip.nextEntry ?: break
            entryOf(next)?.let { onMedia(it, zip) }
        }
    }

    private fun text(from: InputStream): String {
        val bytes = ByteArrayOutputStream()
        val block = ByteArray(16 * 1024)
        while (true) {
            val count = from.read(block)
            if (count < 0) break
            bytes.write(block, 0, count)
            if (bytes.size() > LARGEST_DATA) throw NotABackup()
        }
        return bytes.toString("UTF-8")
    }

    private fun entryOf(entry: ZipEntry): MediaEntry? {
        val path = MediaPath.parse(entry.name) ?: return null
        val fields = ByteBuffer.wrap(entry.extra ?: return null).order(ByteOrder.LITTLE_ENDIAN)
        while (fields.remaining() >= 4) {
            val id = fields.getShort()
            val length = fields.getShort().toInt() and 0xFFFF
            if (length > fields.remaining()) return null
            if (id == FIELD && length == FIELD_BYTES) return MediaEntry(path, fields.getLong(), fields.getLong())
            fields.position(fields.position() + length)
        }
        return null
    }

    override fun close() = input.close()
}

/** Copies exactly [size] bytes, else throws: the source has changed or broken off. */
internal fun copyExactly(from: InputStream, to: OutputStream, size: Long, onBytes: (Int) -> Unit) {
    val block = ByteArray(256 * 1024)
    var left = size
    while (left > 0) {
        val count = from.read(block, 0, minOf(block.size.toLong(), left).toInt())
        if (count < 0) throw IOException("The file is shorter than it should be")
        to.write(block, 0, count)
        left -= count
        onBytes(count)
    }
}
