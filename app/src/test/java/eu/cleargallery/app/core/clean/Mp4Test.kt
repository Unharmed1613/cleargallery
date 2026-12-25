package eu.cleargallery.app.core.clean

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val VIDEO = ascii("video-one.video-two!")
private val SOUND = ascii("sound")
private const val TIME = 0x5EC2E7

class Mp4Test {
    @get:Rule val folder = TemporaryFolder()

    private fun file() = File(folder.root, "file")
    private fun clean(data: ByteArray) = cleanedInPlace(file(), data, ::cleanMp4)
    private fun refused(data: ByteArray) {
        assertThrows(NotCleanable::class.java) { clean(data) }
    }

    private val secretBox = box("udta", box("\u00A9xyz", ascii(SECRET)), fullBox("loci", 0, ascii(SECRET)))
    private val secretMeta = fullBox("meta", 0, hdlr("mdta", SECRET), box("ilst", ascii(SECRET)))
    private val secretUuid = box("uuid", ByteArray(16) { 9 }, ascii(SECRET))

    private fun times(version: Int) = if (version == 0) join(be32(TIME), be32(TIME)) else join(be64(TIME.toLong()), be64(TIME.toLong()))
    private fun length(version: Int) = if (version == 0) be32(4711) else be64(4711)
    private fun mvhd(version: Int = 0) = fullBox("mvhd", version, times(version), be32(600), length(version), ByteArray(80))
    private fun tkhd(version: Int = 0) = fullBox("tkhd", version, times(version), be32(1), be32(0), length(version), ByteArray(60))
    private fun mdhd(version: Int = 0) = fullBox("mdhd", version, times(version), be32(600), length(version), be32(0))

    private val compressor = join(bytes(12), ascii(SECRET), ByteArray(19))
    private fun videoEntry(vararg extensions: ByteArray) =
        box("avc1", ByteArray(6), be16(1), ByteArray(16), be16(640), be16(480), ByteArray(14), compressor, be16(24), be16(-1), *extensions)
    private fun soundEntry(version: Int, vararg extensions: ByteArray) =
        box("mp4a", ByteArray(6), be16(1), be16(version), ByteArray(18), ByteArray(listOf(0, 16, 36)[version]), *extensions)

    private fun stsd(vararg entries: ByteArray) = fullBox("stsd", 0, be32(entries.size), *entries)
    private fun stsc(vararg runs: Pair<Int, Int>) =
        fullBox("stsc", 0, be32(runs.size), *runs.map { join(be32(it.first), be32(it.second), be32(1)) }.toTypedArray())
    private fun stsz(vararg sizes: Int) = fullBox("stsz", 0, be32(0), be32(sizes.size), *sizes.map(::be32).toTypedArray())
    private fun stco(vararg offsets: Int) = fullBox("stco", 0, be32(offsets.size), *offsets.map(::be32).toTypedArray())
    private fun co64(vararg offsets: Long) = fullBox("co64", 0, be32(offsets.size), *offsets.map(::be64).toTypedArray())

    private fun trak(type: String, vararg table: ByteArray, more: ByteArray = ByteArray(0), version: Int = 0) = box(
        "trak", tkhd(version), more,
        box("mdia", mdhd(version), hdlr(type, "$SECRET GoPro AVC"), box("minf", box("vmhd"), box("stbl", *table))),
    )

    // Everything lies behind ftyp and the header of mdat.
    private val at = ftyp("isom").size + 8

    private fun video(vararg offsets: Int = intArrayOf(at), entry: ByteArray = videoEntry(box("avcC", ascii("config")))) =
        trak("vide", stsd(entry), stsc(1 to 1), stsz(*IntArray(offsets.size) { 10 }), stco(*offsets))

    private fun movie(data: ByteArray, vararg inMoov: ByteArray) = join(ftyp("isom"), box("mdat", data), box("moov", mvhd(), *inMoov))

