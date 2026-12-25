package eu.cleargallery.app.backup

import eu.cleargallery.app.core.Favorite
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.UNRESOLVED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RestorePlanTest {
    private val main = "external_primary"

    private fun item(path: String, name: String, size: Long) =
        MediaItem(1, main, Kind.PHOTO, 0, 0, path, name, "image/jpeg", size, 1, 1, 0)

    private fun entry(path: String, name: String, size: Long, volume: String = main) =
        MediaEntry(MediaPath(volume, path, name), size, 0)

    private fun plan(vararg items: MediaItem) = RestorePlan(items.toList(), setOf(main), main)

    @Test
    fun whatIsThereIsNotRestoredAgain() {
        val plan = plan(item("DCIM/Camera/", "a.jpg", 5))
        assertNull(plan.folderFor(entry("DCIM/Camera/", "a.jpg", 5), Kind.PHOTO))
        assertEquals(FolderKey(main, "DCIM/Camera/"), plan.folderFor(entry("DCIM/Camera/", "a.jpg", 6), Kind.PHOTO))
    }

    @Test
    fun forbiddenFoldersAndMissingCardsGiveWay() {
        val whatsApp = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"
        assertEquals(FolderKey(main, "Pictures/WhatsApp Images/"), plan().folderFor(entry(whatsApp, "a.jpg", 5), Kind.PHOTO))
        assertEquals(FolderKey(main, "DCIM/x/"), plan().folderFor(entry("DCIM/x/", "a.jpg", 5, "12ab-34cd"), Kind.PHOTO))
        assertEquals(FolderKey(main, "Movies/x/"), plan().folderFor(entry("Movies/x/", "a.mp4", 5), Kind.VIDEO))
        assertEquals(FolderKey(main, "Pictures/cleargallery/"), plan().folderFor(entry("", "a.jpg", 5), Kind.PHOTO))
    }

    @Test
    fun favoritesFollowTheirPhotos() {
        val plan = plan()
        val from = entry("Download/", "a.jpg", 5)
        plan.restored(from, checkNotNull(plan.folderFor(from, Kind.PHOTO)), "a (1).jpg")
        val other = Favorite(UNRESOLVED, main, "DCIM/", "b.jpg", 1)
        assertEquals(
            listOf(Favorite(UNRESOLVED, main, "Pictures/Download/", "a (1).jpg", 5), other),
            plan.favorites(listOf(Favorite(UNRESOLVED, main, "Download/", "a.jpg", 5), other)),
        )
    }

    @Test
    fun secondRestoreFindsTheOtherFolder() {
        val plan = plan(item("Pictures/Download/", "a.jpg", 5))
        assertNull(plan.folderFor(entry("Download/", "a.jpg", 5), Kind.PHOTO))
        assertEquals(
            "Pictures/Download/",
            plan.favorites(listOf(Favorite(UNRESOLVED, main, "Download/", "a.jpg", 5))).single().relativePath,
        )
    }
}
