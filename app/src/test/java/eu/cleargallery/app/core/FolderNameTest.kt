package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderNameTest {
    @Test fun aFolderIsNamedAfterItsLastPart() {
        assertEquals("Camera", folderName("DCIM/Camera/"))
        assertEquals("Pictures", folderName("Pictures/"))
    }

    @Test fun theTopOfAVolumeHasNoNameOfItsOwn() {
        assertNull(folderName(""))
        assertNull(folderName("/"))
    }
}