    @Test fun placesAndNamesAreGoneEverywhereAndThePictureStays() {
        val data = join(VIDEO, SOUND)
        val sound = trak("soun", stsd(soundEntry(0, box("esds", ascii("config")))), stsc(1 to 1), stsz(5), stco(at + 20), more = join(secretBox, secretMeta, secretUuid, box("tref", ascii(SECRET))))
        val file = join(
            ftyp("isom"), box("mdat", data), secretUuid, secretMeta, box("free", ascii(SECRET)), box("abcd", ascii(SECRET)),
            box("moov", mvhd(), secretBox, secretMeta, secretUuid, video(at, at + 10), sound),
        )
        val result = clean(file)
        assertFalse(SECRET in result)
        assertFalse("GoPro" in result)
        assertEquals(file.size, result.size)
        assertArrayEquals(data, result.copyOfRange(at, at + data.size))
        // The tables still point at the samples.
        assertTrue(result.indexOf(stco(at, at + 10)) > 0)
        assertTrue(result.indexOf(stco(at + 20)) > 0)
        assertTrue(result.indexOf(box("avcC", ascii("config"))) > 0)
        assertTrue(result.indexOf(box("esds", ascii("config"))) > 0)
        // Cleaning what is clean changes nothing.
        assertArrayEquals(result, clean(result))
    }

    /** The `ftyp` that is left of [start] in front of a movie. */
    private fun kindOf(start: ByteArray): ByteArray {
        val at = start.size + 8
        val file = join(start, box("mdat", VIDEO.copyOf(10)), box("moov", mvhd(), video(at)))
        val result = clean(file)
        assertEquals(file.size, result.size)
        assertArrayEquals(VIDEO.copyOf(10), result.copyOfRange(at, at + 10))
        return result.copyOf(start.size)
    }

    @Test fun theBrandOfAMakerBecomesANeutralOne() {
        assertArrayEquals(ftyp("mp42", 0, "isom", "mp42"), kindOf(ftyp("mp42", 1, "CAEP", "mp42")))
        assertArrayEquals(ftyp("qt  ", 0, "qt  ", "isom"), kindOf(ftyp("qt  ", 0x20110700, "qt  ", "niko")))
        assertArrayEquals(ftyp("isom", 0, "isom", "mp42", "iso2"), kindOf(ftyp("XAVC", 0x01000FFF, "XAVC", "mp42", "iso2")))
        assertArrayEquals(ftyp("isom", 0, "isom"), kindOf(ftyp("pana", 7, "caqv")))
        assertArrayEquals(ftyp("isom", 0), kindOf(ftyp("pana", 7)))
        // Only looks like a registered one.
        assertArrayEquals(ftyp("isom", 0, "isom", "isom"), kindOf(ftyp("3gpX", 0, "3gXX", "ISOM")))
    }

    @Test fun aQuickTimeFileOfAMakerStaysOne() {
        assertArrayEquals(ftyp("qt  ", 0, "isom", "qt  "), kindOf(ftyp("niko", 1, "niko", "qt  ")))
    }

    @Test fun ordinaryBrandsStay() {
        for (start in listOf(
            ftyp("isom", 0, "isom", "iso2", "avc1", "mp41"), ftyp("mp42", 0, "isom", "mp42"), ftyp("iso6", 0, "av01", "hvc1", "dby1"),
            ftyp("3gp4", 0, "isom", "3gp4", "3gp6", "3gr6", "3gs9", "3ge6", "3gg6"), ftyp("3g2a", 0, "3g2a"), ftyp("M4V ", 0, "M4V ", "M4A "),
            // QuickTime fills the list with zeros.
            ftyp("qt  ", 0, "qt  ", "\u0000\u0000\u0000\u0000"),
        )) assertArrayEquals(start, kindOf(start))
    }

    @Test fun aKindOfAnotherLengthIsRefused() {
        val movie = join(box("mdat", VIDEO), box("moov", mvhd(), video()))
        for (kind in listOf("", "isom", "isom\u0000\u0000\u0000\u0000GPS")) refused(join(box("ftyp", ascii(kind)), movie))
    }

