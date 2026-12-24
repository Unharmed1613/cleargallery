package eu.cleargallery.app.ui

import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.clean.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ShareActionsTest {
    @Test fun photosOnly() = assertEquals("image/*", shareType(listOf(Kind.PHOTO, Kind.PHOTO)))

    @Test fun videosOnly() = assertEquals("video/*", shareType(listOf(Kind.VIDEO)))

    @Test fun bothKinds() = assertEquals("*/*", shareType(listOf(Kind.PHOTO, Kind.VIDEO)))

    @Test fun theTypeOfACopyFollowsItsExtension() {
        val types = mapOf(
            "a.jpg" to "image/jpeg", "a.JPEG" to "image/jpeg", "a.png" to "image/png", "a.gif" to "image/gif",
            "a.webp" to "image/webp", "a.heic" to "image/heic", "a.heif" to "image/heif", "a.avif" to "image/avif",
            "a.mp4" to "video/mp4", "a.MOV" to "video/quicktime", "a.m4v" to "video/mp4",
            "a.3gp" to "video/3gpp", "a.3g2" to "video/3gpp2", "b.jpg.mp4" to "video/mp4",
        )
        for ((name, type) in types) assertEquals(name, type, typeOfName(name))
        for (format in Format.entries) assertNotNull(format.name, typeOfName("a.${format.extension}"))
        for (name in listOf("jpg", "a.", "a.txt", "")) assertNull(name, typeOfName(name))
    }

    private val photos = listOf(Kind.PHOTO, Kind.PHOTO)

    @Test fun aTypeAllFilesShareIsNamed() {
        assertEquals("image/jpeg", commonType(photos, listOf("image/jpeg", "image/jpeg")))
        assertEquals("video/mp4", commonType(listOf(Kind.VIDEO), listOf("video/mp4")))
    }

    @Test fun differentTypesGoByTheKinds() {
        assertEquals("image/*", commonType(photos, listOf("image/jpeg", "image/png")))
        assertEquals("video/*", commonType(listOf(Kind.VIDEO, Kind.VIDEO), listOf("video/mp4", "video/quicktime")))
        assertEquals("*/*", commonType(listOf(Kind.PHOTO, Kind.VIDEO), listOf("image/jpeg", "video/mp4")))
    }

    @Test fun anUnknownTypeGoesByTheKinds() {
        assertEquals("image/*", commonType(photos, listOf("image/jpeg", null)))
        assertEquals("image/*", commonType(photos, listOf(null, null)))
    }
}
