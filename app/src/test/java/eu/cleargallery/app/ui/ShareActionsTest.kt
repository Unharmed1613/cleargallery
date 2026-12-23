package eu.cleargallery.app.ui

import eu.cleargallery.app.core.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareActionsTest {
    @Test fun photosOnly() = assertEquals("image/*", shareType(listOf(Kind.PHOTO, Kind.PHOTO)))

    @Test fun videosOnly() = assertEquals("video/*", shareType(listOf(Kind.VIDEO)))

    @Test fun bothKinds() = assertEquals("*/*", shareType(listOf(Kind.PHOTO, Kind.VIDEO)))
}