    @Test fun onlyTheNamedFieldsOfACleanFileChange() {
        for (version in 0..1) {
            val track = trak("vide", stsd(videoEntry()), stsc(1 to 2), stsz(10, 10), stco(at), version = version)
            val file = join(ftyp("qt  "), box("mdat", VIDEO), box("moov", mvhd(version), track))
            val expected = file.copyOf()
            for (part in listOf(times(version), ascii("$SECRET GoPro AVC"), compressor)) {
                var found = expected.indexOf(part)
                while (found >= 0) {
                    expected.fill(0, found, found + part.size)
                    found = expected.indexOf(part)
                }
            }
            assertArrayEquals(expected, clean(file))
            assertTrue(expected.indexOf(length(version)) > 0)
        }
    }

    @Test fun boxesWithNamesInsideTheSampleTablesGo() {
        val entries = listOf(
            "vide" to videoEntry(secretBox, secretMeta, secretUuid, box("avcC", ascii("config"))),
            // QuickTime ends the list with four zeros.
            "vide" to videoEntry(secretUuid, box("avcC", ascii("config")), be32(0)),
            "soun" to soundEntry(0, secretUuid, box("esds", ascii("config"))),
            "soun" to soundEntry(1, secretUuid, box("wave", ascii("config"))),
            "soun" to soundEntry(2, secretUuid, box("wave", ascii("config"))),
        )
        for ((type, entry) in entries) {
            val stbl = box("stbl", stsd(entry), secretUuid, secretMeta, stsc(1 to 1), stsz(20), stco(at))
            val file = movie(VIDEO, box("trak", tkhd(), box("mdia", mdhd(), hdlr(type, ""), box("minf", secretBox, stbl))))
            val result = clean(file)
            assertFalse(SECRET in result)
            assertTrue("config" in result)
            assertEquals(file.size, result.size)
            assertArrayEquals(VIDEO, result.copyOfRange(at, at + VIDEO.size))
        }
    }

    @Test fun bytesThatNoTrackNamesAreZero() {
        // Novatek dashcams: "gps " in moov names blocks between the samples.
        val block = box("free", ascii("GPS $SECRET"))
        val data = join(ascii(SECRET), VIDEO.copyOf(10), block, VIDEO.copyOfRange(10, 20), block)
        val from = at + SECRET.length
        val second = from + 10 + block.size
        val file = movie(data, video(from, second), box("gps ", be32(1), be32(1), be32(from + 10), be32(block.size)))
        val expected = join(ByteArray(SECRET.length), VIDEO.copyOf(10), ByteArray(block.size), VIDEO.copyOfRange(10, 20), ByteArray(block.size))
        assertArrayEquals(expected, clean(file).copyOfRange(at, at + data.size))
        // An mdat of which nothing is named, and chunks that are not in order.
        val more = join(movie(data, video(second, from)), box("mdat", ascii(SECRET)))
        val result = clean(more)
        assertArrayEquals(expected, result.copyOfRange(at, at + data.size))
        assertFalse(SECRET in result)
    }

    @Test fun aSecondFileBehindTheFirstIsRefused() {
        refused(join(movie(VIDEO, video()), movie(VIDEO, video())))
        refused(join(box("free"), movie(VIDEO, video())))
    }

    @Test fun samplesThatTwoTracksShare() {
        fun other(offset: Int) = trak("meta", stsc(1 to 1), stsz(10), stco(offset))
        refused(movie(VIDEO, video(), other(at)))
        refused(movie(VIDEO, video(), other(at + 9)))
        refused(movie(VIDEO, video(at + 5), other(at)))
        clean(movie(VIDEO, video(), other(at + 10)))
        // Two that stay may share.
        assertArrayEquals(VIDEO, clean(movie(VIDEO, video(at, at + 10), video())).copyOfRange(at, at + 20))
    }

    @Test fun zerosAtTheEndOfAnyBox() {
        val track = box(
            "trak", tkhd(),
            box("mdia", mdhd(), hdlr("vide", ""), box("minf", box("stbl", stsd(videoEntry(be32(0))), stsc(1 to 1), stsz(10), stco(at), be32(0)), be32(0)), be32(0)),
            be32(0),
        )
        val file = movie(VIDEO, track, be32(0))
        assertArrayEquals(VIDEO.copyOf(10), clean(file).copyOfRange(at, at + 10))
        refused(movie(VIDEO, track, be32(1)))
    }

