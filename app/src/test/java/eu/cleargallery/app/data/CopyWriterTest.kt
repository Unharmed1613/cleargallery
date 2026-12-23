package eu.cleargallery.app.data

import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.item
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyWriterTest {
    /** Notes the steps. [on] is called with the name of each and can fail or cancel. */
    private class Target(private val dated: Boolean = true, private val on: (String) -> Unit = {}) : CopyTarget<String> {
        val steps = mutableListOf<String>()

        private fun step(name: String, what: String = name) {
            steps += what
            on(name)
        }

        override fun create(): String {
            step("create")
            return "copy"
        }

        override fun write(uri: String) = step("write", "write $uri")

        override fun setModified(uri: String, seconds: Long): Boolean {
            step("setModified", "setModified $uri $seconds")
            return dated
        }

        override fun publish(uri: String) = step("publish", "publish $uri")
        override fun discard(uri: String) = step("discard", "discard $uri")
    }

    private val allSteps = listOf("create", "write copy", "setModified copy 42", "publish copy")

    @Test fun aCopyIsDatedBeforeItIsPublished() = runTest {
        val target = Target()
        copyOne(42, target)
        assertEquals(allSteps, target.steps)
    }

    @Test fun aCopyWhoseDateCannotBeSetIsStillPublished() = runTest {
        val target = Target(dated = false)
        copyOne(42, target)
        assertEquals(allSteps, target.steps)
    }

    @Test fun whateverFailsAfterCreatingLeavesNothing() = runTest {
        for ((index, failing) in listOf("write", "setModified", "publish").withIndex()) {
            val failure = IOException(failing)
            val target = Target { if (it == failing) throw failure }
            val thrown = runCatching { copyOne(42, target) }.exceptionOrNull()
            assertSame(failure, thrown)
            assertEquals(allSteps.take(index + 2) + "discard copy", target.steps)
        }
    }

    @Test fun ifNothingWasCreatedNothingIsDiscarded() = runTest {
        val target = Target { throw IOException() }
        assertTrue(runCatching { copyOne(42, target) }.isFailure)
        assertEquals(listOf("create"), target.steps)
    }

    @Test fun aFailingDiscardDoesNotHideWhy() = runTest {
        val failure = IOException("write")
        val target = Target { if (it == "write") throw failure else if (it == "discard") throw IllegalStateException() }
        assertSame(failure, runCatching { copyOne(42, target) }.exceptionOrNull())
    }

    @Test fun aCopyCancelledBeforePublishingIsDiscarded() = runTest {
        for (step in listOf("create", "write", "setModified")) {
            val job = Job()
            var thrown: Throwable? = null
            val target = Target { if (it == step) job.cancel() }
            launch(job) { thrown = runCatching { copyOne(42, target) }.exceptionOrNull() }.join()
            assertTrue(step, thrown is CancellationException)
            assertEquals(step, "discard copy", target.steps.last())
            assertTrue(step, "publish copy" !in target.steps)
        }
    }

    @Test fun aCopyCancelledWhileItIsPublishedIsKept() = runTest {
        val job = Job()
        var finished = false
        val target = Target { if (it == "publish") job.cancel() }
        launch(job) {
            copyOne(42, target)
            finished = true
        }.join()
        assertTrue(finished)
        assertEquals(allSteps, target.steps)
    }

    private val three = (1L..3).map { item(it, it) }

    private suspend fun copyAll(
        items: List<MediaItem> = three,
        free: Long? = null,
        sizeOf: (MediaItem) -> Long = { it.size },
        holds: suspend () -> Boolean = { true },
        onDone: (Int) -> Unit = {},
        copy: suspend (MediaItem) -> Unit = {},
    ) = copyInOrder(items, { free }, sizeOf, holds, onDone, onFailure = {}, copy)

    @Test fun allAreCopiedInOrder() = runTest {
        val copied = mutableListOf<Long>()
        val progress = mutableListOf<Int>()
        val result = copyAll(onDone = { progress += it }) { copied += it.id }
        assertEquals(CopyResult(three, 0), result)
        assertEquals(listOf(1L, 2L, 3L), copied)
        assertEquals(listOf(0, 1, 2, 3), progress)
    }

    @Test fun oneFailureLeavesTheOthersCopied() = runTest {
        val result = copyAll { if (it.id == 2L) throw IOException() }
        assertEquals(CopyResult(listOf(three[0], three[2]), 1), result)
    }

    @Test fun whatDoesNotFitIsNotBegun() = runTest {
        var begun = 0
        val result = copyAll(free = 2) { begun++ }
        assertEquals(CopyResult(emptyList(), 0, noSpace = true), result)
        assertEquals(0, begun)
    }

    @Test fun whatJustFitsIsCopied() = runTest {
        assertEquals(CopyResult(three, 0), copyAll(free = 3))
    }

    @Test fun anUnknownFreeSpaceStopsNothing() = runTest {
        assertEquals(CopyResult(three, 0), copyAll(free = null, sizeOf = { Long.MAX_VALUE / 4 }))
    }

    @Test fun holdsIsAskedBeforeEveryItem() = runTest {
        val copied = mutableListOf<Long>()
        val result = copyAll(holds = { copied.size < 2 }) { copied += it.id }
        assertEquals(listOf(1L, 2L), copied)
        assertEquals(CopyResult(three.take(2), 0, stale = true), result)
    }

    @Test fun cancellingKeepsWhatIsFinishedAndCountsNoFailure() = runTest {
        val job = Job()
        var result: CopyResult? = null
        launch(job) {
            result = copyAll {
                if (it.id == 2L) job.cancel()
                currentCoroutineContext().ensureActive()
            }
        }.join()
        assertEquals(CopyResult(three.take(1), 0), result)
    }

    @Test fun aCopyThatWasFinishedWhenItWasCancelledCounts() = runTest {
        val job = Job()
        var result: CopyResult? = null
        launch(job) { result = copyAll { if (it.id == 2L) job.cancel() } }.join()
        assertEquals(CopyResult(three.take(2), 0), result)
    }
}
