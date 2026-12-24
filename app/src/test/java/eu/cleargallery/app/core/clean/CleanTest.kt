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

    private val mp4At = ftyp("isom").size + 8

    /** A movie of one sample with a place next to it. */
    private fun mp4(data: ByteArray) = join(
        ftyp("isom"), box("mdat", data),
        box(
            "moov", fullBox("mvhd", 0, ByteArray(96)), box("udta", ascii(SECRET)),
            box(
                "trak", fullBox("tkhd", 0, ByteArray(80)),
                box(
                    "mdia", fullBox("mdhd", 0, ByteArray(20)), hdlr("vide", SECRET),
                    box(
                        "minf",
                        box(
                            "stbl", fullBox("stsd", 0, be32(1), box("avc1", ByteArray(78))),
                            fullBox("stsc", 0, be32(1), be32(1), be32(1), be32(1)), fullBox("stsz", 0, be32(data.size), be32(1)),
                            fullBox("stco", 0, be32(1), be32(mp4At)),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun heif(brand: String, type: String) = join(
        ftyp(brand), box("mdat", ascii("data$SECRET")),
        fullBox(
            "meta", 0, fullBox("pitm", 0, be16(1)),
            fullBox("iinf", 0, be16(2), fullBox("infe", 2, be16(1), be16(0), ascii(type)), fullBox("infe", 2, be16(2), be16(0), ascii("mime"))),
            fullBox(
                "iloc", 0, bytes(0x44, 0), be16(2), be16(1), be16(0), be16(1), be32(mp4At), be32(4),
                be16(2), be16(0), be16(1), be32(mp4At + 4), be32(SECRET.length),
            ),
        ),
    )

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

    @Test fun videosAndHeifAreCleanedInTheTarget() {
        val data = ByteArray(200_000) { (it * 7).toByte() }
        for (file in listOf(mp4(data), heif("heic", "hvc1"), heif("avif", "av01"))) {
            clean(ByteArrayInputStream(file), target())
            val result = target().readBytes()
            assertEquals(file.size, result.size)
            assertArrayEquals(file.copyOf(mp4At + 4), result.copyOf(mp4At + 4))
            assertFalse(SECRET in result)
        }
        clean(ByteArrayInputStream(mp4(data)), target())
        assertArrayEquals(data, target().readBytes().copyOfRange(mp4At, mp4At + data.size))
    }

    private fun refused(file: ByteArray) {
        assertThrows(NotCleanable::class.java) { clean(ByteArrayInputStream(file), target()) }
        assertFalse(target().exists())
    }

    @Test fun whatIsUnknownLeavesNoTarget() {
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
            mp4(ByteArray(500_000)),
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

    @Test fun brokenFilesEndWithNothingButARefusal() {
        val random = java.util.Random(1)
        val seeds = listOf(mp4(ByteArray(30)), heif("heic", "hvc1"), join(heif("heic", "hvc1"), mp4(ByteArray(30))))
        for (round in 0 until 1500) {
            val file = seeds[round % seeds.size].copyOf()
            repeat(1 + random.nextInt(4)) {
                file[random.nextInt(file.size)] = if (random.nextBoolean()) random.nextInt(256).toByte() else listOf(0, 1, 255, 127, 128).random(kotlin.random.Random(round)).toByte()
            }
            try {
                clean(ByteArrayInputStream(file), target())
            } catch (_: NotCleanable) {
                assertFalse(target().exists())
            }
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
