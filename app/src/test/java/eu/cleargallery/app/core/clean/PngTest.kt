package eu.cleargallery.app.core.clean

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PngTest {
    private fun clean(file: ByteArray) = cleaned(file, ::cleanPng)

    private val plain = png(IHDR, IDAT, IEND)

    @Test fun whatDrawsThePictureStays() {
        val kept = listOf("PLTE", "tRNS", "cHRM", "gAMA", "iCCP", "sBIT", "sRGB", "cICP", "mDCV", "cLLI", "bKGD", "pHYs")
        val file = png(IHDR, *kept.map { chunk(it, ascii(it)) }.toTypedArray(), IDAT, IDAT, IEND)
        assertArrayEquals(file, clean(file))
    }

    @Test fun textTimeExifAndUnknownChunksGo() {
        val secret = ascii("Comment\u0000$SECRET")
        val file = png(
            IHDR, chunk("tEXt", secret), chunk("zTXt", secret), chunk("iTXt", secret), chunk("tIME", secret),
            chunk("eXIf", tiff(null)), chunk("prVt", secret), IDAT, chunk("tEXt", secret), IEND,
        )
        assertArrayEquals(plain, clean(file))
    }

    @Test fun aRotationBeforeOrAfterTheImageDataIsWrittenRightBeforeTheEnd() {
        val expected = png(IHDR, IDAT, chunk("eXIf", onlyOrientation(6)), IEND)
        val exif = chunk("eXIf", tiff(6, little = true))
        assertArrayEquals(expected, clean(png(IHDR, exif, IDAT, IEND)))
        assertArrayEquals(expected, clean(png(IHDR, IDAT, exif, IEND)))
        assertArrayEquals(expected, clean(png(IHDR, exif, IDAT, chunk("eXIf", tiff(3)), IEND)))
        assertArrayEquals(expected, clean(png(IHDR, chunk("eXIf", join(ascii("Exif\u0000\u0000"), tiff(6))), IDAT, IEND)))
    }

    @Test fun anAnimationStaysAsItIs() {
        val file = png(
            IHDR, chunk("acTL", ByteArray(8)), chunk("fcTL", ByteArray(26)), IDAT,
            chunk("fcTL", ByteArray(26)), chunk("fdAT", ByteArray(70_000) { it.toByte() }), IEND,
        )
        assertArrayEquals(file, clean(file))
    }

    @Test fun nothingAfterTheEndGetsThrough() {
        assertArrayEquals(plain, clean(join(plain, ascii(SECRET))))
        assertArrayEquals(plain, clean(png(IHDR, IDAT, chunk("IEND", ascii(SECRET)))))
    }

    @Test fun aBrokenPictureCannotBeCleaned() {
        val broken = listOf(
            PNG_SIGNATURE,
            png(IHDR, IDAT),
            plain.copyOf(plain.size - 5),
            png(IHDR, IDAT.copyOf(50)),
            png(IDAT, IEND),
            png(IHDR, chunk("CgBI", ByteArray(4)), IDAT, IEND),
            png(IHDR, join(be32(-1), ascii("tEXt")), IDAT, IEND),
            png(IHDR, join(be32(17 * 1024 * 1024), ascii("tEXt")), IDAT, IEND),
            png(IHDR, join(be32(0), bytes(1, 2, 3, 4), be32(0)), IDAT, IEND),
            join(ascii("not a PNG"), IHDR, IEND),
        )
        for (file in broken) assertThrows(NotCleanable::class.java) { clean(file) }
    }
}
