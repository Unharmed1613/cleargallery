package eu.cleargallery.app.core.clean

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

private const val EXTENSION = 0x21
private const val IMAGE = 0x2C
private const val TRAILER = 0x3B
private const val PLAIN_TEXT = 0x01
private const val CONTROL = 0xF9
private const val APPLICATION = 0xFF

/** The application extensions that say how often an animation runs. */
private val loops = setOf("NETSCAPE2.0", "ANIMEXTS1.0")

internal fun cleanGif(source: InputStream, target: OutputStream, checkActive: () -> Unit) {
    val input = Source(source, checkActive)
    val version = input.bytes(6)
    if (formatOf(version) != Format.GIF) throw NotCleanable("no GIF")
    target.write(version)
    val screen = input.bytes(7)
    target.write(screen)
    input.colorTable(screen[4].toInt(), target)
    // A control block belongs to the picture or text after it, so it waits for that.
    var control: ByteArray? = null
    var pictured = false
    while (true) {
        checkActive()
        when (input.read()) {
            // Padding that some encoders leave between blocks.
            0 -> {}
            // The trailer is sometimes missing; a file that ends between two blocks lacks nothing else.
            TRAILER, -1 -> {
                if (!pictured) throw NotCleanable("no picture")
                target.write(TRAILER)
                return
            }
            IMAGE -> {
                pictured = true
                control?.let { target.write(it) }
                control = null
                target.write(IMAGE)
                val descriptor = input.bytes(9)
                target.write(descriptor)
                input.colorTable(descriptor[8].toInt(), target)
                // The smallest code size of the compressed picture.
                target.write(input.byte())
                input.subBlocks { target.subBlock(it) }
                target.write(0)
            }
            EXTENSION -> when (input.byte()) {
                CONTROL -> control = input.control()
                APPLICATION -> input.application(target)
                PLAIN_TEXT -> {
                    control = null
                    input.subBlocks {}
                }
                else -> input.subBlocks {}
            }
            else -> throw NotCleanable("unknown block")
        }
    }
}

/** Copies the color table that the flags announce, if they do. */
private fun Source.colorTable(flags: Int, target: OutputStream) {
    if (flags and 0x80 != 0) target.write(bytes(3 shl (flags and 7) + 1))
}

/** Reads sub blocks up to the empty one that ends them. */
private inline fun Source.subBlocks(use: (ByteArray) -> Unit) {
    while (true) {
        val size = byte()
        if (size == 0) return
        use(bytes(size))
    }
}

private fun OutputStream.subBlock(data: ByteArray) {
    write(data.size)
    write(data)
}

/** The control block as it has to be: four bytes and nothing behind them. */
private fun Source.control(): ByteArray {
    if (byte() != 4) throw NotCleanable("broken control block")
    val data = bytes(4)
    subBlocks {}
    return byteArrayOf(EXTENSION.toByte(), CONTROL.toByte(), 4, *data, 0)
}

/** Keeps the extensions for looping, and of them only the two known sub blocks. */
private fun Source.application(target: OutputStream) {
    val size = byte()
    if (size == 0) return
    val name = bytes(size)
    if (String(name, Charsets.ISO_8859_1) !in loops) return subBlocks {}
    val kept = ByteArrayOutputStream()
    val seen = mutableSetOf<Byte>()
    subBlocks {
        // 1: how often the animation runs; 2: how much to buffer. Once each is all there is to say.
        val known = (it.size == 3 && it[0] == 1.toByte()) || (it.size == 5 && it[0] == 2.toByte())
        if (known && seen.add(it[0])) kept.subBlock(it)
    }
    target.write(EXTENSION)
    target.write(APPLICATION)
    target.subBlock(name)
    kept.writeTo(target)
    target.write(0)
}
