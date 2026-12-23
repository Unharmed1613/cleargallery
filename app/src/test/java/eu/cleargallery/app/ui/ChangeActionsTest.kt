package eu.cleargallery.app.ui

import eu.cleargallery.app.core.Change
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.folder
import eu.cleargallery.app.core.item
import eu.cleargallery.app.core.undone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChangeActionsTest {
    private val album = FolderKey("external_primary", "Pictures/Urlaub/")

    private fun changes(count: Int) = (1L..count).map { Change(item(it, it), album, "$it.jpg") }

    /** Android as the changes meet it, and what it was asked for. */
    private class Android {
        val asked = mutableListOf<List<Long>>()
        val applied = mutableListOf<Long>()
        val progress = mutableListOf<Int>()

        /** What the user answers to the request with this number, from 0. */
        var answer: suspend (Int) -> Boolean = { true }
        var writable: (Long) -> Boolean = { false }
        var apply: suspend (Long) -> Boolean = { true }
        var holds: () -> Boolean = { true }

        suspend fun change(changes: List<Change>, size: Int = 2000) = changeInBatches(
            changes = changes,
            size = size,
            holds = { holds() },
            onDone = { progress += it },
            onFailure = {},
            mayWrite = { item: MediaItem -> writable(item.id) },
            ask = { items ->
                asked += items.map { it.id }
                answer(asked.lastIndex)
            },
            apply = { change ->
                apply(change.item.id).also { if (it) applied += change.item.id }
            },
        )
    }

    private fun ChangeResult.ids() = done.map { it.item.id }

    @Test fun manyChangesAreAskedForInBatches() = runTest {
        val android = Android()
        val all = changes(4500)
        val result = android.change(all)
        assertEquals(listOf(2000, 2000, 500), android.asked.map { it.size })
        assertEquals(ChangeResult(all, declined = false), result)
        assertEquals(4500, android.progress.last())
    }

    @Test fun decliningEndsTheRowAndKeepsWhatWasDone() = runTest {
        val android = Android().apply { answer = { it == 0 } }
        val all = changes(4500)
        val result = android.change(all)
        assertEquals(2, android.asked.size)
        assertEquals(ChangeResult(all.take(2000), declined = true), result)
    }

    @Test fun whatMayBeWrittenIsNotAskedFor() = runTest {
        val android = Android().apply { writable = { it != 2L } }
        assertEquals(listOf<Long>(1, 2, 3), android.change(changes(3)).ids())
        assertEquals(listOf(listOf(2L)), android.asked)
    }

    @Test fun ifAllMayBeWrittenNothingIsAsked() = runTest {
        val android = Android().apply { writable = { true } }
        assertEquals(listOf<Long>(1, 2, 3), android.change(changes(3)).ids())
        assertEquals(emptyList<List<Long>>(), android.asked)
    }

    @Test fun oneFailureLeavesTheOthersDone() = runTest {
        for (fail in listOf<() -> Boolean>({ false }, { throw IllegalStateException() })) {
            val android = Android().apply { apply = { if (it == 2L) fail() else true } }
            val result = android.change(changes(3))
            assertEquals(listOf<Long>(1, 3), result.ids())
            assertEquals(1, result.failed)
        }
    }

    @Test fun aRequestThatCannotBeMadeEndsTheRow() = runTest {
        val android = Android().apply { answer = { if (it == 1) throw IllegalArgumentException() else true } }
        val result = android.change(changes(5), size = 2)
        assertEquals(listOf<Long>(1, 2), result.ids())
        assertEquals(3, result.failed)
        assertEquals(false, result.declined)
    }

    @Test fun onceTheNumbersNoLongerHoldNothingMoreIsAsked() = runTest {
        val android = Android()
        android.holds = { android.applied.size < 2 }
        val result = android.change(changes(4), size = 2)
        assertEquals(listOf(listOf(1L, 2L)), android.asked)
        assertEquals(listOf<Long>(1, 2), result.ids())
        assertEquals(true, result.stale)
        assertEquals(0, result.failed)
    }

    @Test fun numbersThatChangeWhileAndroidAsksAreNotTouched() = runTest {
        val android = Android()
        var holds = true
        android.holds = { holds }
        android.answer = { holds = false; true }
        val result = android.change(changes(2))
        assertEquals(emptyList<Long>(), android.applied)
        assertEquals(true, result.stale)
    }

    @Test fun cancellingKeepsWhatWasDone() = runTest {
        val android = Android()
        var result: ChangeResult? = null
        val job = Job()
        android.apply = { if (it == 3L) job.cancel(); true }
        launch(job) { result = android.change(changes(10)) }.join()
        // The one that was under way when it was cancelled counts too.
        assertEquals(listOf<Long>(1, 2, 3), result?.ids())
        assertEquals(0, result?.failed)
        assertEquals(android.applied, result?.ids())
    }

    @Test fun cancellingWhileAndroidAsksKeepsTheBatchBefore() = runTest {
        val android = Android()
        var result: ChangeResult? = null
        val asking = CompletableDeferred<Unit>()
        android.answer = { if (it == 1) { asking.complete(Unit); awaitCancellation() } else true }
        val job = launch { result = android.change(changes(4), size = 2) }
        asking.await()
        job.cancel()
        job.join()
        assertEquals(listOf<Long>(1, 2), result?.ids())
    }

    @Test fun aCancelledCallerStillGetsTheResultOfAnotherDispatcher() = runTest {
        var result: String? = null
        launch {
            val caller = currentCoroutineContext()
            result = resultOn(Dispatchers.Default) {
                caller.cancel()
                "done"
            }
        }.join()
        assertEquals("done", result)
    }

    @Test fun withoutAResultTheCallerIsCancelled() = runTest {
        var result: String? = null
        launch {
            currentCoroutineContext().cancel()
            result = resultOn(Dispatchers.Default) { "never" }
        }.join()
        assertNull(result)
    }

    @Test fun undoingGoesBackToTheFolderAndTheName() {
        val item = item(1, 1000, name = "a.jpg")
        val change = Change(item, album, "b.jpg")
        val back = change.undone()
        assertEquals(item.folder, back.to)
        assertEquals("a.jpg", back.name)
        assertEquals(item.id, back.item.id)
        // Where the item is by then.
        assertEquals(album, back.item.folder)
        assertEquals(change, back.undone())
    }
}
