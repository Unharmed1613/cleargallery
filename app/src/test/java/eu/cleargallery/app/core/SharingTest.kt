package eu.cleargallery.app.core

import eu.cleargallery.app.core.clean.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharingTest {
    @Test fun theLongSideBecomesTheSmallOne() {
        assertEquals(2048 to 1536, smallSize(4000, 3000))
        assertEquals(1536 to 2048, smallSize(3000, 4000))
        assertEquals(2048 to 2048, smallSize(5000, 5000))
    }

    @Test fun whatIsSmallAlreadyKeepsItsSize() {
        assertNull(smallSize(2048, 1000))
        assertNull(smallSize(1000, 2048))
        assertNull(smallSize(0, 0))
    }

    @Test fun aStripKeepsAtLeastOnePixel() {
        assertEquals(2048 to 3, smallSize(12000, 20))
        assertEquals(2048 to 1, smallSize(100000, 10))
        assertEquals(1 to 2048, smallSize(10, 100000))
    }

    @Test fun theExtensionFollowsTheFormat() {
        assertEquals("IMG_1.jpg", sharedName("IMG_1.heic", Format.JPEG))
        assertEquals("IMG_1.png", sharedName("IMG_1", Format.PNG))
        assertEquals("a.b.webp", sharedName("a.b.jpg", Format.WEBP))
    }

    @Test fun anExtensionOfTheFormatStays() {
        assertEquals("IMG_1.JPEG", sharedName("IMG_1.JPEG", Format.JPEG))
        assertEquals("a.heif", sharedName("a.heif", Format.HEIF))
        // An AVIF may call itself mif1 first, as a HEIC may.
        assertEquals("a.avif", sharedName("a.avif", Format.HEIF))
        for (name in listOf("clip.MOV", "clip.m4v", "clip.3gp", "clip.3g2", "clip.mp4")) {
            assertEquals(name, sharedName(name, Format.MP4))
        }
    }

    @Test fun aNameNeverLeavesItsDirectory() {
        assertEquals("_.._x.jpg", sharedName("../../x.jpg", Format.JPEG))
        assertEquals("_a_b.jpg", sharedName("/a\\b.jpg", Format.JPEG))
        assertEquals("a_.jpg", sharedName("a\u0000", Format.JPEG))
        for (name in listOf("", ".", "..", "...")) assertEquals("file.jpg", sharedName(name, Format.JPEG))
        assertEquals("hidden.png", sharedName(".hidden.png", Format.PNG))
    }

    @Test fun aLongNameIsCutAtTheStemTo255Bytes() {
        assertEquals("a".repeat(251) + ".jpg", sharedName("a".repeat(300) + ".jpg", Format.JPEG))
        assertEquals("a".repeat(251) + ".png", sharedName("a".repeat(255), Format.PNG))
        // Two bytes each, 255 in all.
        val whole = "\u00e4".repeat(125) + "a.jpg"
        assertEquals(whole, sharedName(whole, Format.JPEG))
        // Four bytes each, and none is cut in two.
        val face = "\uD83D\uDE00"
        assertEquals(face.repeat(62) + ".jpeg", sharedName(face.repeat(70) + ".jpeg", Format.JPEG))
    }

    @Test fun aSmallPhotoNeedsAtMostFourMegabytes() {
        val small = ShareOptions(size = ShareSize.SMALL)
        val most = 4L * 1024 * 1024
        assertEquals(most, spaceNeeded(photo, small) { 20 * most })
        assertEquals(100L, spaceNeeded(photo, small) { 100 })
        assertEquals(20 * most, spaceNeeded(video, small) { 20 * most })
        assertEquals(20 * most, spaceNeeded(photo, ShareOptions()) { 20 * most })
        // What goes out as it is takes none, and is not even measured.
        assertEquals(0L, spaceNeeded(video, small.copy(clean = false)) { error("measured") })
    }

    private val photo = item(1, 1_000)
    private val video = item(2, 2_000, kind = Kind.VIDEO)

    @Test fun withoutCleaningAndShrinkingNothingChanges() {
        assertTrue(staysAsIs(listOf(photo, video), ShareOptions(clean = false)))
        assertTrue(staysAsIs(listOf(video), ShareOptions(clean = false, size = ShareSize.SMALL)))
        assertFalse(staysAsIs(listOf(video, photo), ShareOptions(clean = false, size = ShareSize.SMALL)))
    }

    @Test fun cleaningIsTheDefaultAndNeedsCopies() {
        assertFalse(staysAsIs(listOf(video), ShareOptions()))
        assertFalse(staysAsIs(listOf(photo), ShareOptions()))
    }
}
