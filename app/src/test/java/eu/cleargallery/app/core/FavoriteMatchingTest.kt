package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteMatchingTest {
    private fun picture(id: Long, name: String = "a.jpg", path: String = "DCIM/Camera/", size: Long = 10, volume: String = "external_primary") =
        item(id, 1_000, volume = volume, relativePath = path).copy(name = name, size = size)

    private fun favorite(id: Long, name: String = "a.jpg", path: String = "DCIM/Camera/", size: Long = 10, volume: String = "external_primary") =
        Favorite(id, volume, path, name, size)

    @Test fun matchedByIdAndRefreshedAfterAMoveOrRename() {
        val matched = matchFavorites(listOf(favorite(1)), listOf(picture(1, "b.jpg", "Pictures/", 12)), idsStillValid = true)

        assertEquals(Matched(listOf(favorite(1, "b.jpg", "Pictures/", 12)), emptyList()), matched)
    }

    @Test fun aNumberThatIsGoneIsReplacedByTheSameFileUnderItsNewNumber() {
        val matched = matchFavorites(listOf(favorite(1)), listOf(picture(2)), idsStillValid = true)

        assertEquals(Matched(listOf(favorite(2)), emptyList()), matched)
    }

    @Test fun aNumberStillPresentElsewhereWinsOverAFileAtTheOldPlace() {
        val items = listOf(picture(2), picture(1, "moved.jpg", "Pictures/"))

        val matched = matchFavorites(listOf(favorite(1)), items, idsStillValid = true)

        assertEquals(Matched(listOf(favorite(1, "moved.jpg", "Pictures/")), emptyList()), matched)
    }

    @Test fun withNeitherNumberNorFileTheNumberIsKept() {
        val others = listOf(picture(2, name = "b.jpg"), picture(3, path = "Pictures/"), picture(4, size = 11))

        val matched = matchFavorites(listOf(favorite(1)), others, idsStillValid = true)

        assertEquals(Matched(emptyList(), listOf(favorite(1))), matched)
    }

    @Test fun twoFavoritesThatTurnOutToBeOneItemBecomeOne() {
        // The second was marked after the file got its new number.
        val saved = listOf(favorite(1), favorite(2))

        val matched = matchFavorites(saved, listOf(picture(2)), idsStillValid = true)

        assertEquals(Matched(listOf(favorite(2)), emptyList()), matched)
    }

    @Test fun anIdOnAnotherVolumeIsNotAMatch() {
        val matched = matchFavorites(listOf(favorite(1)), listOf(picture(1, volume = "1234-5678")), idsStillValid = true)

        assertEquals(listOf(favorite(1)), matched.missing)
    }

    @Test fun withNewIdsMatchedByVolumePathNameAndSize() {
        val matched = matchFavorites(listOf(favorite(1)), listOf(picture(7)), idsStillValid = false)

        assertEquals(Matched(listOf(favorite(7)), emptyList()), matched)
    }

    @Test fun withNewIdsTheSameIdOnAnotherFileIsNotAMatch() {
        val others = listOf(
            picture(1, name = "b.jpg"),
            picture(1, path = "Pictures/"),
            picture(1, size = 11),
            picture(1, volume = "1234-5678"),
        )
        for (other in others) {
            val matched = matchFavorites(listOf(favorite(1)), listOf(other), idsStillValid = false)

            assertEquals("$other", emptyList<Favorite>(), matched.keep)
            assertEquals("$other", listOf(favorite(UNRESOLVED)), matched.missing)
        }
    }

    @Test fun notFoundIsKeptAndFoundAgainLater() {
        val gone = matchFavorites(listOf(favorite(1)), emptyList(), idsStillValid = true)
        val back = matchFavorites(gone.missing, listOf(picture(1)), idsStillValid = true)

        assertEquals(listOf(favorite(1)), gone.missing)
        assertEquals(Matched(listOf(favorite(1)), emptyList()), back)
    }

    @Test fun aFavoriteMissingWhenTheIdsChangedNeverTakesOverItsOldNumber() {
        // First run after the change: the picture is not there, and its old number belongs to another file.
        val stranger = picture(1, name = "stranger.jpg")
        val first = matchFavorites(listOf(favorite(1)), listOf(stranger), idsStillValid = false)
        // Second run: the new numbers are stored and valid now.
        val second = matchFavorites(first.missing, listOf(stranger), idsStillValid = true)
        val third = matchFavorites(second.missing, listOf(stranger, picture(8)), idsStillValid = true)

        assertEquals(Matched(emptyList(), listOf(favorite(UNRESOLVED))), first)
        assertEquals(Matched(emptyList(), listOf(favorite(UNRESOLVED))), second)
        assertEquals(Matched(listOf(favorite(8)), emptyList()), third)
    }

    @Test fun manyFavoritesAgainstManyItemsAreQuick() {
        val items = (1L..50_000).map { picture(it, "$it.jpg") }
        val saved = (1L..5_000).map { favorite(it * 10, "${it * 10}.jpg") }

        for (valid in listOf(true, false)) {
            val start = System.nanoTime()
            val matched = matchFavorites(saved, items, valid)
            val millis = (System.nanoTime() - start) / 1_000_000

            assertEquals(5_000, matched.keep.size)
            assertTrue("$millis ms with idsStillValid = $valid", millis < 500)
        }
    }
}
