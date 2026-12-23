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

    private fun changes(count: Int) = (1L..count).map { Change(item(it, it), to = album) }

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
            current = { it },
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

    /**
     * One file in a folder with the files [others], as Android treats it: a new name that differs only
     * in case is reported as made but is not, and a taken one gets a number.
     */
    private class OneFile(var name: String = "strand.jpg", private val others: Set<String> = emptySet()) {
        val updates = mutableListOf<String?>()
        val written = mutableListOf<Set<String>>()
        val failures = mutableListOf<Exception>()

        /** Set to let an update fail: false as Android's answer, or by throwing. */
        var refuses: (String) -> Boolean = { false }

        fun update(change: Change): Boolean {
            updates += change.name
            written += columnsOf(change).keys
            val new = change.name ?: name
            if (refuses(new)) return false
            if (!new.equals(name, ignoreCase = true)) {
                val taken = others.any { it.equals(new, ignoreCase = true) }
                name = if (taken) new.replace(".", " (1).") else new
            }
            return true
        }

        fun change(to: String, folder: FolderKey? = null): Boolean {
            val item = item(1, 1000, name = name)
            return makeChange(
                change = Change(item, folder, to),
                update = ::update,
                nameNow = { name },
                isFree = { free -> others.none { it.equals(free, ignoreCase = true) } },
                onFailure = { failures += it },
            )
        }
    }

    @Test fun aNewNameThatDiffersOnlyInCaseGoesOverAnotherName() {
        val file = OneFile()
        assertEquals(true, file.change("STRAND.jpg"))
        assertEquals("STRAND.jpg", file.name)
        assertEquals(listOf("strand~.jpg", "STRAND.jpg"), file.updates)
    }

    @Test fun anyOtherChangeTakesOneStep() {
        val renamed = OneFile()
        assertEquals(true, renamed.change("meer.jpg"))
        assertEquals(listOf("meer.jpg"), renamed.updates)
        // A move brings the name into another folder, where the case counts from the start.
        val moved = OneFile()
        moved.change("STRAND.jpg", folder = album)
        assertEquals(listOf("STRAND.jpg"), moved.updates)
    }

    @Test fun theNameOnTheWayIsOneThatIsFree() {
        val file = OneFile(others = setOf("Strand~.jpg", "strand~2.jpg"))
        assertEquals(true, file.change("Strand.jpg"))
        assertEquals(listOf("strand~3.jpg", "Strand.jpg"), file.updates)
        assertEquals("Strand.jpg", file.name)
    }

    @Test fun ifTheFirstStepFailsNothingElseIsTried() {
        val file = OneFile().apply { refuses = { true } }
        assertEquals(false, file.change("STRAND.jpg"))
        assertEquals(listOf("strand~.jpg"), file.updates)
    }

    @Test fun ifTheSecondStepFailsTheOldNameComesBack() {
        for (failure in listOf<() -> Boolean>({ true }, { throw IllegalStateException() })) {
            val file = OneFile().apply { refuses = { it == "STRAND.jpg" && failure() } }
            assertEquals(false, file.change("STRAND.jpg"))
            assertEquals("strand.jpg", file.name)
        }
    }

    @Test fun ifTheOldNameCannotComeBackTheFileKeepsTheOneOnTheWay() {
        for (failure in listOf<() -> Boolean>({ true }, { throw IllegalStateException() })) {
            val file = OneFile().apply { refuses = { it != "strand~.jpg" && failure() } }
            assertEquals(false, file.change("STRAND.jpg"))
            assertEquals("strand~.jpg", file.name)
        }
    }

    @Test fun aNameThatIsThereAfterAllCountsAsDone() {
        val file = OneFile()
        val item = item(1, 1000, name = "strand.jpg")
        val done = makeChange(
            change = Change(item, name = "STRAND.jpg"),
            update = { step -> file.update(step).also { if (step.name == "STRAND.jpg") throw IllegalStateException() } },
            nameNow = { file.name },
            isFree = { true },
            onFailure = {},
        )
        assertEquals(true, done)
        assertEquals("STRAND.jpg", file.name)
    }

    @Test fun cancellingBetweenTheTwoStepsDoesNotSeparateThem() = runTest {
        val file = OneFile()
        val job = Job()
        var result: ChangeResult? = null
        val item = item(1, 1000, name = "strand.jpg")
        launch(job) {
            result = changeInBatches(
                listOf(Change(item, name = "STRAND.jpg")),
                holds = { true },
                onFailure = {},
                mayWrite = { true },
                ask = { true },
                current = { it },
                apply = { change ->
                    makeChange(change, { job.cancel(); file.update(it) }, { file.name }, { true }, onFailure = {})
                },
            )
        }.join()
        assertEquals("STRAND.jpg", file.name)
        assertEquals(1, result?.done?.size)
    }

    @Test fun undoingGoesBackToTheFolderAndTheName() {
        val item = item(1, 1000, name = "a.jpg")
        val back = Change(item, to = album).undone()
        assertEquals(item.folder, back.to)
        assertEquals("a.jpg", back.name)
        assertEquals(item.id, back.item.id)
        // Where the item is by then.
        assertEquals(album, back.item.folder)
    }

    private val path = "relative_path"
    private val displayName = "_display_name"

    @Test fun aMoveWritesOnlyTheFolder() {
        assertEquals(mapOf(path to album.relativePath), columnsOf(Change(item(1, 1000), to = album)))
    }

    @Test fun aRenameWritesOnlyTheName() {
        assertEquals(mapOf(displayName to "b.jpg"), columnsOf(Change(item(1, 1000), name = "b.jpg")))
    }

    @Test fun aRenameInTwoStepsWritesOnlyTheNameAlsoOnTheWayBack() {
        val file = OneFile().apply { refuses = { it == "STRAND.jpg" } }
        file.change("STRAND.jpg")
        assertEquals(listOf("strand~.jpg", "STRAND.jpg", "strand.jpg"), file.updates)
        assertEquals(List(3) { setOf(displayName) }, file.written)
    }

    @Test fun undoingAMoveWritesFolderAndName() {
        val item = item(1, 1000, name = "a.jpg")
        assertEquals(
            mapOf(path to item.relativePath, displayName to "a.jpg"),
            columnsOf(Change(item, to = album).undone()),
        )
    }

    @Test fun theResultHasTheItemAsItWasRightBefore() = runTest {
        val old = item(1, 1000, name = "a.jpg")
        val now = old.copy(relativePath = "Pictures/B/", name = "b.jpg")
        val result = changeInBatches(
            listOf(Change(old, to = album)),
            holds = { true },
            onFailure = {},
            mayWrite = { true },
            ask = { true },
            current = { now },
            apply = { it.item == now },
        )
        assertEquals(listOf(Change(now, to = album)), result.done)
    }
}
