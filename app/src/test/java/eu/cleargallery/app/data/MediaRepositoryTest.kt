package eu.cleargallery.app.data

import android.os.OperationCanceledException
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.item
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRepositoryTest {
    private fun row(mediaType: Int = 1, dateTaken: Long? = 5_000) = mediaItem(
        id = 7, volume = "external_primary", mediaType = mediaType, dateTaken = dateTaken, dateModified = 100,
        relativePath = "DCIM/Camera/", name = "a.jpg", mimeType = "image/jpeg", size = 9, width = 4, height = 3,
        duration = 0,
    )

    @Test fun rowBecomesAnItem() {
        assertEquals(
            MediaItem(7, "external_primary", Kind.PHOTO, 5_000, 100, "DCIM/Camera/", "a.jpg", "image/jpeg", 9, 4, 3, 0),
            row(),
        )
        assertEquals(Kind.VIDEO, row(mediaType = 3).kind)
        assertEquals(100_000L, row(dateTaken = null).takenAt)
    }

    @Test fun missingTextColumnsBecomeEmpty() {
        val item = mediaItem(1, null, 1, null, 100, null, null, null, 0, 0, 0, 0)

        assertEquals("external_primary", item.volume)
        assertEquals("", item.relativePath)
        assertEquals("", item.name)
        assertEquals("", item.mimeType)
    }

    private val stamp = LibraryStamp("full", mapOf("external_primary" to VolumeStamp("v1", 10)))

    @Test fun nothingToReadWhileVersionGenerationAndAccessAreUnchanged() {
        assertTrue(isCurrent(stamp.copy(), covered = stamp))
    }

    @Test fun anyChangeIsReadAgain() {
        val changed = listOf(
            stamp.copy(volumes = mapOf("external_primary" to VolumeStamp("v1", 11))),
            stamp.copy(volumes = mapOf("external_primary" to VolumeStamp("v2", 10))),
            stamp.copy(volumes = stamp.volumes + ("1234-5678" to VolumeStamp("v1", 1))),
            stamp.copy(grant = "other"),
        )
        for (now in changed) assertFalse("$now", isCurrent(now, covered = stamp))
        assertFalse(isCurrent(stamp, covered = null))
    }

    @Test fun accessThatChangesUnnoticedIsAlwaysReadAgain() {
        val partial = stamp.copy(grant = null)

        assertFalse(isCurrent(partial, covered = partial))
    }

    private val few = listOf(item(2, 2_000))
    private val all = listOf(item(2, 2_000), item(1, 1_000))

    @Test fun firstLoadShowsTheNewestItemsBeforeAllOfThem() = runTest {
        val state = MutableStateFlow<MediaList?>(null)
        val seen = mutableListOf<Pair<Int?, MediaList?>>()

        publishLibrary(state) { limit ->
            seen += limit to state.value
            if (limit == null) all else few
        }

        assertEquals(listOf(200 to null, null to MediaList(few, complete = false)), seen)
        assertEquals(MediaList(all, complete = true), state.value)
    }

    @Test fun laterLoadsReadEverythingAtOnce() = runTest {
        val state = MutableStateFlow<MediaList?>(MediaList(few, complete = true))
        val limits = mutableListOf<Int?>()

        publishLibrary(state) { limit -> all.also { limits += limit } }

        assertEquals(listOf<Int?>(null), limits)
        assertEquals(MediaList(all, complete = true), state.value)
    }

    @Test fun failingFullQueryKeepsTheNewestItemsAsIncomplete() = runTest {
        val state = MutableStateFlow<MediaList?>(null)

        val result = runCatching {
            publishLibrary(state) { limit -> if (limit == null) throw IOException() else few }
        }

        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(MediaList(few, complete = false), state.value)
    }

    @Test fun failingQueryKeepsTheOldState() = runTest {
        val old = MediaList(all, complete = true)
        val state = MutableStateFlow<MediaList?>(old)
        val empty = MutableStateFlow<MediaList?>(null)

        runCatching { publishLibrary(state) { throw IOException() } }
        runCatching { publishLibrary(empty) { throw IOException() } }

        assertEquals(old, state.value)
        assertNull(empty.value)
    }

    @Test fun aListSaysWhichVersionAndAccessItWasReadWith() = runTest {
        val state = MutableStateFlow<MediaList?>(null)
        val seen = mutableListOf<MediaList?>()

        publishLibrary(state, { ReadState("v1", full = true) }) { limit -> all.also { seen += state.value } }

        assertEquals(MediaList(all, complete = false, version = "v1", full = true), seen[1])
        assertEquals(MediaList(all, complete = true, version = "v1", full = true), state.value)
    }

    @Test fun whatChangesDuringAReadDoesNotCountForIt() = runTest {
        val state = MutableStateFlow<MediaList?>(MediaList(few, complete = true))
        var now = ReadState("v1", full = true)

        publishLibrary(state, { now }) { all.also { now = ReadState("v2", full = false) } }

        assertEquals(MediaList(all, complete = true, version = null, full = false), state.value)
    }

    @Test fun aListWithoutAVersionDoesNotCoverTheLibrary() = runTest {
        val state = MutableStateFlow<MediaList?>(null)
        assertFalse(publishLibrary(state, { ReadState(null, full = true) }) { emptyList() })
        assertTrue(publishLibrary(state, { ReadState("v1", full = true) }) { emptyList() })
        var version = "v1"
        assertFalse(publishLibrary(state, { ReadState(version, full = true) }) { emptyList<MediaItem>().also { version = "v2" } })
    }

    @Test fun aRecentUndatedItemIsAmongTheNewestOfOlderDatedOnes() {
        // Each list as its query returns it: the dated by date taken, the undated by modification date.
        val dated = listOf(item(1, 3_000), item(2, 2_000), item(3, 1_000))
        val undated = listOf(item(4, 9_000), item(5, 500))

        assertEquals(listOf(4L, 1L, 2L), newestOf(dated, undated, limit = 3).map { it.id })
    }

    @Test fun newestItemsOfTheSameInstantComeWithTheHigherIdFirst() {
        val merged = newestOf(listOf(item(1, 1_000), item(3, 1_000)), listOf(item(2, 1_000)), limit = 2)

        assertEquals(listOf(3L, 2L), merged.map { it.id })
    }

    @Test fun cancellingTheCallerDuringAQueryEndsItAsCancelled() = runBlocking {
        val started = CountDownLatch(1)
        val signalled = CountDownLatch(1)

        supervisorScope {
            val caller = async(Dispatchers.Default) {
                // Like a query of MediaStore: it throws once its signal is cancelled.
                cancellable<Unit>(cancel = signalled::countDown) {
                    started.countDown()
                    check(signalled.await(5, TimeUnit.SECONDS)) { "Never signalled" }
                    throw OperationCanceledException()
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            caller.cancel()

            val failure = runCatching { caller.await() }.exceptionOrNull()

            assertTrue("$failure", failure is CancellationException)
        }
    }
}