    @Test fun makersAreGone() {
        fun named(component: String) = fullBox("hdlr", 0, ascii(component), ascii("vide"), ascii("appl"), ByteArray(8), ascii(SECRET))
        fun entry(type: String, size: Int) = box(type, ByteArray(6), be16(1), be32(0), ascii("appl"), ByteArray(size - 16), box("esds"))
        for ((type, entry) in listOf("vide" to entry("avc1", 78), "soun" to entry("mp4a", 28))) {
            val table = box("stbl", stsd(entry), stsc(1 to 1), stsz(10), stco(at))
            val file = movie(
                VIDEO,
                box("trak", tkhd(), box("mdia", mdhd(), hdlr(type, ""), box("minf", named("dhlr"), table))),
                box("trak", tkhd(), box("mdia", mdhd(), named("mhlr"), box("minf", box("stbl", stsd(videoEntry()), stsc(1 to 1), stsz(10), stco(at))))),
            )
            val result = clean(file)
            assertFalse("appl" in result)
            assertFalse(SECRET in result)
            assertTrue("dhlr" in result && "mhlr" in result)
        }
    }

    @Test fun onlyKnownBoxesStayInTheTables() {
        val unknown = box("abcd", ascii(SECRET))
        val entry = videoEntry(unknown, box("avcC", ascii("one")), box("colr", ascii("two")), box("dvvC", ascii("three")))
        val stts = fullBox("stts", 0, be32(1), be32(1), be32(1))
        val table = box("stbl", stsd(entry), stts, unknown, stsc(1 to 1), stsz(10), stco(at))
        val data = box("dinf", fullBox("dref", 0, be32(1), box("url ", be32(1))), unknown)
        val result = clean(movie(VIDEO, box("trak", tkhd(), box("mdia", mdhd(), hdlr("vide", ""), box("minf", box("vmhd"), unknown, data, table)))))
        assertFalse(SECRET in result)
        for (kept in listOf("one", "two", "three")) assertTrue(kept in result)
        assertTrue(result.indexOf(stts) > 0)
        // The name of the tool that made a video of 360 degrees.
        val sphere = videoEntry(box("sv3d", fullBox("svhd", 0, ascii(SECRET)), box("proj", ascii("sphere"))))
        val round = clean(movie(VIDEO, video(entry = sphere)))
        assertFalse(SECRET in round)
        assertTrue("sphere" in round)
        // Data for decryption is outside of the samples.
        refused(movie(VIDEO, trak("vide", stsd(entry), stsc(1 to 1), stsz(10), stco(at), fullBox("saio", 0, be32(1), be32(at + 10)))))
    }

    @Test fun theSetupOfAnUnknownCodecIsNotLost() {
        fun picture(type: String, vararg more: ByteArray) = movie(VIDEO, video(entry = box(type, ByteArray(78), *more)))
        fun sound(type: String, vararg more: ByteArray) =
            movie(VIDEO, trak("soun", stsd(box(type, ByteArray(28), *more)), stsc(1 to 1), stsz(10), stco(at)))
        val unknown = box("abcC", ascii(SECRET))
        refused(picture("abcd", unknown))
        refused(sound("abcd", unknown))
        // Without one there is nothing to lose, and what is known to be metadata or padding can go.
        clean(picture("abcd", box("colr", ascii("nclc"))))
        for (file in listOf(picture("abcd", secretBox, secretMeta, box("free", ascii(SECRET))), picture("avc1", unknown), sound("mp4a", unknown))) {
            val result = clean(file)
            assertFalse(SECRET in result)
            assertFalse("abcC" in result)
        }
        // Spatial sound of the iPhone, whose boxes are not published.
        val kept = join(box("dapa", ascii("setup")), box("abcC", ascii("more")))
        val spatial = clean(sound("apac", secretBox, kept, secretMeta, secretUuid))
        assertTrue(spatial.indexOf(kept) > 0)
        assertFalse(SECRET in spatial)
        assertTrue(clean(picture("hvc1", box("cuvv", ascii("vivid")))).indexOf(box("cuvv", ascii("vivid"))) > 0)
    }

