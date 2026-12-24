package eu.cleargallery.app.core.clean

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GifTest {
    private fun clean(file: ByteArray) = cleaned(file, ::cleanGif)

    // A screen of 16 x 16 with a global table of four colors.
    private val head = join(ascii("GIF89a"), le16(16), le16(16), bytes(0x81, 0, 0), ByteArray(12) { it.toByte() })
    private val trailer = bytes(0x3B)

    private fun delay(hundredths: Int) = extension(0xF9, join(bytes(4), le16(hundredths), bytes(0)))
    private fun frame(local: Boolean = false) = join(
        bytes(0x2C), le16(0), le16(0), le16(16), le16(16),
        if (local) join(bytes(0x80), ByteArray(6) { 9 }) else bytes(0),
        bytes(2), subBlocks(ByteArray(255) { it.toByte() }, ascii("rest")),
    )

    private val loop = extension(0xFF, ascii("NETSCAPE2.0"), bytes(1, 0, 0))
    private val animexts = extension(0xFF, ascii("ANIMEXTS1.0"), bytes(1, 5, 0))
    private val animation = join(head, loop, delay(10), frame(), delay(20), frame(true), delay(30), frame(), trailer)

    @Test fun framesDelaysAndTheEndlessLoopStay() {
        assertArrayEquals(animation, clean(animation))
        val other = join(ascii("GIF87a"), head.copyOfRange(6, head.size), animexts, frame(), trailer)
        assertArrayEquals(other, clean(other))
    }

    @Test fun commentsTextAndXmpGo() {
        val comment = extension(0xFE, ascii(SECRET))
        val xmp = extension(0xFF, ascii("XMP DataXMP"), ascii("<x>$SECRET</x>"))
        val unknown = extension(0x99, ascii(SECRET))
        val application = extension(0xFF, ascii("OTHERAPP1.0"), ascii(SECRET))
        val file = join(head, comment, xmp, loop, unknown, delay(10), comment, frame(), application, trailer)
        assertArrayEquals(join(head, loop, delay(10), frame(), trailer), clean(file))
    }

    @Test fun xmpAsItIsWrittenGoes() {
        // The XMP is not cut into sub blocks; a trailer of 258 bytes lets any reader find its end.
        val magic = join(bytes(1), ByteArray(256) { (255 - it).toByte() }, bytes(0))
        val xmp = join(bytes(0x21, 0xFF, 11), ascii("XMP DataXMP"), ascii("<x:xmpmeta>$SECRET ".repeat(40)), magic)
        assertArrayEquals(animation, clean(join(head, loop, xmp, animation.copyOfRange(head.size + loop.size, animation.size))))
    }

    @Test fun zeroBytesBetweenBlocksAreSkipped() {
        val file = join(head, bytes(0), delay(10), bytes(0, 0), frame(), bytes(0), trailer)
        assertArrayEquals(join(head, delay(10), frame(), trailer), clean(file))
    }

    @Test fun aMissingTrailerAfterAFrameIsAdded() {
        val whole = join(head, frame(), trailer)
        for (end in listOf(ByteArray(0), bytes(0), delay(10), extension(0xFE, ascii(SECRET)))) {
            assertArrayEquals(whole, clean(join(head, frame(), end)))
        }
    }

    @Test fun aLoopIsSaidOnlyOnce() {
        val twice = extension(0xFF, ascii("NETSCAPE2.0"), bytes(1, 0, 0), bytes(1, 7, 7), bytes(2, 1, 0, 0, 0), bytes(2, 9, 9, 9, 9))
        val once = extension(0xFF, ascii("NETSCAPE2.0"), bytes(1, 0, 0), bytes(2, 1, 0, 0, 0))
        assertArrayEquals(join(head, once, frame(), trailer), clean(join(head, twice, frame(), trailer)))
    }

    @Test fun plainTextGoesWithItsControlBlock() {
        val text = extension(0x01, ByteArray(12), ascii(SECRET))
        val file = join(head, delay(10), text, frame(), trailer)
        assertArrayEquals(join(head, frame(), trailer), clean(file))
    }

    @Test fun nothingElseHidesInTheKeptExtensions() {
        val netscape = extension(0xFF, ascii("NETSCAPE2.0"), ascii(SECRET), bytes(1, 0, 0), bytes(9, 9, 9))
        val control = extension(0xF9, bytes(4, 10, 0, 0), ascii(SECRET))
        val file = join(head, netscape, control, frame(), trailer)
        assertArrayEquals(join(head, loop, delay(10), frame(), trailer), clean(file))
    }

    @Test fun nothingAfterTheEndGetsThrough() {
        assertArrayEquals(animation, clean(join(animation, ascii(SECRET))))
    }

    @Test fun aBrokenPictureCannotBeCleaned() {
        val broken = listOf(
            ascii("GIF89a"),
            ascii("GIF90a_______"),
            head.copyOf(head.size - 1),
            join(head, trailer),
            join(head, delay(10)),
            join(head, frame(), ascii(SECRET)),
            animation.copyOf(animation.size - 20),
            join(head, ascii(SECRET), trailer),
            join(head, extension(0xF9, ascii("abc")), frame(), trailer),
        )
        for (file in broken) assertThrows(NotCleanable::class.java) { clean(file) }
    }
}
