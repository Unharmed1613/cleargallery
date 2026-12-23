package eu.cleargallery.app

import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.MoveLimit
import eu.cleargallery.app.core.Placement
import eu.cleargallery.app.core.foldersOf
import eu.cleargallery.app.core.item
import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumChooserTest {
    private val camera = item(1, 3000)
    private val holiday = item(2, 2000, relativePath = "Pictures/Urlaub/")
    private val chat = item(3, 1000, relativePath = "Android/media/chat/")

    private fun choice(vararg items: MediaItem) = AlbumChoice(
        items.toList(),
        FolderList(foldersOf(listOf(camera, holiday, chat)), emptyMap(), complete = true, version = "a"),
    )

    private fun AlbumChoice.paths(placement: Placement) = targetsFor(placement).map { it.relativePath }

    @Test fun copyingAlsoOffersTheFolderTheItemsAreIn() {
        val choice = choice(camera)
        assertEquals(listOf("Pictures/Urlaub/"), choice.paths(Placement.MOVE))
        assertEquals(listOf("DCIM/Camera/", "Pictures/Urlaub/"), choice.paths(Placement.COPY))
    }

    @Test fun whatCannotBeMovedCanStillBeCopied() {
        val choice = choice(chat)
        assertEquals(MoveLimit.OTHER_APP, choice.limit)
        assertEquals(emptyList<String>(), choice.paths(Placement.MOVE))
        assertEquals(listOf("DCIM/Camera/", "Pictures/Urlaub/"), choice.paths(Placement.COPY))
    }
}
