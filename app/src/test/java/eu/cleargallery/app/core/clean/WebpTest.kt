package eu.cleargallery.app.core.clean

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebpTest {
    @get:Rule val folder = TemporaryFolder()

    private fun clean(file: ByteArray): ByteArray {
        val target: File = folder.newFile()
        // Something longer than the result, which must not survive.
        target.writeBytes(ByteArray(file.size + 100) { 'x'.code.toByte() })
        RandomAccessFile(target, "rw").use { cleanWebp(ByteArrayInputStream(file), it) {} }
        val result = target.readBytes()
        assertEquals(result.size - 8, result.littleEndian(4))
        return result
    }

    private fun ByteArray.littleEndian(at: Int) = (0..3).sumOf { (this[at + it].toInt() and 0xFF) shl (8 * it) }

    private val picture = riffChunk("VP8 ", ByteArray(101) { it.toByte() })
    private val profile = riffChunk("ICCP", ascii("profile"))
    private val exif = riffChunk("EXIF", tiff(null))
    private val xmp = riffChunk("XMP ", ascii("<x>$SECRET</x>"))

    @Test fun exifXmpAndUnknownChunksGoAndTheirFlagsAreCleared() {
        val file = webp(vp8x(0x2C), profile, picture, exif, xmp, riffChunk("JUNK", ascii(SECRET)))
        assertArrayEquals(webp(vp8x(0x20), profile, picture), clean(file))
    }

    @Test fun aRotationIsAllThatIsKeptOfTheExif() {
        val expected = webp(vp8x(0x08), picture, riffChunk("EXIF", onlyOrientation(6)))
        for (data in listOf(tiff(6), join(ascii("Exif\u0000\u0000"), tiff(6, little = true)))) {
            assertArrayEquals(expected, clean(webp(vp8x(0x0C), picture, riffChunk("EXIF", data), xmp)))
        }
    }

    @Test fun aSimpleFileStaysAsItIs() {
        for (type in listOf("VP8 ", "VP8L")) {
            val file = webp(riffChunk(type, ByteArray(101) { it.toByte() }))
            assertArrayEquals(file, clean(file))
        }
    }

    @Test fun aSimpleFileHasNoPlaceForARotation() {
        assertArrayEquals(webp(picture), clean(webp(picture, riffChunk("EXIF", tiff(6)))))
    }

    @Test fun anAnimationKeepsItsFrames() {
        val header = ByteArray(16) { 1 }
        val alpha = riffChunk("ALPH", ascii("alpha"))
        val large = riffChunk("VP8L", ByteArray(70_001) { it.toByte() })
        val anim = riffChunk("ANIM", ByteArray(6))
        val frames = arrayOf(riffChunk("ANMF", join(header, alpha, picture)), riffChunk("ANMF", join(header, large)))
        val file = webp(vp8x(0x12), anim, *frames)
        assertArrayEquals(file, clean(file))
    }

    @Test fun anUnknownChunkInsideAFrameGoes() {
        val header = ByteArray(16) { 1 }
        val frame = riffChunk("ANMF", join(header, picture, riffChunk("meta", ascii(SECRET))))
        assertArrayEquals(webp(vp8x(0x02), riffChunk("ANMF", join(header, picture))), clean(webp(vp8x(0x02), frame)))
    }

    @Test fun nothingAfterTheEndOrInPaddingGetsThrough() {
        val odd = join(ascii("VP8 "), le32(3), ascii("abc"), ascii("S"))
        assertArrayEquals(webp(riffChunk("VP8 ", ascii("abc"))), clean(join(webp(odd), ascii(SECRET))))
    }

    @Test fun aMissingLastPaddingByteIsAdded() {
        val whole = webp(riffChunk("VP8 ", ascii("abc")))
        val cut = join(ascii("RIFF"), le32(whole.size - 9), whole.copyOfRange(8, whole.size - 1))
        assertArrayEquals(whole, clean(cut))
    }

    @Test fun whatVp8xHidesInReservedBitsGoes() {
        val data = join(bytes(0xEC, 7, 7, 7), bytes(15, 0, 0), bytes(15, 0, 0), ascii(SECRET))
        assertArrayEquals(webp(vp8x(0x20), picture), clean(webp(riffChunk("VP8X", data), picture)))
    }

    @Test fun aSizeThatSaysEightMoreIsForgivenAfterAPicture() {
        val whole = webp(vp8x(0), picture)
        assertArrayEquals(whole, clean(join(ascii("RIFF"), le32(whole.size), whole.copyOfRange(8, whole.size))))
        for (more in listOf(9, 20)) {
            val cut = join(ascii("RIFF"), le32(whole.size - 8 + more), whole.copyOfRange(8, whole.size))
            assertThrows(NotCleanable::class.java) { clean(cut) }
        }
        val empty = join(ascii("RIFF"), le32(webp(vp8x(0)).size), webp(vp8x(0)).copyOfRange(8, 30))
        assertThrows(NotCleanable::class.java) { clean(empty) }
    }

    @Test fun aFileWithoutAPictureCannotBeCleaned() {
        val alpha = riffChunk("ALPH", ascii("alpha"))
        val files = listOf(
            webp(),
            webp(vp8x(0)),
            webp(vp8x(0x20), profile, alpha),
            webp(vp8x(0x02), riffChunk("ANIM", ByteArray(6))),
            webp(vp8x(0x02), riffChunk("ANMF", join(ByteArray(16), alpha))),
        )
        for (file in files) assertThrows(NotCleanable::class.java) { clean(file) }
    }

    @Test fun theAnimationHeaderHasExactlySixBytes() {
        val frame = riffChunk("ANMF", join(ByteArray(16), picture))
        val anim = riffChunk("ANIM", ByteArray(6) { 1 })
        val long = riffChunk("ANIM", join(ByteArray(6) { 1 }, ascii(SECRET)))
        assertArrayEquals(webp(vp8x(2), anim, frame), clean(webp(vp8x(2), long, frame)))
        assertThrows(NotCleanable::class.java) { clean(webp(vp8x(2), riffChunk("ANIM", ByteArray(5)), frame)) }
    }

    @Test fun aBrokenPictureCannotBeCleaned() {
        val whole = webp(vp8x(0), picture)
        val broken = listOf(
            ascii("RIFF"),
            join(ascii("RIFF"), le32(4), ascii("WAVE")),
            whole.copyOf(whole.size - 10),
            whole.copyOf(14),
            webp(picture, vp8x(0)),
            webp(riffChunk("VP8X", ByteArray(4)), picture),
            webp(join(ascii("EXIF"), le32(-1))),
            webp(join(ascii("VP8 "), le32(50), ascii("short"))),
            webp(vp8x(2), riffChunk("ANMF", ByteArray(8))),
            webp(vp8x(2), riffChunk("ANMF", join(ByteArray(16), ascii("VP8 "), le32(99)))),
        )
        for (file in broken) assertThrows(NotCleanable::class.java) { clean(file) }
    }
}
