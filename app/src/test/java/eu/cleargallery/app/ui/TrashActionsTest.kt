package eu.cleargallery.app.ui

import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.item
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TrashActionsTest {
    /** The library as MediaStore would have it: which numbers exist and which of them are in the trash. */
    private class Library(count: Int) {
        val trashed = HashMap<Long, Boolean>().apply { for (id in 1L..count) put(id, false) }
        val asked = mutableListOf<List<Long>>()

        /** What the user answers to the request with this number, from 0. */
        var answer: (Int) -> Boolean = { true }

        /** Numbers Android fails to move although the user agreed. */
        var stuck = emptySet<Long>()

        suspend fun move(items: List<MediaItem>, to: Boolean, size: Int = 3) = moveInBatches(
            items = items,
            trashed = to,
            size = size,
            onFailure = {},
            inState = { batch, state -> batch.mapNotNullTo(HashSet()) { item -> item.id.takeIf { trashed[it] == state } } },
            ask = { batch ->
                asked += batch.map { it.id }
                answer(asked.lastIndex).also { yes ->
                    if (yes) batch.filter { it.id !in stuck }.forEach { trashed[it.id] = to }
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
}
