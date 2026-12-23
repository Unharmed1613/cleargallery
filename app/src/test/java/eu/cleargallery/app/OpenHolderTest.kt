package eu.cleargallery.app

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OpenHolderTest {
    private val saved = SavedStateHandle()
    private val reads = mutableListOf<String>()
    private val left = mutableListOf<String>()
    private val answers = mutableMapOf<String, CompletableDeferred<String?>>()

    private fun answer(address: String) = answers.getOrPut(address) { CompletableDeferred() }

    private fun TestScope.holder() = OpenHolder<String, String>(saved, backgroundScope) { address, _ ->
        reads += address
        try {
            answer(address).await()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            left += address
            throw e
        }
    }

    /** What the activity does each time it is created. */
    private fun created(holder: OpenHolder<String, String>, intent: String) {
        if (!holder.isSet) holder.open(intent, null)
    }

    private fun OpenHolder<String, String>.shown() = (opened as? Opened.Shown)?.file

    @Test fun turningThePhoneReadsNothingAgain() = runTest {
        val holder = holder()
        created(holder, "a")
        runCurrent()
        created(holder, "a")
        runCurrent()
        assertEquals("while it is read", listOf("a"), reads)
        answer("a").complete("picture")
        runCurrent()
        created(holder, "a")
        runCurrent()
        assertEquals("when it is there", listOf("a"), reads)
        assertEquals("picture", holder.shown())
        assertTrue(left.isEmpty())
    }

    @Test fun aSecondFileTakesThePlaceOfTheFirst() = runTest {
        val holder = holder()
        created(holder, "a")
        runCurrent()
        holder.open("b", null)
        runCurrent()
        assertEquals(listOf("a"), left)
        answer("a").complete("old picture")
        answer("b").complete("picture")
        runCurrent()
        assertEquals("picture", holder.shown())
        // Turned after that, with the first intent still at hand.
        created(holder, "a")
        assertEquals(listOf("a", "b"), reads)
    }

    @Test fun afterTheProcessWasEndedTheLastFileIsReadAgain() = runTest {
        val first = holder()
        created(first, "a")
        first.open("b", null)
        reads.clear()
        created(holder(), "a")
        runCurrent()
        assertEquals("b", reads.last())
        assertTrue("a" !in reads)
    }

    @Test fun whatMustNotBeShownIsNotReadEitherAfterTurning() = runTest {
        val holder = holder()
        holder.open(null, "image/*")
        created(holder, "a")
        runCurrent()
        assertSame(Opened.Failed, holder.opened)
        assertTrue(reads.isEmpty())
    }

    @Test fun aFinishedActivityLetsGoOfTheFile() = runTest {
        val holder = holder()
        holder.open("a", null)
        answer("a").complete("picture")
        runCurrent()
        holder.close()
        assertSame(Opened.Loading, holder.opened)
        holder.open("b", null)
        runCurrent()
        holder.close()
        runCurrent()
        assertEquals(listOf("b"), left)
    }
}
