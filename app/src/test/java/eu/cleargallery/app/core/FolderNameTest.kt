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

    @Test fun theNameOfAVolumeIsAskedForOnce() {
        val folders = foldersOf(
            listOf(
                item(1, 3_000),
                item(2, 2_000, relativePath = "Pictures/"),
                item(3, 1_000, volume = "1234-5678"),
                item(4, 500, volume = "1234-5678", relativePath = "Pictures/"),
            ),
        )
        val asked = mutableListOf<String>()

        val names = namesByVolume(folders) { volume ->
            asked += volume
            "Card".takeIf { volume == "1234-5678" }
        }

        assertEquals(listOf("external_primary", "1234-5678"), asked)
        assertEquals(mapOf("external_primary" to null, "1234-5678" to "Card"), names)
    }
}