    @Test fun aLimitedNumberOfPartsIsKeptInMemory() {
        val parts = Ranges()
        for (index in 0 until 500_000L) parts.add(index * 3, index * 3 + 1)
        // A neighbour of the last one needs no more room.
        parts.add(1_499_998, 1_499_999)
        assertEquals(500_000, parts.size)
        assertThrows(NotCleanable::class.java) { parts.add(1_500_001, 1_500_002) }
    }

    @Test fun dataInOtherFilesIsRefused() {
        fun file(vararg entries: ByteArray) = movie(
            VIDEO,
            box(
                "trak", tkhd(),
                box(
                    "mdia", mdhd(), hdlr("vide", ""),
                    box(
                        "minf", box("dinf", fullBox("dref", 0, be32(entries.size), *entries)),
                        box("stbl", stsd(videoEntry()), stsc(1 to 1), stsz(10), stco(at)),
                    ),
                ),
            ),
        )
        for (type in listOf("url ", "alis")) {
            clean(file(box(type, be32(1))))
            clean(file(box(type, be32(1), bytes(0))))
            refused(file(box(type, be32(0))))
            refused(file(box(type, be32(1), ascii("C:/Users"))))
            refused(file(box(type, be32(1)), box(type, be32(0), ascii("C:/Users"))))
        }
    }

    @Test fun videosMadeOfPhotosAreRefused() {
        fun entry(type: String, vararg more: ByteArray) = box(type, ByteArray(78), *more)
        for (type in listOf("jpeg", "mjpa", "mjpb", "mjpg", "png ")) refused(movie(VIDEO, video(entry = entry(type))))
        // Motion JPEG in MP4 has the code 6C in esds, here with the long and the short form of the lengths.
        fun esds(code: Int, vararg length: Int) =
            fullBox("esds", 0, bytes(3), bytes(*length), bytes(0, 1, 0), bytes(4), bytes(*length), bytes(code), ByteArray(12))
        for (length in listOf(intArrayOf(0x80, 0x80, 0x80, 20), intArrayOf(20))) {
            refused(movie(VIDEO, video(entry = entry("mp4v", esds(0x6C, *length)))))
            clean(movie(VIDEO, video(entry = entry("mp4v", esds(0x20, *length)))))
        }
    }

    // Uncompressed sound

    private fun sound(type: String, version: Int, channels: Int, bits: Int, vararg fields: ByteArray) =
        box(type, ByteArray(6), be16(1), be16(version), ByteArray(6), be16(channels), be16(bits), ByteArray(8), *fields)
    private fun version1(perPacket: Int, perFrame: Int) = join(be32(perPacket), be32(0), be32(perFrame), be32(2))
    private fun version2(perPacket: Int, frames: Int) =
        join(be32(72), ByteArray(8), be32(2), be32(0x7F000000), be32(24), be32(12), be32(perPacket), be32(frames))

    /** Two chunks of 6 and 4 frames of [frame] bytes with secrets around them. */
    private fun soundFile(entry: ByteArray, frame: Int, sizes: ByteArray, inFrame: Int = 1): Pair<ByteArray, ByteArray> {
        val first = ByteArray(6 / inFrame * frame) { (it % 200 + 1).toByte() }
        val second = ByteArray(4 / inFrame * frame) { (it % 200 + 7).toByte() }
        val data = join(ascii(SECRET), first, ascii(SECRET), second, ascii(SECRET))
        val gap = ByteArray(SECRET.length)
        val from = at + SECRET.length
        val offsets = stco(from, from + first.size + SECRET.length)
        return movie(data, trak("soun", stsd(entry), stsc(1 to 6, 2 to 4), sizes, offsets)) to join(gap, first, gap, second, gap)
    }

    private fun same(size: Int, count: Int = 10) = fullBox("stsz", 0, be32(size), be32(count))

