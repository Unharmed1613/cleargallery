package eu.cleargallery.app.ui

import eu.cleargallery.app.Message
import eu.cleargallery.app.Messenger
import eu.cleargallery.app.ShareHolder
import eu.cleargallery.app.ShareMessage
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.ShareOptions
import eu.cleargallery.app.core.item
import eu.cleargallery.app.data.Prepared
import eu.cleargallery.app.data.Shared
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShareSheetTest {
    private val two = listOf(item(1, 1), item(2, 2))
    private val out = two.map(::asIs)

    private fun asIs(item: MediaItem) = Shared(item, "asis:${item.id}")

    private class Screen(scope: TestScope, asIs: (MediaItem) -> Shared) {
        /** Runs while the version is asked. */
        var asking: suspend () -> Unit = {}
        var version = "a"
        val said = mutableListOf<Message>()
        val holder = ShareHolder(
            scope = scope.backgroundScope,
            messenger = Messenger(scope.backgroundScope) { said += it; false },
            version = {
                asking()
                version
            },
            // The second one always fails.
            prepare = { items, _, _, _ -> Prepared(items.take(1).map(asIs), notClean = emptyList(), failed = 1) },
            asIs = asIs,
            clock = { 0 },
        )

        fun share(items: List<MediaItem>, clean: Boolean = false) {
            holder.open(items, "a")
            holder.start(ShareOptions(clean))
        }
    }

    private fun test(run: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { run() }

    @Test fun whatIsReadyGoesOutOnceAlsoAfterComingBack() = test {
        val screen = Screen(this, ::asIs)
        val sent = mutableListOf<List<Shared>>()
        val before = backgroundScope.launch { handOut(screen.holder) { sent += it } }
        screen.share(two)
        assertEquals(listOf(out), sent)
        before.cancel()
        backgroundScope.launch { handOut(screen.holder) { sent += it } }
        assertEquals(listOf(out), sent)
        // The same again is another share.
        screen.share(two)
        assertEquals(listOf(out, out), sent)
    }

    @Test fun whatFailedIsSaidWhenTheAppComesBackAndNotAgainAfterATurn() = test {
        val screen = Screen(this, ::asIs)
        val sent = mutableListOf<List<Shared>>()
        val before = backgroundScope.launch { handOut(screen.holder) { sent += it } }
        screen.share(two, clean = true)
        assertEquals(1, sent.size)
        assertEquals(emptyList<Message>(), screen.said)
        before.cancel()
        repeat(2) {
            backgroundScope.launch { handOut(screen.holder) { sent += it } }.cancel()
            assertEquals(listOf<Message>(ShareMessage(failed = 1)), screen.said)
        }
        assertEquals(1, sent.size)
    }

    @Test fun whatGotReadyInTheBackgroundWaitsForTheScreen() = test {
        val screen = Screen(this, ::asIs)
        screen.share(two)
        val sent = mutableListOf<List<Shared>>()
        backgroundScope.launch { handOut(screen.holder) { sent += it } }
        assertEquals(listOf(out), sent)
    }

    @Test fun anEqualListThatCameMeanwhileIsNotLeftLying() = test {
        val screen = Screen(this, ::asIs)
        screen.share(two)
        val answer = CompletableDeferred<Unit>()
        screen.asking = { answer.await() }
        val sent = mutableListOf<List<Shared>>()
        backgroundScope.launch { handOut(screen.holder) { sent += it } }
        screen.asking = {}
        screen.share(two)
        answer.complete(Unit)
        assertEquals(listOf(out), sent)
        assertNull(screen.holder.ready.value)
    }

    @Test fun aStaleListIsNotSentAndTheNextOneIs() = test {
        val screen = Screen(this, ::asIs)
        screen.share(two)
        screen.version = "b"
        val sent = mutableListOf<List<Shared>>()
        backgroundScope.launch { handOut(screen.holder) { sent += it } }
        assertEquals(emptyList<List<Shared>>(), sent)
        assertNull(screen.holder.ready.value)
        assertEquals(listOf<Message>(ShareMessage(failed = 0, stale = true)), screen.said)
        screen.version = "a"
        screen.share(two)
        assertEquals(listOf(out), sent)
    }

    @Test fun whatWasBeingCheckedWhenTheScreenWentAwayGoesOutLater() = test {
        val screen = Screen(this, ::asIs)
        screen.share(two)
        screen.asking = { awaitCancellation() }
        val sent = mutableListOf<List<Shared>>()
        backgroundScope.launch { handOut(screen.holder) { sent += it } }.cancel()
        assertEquals(emptyList<List<Shared>>(), sent)
        screen.asking = {}
        backgroundScope.launch { handOut(screen.holder) { sent += it } }
        assertEquals(listOf(out), sent)
        assertNull(screen.holder.ready.value)
    }
}
