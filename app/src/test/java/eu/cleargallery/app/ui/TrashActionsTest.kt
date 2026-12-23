package eu.cleargallery.app.ui

import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.item
import eu.cleargallery.app.core.key
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TrashActionsTest {
    /** The library as MediaStore would have it: which files exist and which of them are in the trash. */
    private class Library(count: Int) {
        val trashed = HashMap<Long, Boolean>().apply { for (id in 1L..count) put(id, false) }
        val files = HashMap<Long, MediaItem>().apply { for (id in 1L..count) put(id, item(id, id)) }
        val asked = mutableListOf<List<Long>>()

        /** What the user answers to the request with this number, from 0. */
        var answer: (Int) -> Boolean = { true }

        /** Numbers Android fails to move although the user agreed. */
        var stuck = emptySet<Long>()

        /** How many of the checks after an agreed request fail. */
        var brokenChecks = 0
        var holds = true

        /** Numbers that MediaStore shows nowhere once moved, as it may with the selected photos only. */
        var hidden = emptySet<Long>()
        private var agreed = false

        suspend fun move(items: List<MediaItem>, to: Boolean, size: Int = 3) = moveInBatches(
            items = items,
            trashed = to,
            size = size,
            onFailure = {},
            holds = { holds },
            inState = { batch, state ->
                if (state == to && agreed && brokenChecks > 0) {
                    brokenChecks--
                    throw IllegalStateException()
                }
                batch.mapNotNull { item -> files[item.id]?.takeIf { trashed[item.id] == state }?.key }.toSet()
            },
            ask = { batch ->
                asked += batch.map { it.id }
                answer(asked.lastIndex).also { yes ->
                    agreed = yes
                    if (yes) batch.filter { it.id !in stuck }.forEach { trashed[it.id] = to }
                    if (yes) batch.filter { it.id in hidden }.forEach { trashed.remove(it.id) }
                }
            },
        )
    }

    private fun items(vararg ids: Long) = ids.map { item(it, it) }

    private fun TrashResult.ids() = done.map { it.id }

    @Test fun everyBatchIsAskedForInTurn() = runTest {
        val library = Library(7)
        val result = library.move(items(1, 2, 3, 4, 5, 6, 7), true)
        assertEquals(listOf(listOf(1L, 2L, 3L), listOf(4L, 5L, 6L), listOf(7L)), library.asked)
        assertEquals(listOf<Long>(1, 2, 3, 4, 5, 6, 7), result.ids())
        assertEquals(false, result.declined)
        assertEquals(0, result.failed)
    }

    @Test fun decliningEndsTheRowAndOnlyConfirmedBatchesCount() = runTest {
        val library = Library(7).apply { answer = { it == 0 } }
        val result = library.move(items(1, 2, 3, 4, 5, 6, 7), true)
        assertEquals(2, library.asked.size)
        assertEquals(listOf<Long>(1, 2, 3), result.ids())
        assertEquals(true, result.declined)
        assertEquals(0, result.failed)
    }

    @Test fun decliningTheFirstLeavesNothingDone() = runTest {
        val library = Library(3).apply { answer = { false } }
        val result = library.move(items(1, 2, 3), true)
        assertEquals(emptyList<Long>(), result.ids())
        assertEquals(true, result.declined)
    }

    @Test fun anItemThatIsGoneIsSkipped() = runTest {
        val library = Library(3).apply { trashed.remove(2) }
        val result = library.move(items(1, 2, 3), true)
        assertEquals(listOf(listOf(1L, 3L)), library.asked)
        assertEquals(listOf<Long>(1, 3), result.ids())
        assertEquals(0, result.failed)
    }

    @Test fun withNothingLeftNothingIsAsked() = runTest {
        val library = Library(0)
        val result = library.move(items(1, 2), true)
        assertEquals(emptyList<List<Long>>(), library.asked)
        assertEquals(TrashResult(emptyList(), declined = false), result)
    }

    @Test fun whatAndroidDidNotMoveIsNotReportedAsDone() = runTest {
        val library = Library(3).apply { stuck = setOf(2) }
        val result = library.move(items(1, 2, 3), true)
        assertEquals(listOf<Long>(1, 3), result.ids())
        assertEquals(1, result.failed)
    }

    @Test fun restoringAsksOnlyForWhatIsInTheTrash() = runTest {
        val library = Library(3).apply { trashed[1] = true; trashed[2] = true }
        val result = library.move(items(1, 2, 3), false)
        assertEquals(listOf(listOf(1L, 2L)), library.asked)
        assertEquals(listOf<Long>(1, 2), result.ids())
    }

    @Test fun aRequestThatCannotBeMadeEndsTheRowWithoutAClaim() = runTest {
        val library = Library(6).apply { answer = { if (it == 1) throw IllegalArgumentException() else true } }
        val result = library.move(items(1, 2, 3, 4, 5, 6), true)
        assertEquals(listOf<Long>(1, 2, 3), result.ids())
        assertEquals(false, result.declined)
        assertEquals(3, result.failed)
    }

    @Test fun anEditedItemIsDeleted() = runTest {
        val library = Library(1)
        library.files[1] = library.files.getValue(1).copy(size = 999, modifiedAt = 999)
        assertEquals(listOf<Long>(1), library.move(items(1), true).ids())
    }

    @Test fun aRenamedItemIsRestored() = runTest {
        val library = Library(1).apply { trashed[1] = true }
        library.files[1] = library.files.getValue(1).copy(name = "new.jpg", relativePath = "Pictures/")
        assertEquals(listOf<Long>(1), library.move(items(1), false).ids())
    }

    @Test fun aNumberOfAnotherVolumeOrKindIsNotAskedFor() = runTest {
        val library = Library(3)
        library.files[1] = library.files.getValue(1).copy(volume = "1234-5678")
        library.files[2] = library.files.getValue(2).copy(kind = Kind.VIDEO)
        library.move(items(1, 2, 3), true)
        assertEquals(listOf(listOf(3L)), library.asked)
    }

    @Test fun whatIsNeitherInNorOutAfterwardsIsUnchecked() = runTest {
        val library = Library(6).apply { hidden = setOf(2, 5); stuck = setOf(3) }
        val result = library.move(items(1, 2, 3, 4, 5, 6), true)
        assertEquals(listOf<Long>(1, 4, 6), result.ids())
        assertEquals(2, result.unchecked)
        assertEquals(1, result.failed)
    }

    @Test fun aCheckThatFailsOnceIsRepeated() = runTest {
        val library = Library(3).apply { brokenChecks = 1 }
        val result = library.move(items(1, 2, 3), true)
        assertEquals(listOf<Long>(1, 2, 3), result.ids())
        assertEquals(0, result.unchecked)
    }

    @Test fun whatCannotBeCheckedIsSaidToBeUncheckedAndNothingMoreIsAsked() = runTest {
        val library = Library(6).apply { brokenChecks = 2 }
        val result = library.move(items(1, 2, 3, 4, 5, 6), true)
        assertEquals(1, library.asked.size)
        assertEquals(emptyList<Long>(), result.ids())
        assertEquals(3, result.unchecked)
        assertEquals(3, result.failed)
    }

    @Test fun onceTheNumbersNoLongerHoldNothingIsAsked() = runTest {
        val library = Library(3).apply { holds = false }
        val result = library.move(items(1, 2, 3), true)
        assertEquals(emptyList<List<Long>>(), library.asked)
        assertEquals(true, result.stale)
        assertEquals(0, result.failed)
    }

    @Test fun numbersThatChangeWhileAndroidAsksProveNothing() = runTest {
        val library = Library(3)
        library.answer = { library.holds = false; true }
        val result = library.move(items(1, 2, 3), true)
        assertEquals(emptyList<Long>(), result.ids())
        assertEquals(3, result.unchecked)
    }

    @Test fun whatIsAlreadyWhereItShouldBeIsNeitherDoneNorFailed() = runTest {
        val library = Library(3).apply { trashed[1] = true; trashed.remove(3) }
        val result = library.move(items(1, 2, 3), false)
        assertEquals(listOf<Long>(1), result.ids())
        assertEquals(1, result.already)
        assertEquals(0, result.failed)
    }
}
