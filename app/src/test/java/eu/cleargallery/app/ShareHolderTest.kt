package eu.cleargallery.app

import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.ShareOptions
import eu.cleargallery.app.core.ShareSize
import eu.cleargallery.app.core.clean.NotCleanable
import eu.cleargallery.app.core.item
import eu.cleargallery.app.data.Prepared
import eu.cleargallery.app.data.Shared
import eu.cleargallery.app.data.prepareInOrder
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShareHolderTest {
    private val three = (1L..3).map { item(it, it) }
    private val two = three.take(2)

    private val unchanged = ShareOptions(clean = false)

    private fun copy(item: MediaItem) = Shared(item, "copy:${item.id}")

    private fun asIs(item: MediaItem) = Shared(item, "asis:${item.id}")

    /** The copies behind the real order of steps, see [prepareInOrder]. */
    private inner class Screen(scope: TestScope) {
        val said = mutableListOf<Message>()
        var version: String? = "a"

        /** The items and options of each call. */
        val calls = mutableListOf<Pair<List<MediaItem>, ShareOptions>>()
        var notClean = emptySet<Long>()
        var failing = emptySet<Long>()
        var free: Long? = null

        /** Runs while the copy of an item is made. */
        var work: suspend (MediaItem) -> Unit = {}
        var asIsCalls = 0

        /** What the clock shows. */
        var now = 7L

        val holder = ShareHolder(
            scope = scope.backgroundScope,
            messenger = Messenger(scope.backgroundScope) { message ->
                said += message
                awaitCancellation()
            },
            version = { version },
            prepare = { items, options, holds, onDone ->
                calls += items to options
                prepareInOrder(
                    items, { free }, { 1 }, holds, onDone,
                    isNoSpace = { false },
                    onFailure = {},
                ) { _, item ->
                    work(item)
                    if (item.id in notClean) throw NotCleanable("broken")
                    if (item.id in failing) throw IOException()
                    copy(item)
                }
            },
            asIs = { asIsCalls++; asIs(it) },
            clock = { now },
        )

        /** Opens the sheet for [items], read under the version "a", and taps Share. */
        fun share(items: List<MediaItem>, options: ShareOptions = ShareOptions()) {
            holder.open(items, "a")
            holder.start(options)
        }
    }

    private fun test(run: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { run() }

    @Test fun theSheetIsAboutWhatWasPicked() = test {
        val screen = Screen(this)
        screen.holder.open(two, "a")
        assertEquals(ShareChoice(two, "a"), screen.holder.choice.value)
        assertTrue(screen.holder.choice.value!!.hasPhotos)
        screen.holder.close()
        assertNull(screen.holder.choice.value)
        screen.holder.open(listOf(item(4, 4, kind = Kind.VIDEO)), "a")
        assertFalse(screen.holder.choice.value!!.hasPhotos)
    }

    @Test fun withNothingOpenNothingHappens() = test {
        val screen = Screen(this)
        screen.holder.open(emptyList(), "a")
        assertNull(screen.holder.choice.value)
        screen.holder.start(ShareOptions())
        screen.holder.answer(true)
        assertNull(screen.holder.ready.value)
        assertTrue(screen.calls.isEmpty())
        assertTrue(screen.said.isEmpty())
    }

    @Test fun whatIsLeftAsItIsNeedsNoCopies() = test {
        val screen = Screen(this)
        screen.share(two, unchanged)
        assertEquals(two.map(::asIs), screen.holder.ready.value)
        assertTrue(screen.calls.isEmpty())
        assertNull(screen.holder.progress.value)
        assertNull(screen.holder.choice.value)
    }

    @Test fun theCopiesAreReadyInTheOrderOfTheItems() = test {
        val screen = Screen(this)
        screen.share(three)
        assertNull(screen.holder.choice.value)
        assertEquals(listOf(three to ShareOptions()), screen.calls)
        assertEquals(three.map(::copy), screen.holder.ready.value)
        assertNull(screen.holder.progress.value)
        assertNull(screen.holder.question.value)
        assertEquals(0, screen.asIsCalls)
        assertTrue(screen.said.isEmpty())
    }

    @Test fun smallerWithoutCleaningNeedsCopiesToo() = test {
        val screen = Screen(this)
        val options = ShareOptions(clean = false, size = ShareSize.SMALL)
        screen.share(two, options)
        assertEquals(listOf(two to options), screen.calls)
    }

    @Test fun progressFollowsTheCopies() = test {
        val screen = Screen(this)
        val second = CompletableDeferred<Unit>()
        screen.work = { if (it.id == 2L) second.await() }
        screen.share(two)
        assertEquals(ShareProgress(1, 2, startedAt = 7), screen.holder.progress.value)
        second.complete(Unit)
        assertNull(screen.holder.progress.value)
        assertEquals(two.map(::copy), screen.holder.ready.value)
    }

    @Test fun whatCannotBeCleanedIsAskedAbout() = test {
        val screen = Screen(this).apply { notClean = setOf(1, 3) }
        screen.share(three)
        assertEquals(NotCleanQuestion(2, othersReady = true), screen.holder.question.value)
        assertNull(screen.holder.ready.value)
        // Nothing goes out unchanged before the user has agreed.
        assertEquals(0, screen.asIsCalls)
        assertTrue(screen.said.isEmpty())
    }

    @Test fun withoutThemTheOthersGoOut() = test {
        val screen = Screen(this).apply { notClean = setOf(1, 3) }
        screen.share(three)
        screen.holder.answer(false)
        assertNull(screen.holder.question.value)
        assertEquals(listOf(copy(three[1])), screen.holder.ready.value)
        assertEquals(0, screen.asIsCalls)
    }

    @Test fun withThemAllGoOutInTheOrderOfTheItems() = test {
        val screen = Screen(this).apply { notClean = setOf(1, 3) }
        screen.share(three)
        screen.holder.answer(true)
        assertNull(screen.holder.question.value)
        assertEquals(listOf(asIs(three[0]), copy(three[1]), asIs(three[2])), screen.holder.ready.value)
    }

    @Test fun withThemWhatFailedStaysOut() = test {
        val screen = Screen(this).apply { notClean = setOf(3); failing = setOf(2) }
        screen.share(three)
        assertEquals(listOf<Message>(ShareMessage(failed = 1)), screen.said)
        screen.holder.answer(true)
        assertEquals(listOf(copy(three[0]), asIs(three[2])), screen.holder.ready.value)
        assertEquals(1, screen.said.size)
    }

    @Test fun aDismissedQuestionSendsNothing() = test {
        val screen = Screen(this).apply { notClean = setOf(1) }
        screen.share(two)
        screen.holder.dismissQuestion()
        assertNull(screen.holder.question.value)
        assertNull(screen.holder.ready.value)
        screen.holder.answer(true)
        assertNull(screen.holder.ready.value)
    }

    @Test fun nothingCanBeCleaned() = test {
        val screen = Screen(this).apply { notClean = setOf(1, 2) }
        screen.share(two)
        assertEquals(NotCleanQuestion(2, othersReady = false), screen.holder.question.value)
        screen.holder.answer(false)
        assertNull(screen.holder.question.value)
        assertNull(screen.holder.ready.value)
    }

    @Test fun anotherVersionWhileAskedLetsNothingGoOutUnchanged() = test {
        val screen = Screen(this).apply { notClean = setOf(1) }
        screen.share(two)
        screen.version = "b"
        screen.holder.answer(true)
        assertEquals(listOf<Message>(ShareMessage(failed = 0, stale = true)), screen.said)
        assertNull(screen.holder.ready.value)
        assertNull(screen.holder.question.value)
        assertEquals(0, screen.asIsCalls)
    }

    @Test fun theCopiesStayGoodUnderAnotherVersion() = test {
        val screen = Screen(this).apply { notClean = setOf(1) }
        screen.share(two)
        screen.version = "b"
        screen.holder.answer(false)
        assertEquals(listOf(copy(two[1])), screen.holder.ready.value)
        assertTrue(screen.said.isEmpty())
    }

    @Test fun whatFailsIsSaidAndTheRestGoesOut() = test {
        val screen = Screen(this).apply { failing = setOf(2) }
        screen.share(two)
        assertEquals(listOf(copy(two[0])), screen.holder.ready.value)
        assertEquals(listOf<Message>(ShareMessage(failed = 1)), screen.said)
    }

    @Test fun ifAllFailOnlyTheMessageIsLeft() = test {
        val screen = Screen(this).apply { failing = setOf(1, 2) }
        screen.share(two)
        assertNull(screen.holder.ready.value)
        assertEquals(listOf<Message>(ShareMessage(failed = 2)), screen.said)
    }

    @Test fun aFullStorageIsSaid() = test {
        val screen = Screen(this).apply { free = 1 }
        screen.share(two)
        assertNull(screen.holder.ready.value)
        assertNull(screen.holder.progress.value)
        assertEquals(listOf<Message>(ShareMessage(failed = 0, noSpace = true)), screen.said)
    }

    @Test fun anotherVersionOnTheWayIsSaid() = test {
        val screen = Screen(this)
        screen.work = { screen.version = "b" }
        screen.share(two)
        assertNull(screen.holder.ready.value)
        assertEquals(listOf<Message>(ShareMessage(failed = 0, stale = true)), screen.said)
    }

    @Test fun anotherVersionWhileTheSheetIsOpenPreparesNothing() = test {
        for (options in listOf(ShareOptions(), unchanged)) {
            val screen = Screen(this)
            screen.holder.open(two, "a")
            screen.version = "b"
            screen.holder.start(options)
            assertEquals(listOf<Message>(ShareMessage(failed = 0, stale = true)), screen.said)
            assertTrue(screen.calls.isEmpty())
            assertNull(screen.holder.ready.value)
            assertNull(screen.holder.choice.value)
        }
    }

    @Test fun anUnknownVersionIsStale() = test {
        val screen = Screen(this).apply { version = null }
        screen.holder.open(two, null)
        screen.holder.start(unchanged)
        assertEquals(listOf<Message>(ShareMessage(failed = 0, stale = true)), screen.said)
        assertNull(screen.holder.ready.value)
    }

    @Test fun cancellingSendsAndSaysNothing() = test {
        val screen = Screen(this)
        var stopped = false
        screen.work = {
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                stopped = true
                throw e
            }
        }
        screen.share(two)
        assertEquals(ShareProgress(0, 2, startedAt = 7), screen.holder.progress.value)
        screen.holder.cancel()
        assertTrue(stopped)
        assertNull(screen.holder.progress.value)
        assertNull(screen.holder.ready.value)
        assertTrue(screen.said.isEmpty())
    }

    @Test fun whileOneIsRunningNoOtherStarts() = test {
        val screen = Screen(this)
        val end = CompletableDeferred<Unit>()
        screen.work = { end.await() }
        screen.share(two)
        screen.share(three)
        assertNull(screen.holder.choice.value)
        end.complete(Unit)
        assertEquals(1, screen.calls.size)
        assertEquals(two.map(::copy), screen.holder.ready.value)
    }

    @Test fun whatIsCancelledEndsBeforeTheNextOneBegins() = test {
        val screen = Screen(this)
        // Work that cannot be stopped at once.
        val end = CompletableDeferred<Unit>()
        screen.work = { if (it.id == 1L) withContext(NonCancellable) { end.await() } }
        screen.share(listOf(three[0]))
        screen.holder.cancel()
        assertNull(screen.holder.progress.value)
        screen.share(listOf(three[1]))
        assertEquals(1, screen.calls.size)
        end.complete(Unit)
        assertEquals(2, screen.calls.size)
        assertEquals(listOf(copy(three[1])), screen.holder.ready.value)
    }

    @Test fun whatIsHandedOverIsGone() = test {
        val screen = Screen(this)
        screen.share(two)
        screen.holder.handedOver()
        assertNull(screen.holder.ready.value)
    }
}
