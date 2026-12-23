package eu.cleargallery.app

import eu.cleargallery.app.core.Kind
import java.io.FileNotFoundException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OpenActivityTest {
    private val failures =
        listOf(SecurityException(), FileNotFoundException(), IllegalArgumentException(), IllegalStateException())

    private val reported = mutableListOf<Exception>()

    private suspend fun TestScope.kind(
        sent: String?,
        type: suspend () -> String?,
        open: suspend () -> Unit = {},
    ): Kind? = openedKind(sent, type, open, StandardTestDispatcher(testScheduler)) { reported += it }

    @Test fun theProviderKnowsTheKindBest() = runTest {
        assertEquals(Kind.VIDEO, kind("image/*", { "video/mp4" }))
    }

    @Test fun theSentTypeHelpsWhereTheProviderKnowsNothing() = runTest {
        assertEquals(Kind.PHOTO, kind("image/*", { null }))
        assertEquals(Kind.PHOTO, kind("image/*", { "application/octet-stream" }))
        for (failure in failures) assertEquals(Kind.PHOTO, kind("image/*", { throw failure }))
    }

    @Test fun aFileWithoutAKindIsNotEvenOpened() = runTest {
        var opened = false
        assertNull(kind(null, { "application/pdf" }, { opened = true }))
        assertFalse(opened)
    }

    @Test fun aFileThatDoesNotOpenIsNotShown() = runTest {
        for (failure in failures) assertNull(kind("image/*", { "image/jpeg" }, { throw failure }))
        assertEquals(failures, reported)
    }

    @Test fun anAppThatNeverAnswersIsNotWaitedForEndlessly() = runTest {
        // Like a call into another app, which goes on whether or not anybody still waits for it.
        val hang: suspend () -> Unit = { withContext(NonCancellable) { delay(Long.MAX_VALUE / 4) } }
        assertNull(kind("image/*", { hang(); null }))
        assertNull(kind("image/*", { "image/jpeg" }, hang))
        assertTrue(testScheduler.currentTime < 120_000)
    }

    @Test fun aRealGrantIsEnough() {
        assertTrue(mayShow(granted = true, senderCouldRead = false, claimsGrant = false))
        assertTrue(mayShow(granted = true, senderCouldRead = null, claimsGrant = false))
    }

    @Test fun whatTheSenderCouldNotReadIsNotShown() {
        assertFalse(mayShow(granted = false, senderCouldRead = false, claimsGrant = true))
        assertTrue(mayShow(granted = false, senderCouldRead = true, claimsGrant = false))
    }

    @Test fun whereAndroidDoesNotTellTheSendersRightsAGrantMustAtLeastBeSent() {
        assertTrue(mayShow(granted = false, senderCouldRead = null, claimsGrant = true))
        assertFalse(mayShow(granted = false, senderCouldRead = null, claimsGrant = false))
    }
}
