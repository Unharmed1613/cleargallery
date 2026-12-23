package eu.cleargallery.app.ui

import eu.cleargallery.app.core.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageMediaTest {
    @Test fun imagesArePhotos() {
        assertEquals(Kind.PHOTO, kindOf("image/jpeg"))
        assertEquals(Kind.PHOTO, kindOf("image/*"))
    }

    @Test fun caseDoesNotMatter() {
        assertEquals(Kind.VIDEO, kindOf("VIDEO/mp4"))
        assertEquals(Kind.PHOTO, kindOf("Image/PNG"))
    }

    @Test fun parametersAndSpacesDoNotMatter() {
        assertEquals(Kind.VIDEO, kindOf("video/mp4; codecs=\"avc1\""))
        assertEquals(Kind.PHOTO, kindOf(" image/jpeg;name=a.jpg"))
    }

    @Test fun everythingElseHasNoKind() {
        for (type in listOf("application/pdf", "*/*", "image", "imagery/x", "application/x; image/png", "", null)) {
            assertNull("$type", kindOf(type))
        }
    }
}