    @Test fun everyByteOfUncompressedSoundStays() {
        val entries = listOf(
            sound("sowt", 0, 2, 16) to 4,
            sound("twos", 0, 1, 16) to 2,
            sound("twos", 0, 2, 8) to 2,
            sound("raw ", 0, 1, 8) to 1,
            sound("lpcm", 0, 2, 24) to 6,
            sound("ipcm", 0, 2, 24) to 6,
            sound("ipcm", 0, 2, 16, fullBox("pcmC", 0, bytes(1, 24))) to 6,
            // The type names the size here, whatever the number of bits says.
            sound("in24", 0, 2, 16) to 6,
            sound("fl32", 0, 2, 16) to 8,
            sound("fl64", 0, 1, 16) to 8,
            sound("ulaw", 0, 2, 16) to 2,
            sound("alaw", 0, 1, 16) to 1,
            sound("sowt", 1, 2, 16, version1(1, 4)) to 4,
            sound("sowt", 1, 2, 16, version1(0, 0)) to 4,
            sound("in24", 1, 2, 16, version1(1, 6)) to 6,
            sound("lpcm", 1, 2, 24, version1(1, 6)) to 6,
            // In version 2 the numbers in front say nothing.
            sound("lpcm", 2, 3, 16, version2(6, 1)) to 6,
            sound("lpcm", 2, 3, 16, version2(48, 1)) to 48,
        )
        for ((entry, frame) in entries) {
            for (size in setOf(1, frame)) {
                val (file, expected) = soundFile(entry, frame, same(size))
                assertArrayEquals(String(entry, 4, 4), expected, clean(file).copyOfRange(at, at + expected.size))
            }
            // A size for each frame.
            val (file, expected) = soundFile(entry, frame, stsz(*IntArray(10) { frame }))
            assertArrayEquals(expected, clean(file).copyOfRange(at, at + expected.size))
        }
    }

    @Test fun compressedSoundInPacketsStays() {
        // Two frames make a packet of 34 bytes; the table counts frames.
        val (file, expected) = soundFile(sound("ima4", 1, 1, 16, version1(2, 34)), 34, same(1), inFrame = 2)
        assertArrayEquals(expected, clean(file).copyOfRange(at, at + expected.size))
        // Here it counts packets.
        for (entry in listOf(sound("samr", 0, 2, 16), sound("samr", 1, 2, 16, version1(160, 32)), sound("ac-3", 1, 2, 16, version1(1536, 0)))) {
            val (packets, stays) = soundFile(entry, 32, same(32))
            assertArrayEquals(stays, clean(packets).copyOfRange(at, at + stays.size))
        }
    }

    @Test fun soundOfUnknownSizeIsRefused() {
        fun other(entry: ByteArray, sizes: ByteArray = same(1)) = refused(soundFile(entry, 4, sizes).first)
        other(sound("ima4", 0, 2, 16))
        other(sound("ima4", 1, 2, 16, version1(0, 0)))
        other(sound("ima4", 1, 2, 16, version1(4, 34)))
        other(sound("lpcm", 2, 3, 16, version2(0, 0)))
        other(sound("sowt", 0, 0, 16))
        other(sound("sowt", 0, 2, 0))
        other(sound("sowt", 0, 2, 12))
        other(sound("sowt", 1, 2, 16, version1(1, 6)))
        other(sound("sowt", 0, 2, 16), same(2))
        other(sound("sowt", 0, 2, 16), stsz(*IntArray(10) { 1 }))
        other(sound("sowt", 3, 2, 16))
        // Two descriptions that do not agree.
        val two = movie(ByteArray(100), trak("soun", stsd(sound("sowt", 0, 2, 16), sound("sowt", 0, 1, 16)), stsc(1 to 6, 2 to 4), same(1), stco(at, at + 24)))
        refused(two)
        // Pictures of one byte.
        refused(movie(VIDEO, trak("vide", stsd(videoEntry()), stsc(1 to 5), same(1, 5), stco(at))))
    }

    // Video, two samples of 6 and 5 bytes, video, one sample of 7 bytes.
    private val mixed = join(VIDEO.copyOf(10), ascii("GPS-51GPS-7"), VIDEO.copyOfRange(10, 20), ascii("GPS-end"))
    private val mixedClean = join(VIDEO.copyOf(10), ByteArray(11), VIDEO.copyOfRange(10, 20), ByteArray(7))
    private val runs = stsc(1 to 2, 2 to 1)
    private val chunks = stco(at + 10, at + 31)

