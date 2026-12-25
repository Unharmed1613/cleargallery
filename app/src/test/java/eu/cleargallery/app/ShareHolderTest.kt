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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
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

        /** The items that need no copy, as a small photo with cleaning off. */
        var uncopied = emptySet<Long>()

        /** How each call reports its progress. */
        val reports = mutableListOf<(Int) -> Unit>()

        /** Runs while the version is asked. */
        var asking: suspend () -> Unit = {}
        var asked = 0

        /** What a run has thrown. */
        val thrown = mutableListOf<Throwable>()

        /** What the clock shows. */
        var now = 7L

        val holder = ShareHolder(
            scope = CoroutineScope(
                scope.backgroundScope.coroutineContext +
                    SupervisorJob(scope.backgroundScope.coroutineContext.job) +
                    CoroutineExceptionHandler { _, e -> thrown += e },
            ),
            messenger = Messenger(scope.backgroundScope) { message ->
                said += message
                awaitCancellation()
            },
            version = {
                asked++
                asking()
                version
            },
            prepare = { items, options, holds, onDone ->
                calls += items to options
                reports += onDone
                prepareInOrder(
                    items, { free }, { 1 }, holds, onDone,
                    isNoSpace = { false },
                    onFailure = {},
                ) { _, item ->
                    work(item)
                    if (item.id in notClean) throw NotCleanable("broken")
                    if (item.id in failing) throw IOException()
                    if (item.id in uncopied) asIs(item) else copy(item)
                }
            },
            asIs = ::asIs,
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
        assertTrue(screen.said.isEmpty())
    }

    @Test fun withoutThemTheOthersGoOut() = test {
        val screen = Screen(this).apply { notClean = setOf(1, 3) }
        screen.share(three)
        screen.holder.answer(false)
        assertNull(screen.holder.question.value)
        assertEquals(listOf(copy(three[1])), screen.holder.ready.value)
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
        screen.holder.answer(true)
        assertEquals(listOf(copy(three[0]), asIs(three[2])), screen.holder.take())
        assertTrue(screen.said.isEmpty())
        screen.holder.inFront()
        assertEquals(listOf<Message>(ShareMessage(failed = 1)), screen.said)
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
    }

    @Test fun theCopiesStayGoodUnderAnotherVersion() = test {
        val screen = Screen(this).apply { notClean = setOf(1) }
        screen.share(two)
        screen.version = "b"
        screen.holder.answer(false)
        assertEquals(listOf(copy(two[1])), screen.holder.ready.value)
        assertTrue(screen.said.isEmpty())
    }

    @Test fun whatFailsIsSaidOnceTheAppIsBackInFront() = test {
        val screen = Screen(this).apply { failing = setOf(2) }
        screen.share(two)
        // Coming to the front before it went out does not count.
        screen.holder.inFront()
        assertEquals(listOf(copy(two[0])), screen.holder.take())
        assertTrue(screen.said.isEmpty())
        screen.holder.inFront()
        screen.holder.inFront()
        assertEquals(listOf<Message>(ShareMessage(failed = 1)), screen.said)
    }

    @Test fun whatFailedIsSaidAtOnceIfNothingGoesOutAfterTheQuestion() = test {
        val ways = listOf<ShareHolder.() -> Unit>({ dismissQuestion() }, { answer(false) })
        for (way in ways) {
            val screen = Screen(this).apply { notClean = setOf(1); failing = setOf(2) }
            screen.share(two)
            assertTrue(screen.said.isEmpty())
            screen.holder.way()
            assertNull(screen.holder.ready.value)
            screen.holder.inFront()
            assertEquals(listOf<Message>(ShareMessage(failed = 1)), screen.said)
        }
    }

    @Test fun whatCouldNotBeHandedOverIsSaidTogetherWithWhatFailed() = test {
        val screen = Screen(this).apply { failing = setOf(2) }
        screen.share(three)
        screen.holder.notHandedOver(screen.holder.take()!!)
        screen.holder.inFront()
        assertEquals(listOf<Message>(ShareMessage(failed = 3)), screen.said)
    }

    @Test fun whatFailedBeforeIsNotSaidOfTheNextOne() = test {
        val screen = Screen(this).apply { uncopied = setOf(1); failing = setOf(2) }
        screen.share(two)
        screen.version = "b"
        assertNull(screen.holder.take())
        screen.version = "a"
        screen.failing = emptySet()
        screen.share(two)
        screen.holder.take()
        screen.holder.inFront()
        assertEquals(listOf<Message>(ShareMessage(failed = 0, stale = true)), screen.said)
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

    @Test fun whatIsTakenIsGone() = test {
        val screen = Screen(this)
        screen.share(two)
        assertEquals(two.map(::copy), screen.holder.take())
        assertNull(screen.holder.ready.value)
        assertNull(screen.holder.take())
        assertTrue(screen.said.isEmpty())
    }

    @Test fun itemsAsTheyAreDoNotGoOutUnderAnotherVersion() = test {
        // Without copies, with one the preparing left alone, and after the question.
        val ways = listOf<Screen.() -> Unit>(
            { share(two, unchanged) },
            { uncopied = setOf(2); share(two, ShareOptions(clean = false, size = ShareSize.SMALL)) },
            { notClean = setOf(1); share(two); holder.answer(true) },
        )
        for (way in ways) {
            val screen = Screen(this)
            screen.way()
            assertTrue(screen.holder.ready.value != null)
            screen.version = "b"
            assertNull(screen.holder.take())
            assertNull(screen.holder.ready.value)
            assertNull(screen.holder.take())
            assertEquals(listOf<Message>(ShareMessage(failed = 0, stale = true)), screen.said)
        }
    }

    @Test fun itemsAsTheyAreAreTakenUnderTheirVersion() = test {
        val screen = Screen(this)
        screen.share(two, unchanged)
        assertEquals(two.map(::asIs), screen.holder.take())
        assertNull(screen.holder.ready.value)
    }

    @Test fun copiesGoOutUnderAnyVersion() = test {
        val screen = Screen(this)
        screen.share(two)
        screen.version = "b"
        val asked = screen.asked
        assertEquals(two.map(::copy), screen.holder.take())
        assertEquals(asked, screen.asked)
        assertTrue(screen.said.isEmpty())
    }

    @Test fun aCallerCancelledWhileTheVersionIsAskedLeavesWhatIsReady() = test {
        val screen = Screen(this)
        screen.share(two, unchanged)
        screen.asking = { awaitCancellation() }
        var taken = false
        val caller = launch {
            screen.holder.take()
            taken = true
        }
        caller.cancel()
        assertFalse(taken)
        assertEquals(two.map(::asIs), screen.holder.ready.value)
    }

    @Test fun ofTwoCallersExactlyOneGetsTheList() = test {
        for (version in listOf("a", "b")) {
            val screen = Screen(this)
            screen.share(two, unchanged)
            val answer = CompletableDeferred<Unit>()
            screen.asking = { answer.await() }
            screen.version = version
            val first = async { screen.holder.take() }
            val second = async { screen.holder.take() }
            answer.complete(Unit)
            val got = listOfNotNull(first.await(), second.await())
            assertEquals(if (version == "a") listOf(two.map(::asIs)) else emptyList(), got)
            assertEquals(if (version == "a") 0 else 1, screen.said.size)
            assertNull(screen.holder.ready.value)
        }
    }

    @Test fun whatIsNewSinceTheVersionWasAskedStays() = test {
        val screen = Screen(this)
        screen.share(two, unchanged)
        val answer = CompletableDeferred<Unit>()
        screen.asking = { answer.await() }
        val caller = async { screen.holder.take() }
        screen.asking = {}
        screen.share(three)
        answer.complete(Unit)
        assertNull(caller.await())
        assertEquals(three.map(::copy), screen.holder.ready.value)
    }

    @Test fun cancellingTwiceStillLeavesOneAtATime() = test {
        val screen = Screen(this)
        // The first run cannot be stopped at once, the last one waits to be looked at.
        val first = CompletableDeferred<Unit>()
        val last = CompletableDeferred<Unit>()
        screen.work = {
            if (it.id == 1L) withContext(NonCancellable) { first.await() } else last.await()
        }
        screen.share(listOf(three[0]))
        screen.holder.cancel()
        screen.now = 8
        screen.share(listOf(three[1]))
        screen.holder.cancel()
        assertNull(screen.holder.progress.value)
        screen.now = 9
        screen.share(three.drop(1))
        // Shown while it waits.
        assertEquals(ShareProgress(0, 2, startedAt = 9), screen.holder.progress.value)
        assertEquals(1, screen.calls.size)
        screen.reports[0](1)
        assertEquals(ShareProgress(0, 2, startedAt = 9), screen.holder.progress.value)
        screen.now = 10
        first.complete(Unit)
        assertEquals(2, screen.calls.size)
        assertEquals(ShareProgress(0, 2, startedAt = 9), screen.holder.progress.value)
        screen.reports[0](1)
        assertEquals(ShareProgress(0, 2, startedAt = 9), screen.holder.progress.value)
        last.complete(Unit)
        assertNull(screen.holder.progress.value)
        assertEquals(three.drop(1).map(::copy), screen.holder.ready.value)
    }

    @Test fun whatWaitsCanBeCancelled() = test {
        val screen = Screen(this)
        val end = CompletableDeferred<Unit>()
        screen.work = { withContext(NonCancellable) { end.await() } }
        screen.share(two)
        screen.holder.cancel()
        screen.share(three)
        screen.holder.cancel()
        assertNull(screen.holder.progress.value)
        end.complete(Unit)
        assertEquals(1, screen.calls.size)
        assertNull(screen.holder.ready.value)
        assertNull(screen.holder.progress.value)
    }

    @Test fun whatPreparingThrowsLeavesNoProgress() = test {
        val screen = Screen(this)
        // An error gets past the steps of an item, which count an exception as failed.
        screen.work = { throw AssertionError("broken") }
        screen.share(two)
        assertTrue(screen.thrown.single() is AssertionError)
        assertNull(screen.holder.progress.value)
        assertNull(screen.holder.ready.value)
    }

    @Test fun cancellingWhileTheVersionIsAskedAfterTheAnswerSendsNothing() = test {
        val screen = Screen(this).apply { notClean = setOf(1) }
        screen.share(two)
        val answer = CompletableDeferred<Unit>()
        screen.asking = { answer.await() }
        screen.holder.answer(true)
        screen.holder.cancel()
        answer.complete(Unit)
        assertNull(screen.holder.ready.value)
        assertTrue(screen.said.isEmpty())
    }
}
