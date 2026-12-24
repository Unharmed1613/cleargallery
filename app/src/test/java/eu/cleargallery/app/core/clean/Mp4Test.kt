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
            val stbl = box("stbl", stsd(entry), secretUuid, secretMeta, stsc(1 to 1), stsz(10), stco(at))
            val file = movie(VIDEO, box("trak", tkhd(), box("mdia", mdhd(), hdlr(type, ""), box("minf", secretBox, stbl))))
            val result = clean(file)
            assertFalse(SECRET in result)
            assertTrue("config" in result)
            assertEquals(file.size, result.size)
            assertArrayEquals(VIDEO, result.copyOfRange(at, at + VIDEO.size))
        }
    }

    // Video, two samples of 6 and 5 bytes, video, one sample of 7 bytes.
    private val mixed = join(VIDEO.copyOf(10), ascii("GPS-51GPS-7"), VIDEO.copyOfRange(10, 20), ascii("GPS-end"))
    private val mixedClean = join(VIDEO.copyOf(10), ByteArray(11), VIDEO.copyOfRange(10, 20), ByteArray(7))
    private val runs = stsc(1 to 2, 2 to 1)
    private val chunks = stco(at + 10, at + 31)

    private fun samplesGo(vararg table: ByteArray, data: ByteArray = mixed, expected: ByteArray = mixedClean) {
        for (type in listOf("meta", "text", "tmcd")) {
            val file = movie(data, video(at, at + 21), trak(type, stsd(box("mebx", ascii(SECRET))), *table))
            val result = clean(file)
            assertEquals(file.size, result.size)
            assertArrayEquals(expected, result.copyOfRange(at, at + data.size))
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

    @Test fun aSampleSizeForAllSamples() {
        val expected = join(mixed.copyOf(10), ByteArray(10), mixed.copyOfRange(20, 31), ByteArray(5), mixed.copyOfRange(36, 38))
        samplesGo(runs, fullBox("stsz", 0, be32(5), be32(3)), chunks, expected = expected)
    }

    @Test fun aTrackWithoutSamplesGoesToo() = samplesGo(stsc(), stsz(), stco(), expected = mixed)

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
        val result = clean(movie(data, video(), trak("meta", stsc(1 to count), fullBox("stsz", 0, be32(0), be32(count), table), stco(at + 20))))
        assertArrayEquals(join(VIDEO, ByteArray(total), ascii("rest")), result.copyOfRange(at, at + data.size))
    }

    @Test fun positionsBeyondFourGigabytes() {
        assumeTrue(folder.root.usableSpace > 8L shl 30)
        val far = 5L shl 30
        val head = join(
            ftyp("isom"),
            box("moov", mvhd(), trak("vide", stsd(videoEntry()), stsc(1 to 1), stsz(10), co64(far)), trak("meta", stsc(1 to 1), stsz(6), co64(far + 10))),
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
            assertArrayEquals(join(ascii("video-one."), ByteArray(6), ascii("rest")), ByteArray(20).also(it::readFully))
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
