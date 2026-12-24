package eu.cleargallery.app.core.clean

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegTest {
    private fun clean(file: ByteArray) = cleaned(file, ::cleanJpeg)

    private val plain = jpeg()

    @Test fun aPlainPictureStaysByteForByte() = assertArrayEquals(plain, clean(plain))

    @Test fun nothingOfTheMetadataIsLeft() {
        val file = jpeg(
            exifSegment(tiff(null)),
            segment(0xE1, ascii("http://ns.adobe.com/xap/1.0/\u0000<x>$SECRET</x>")),
            segment(0xED, ascii("Photoshop 3.0\u0000$SECRET")),
            segment(0xFE, ascii(SECRET)),
            segment(0xE2, ascii("MPF\u0000$SECRET")),
            segment(0xEB, ascii("JP jumbf $SECRET")),
            segment(0xE0, ascii("JFXX\u0000$SECRET")),
            segment(0xEE, ascii("Other$SECRET")),
            segment(0xE2, ascii("ICC_PROFIL\u0000$SECRET")),
            segment(0xDE, ascii(SECRET)),
            segment(0xDF, ascii(SECRET)),
            segment(0xF0, ascii(SECRET)),
        )
        assertArrayEquals(plain, clean(file))
    }

    @Test fun nothingBetweenSegmentsOrAfterTheEndGetsThrough() {
        val second = jpeg(exifSegment(tiff(null)))
        val video = join(be32(24), ascii("ftypisom"), ascii(SECRET))
        val file = join(SOI, DQT, ascii(SECRET), SOF, DHT, SOS, SCAN, EOI, ascii(SECRET), second, video)
        assertArrayEquals(plain, clean(file))
    }

    @Test fun progressiveScansAreAllKept() {
        val file = join(SOI, DQT, SOF, DHT, SOS, SCAN, DHT, SOS, SCAN, segment(0xDD, be16(4)), SOS, SCAN, EOI)
        assertArrayEquals(file, clean(file))
    }

    @Test fun theColorProfileAndTheAdobeMarkerStay() {
        val adobe = segment(0xEE, join(ascii("Adobe"), bytes(0, 100, 0x80, 0, 0, 0, 1)))
        val file = jpeg(icc(1, 2, "first"), icc(2, 2, "second"), adobe, segment(0xCC, bytes(0, 16)))
        assertArrayEquals(file, clean(file))
    }

    @Test fun bytesBehindTheAdobeMarkerGo() {
        val adobe = join(ascii("Adobe"), bytes(0, 100, 0x80, 0, 0, 0, 1))
        assertArrayEquals(jpeg(segment(0xEE, adobe)), clean(jpeg(segment(0xEE, join(adobe, ascii(SECRET))))))
    }

    @Test fun aRotationIsAllThatIsKeptOfTheExif() {
        for (orientation in 2..8) {
            for (little in listOf(false, true)) {
                val file = join(SOI, jfif(), exifSegment(tiff(orientation, little)), DQT, SOF, DHT, SOS, SCAN, EOI)
                val expected = join(SOI, jfif(), exifSegment(onlyOrientation(orientation)), DQT, SOF, DHT, SOS, SCAN, EOI)
                assertArrayEquals("$orientation $little", expected, clean(file))
            }
        }
    }

    @Test fun onlyTheFirstExifCounts() {
        val file = jpeg(exifSegment(tiff(6)), exifSegment(tiff(3)))
        assertArrayEquals(jpeg(exifSegment(onlyOrientation(6))), clean(file))
    }

    @Test fun noRotationNeedsNoExif() {
        assertArrayEquals(plain, clean(jpeg(exifSegment(tiff(1)))))
        assertArrayEquals(plain, clean(jpeg(exifSegment(tiff(null)))))
    }

    @Test fun aBrokenExifIsDroppedAndThePictureCleaned() {
        val valid = tiff(6)
        val broken = listOf(
            tiff(9),
            tiff(0),
            ByteArray(0),
            ascii("II"),
            join(ascii("XX"), valid.copyOfRange(2, valid.size)),
            join(valid.copyOfRange(0, 4), be32(-1), valid.copyOfRange(8, valid.size)),
            join(valid.copyOfRange(0, 4), be32(1_000_000), valid.copyOfRange(8, valid.size)),
            join(valid.copyOfRange(0, 8), be16(0xFFFF)),
            valid.copyOfRange(0, 24),
        )
        for (data in broken) assertArrayEquals(plain, clean(jpeg(exifSegment(data))))
    }

    @Test fun aJfifThumbnailGoes() {
        val file = jpeg(jfif(2, 2, ascii("$SECRET!")))
        assertArrayEquals(jpeg(jfif()), clean(file))
    }

    @Test fun fillBytesBeforeMarkersAreNotCopied() {
        val fill = bytes(0xFF, 0xFF, 0xFF)
        val file = join(SOI, fill, DQT, SOF, fill, DHT, SOS, bytes(1, 0xFF), fill, bytes(0xD0, 2), fill, EOI)
        val expected = join(SOI, DQT, SOF, DHT, SOS, bytes(1, 0xFF, 0xD0, 2), EOI)
        assertArrayEquals(expected, clean(file))
    }

    @Test fun aLineCountAfterTheScanIsDropped() {
        val file = join(SOI, DQT, SOF, DHT, SOS, SCAN, segment(0xDC, be16(16)), EOI)
        assertArrayEquals(plain, clean(file))
    }

    @Test fun aPictureThatNeedsItsLineCountCannotBeCleaned() {
        val open = segment(0xC0, bytes(8, 0, 0, 0, 16, 1, 1, 0x11, 0))
        val file = join(SOI, DQT, open, DHT, SOS, SCAN, segment(0xDC, be16(16)), EOI)
        assertThrows(NotCleanable::class.java) { clean(file) }
    }

    @Test fun whatMakesNoSenseCannotBeCleaned() {
        val senseless = listOf(
            ByteArray(0),
            SOI,
            join(SOI, EOI),
            join(SOI, DQT, SOF, EOI),
            join(SOI, DQT, SOS, SCAN, EOI),
            jpeg(SOF),
            jpeg(SOI),
            jpeg(bytes(0xFF, 0x00)),
            jpeg(bytes(0xFF, 0x02, 0, 2)),
            jpeg(bytes(0xFF, 0xD3)),
            jpeg(bytes(0xFF, 0xE1, 0, 1)),
            ascii("no picture at all"),
        )
        for (file in senseless) assertThrows(NotCleanable::class.java) { clean(file) }
    }

    @Test fun anEndInsideASegmentCannotBeCleaned() {
        val segments = join(SOI, DQT, SOF, DHT)
        for (end in listOf(3, 4, 5, 20, segments.size - 1)) {
            assertThrows(NotCleanable::class.java) { clean(segments.copyOf(end)) }
        }
        assertThrows(NotCleanable::class.java) { clean(join(segments, SOS.copyOf(5))) }
    }

    @Test fun aPictureCutOffInTheImageDataCannotBeCleaned() {
        val start = join(SOI, DQT, SOF, DHT, SOS)
        val cut = listOf(
            start,
            join(start, bytes(1, 2, 3)),
            join(start, bytes(1, 2, 3, 0xFF)),
            join(start, SCAN),
            // Whatever was appended to a cut off picture would pass as image data.
            join(start, SCAN, ascii(SECRET)),
        )
        for (file in cut) assertThrows(NotCleanable::class.java) { clean(file) }
    }

    @Test fun tablesAndHeadersHaveExactlyTheirSize() {
        val two = segment(0xDB, join(ByteArray(65), bytes(0x11), ByteArray(128)))
        val both = segment(0xC4, join(DHT.copyOfRange(4, DHT.size), bytes(0x11), ByteArray(16)))
        val file = join(SOI, two, SOF, both, segment(0xDD, be16(4)), SOS, SCAN, EOI)
        assertArrayEquals(file, clean(file))

        fun longer(segment: ByteArray) = segment(segment[1].toInt() and 0xFF, join(segment.copyOfRange(4, segment.size), ascii(SECRET)))
        fun shorter(segment: ByteArray) = segment(segment[1].toInt() and 0xFF, segment.copyOfRange(4, segment.size - 1))
        val dri = segment(0xDD, be16(4))
        val dac = segment(0xCC, bytes(0, 16))
        for (part in listOf(DQT, DHT, dri, dac)) {
            for (wrong in listOf(longer(part), shorter(part))) {
                assertThrows(NotCleanable::class.java) { clean(jpeg(wrong)) }
            }
        }
        for (wrong in listOf(longer(SOF), shorter(SOF), segment(0xC0, ByteArray(0)))) {
            assertThrows(NotCleanable::class.java) { clean(join(SOI, DQT, wrong, DHT, SOS, SCAN, EOI)) }
        }
        for (wrong in listOf(longer(SOS), shorter(SOS), segment(0xDA, ByteArray(0)))) {
            assertThrows(NotCleanable::class.java) { clean(join(SOI, DQT, SOF, DHT, wrong, SCAN, EOI)) }
        }
        assertThrows(NotCleanable::class.java) { clean(jpeg(segment(0xDB, join(bytes(0x20), ByteArray(64))))) }
    }

    @Test fun largeImageDataStaysByteForByte() {
        val data = ByteArray(300_000) { (it % 255).toByte() }
        val file = join(SOI, DQT, SOF, DHT, SOS, data, EOI)
        assertArrayEquals(file, clean(file))
        assertFalse(SECRET in clean(file))
        assertEquals(file.size, clean(file).size)
        assertTrue(file.size > 65536)
    }
}
