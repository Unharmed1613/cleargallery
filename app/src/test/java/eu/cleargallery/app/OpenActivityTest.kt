package eu.cleargallery.app

import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.ui.leavable
import java.io.FileNotFoundException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    ): Kind? {
        val reads = StandardTestDispatcher(testScheduler)
        return openedFile(sent, type, { kind -> reads.leavable(open).let { kind } }, reads) { reported += it }
    }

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
        // By class: a failure can arrive as a copy from the thread it happened on.
        assertEquals(failures.map { it.javaClass }, reported.map { it.javaClass })
    }

    // Like a call into another app, which goes on whether or not anybody still waits for it.
    private suspend fun hang(millis: Long) = withContext(NonCancellable) { delay(millis) }

    @Test fun anAppThatNeverTellsTheTypeIsNotWaitedForEndlessly() = runTest {
        assertEquals(Kind.PHOTO, kind("image/*", { hang(DAY_MS); null }))
        assertNull(kind(null, { hang(DAY_MS); null }))
        assertTrue(testScheduler.currentTime < 60_000)
    }

    @Test fun aSlowFileIsWaitedFor() = runTest {
        assertEquals(Kind.PHOTO, kind("image/*", { "image/jpeg" }, { hang(DAY_MS) }))
        assertTrue(reported.isEmpty())
    }

    @Test fun aFileThatNeverOpensCanBeLeft() = runTest {
        val opening = launch { kind("image/*", { "image/jpeg" }, { hang(DAY_MS) }) }
        delay(1000)
        opening.cancelAndJoin()
        assertEquals(1000, testScheduler.currentTime)
        assertTrue(reported.isEmpty())
    }

    @Test fun aRealGrantIsEnough() {
        assertTrue(mayShow(granted = true, senderCouldRead = false, claimsGrant = false, lendable = true))
        assertTrue(mayShow(granted = true, senderCouldRead = null, claimsGrant = false, lendable = true))
    }

    @Test fun whatTheSenderCouldNotReadIsNotShown() {
        assertFalse(mayShow(granted = false, senderCouldRead = false, claimsGrant = true, lendable = true))
        assertTrue(mayShow(granted = false, senderCouldRead = true, claimsGrant = false, lendable = true))
    }

    @Test fun whereAndroidDoesNotTellTheSendersRightsAMediaStoreFileNeedsAGrantSentAlong() {
        assertTrue(mayShow(granted = false, senderCouldRead = null, claimsGrant = true, lendable = true))
        assertFalse(mayShow(granted = false, senderCouldRead = null, claimsGrant = false, lendable = true))
    }

    @Test fun whatTheGalleryHasNoRightOfItsOwnToNeedsNoGrantSentAlong() {
        assertTrue(mayShow(granted = false, senderCouldRead = null, claimsGrant = false, lendable = false))
        // Where Android tells, that counts.
        assertFalse(mayShow(granted = false, senderCouldRead = false, claimsGrant = true, lendable = false))
    }

    @Test fun mediaStoreIsKnownAlsoWithAUserInFront() {
        for (authority in listOf("media", "10@media", "0@media")) assertTrue(authority, isMediaStore(authority))
        for (authority in listOf("com.android.providers.media.documents", "media@other", "media.files", "", null)) {
            assertFalse("$authority", isMediaStore(authority))
        }
    }
}

private const val DAY_MS = 86_400_000L
