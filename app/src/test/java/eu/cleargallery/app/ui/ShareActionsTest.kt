package eu.cleargallery.app.ui

import eu.cleargallery.app.core.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareActionsTest {
    @Test fun photosOnly() = assertEquals("image/*", shareType(listOf(Kind.PHOTO, Kind.PHOTO)))

    @Test fun videosOnly() = assertEquals("video/*", shareType(listOf(Kind.VIDEO)))

    @Test fun bothKinds() = assertEquals("*/*", shareType(listOf(Kind.PHOTO, Kind.VIDEO)))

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
