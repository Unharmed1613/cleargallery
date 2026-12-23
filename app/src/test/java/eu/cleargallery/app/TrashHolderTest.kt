package eu.cleargallery.app

import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.item
import eu.cleargallery.app.ui.TrashAccess
import eu.cleargallery.app.ui.TrashResult
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrashHolderTest {
    private val two = listOf(item(1, 1000), item(2, 2000))
    private val stale = TrashMessage(restoring = false, done = 0, failed = 0, unchecked = 0, undo = false, stale = true)

    private class Access : TrashAccess {
        val asked = mutableListOf<Pair<List<Long>, Boolean>>()
        var manages = false
        var opened = 0

        /** What MediaStore says when asked at this moment. */
        var version: String? = "a"
        var result: (List<MediaItem>) -> TrashResult = { TrashResult(it, declined = false) }

        /** Set to keep a request waiting. */
        var waiting: CompletableDeferred<Unit>? = null
        var heldAfterwards: Boolean? = null

        override suspend fun setTrashed(items: List<MediaItem>, trashed: Boolean, holds: suspend () -> Boolean): TrashResult {
            asked += items.map { it.id } to trashed
            waiting?.await()
            heldAfterwards = holds()
            return result(items)
        }

        override suspend fun libraryVersion() = version

        override fun managesMedia() = manages

        override suspend fun openMediaAccessSettings(): Boolean {
            opened++
            return true
        }
    }

    private class Screen(scope: TestScope, canOffer: Boolean = true) {
        var offered = false
        val said = mutableListOf<TrashMessage>()

        /** Completed with true when the user taps undo on the message of the same place in [said]. */
        val taps = mutableListOf<CompletableDeferred<Boolean>>()
        val deselected = mutableListOf<List<Long>>()

        /** The messages that were taken off the screen before the user was done with them. */
        val dismissed = mutableListOf<TrashMessage>()
        var cleared = 0
        var changed = 0
        val removed = mutableListOf<Pair<List<Long>, String?>>()

        /** What was removed when the library was to be read again. */
        val removedBefore = mutableListOf<Int>()
        val holder = TrashHolder(
            scope = scope.backgroundScope,
            canOffer = canOffer,
            offered = { offered },
            setOffered = { offered = true },
            say = { message ->
                said += message
                val tap = CompletableDeferred<Boolean>().also { taps += it }
                try {
                    tap.await()
                } catch (e: CancellationException) {
                    dismissed += message
                    throw e
                }
            },
            deselect = { items -> deselected += items.map { it.id } },
            clearSelection = { cleared++ },
            removed = { items, version -> removed += items.map { it.id } to version },
            changed = {
                changed++
                removedBefore += removed.size
            },
            worker = EmptyCoroutineContext,
        )

        /** A tap on Delete with items that were read under version "a". */
        fun delete(items: List<MediaItem>, access: Access) = holder.delete({ items }, "a", access)

        fun answer(allow: Boolean?) = checkNotNull(holder.offer.value) { "No offer" }.complete(allow)
    }

    private fun test(run: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { run() }

    @Test fun theOfferComesOnlyOnce() = test {
        val screen = Screen(this)
        val access = Access()
        screen.delete(two, access)
        assertEquals(emptyList<Any>(), access.asked)
        screen.answer(false)
        screen.delete(two, access)
        assertNull(screen.holder.offer.value)
        assertEquals(2, access.asked.size)
    }

    @Test fun notNowDeletesWithTheNormalRequest() = test {
        val screen = Screen(this)
        val access = Access()
        screen.delete(two, access)
        screen.answer(false)
        assertEquals(0, access.opened)
        assertEquals(listOf(listOf(1L, 2L) to true), access.asked)
    }

    @Test fun allowingOpensThePageAndThenDeletes() = test {
        val screen = Screen(this)
        val access = Access()
        screen.delete(two, access)
        screen.answer(true)
        assertEquals(1, access.opened)
        assertEquals(1, access.asked.size)
    }

    @Test fun turningAwayFromTheOfferDeletesNothing() = test {
        val screen = Screen(this)
        val access = Access()
        screen.delete(two, access)
        screen.answer(null)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(emptyList<TrashMessage>(), screen.said)
        assertNull(screen.holder.offer.value)
    }

    @Test fun thereIsNoOfferOnAndroid11() = test {
        val screen = Screen(this, canOffer = false)
        val access = Access()
        screen.delete(two, access)
        assertNull(screen.holder.offer.value)
        assertEquals(1, access.asked.size)
    }

    @Test fun thereIsNoOfferOnceTheAccessIsThere() = test {
        val screen = Screen(this)
        val access = Access().apply { manages = true }
        screen.delete(two, access)
        assertNull(screen.holder.offer.value)
        assertEquals(1, access.asked.size)
    }

    @Test fun aSecondTapOnTheSamePictureDeletesNothingMore() = test {
        for (declined in listOf(false, true)) {
            val screen = Screen(this).apply { offered = true }
            val access = Access().apply { waiting = CompletableDeferred() }
            if (declined) access.result = { TrashResult(emptyList(), declined = true) }
            repeat(3) { screen.delete(two.take(1), access) }
            access.waiting!!.complete(Unit)
            assertEquals(listOf(listOf(1L) to true), access.asked)
            // Once that is over, the same picture can be asked for again.
            screen.delete(two.take(1), access)
            assertEquals(2, access.asked.size)
        }
    }

    @Test fun aDeleteDuringAnotherOneRunsAfterIt() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access().apply { waiting = CompletableDeferred() }
        screen.delete(two.take(1), access)
        screen.delete(two, access)
        screen.delete(listOf(item(3, 3000)), access)
        assertEquals(listOf(listOf(1L) to true), access.asked)
        access.waiting!!.complete(Unit)
        assertEquals(listOf(listOf(1L) to true, listOf(2L) to true, listOf(3L) to true), access.asked)
        assertEquals(listOf(1L, 2L, 3L), screen.removed.flatMap { it.first })
    }

    @Test fun aWaitingDeleteAsksForNothingUnderAnotherVersion() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access().apply { waiting = CompletableDeferred() }
        screen.delete(two.take(1), access)
        screen.delete(two.drop(1), access)
        access.version = "b"
        access.waiting!!.complete(Unit)
        assertEquals(1, access.asked.size)
        assertEquals(stale, screen.said.last())
    }

    @Test fun whatIsConfirmedIsRemovedBeforeTheLibraryIsReadAgain() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access().apply { result = { TrashResult(it.take(1), declined = false, failed = 1) } }
        screen.delete(two, access)
        assertEquals(listOf(listOf(1L) to "a"), screen.removed)
        assertEquals(listOf(1), screen.removedBefore)
        // An undo removes nothing.
        screen.taps.single().complete(true)
        assertEquals(1, screen.removed.size)
        assertEquals(2, screen.changed)
    }

    @Test fun withoutAConfirmationNothingIsRemoved() = test {
        for (result in listOf(
            TrashResult(emptyList(), declined = true),
            TrashResult(emptyList(), declined = false, unchecked = 2),
            TrashResult(emptyList(), declined = false, failed = 2),
        )) {
            val screen = Screen(this).apply { offered = true }
            screen.delete(two, Access().apply { this.result = { result } })
            assertEquals(emptyList<Any>(), screen.removed)
        }
    }

    @Test fun onlyTheFirstTapOfADoubleTapCounts() {
        val taps = DoubleTap()
        assertEquals(listOf(false, true, true, false), listOf(1_000L, 1_200L, 1_600L, 2_100L).map(taps::isRepeated))
    }

    @Test fun undoRestoresExactlyWhatWasConfirmed() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access().apply { result = { TrashResult(it.take(1), declined = false, failed = 1) } }
        screen.delete(two, access)
        assertEquals(TrashMessage(restoring = false, done = 1, failed = 1, unchecked = 0, undo = true), screen.said.single())
        assertEquals(listOf(listOf(1L)), screen.deselected)
        access.result = { TrashResult(it, declined = false) }
        screen.taps.single().complete(true)
        assertEquals(listOf(1L) to false, access.asked.last())
        // A restore that worked has nothing to say.
        assertEquals(1, screen.said.size)
        assertEquals(2, screen.changed)
    }

    @Test fun aDeclinedRequestSaysNothing() = test {
        val screen = Screen(this).apply { offered = true }
        screen.delete(two, Access().apply { result = { TrashResult(emptyList(), declined = true) } })
        assertEquals(emptyList<TrashMessage>(), screen.said)
        assertEquals(0, screen.changed)
    }

    @Test fun aFailedCheckIsSaidWithoutUndoAndReadsAgain() = test {
        val screen = Screen(this).apply { offered = true }
        screen.delete(two, Access().apply { result = { TrashResult(emptyList(), declined = false, unchecked = 2) } })
        assertEquals(TrashMessage(restoring = false, done = 0, failed = 0, unchecked = 2, undo = false), screen.said.single())
        assertEquals(1, screen.changed)
    }

    @Test fun newNumbersDropTheSelectionAndTheUndo() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access()
        screen.holder.onLibrary("a")
        screen.delete(two, access)
        screen.holder.onLibrary("b")
        assertEquals(1, screen.cleared)
        screen.taps.single().complete(true)
        assertEquals(1, access.asked.size)
    }

    @Test fun anUnknownVersionChangesNothing() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access()
        screen.holder.onLibrary("a")
        screen.delete(two, access)
        screen.holder.onLibrary(null)
        screen.holder.onLibrary("a")
        assertEquals(0, screen.cleared)
        screen.taps.single().complete(true)
        assertEquals(2, access.asked.size)
    }

    @Test fun aWaitingRequestLearnsThatItsNumbersNoLongerHold() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access().apply { waiting = CompletableDeferred() }
        screen.holder.onLibrary("a")
        screen.delete(two, access)
        screen.holder.onLibrary("b")
        access.version = "b"
        access.waiting!!.complete(Unit)
        assertEquals(false, access.heldAfterwards)
        // What was confirmed before cannot be undone by number any more.
        assertEquals(false, screen.said.single().undo)
    }

    @Test fun newNumbersCloseTheOffer() = test {
        val screen = Screen(this)
        val access = Access()
        screen.holder.onLibrary("a")
        screen.delete(two, access)
        access.version = "b"
        screen.holder.onLibrary("b")
        assertNull(screen.holder.offer.value)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(stale, screen.said.single())
    }

    @Test fun aVersionThatDiffersLiveAsksForNothingAndSaysSo() = test {
        for (live in listOf("b", null)) {
            val screen = Screen(this)
            val access = Access().apply { version = live }
            screen.delete(two, access)
            assertNull(screen.holder.offer.value)
            assertEquals(emptyList<Any>(), access.asked)
            assertEquals(stale, screen.said.single())
            assertEquals(1, screen.changed)
        }
    }

    @Test fun aSelectionLostToANewVersionIsNotSilent() = test {
        val screen = Screen(this)
        screen.holder.delete({ emptyList() }, null, Access())
        assertEquals(stale, screen.said.single())
    }

    @Test fun itemsOfAnUnknownVersionAreNotAskedFor() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access()
        screen.holder.delete({ two }, null, access)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(stale, screen.said.single())
    }

    @Test fun aChangeFoundBeforeTheRequestIsSaid() = test {
        val screen = Screen(this).apply { offered = true }
        screen.delete(two, Access().apply { result = { TrashResult(emptyList(), declined = false, stale = true) } })
        assertEquals(stale, screen.said.single())
        assertEquals(1, screen.changed)
    }

    @Test fun whenAllHasVanishedTheLibraryIsReadAgain() = test {
        for (items in listOf(emptyList(), two)) {
            val screen = Screen(this).apply { offered = true }
            screen.delete(items, Access().apply { result = { TrashResult(emptyList(), declined = false) } })
            assertEquals(1, screen.changed)
            assertEquals(emptyList<TrashMessage>(), screen.said)
        }
    }

    @Test fun aRestoreThatBringsNothingBackSaysSo() = test {
        for (items in listOf(emptyList(), two)) {
            val screen = Screen(this)
            val access = Access().apply { result = { TrashResult(emptyList(), declined = false) } }
            screen.holder.restore({ items }, 2, "a", access)
            assertEquals(TrashMessage(restoring = true, done = 0, failed = 2, unchecked = 0, undo = false), screen.said.single())
            assertEquals(1, screen.changed)
        }
    }

    @Test fun anUndoAfterAChangeSaysThatNothingCameBack() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access()
        screen.delete(two, access)
        access.version = "b"
        access.result = { TrashResult(emptyList(), declined = false, stale = true) }
        screen.taps.single().complete(true)
        assertEquals(
            TrashMessage(restoring = true, done = 0, failed = 2, unchecked = 0, undo = false, stale = true),
            screen.said.last(),
        )
    }

    @Test fun theMessageThatTheLibraryChangedStaysWhenTheListFollows() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access()
        screen.holder.onLibrary("a")
        access.version = "b"
        screen.delete(two, access)
        screen.holder.onLibrary("b")
        assertEquals(listOf(stale), screen.said)
        assertEquals(emptyList<TrashMessage>(), screen.dismissed)
    }

    @Test fun aMessageWithUndoGoesWithItsVersion() = test {
        val screen = Screen(this).apply { offered = true }
        screen.holder.onLibrary("a")
        screen.delete(two, Access())
        screen.holder.onLibrary("b")
        assertEquals(screen.said, screen.dismissed)
    }

    @Test fun aSecondRestoreWhileOneIsRunningIsIgnored() = test {
        val screen = Screen(this)
        val access = Access().apply { waiting = CompletableDeferred() }
        screen.holder.restore({ two }, 2, "a", access)
        screen.holder.restore({ two }, 2, "a", access)
        assertEquals(1, access.asked.size)
    }

    @Test fun whatIsBackAlreadyIsNotReportedAsFailed() = test {
        val screen = Screen(this)
        val access = Access().apply { result = { TrashResult(emptyList(), declined = false, already = 2) } }
        screen.holder.restore({ two }, 2, "a", access)
        assertEquals(emptyList<TrashMessage>(), screen.said)
        assertEquals(1, screen.changed)
    }

    @Test fun aRestoreOfAnotherVersionAsksForNothingAndSaysSo() = test {
        val screen = Screen(this)
        val access = Access().apply { version = "b" }
        screen.holder.restore({ emptyList() }, 2, "a", access)
        assertEquals(emptyList<Any>(), access.asked)
        assertEquals(
            TrashMessage(restoring = true, done = 0, failed = 2, unchecked = 0, undo = false, stale = true),
            screen.said.single(),
        )
    }

    @Test fun otherUsesOfNumbersNeedTheirVersionToo() = test {
        val screen = Screen(this)
        var used = 0
        screen.holder.withCurrent("a", { "a" }) { used++ }
        for ((version, live) in listOf("a" to "b", "a" to null, null to "a")) {
            screen.holder.withCurrent(version, { live }) { used++ }
        }
        assertEquals(1, used)
        assertEquals(listOf(stale, stale, stale), screen.said)
        assertEquals(3, screen.changed)
    }

    @Test fun anUndoWaitsForARunningRestoreInsteadOfBeingLost() = test {
        val screen = Screen(this).apply { offered = true }
        val access = Access()
        screen.delete(two, access)
        access.waiting = CompletableDeferred()
        screen.holder.restore({ listOf(item(3, 3000)) }, 1, "a", access)
        screen.taps.single().complete(true)
        assertEquals(listOf(listOf(3L) to false, listOf(1L, 2L) to false), access.asked.drop(1))
    }
}