    private fun samplesGo(vararg table: ByteArray) {
        for (type in listOf("meta", "text", "tmcd")) {
            val file = movie(mixed, video(at, at + 21), trak(type, stsd(box("mebx", ascii(SECRET))), *table))
            val result = clean(file)
            assertEquals(file.size, result.size)
            assertArrayEquals(mixedClean, result.copyOfRange(at, at + mixed.size))
            assertFalse(SECRET in result)
            assertFalse("mebx" in result)
        }
    }

    @Test fun theSamplesOfOtherTracksAreZero() {
        samplesGo(runs, stsz(6, 5, 7), chunks)
        samplesGo(runs, stsz(6, 5, 7), co64(at + 10L, at + 31L))
        samplesGo(runs, fullBox("stz2", 0, bytes(0, 0, 0, 4), be32(3), bytes(0x65, 0x70)), chunks)
        samplesGo(runs, fullBox("stz2", 0, bytes(0, 0, 0, 8), be32(3), bytes(6, 5, 7)), chunks)
        samplesGo(runs, fullBox("stz2", 0, bytes(0, 0, 0, 16), be32(3), be16(6), be16(5), be16(7)), chunks)
    }

    @Test fun aSampleSizeForAllSamples() = samplesGo(runs, fullBox("stsz", 0, be32(5), be32(3)), chunks)

    @Test fun aTrackWithoutSamplesGoesToo() = samplesGo(stsc(), stsz(), stco())

    @Test fun tablesThatDoNotFitTogetherAreRefused() {
        fun other(vararg table: ByteArray) = refused(movie(mixed, video(), trak("meta", *table)))
        val stsz = stsz(6, 5, 7)
        // Outside of mdat: in front of it, behind it, across its end, far away.
        other(runs, stsz, stco(at - 1, at + 31))
        other(runs, stsz, stco(at + 10, at + 38))
        other(runs, stsz, stco(at + 10, at + 32))
        other(runs, stsz, stco(at + 10, -1))
        other(runs, stsz, co64(at + 10L, -1))
        other(runs, stsz, co64(at + 10L, Long.MAX_VALUE))
        // Counts that do not match.
        other(runs, stsz(6, 5), chunks)
        other(runs, stsz(6, 5, 7, 1), chunks)
        other(stsc(1 to 3), stsz, chunks)
        other(stsc(2 to 1), stsz, chunks)
        other(stsc(1 to 2, 1 to 1), stsz, chunks)
        other(stsc(1 to 2, 2 to 1, 3 to 1), stsz, chunks)
        // Tables that are missing, there twice, or cut off.
        other(stsz, chunks)
        other(runs, chunks)
        other(runs, stsz)
        other(runs, stsz, fullBox("stz2", 0, bytes(0, 0, 0, 8), be32(3), bytes(6, 5, 7)), chunks)
        other(runs, stsz, chunks, co64(at + 10L, at + 31L))
        other(runs, fullBox("stsz", 0, be32(0), be32(3), be32(6), be32(5)), chunks)
        other(runs, fullBox("stz2", 0, bytes(0, 0, 0, 5), be32(3), ByteArray(9)), chunks)
        other(fullBox("stsc", 0), stsz, chunks)
    }

    @Test(timeout = 5000) fun absurdCountsEndQuickly() {
        fun other(vararg table: ByteArray) = refused(movie(ByteArray(4_000_000), video(), trak("meta", *table)))
        val all = -1
        other(stsc(1 to all), fullBox("stsz", 0, be32(all), be32(all)), stco(at))
        other(stsc(1 to 1), fullBox("stsz", 0, be32(1), be32(all)), fullBox("stco", 0, be32(all), be32(at)))
        // The same four million bytes a hundred thousand times.
        other(stsc(1 to 1), fullBox("stsz", 0, be32(4_000_000), be32(100_000)), stco(*IntArray(100_000) { at }))
    }

