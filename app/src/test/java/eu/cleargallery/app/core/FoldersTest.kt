package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FoldersTest {
    @Test fun theSamePathOnTwoVolumesGivesTwoFolders() {
        val folders = foldersOf(listOf(item(1, 2_000), item(2, 1_000, volume = "1234-5678")))

        assertEquals(
            listOf("external_primary" to "DCIM/Camera/", "1234-5678" to "DCIM/Camera/"),
            folders.map { it.volume to it.relativePath },
        )
    }

    @Test fun newestFolderFirstAndItemsInTimelineOrder() {
        val folders = foldersOf(
            listOf(
                item(1, 1_000, relativePath = "Pictures/"),
                item(2, 3_000),
                item(3, 2_000, relativePath = "Pictures/"),
                item(5, 500),
                item(4, 3_000),
            ),
        )

        assertEquals(listOf("DCIM/Camera/", "Pictures/"), folders.map { it.relativePath })
        assertEquals(listOf(listOf(4L, 2L, 5L), listOf(3L, 1L)), folders.map { folder -> folder.items.map { it.id } })
    }

    @Test fun noItemsGiveNoFolders() {
        assertEquals(emptyList<Folder>(), foldersOf(emptyList()))
    }

    // The flow that holds them compares old and new on the main thread, which must not walk the items.
    @Test fun aFolderIsOnlyEqualToItself() {
        val items = listOf(item(1, 1_000))

        assertNotEquals(foldersOf(items).single(), foldersOf(items).single())
    }
}
