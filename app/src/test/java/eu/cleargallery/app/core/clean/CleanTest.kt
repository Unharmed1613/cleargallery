package eu.cleargallery.app.core.clean

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CleanTest {
    @get:Rule val folder = TemporaryFolder()

    // One frame of one pixel without a color table.
    private val gif = join(
        ascii("GIF89a"), le16(1), le16(1), bytes(0, 0, 0),
        bytes(0x2C), le16(0), le16(0), le16(1), le16(1), bytes(0, 2), subBlocks(bytes(0x44, 0x01)), bytes(0x3B),
    )
    private fun target() = File(folder.root, "target")

    private fun ftyp(brand: String) = join(be32(24), ascii("ftyp$brand"), ByteArray(12))

    @Test fun theFormatIsReadFromTheFirstBytes() {
        assertEquals(Format.JPEG, formatOf(jpeg()))
        assertEquals(Format.PNG, formatOf(png(IHDR)))
        assertEquals(Format.WEBP, formatOf(webp(vp8x(0))))
        assertEquals(Format.GIF, formatOf(ascii("GIF87a")))
        assertEquals(Format.GIF, formatOf(gif))
        for (brand in listOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")) {
            assertEquals(brand, Format.HEIF, formatOf(ftyp(brand).copyOf(12)))
        }
        for (brand in listOf("avif", "avis")) assertEquals(Format.AVIF, formatOf(ftyp(brand)))
        for (brand in listOf("isom", "mp42", "qt  ", "3gp4")) assertEquals(Format.MP4, formatOf(ftyp(brand)))
    }

    @Test fun anythingElseHasNoFormat() {
        assertNull(formatOf(ascii("II*\u0000____________")))
        assertNull(formatOf(ascii("MM\u0000*____________")))
        assertNull(formatOf(ascii("RIFF____WAVE")))
        assertNull(formatOf(ascii("____ftyp")))
        assertNull(formatOf(ByteArray(0)))
        assertNull(formatOf(bytes(0xFF, 0xD8)))
        // A raw picture of Canon (CR3).
        assertNull(formatOf(ftyp("crx ")))
    }

    @Test fun eachPictureFormatIsCleanedIntoTheTarget() {
        val files = listOf(
            jpeg(segment(0xFE, ascii(SECRET))) to jpeg(),
            png(IHDR, chunk("tEXt", ascii(SECRET)), IDAT, IEND) to png(IHDR, IDAT, IEND),
            webp(riffChunk("VP8 ", ascii("data")), riffChunk("XMP ", ascii(SECRET))) to webp(riffChunk("VP8 ", ascii("data"))),
            join(gif.copyOf(gif.size - 1), extension(0xFE, ascii(SECRET)), bytes(0x3B)) to gif,
        )
        for ((file, expected) in files) {
            // A stream that hands out one byte at a time, as a provider may.
            val slow = object : InputStream() {
                private val data = ByteArrayInputStream(file)
                override fun read() = data.read()
                override fun read(b: ByteArray, off: Int, len: Int) = data.read(b, off, minOf(len, 1))
            }
            clean(slow, target())
            assertArrayEquals(expected, target().readBytes())
        }
    }

    private fun refused(file: ByteArray) {
        assertThrows(NotCleanable::class.java) { clean(ByteArrayInputStream(file), target()) }
        assertFalse(target().exists())
    }

    @Test fun whatIsUnknownOrNotSupportedLeavesNoTarget() {
        refused(ascii("II*\u0000 a raw picture"))
        refused(ByteArray(0))
        refused(ftyp("heic"))
        refused(ftyp("avif"))
        refused(ftyp("isom"))
    }

    @Test fun aBrokenFileLeavesNoTarget() {
        refused(png(IHDR, IDAT))
        refused(webp(vp8x(0)).copyOf(20))
    }

    @Test fun stoppingInTheMiddlePassesThroughAndLeavesNoTarget() {
        val files = listOf(
            join(SOI, DQT, SOF, DHT, SOS, ByteArray(500_000), EOI),
            png(IHDR, chunk("IDAT", ByteArray(500_000)), IEND),
            webp(riffChunk("VP8 ", ByteArray(500_000))),
            join(gif.copyOf(gif.size - 1), bytes(0x2C), ByteArray(9), bytes(2), subBlocks(*Array(2000) { ByteArray(255) }), bytes(0x3B)),
        )
        for (file in files) {
            var calls = 0
            clean(ByteArrayInputStream(file), target()) { calls++ }
            val all = calls
            val stop = CancellationException("stop")
            calls = 0
            val thrown = assertThrows(CancellationException::class.java) {
                clean(ByteArrayInputStream(file), target()) { if (++calls > all / 2) throw stop }
            }
            assertSame(stop, thrown)
            assertFalse(target().exists())
        }
    }

    @Test fun aFailingSourcePassesThroughAndLeavesNoTarget() {
        val failure = IOException("gone")
        val source = object : InputStream() {
            private val data = ByteArrayInputStream(jpeg())
            override fun read() = if (data.available() > 4) data.read() else throw failure
        }
        assertSame(failure, assertThrows(IOException::class.java) { clean(source, target()) })
        assertFalse(target().exists())
    }
}