    @Test fun aLongTableIsReadInBlocks() {
        val count = 1_000_000
        val table = ByteBuffer.allocate(count * 4).apply { repeat(count) { putInt(it % 3) } }.array()
        val total = (0 until count).sumOf { it % 3 }
        val data = join(VIDEO, ByteArray(total) { 7 }, ascii("rest"))
        val result = clean(movie(data, video(at, at + 10), trak("meta", stsc(1 to count), fullBox("stsz", 0, be32(0), be32(count), table), stco(at + 20))))
        assertArrayEquals(join(VIDEO, ByteArray(total + 4)), result.copyOfRange(at, at + data.size))
    }

    @Test fun positionsBeyondFourGigabytes() {
        assumeTrue(folder.root.usableSpace > 8L shl 30)
        val far = 5L shl 30
        // Two huge samples in front, so that there is no gap to fill with zeros.
        val half = 0x9FFF0000.toInt()
        val head = join(
            ftyp("isom"),
            box("moov", mvhd(), trak("vide", stsd(videoEntry()), stsc(1 to 3), stsz(half, half, 10), co64(far - 2 * half.toUInt().toLong())), trak("meta", stsc(1 to 1), stsz(6), co64(far + 10))),
        )
        val file = file()
        // Sparse, so that nothing is written in between.
        Files.newByteChannel(file.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE).use {
            it.write(ByteBuffer.wrap(join(head, be32(1), ascii("mdat"), be64(far + 20 - head.size))))
            it.position(far)
            it.write(ByteBuffer.wrap(ascii("video-one.GPS-51rest")))
        }
        RandomAccessFile(file, "rw").use {
            cleanMp4(it) {}
            assertEquals(far + 20, it.length())
            it.seek(far)
            assertArrayEquals(join(ascii("video-one."), ByteArray(10)), ByteArray(20).also(it::readFully))
        }
    }

    @Test fun whatIsNoBoxAtTheEndIsCutOff() {
        val file = movie(VIDEO, video())
        val clean = clean(file)
        val noBox = join(ascii("SEFH"), ByteArray(24) { 1 }, ascii(SECRET))
        assertArrayEquals(clean, clean(join(file, noBox)))
        assertArrayEquals(clean, clean(join(file, be32(0))))
        // In front of the movie it is not known what is missing.
        refused(join(ftyp("isom"), box("mdat", VIDEO), noBox))
        refused(join(ftyp("isom"), box("moov", mvhd(), video()), noBox))
    }

    @Test fun samplesInAPartThatIsCutOffAreRefused() {
        val head = movie(VIDEO, video(at, 5000))
        refused(join(head, be32(100_000), ascii("mdat"), ByteArray(10_000)))
    }

    @Test fun otherStructuresAreRefused() {
        val mdat = box("mdat", VIDEO)
        val meta = trak("meta", stsc(1 to 1), stsz(6), stco(at))
        refused(ftyp("isom"))
        refused(join(ftyp("isom"), mdat))
        refused(join(ftyp("M4A "), fullBox("meta", 0, hdlr("pict", ""))))
        refused(movie(VIDEO, video(), box("mvex")))
        refused(movie(VIDEO, video(), box("cmov")))
        refused(join(movie(VIDEO, video()), box("moof")))
        refused(join(movie(VIDEO, video()), box("moov", mvhd(), video())))
        refused(movie(VIDEO))
        refused(movie(VIDEO, meta))
        refused(join(ftyp("isom"), box("moov", mvhd(), video()), be32(100), ascii("mdat"), VIDEO))
        // Boxes that are missing, too short, or of an unknown version.
        refused(join(ftyp("isom"), mdat, box("moov", video())))
        refused(movie(VIDEO, box("trak", tkhd())))
        refused(movie(VIDEO, box("trak", tkhd(), box("mdia", mdhd(), hdlr("vide", "")))))
        refused(join(ftyp("isom"), mdat, box("moov", fullBox("mvhd", 0, be32(TIME)), video())))
        refused(join(ftyp("isom"), mdat, box("moov", fullBox("mvhd", 2, ByteArray(100)), video())))
        refused(movie(VIDEO, video(entry = box("avc1", ByteArray(40)))))
        refused(movie(VIDEO, trak("vide", stsc(1 to 1), stsz(10), stco(at))))
    }
}
