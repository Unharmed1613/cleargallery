package eu.cleargallery.app.data

import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.item
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val VOLUME = "external_primary"

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryReaderTest {
    private val a = item(1, 1_000)
    private val b = item(2, 2_000)
    private val c = item(3, 3_000)

    private inner class Fake : Library {
        var files = listOf(a, b)
        var version = "v1"
        var generation = 1L
        var grant: Any? = "full"
        var readable = true
        var failing = false

        /** How long a query for everything takes. It answers with the files of its beginning. */
        var takesMs = 0L

        /** Whether a query goes on when its read is stopped. */
        var stubborn = false
        val limits = mutableListOf<Int?>()
        var finished = 0

        fun change(files: List<MediaItem>) {
            this.files = files
            generation++
        }

        override fun mayRead() = readable
        override fun grant() = grant
        override fun stamp(grant: Any?) = LibraryStamp(grant, mapOf(VOLUME to VolumeStamp(version, generation)))
        override fun state() = ReadState(version, full = grant == "full")

        override suspend fun query(limit: Int?): List<MediaItem> {
            limits += limit
            val found = files
            if (failing) {
                delay(takesMs)
                throw IOException()
            }
            if (limit != null) return found.take(1)
            if (stubborn) withContext(NonCancellable) { delay(takesMs) } else delay(takesMs)
            finished++
            return found
        }
    }

    private val library = Fake()
    private val failures = mutableListOf<Exception>()

    private fun TestScope.reader() =
        LibraryReader(library, backgroundScope, StandardTestDispatcher(testScheduler), { currentTime }) { failures += it }

    /** A reader that has read everything once. */
    private fun TestScope.readyReader() = reader().also {
        it.refresh()
        settled(library.takesMs)
        library.limits.clear()
        library.finished = 0
    }

    private fun TestScope.settled(ms: Long = 0) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun LibraryReader.ids() = items.value?.items?.map { it.id }

    @Test fun aQuietLibraryIsReadHalfASecondAfterItsLastChange() = runTest {
        val reader = readyReader()
        library.change(listOf(a, b, c))
        reader.onChange()
        settled(400)
        reader.onChange()
        settled(499)
        assertEquals(listOf(1L, 2L), reader.ids())
        settled(1)
        assertEquals(listOf(1L, 2L, 3L), reader.ids())
    }

    @Test fun steadyChangesPutAReadOffForTwoSecondsAtMost() = runTest {
        val reader = readyReader()
        val times = mutableListOf<Long>()
        val start = currentTime
        backgroundScope.launch { reader.items.collect { if (it?.items?.size != 2) times += currentTime - start } }
        repeat(45) {
            library.change(library.files + item(10L + it, 5_000))
            reader.onChange()
            settled(100)
        }
        // The wait begins anew with the first change after each read.
        assertEquals(listOf(2_000L, 4_000L), times.take(2))
    }

    @Test fun aSlowReadCompletesDuringSteadyChanges() = runTest {
        library.takesMs = 3_000
        val reader = reader()
        reader.refresh()
        repeat(100) {
            library.change(library.files + item(10L + it, 5_000))
            reader.onChange()
            settled(100)
            if (currentTime == 3_000L) assertEquals(true, reader.items.value?.complete)
        }
        // From 0 to 3 and from 6 to 9 seconds, with a rest as long as the read.
        assertEquals(2, library.finished)
        assertEquals(true, reader.items.value?.complete)
    }

    /** A reader whose read of [tookMs] has just ended, with another change seen during it. */
    private fun TestScope.restingReader(tookMs: Long): LibraryReader {
        library.takesMs = tookMs
        val reader = reader()
        reader.refresh()
        settled(tookMs - 600)
        library.change(listOf(a, b, c))
        reader.onChange()
        settled(600)
        assertEquals(1, library.finished)
        assertEquals(listOf(1L, 2L), reader.ids())
        library.takesMs = 0
        return reader
    }

    @Test fun aReadThatFollowsAChangeWaitsAsLongAsTheLastOneTook() = runTest {
        val reader = restingReader(3_000)
        settled(1_000)
        // Further changes make the rest neither shorter nor longer.
        reader.onChange()
        settled(1_999)
        assertEquals(1, library.finished)
        settled(1)
        assertEquals(listOf(1L, 2L, 3L), reader.ids())
        assertEquals(2, library.finished)
    }

    @Test fun afterAShortReadTheRestIsHalfASecond() = runTest {
        library.takesMs = 200
        val reader = reader()
        reader.onChange()
        settled(400)
        reader.refresh()
        settled(50)
        library.change(listOf(a, b, c))
        // The change of the beginning is followed up at 500 ms, during the read, which ends at 600.
        settled(150)
        library.takesMs = 0
        settled(499)
        assertEquals(1, library.finished)
        settled(1)
        assertEquals(listOf(1L, 2L, 3L), reader.ids())
    }

    @Test fun afterAVeryLongReadTheRestIsTenSeconds() = runTest {
        val reader = restingReader(3_600_000)
        settled(9_999)
        assertEquals(1, library.finished)
        settled(1)
        assertEquals(listOf(1L, 2L, 3L), reader.ids())
    }

    @Test fun aRefreshEndsTheRest() = runTest {
        val reader = restingReader(3_000)
        settled(1_000)
        library.change(listOf(b, c))
        reader.refresh()
        settled()
        assertEquals(listOf(2L, 3L), reader.ids())
        settled(10_000)
        assertEquals(2, library.finished)
    }

    @Test fun aRefreshDuringAReadIsFollowedWithoutARest() = runTest {
        library.takesMs = 3_000
        val reader = reader()
        reader.refresh()
        settled(1_000)
        library.change(listOf(b))
        reader.refresh()
        reader.onChange()
        settled(5_000)
        assertEquals(listOf(2L), reader.ids())
        assertEquals(2, library.finished)
    }

    @Test fun anotherVersionDoesNotWaitForTheRest() = runTest {
        val reader = restingReader(3_000)
        library.version = "v2"
        reader.onChange()
        settled(500)
        assertEquals("v2", reader.items.value?.version)
    }

    @Test fun changesDuringAReadLeadToExactlyOneMore() = runTest {
        library.takesMs = 1_000
        val reader = readyReader()
        library.change(listOf(a))
        reader.refresh()
        settled(100)
        repeat(3) {
            library.change(listOf(a, b, c))
            reader.refresh()
            settled(100)
        }
        settled(600)
        assertEquals(listOf(1L), reader.ids())
        settled(10_000)
        assertEquals(listOf(1L, 2L, 3L), reader.ids())
        assertEquals(2, library.finished)
    }

    @Test fun nothingIsReadAgainWithoutAChange() = runTest {
        library.takesMs = 1_000
        val reader = readyReader()
        reader.refresh()
        settled(5_000)
        library.change(listOf(a))
        reader.refresh()
        settled(100)
        reader.refresh()
        settled(5_000)
        assertEquals(listOf<Int?>(null), library.limits)
    }

    @Test fun anotherAccessStopsTheReadAndMakesTheListIncomplete() = runTest {
        library.takesMs = 1_000
        val reader = readyReader()
        library.change(listOf(a))
        reader.refresh()
        settled(500)
        library.grant = "other"
        library.files = listOf(c)
        reader.refresh()
        settled()
        assertEquals(false, reader.items.value?.complete)
        settled(1_000)
        assertEquals(listOf(3L), reader.ids())
        assertEquals(true, reader.items.value?.complete)
        assertEquals(1, library.finished)
    }

    @Test fun anotherLibraryVersionStopsTheRead() = runTest {
        library.takesMs = 1_000
        val reader = readyReader()
        library.change(listOf(a))
        reader.refresh()
        settled(500)
        library.version = "v2"
        reader.refresh()
        settled(1_000)
        assertEquals("v2", reader.items.value?.version)
        assertEquals(1, library.finished)
    }

    @Test fun aStoppedReadNeverPublishesLate() = runTest {
        library.takesMs = 1_000
        library.stubborn = true
        val reader = readyReader()
        library.change(listOf(a))
        reader.refresh()
        settled(500)
        library.version = "v2"
        library.files = listOf(c)
        library.takesMs = 100
        reader.refresh()
        settled(100)
        assertEquals(listOf(3L), reader.ids())
        settled(5_000)
        assertEquals(listOf(3L), reader.ids())
        assertEquals(2, library.finished)
    }

    @Test fun aFailedReadIsSaidAndCanBeTriedAgain() = runTest {
        library.failing = true
        val reader = reader()
        reader.refresh()
        settled()
        assertNull(reader.items.value)
        assertEquals(true, reader.failed.value)
        assertEquals(1, failures.size)

        library.failing = false
        reader.refresh()
        settled()
        assertEquals(listOf(1L, 2L), reader.ids())
        assertEquals(false, reader.failed.value)
    }

    @Test fun aFailedReadKeepsTheListAndIsRepeatedIfSomethingChangedMeanwhile() = runTest {
        library.takesMs = 1_000
        val reader = readyReader()
        library.failing = true
        library.change(listOf(a))
        reader.refresh()
        settled(500)
        library.failing = false
        library.change(listOf(b))
        reader.refresh()
        settled(500)
        assertEquals(1, failures.size)
        assertEquals(listOf(1L, 2L), reader.ids())
        assertEquals(true, reader.items.value?.complete)

        settled(1_000)
        assertEquals(listOf(2L), reader.ids())
    }

    @Test fun withoutAccessNothingIsReadAndTheNewestComeFirstAfterwards() = runTest {
        library.readable = false
        library.takesMs = 1_000
        val reader = reader()
        reader.refresh()
        reader.onChange()
        settled(5_000)
        assertEquals(emptyList<Int?>(), library.limits)
        assertNull(reader.items.value)

        library.readable = true
        reader.refresh()
        settled()
        assertEquals(MediaList(listOf(a), complete = false, version = "v1", full = true), reader.items.value)
        settled(1_000)
        assertEquals(listOf<Int?>(200, null), library.limits)
        assertEquals(true, reader.items.value?.complete)
    }

    @Test fun whatWasRemovedIsGoneBeforeTheNextRead() = runTest {
        val reader = readyReader()
        library.takesMs = 1_000
        reader.remove(listOf(a), "v1")
        assertEquals(listOf(2L), reader.ids())
        assertEquals(true, reader.items.value?.complete)
    }

    @Test fun onlyTheSameItemOfTheSameVersionIsRemoved() = runTest {
        val reader = readyReader()
        reader.remove(listOf(a), "v0")
        reader.remove(listOf(a), null)
        reader.remove(listOf(a.copy(volume = "1234-5678")), "v1")
        assertEquals(listOf(1L, 2L), reader.ids())
    }

    @Test fun aReadFromBeforeADeletionDoesNotBringTheItemBack() = runTest {
        library.takesMs = 1_000
        val reader = readyReader()
        val seen = mutableListOf<List<Long>?>()
        backgroundScope.launch { reader.items.collect { seen += reader.ids() } }
        library.change(listOf(a, b, c))
        reader.refresh()
        settled(500)

        library.change(listOf(b, c))
        reader.remove(listOf(a), "v1")
        reader.refresh()
        settled(5_000)

        assertEquals(listOf(listOf(1L, 2L), listOf(2L), listOf(2L, 3L)), seen)
    }

    @Test fun aRestoredItemComesBackWithTheNextRead() = runTest {
        library.takesMs = 1_000
        val reader = readyReader()
        library.change(listOf(a, b, c))
        reader.refresh()
        settled(500)
        library.change(listOf(b, c))
        reader.remove(listOf(a), "v1")
        reader.refresh()
        library.change(listOf(a, b, c))
        reader.refresh()
        settled(500)
        assertEquals(listOf(2L, 3L), reader.ids())
        settled(1_000)
        assertEquals(listOf(1L, 2L, 3L), reader.ids())
    }

    @Test fun aReadUnderAnotherVersionKeepsTheNumbersOfRemovedItems() = runTest {
        library.takesMs = 1_000
        val reader = readyReader()
        library.change(listOf(a, b, c))
        reader.refresh()
        settled(500)
        reader.remove(listOf(a), "v1")
        library.version = "v2"
        reader.refresh()
        settled(1_000)
        assertEquals(listOf(1L, 2L, 3L), reader.ids())
    }
}
