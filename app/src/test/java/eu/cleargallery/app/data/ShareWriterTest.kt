package eu.cleargallery.app.data

import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.ShareOptions
import eu.cleargallery.app.core.ShareSize
import eu.cleargallery.app.core.clean.NotCleanable
import eu.cleargallery.app.core.clean.SECRET
import eu.cleargallery.app.core.clean.contains
import eu.cleargallery.app.core.clean.exifSegment
import eu.cleargallery.app.core.clean.jpeg
import eu.cleargallery.app.core.clean.tiff
import eu.cleargallery.app.core.item
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShareWriterTest {
    @get:Rule val folder = TemporaryFolder()

    private val three = (1L..3).map { item(it, it) }

    private fun shared(item: MediaItem) = Shared(item, "content://${item.id}")

    /** Stands for the cause Android gives when the storage is full. */
    private class Full : Exception()

    private suspend fun prepareAll(
        free: Long? = null,
        sizeOf: (MediaItem) -> Long = { it.size },
        holds: suspend () -> Boolean = { true },
        onDone: (Int) -> Unit = {},
        prepare: suspend (MediaItem) -> Shared = ::shared,
    ) = prepareInOrder(
        three, { free }, sizeOf, holds, onDone,
        isNoSpace = { it.cause is Full },
        onFailure = {},
    ) { index, item ->
        assertEquals(three.indexOf(item), index)
        prepare(item)
    }

    @Test fun allAreReadyInOrder() = runTest {
        val progress = mutableListOf<Int>()
        assertEquals(Prepared(three.map(::shared), emptyList(), 0), prepareAll(onDone = { progress += it }))
        assertEquals(listOf(0, 1, 2, 3), progress)
    }

    @Test fun whatCannotBeCleanedIsKeptApartFromWhatFails() = runTest {
        val result = prepareAll {
            when (it.id) {
                2L -> throw NotCleanable("broken")
                3L -> throw IOException()
                else -> shared(it)
            }
        }
        assertEquals(Prepared(listOf(shared(three[0])), listOf(three[1]), 1), result)
    }

    @Test fun runningOutOfMemoryIsAFailure() = runTest {
        val result = prepareAll { if (it.id == 2L) throw OutOfMemoryError() else shared(it) }
        assertEquals(Prepared(listOf(shared(three[0]), shared(three[2])), emptyList(), 1), result)
    }

    @Test fun whatDoesNotFitIsNotBegun() = runTest {
        var begun = 0
        val result = prepareAll(free = 2) { begun++; shared(it) }
        assertEquals(Prepared(emptyList(), emptyList(), 0, noSpace = true), result)
        assertEquals(0, begun)
    }

    @Test fun whatJustFitsIsPrepared() = runTest {
        assertEquals(3, prepareAll(free = 3).ready.size)
    }

    @Test fun theStorageRunningFullOnTheWayLeavesNothingToSend() = runTest {
        val begun = mutableListOf<Long>()
        val result = prepareAll {
            begun += it.id
            if (it.id == 2L) throw IOException(Full()) else shared(it)
        }
        assertEquals(Prepared(emptyList(), emptyList(), 0, noSpace = true), result)
        assertEquals(listOf(1L, 2L), begun)
    }

    @Test fun anotherLibraryVersionLeavesNothingToSend() = runTest {
        val begun = mutableListOf<Long>()
        val result = prepareAll(holds = { begun.isEmpty() }) { begun += it.id; shared(it) }
        assertEquals(Prepared(emptyList(), emptyList(), 0, stale = true), result)
        assertEquals(listOf(1L), begun)
    }

    @Test fun theVersionIsAskedOnceMoreAfterTheLastItem() = runTest {
        var begun = 0
        val result = prepareAll(holds = { begun < 3 }) { begun++; shared(it) }
        assertTrue(result.stale)
        assertTrue(result.ready.isEmpty())
    }

    @Test fun cancellingPassesOn() = runTest {
        // While an item is worked on, and right after one is finished.
        for (throwing in listOf(true, false)) {
            val job = Job()
            var thrown: Throwable? = null
            var begun = 0
            launch(job) {
                thrown = runCatching {
                    prepareAll {
                        begun++
                        job.cancel()
                        if (throwing) currentCoroutineContext().ensureActive()
                        shared(it)
                    }
                }.exceptionOrNull()
            }.join()
            assertTrue(thrown is CancellationException)
            assertEquals(1, begun)
        }
    }

    private val hour = 60 * 60 * 1000L
    private val now = 1_800_000_000_000L

    private fun run(root: File, time: Long) = File(root, "$time/0").apply { mkdirs() }.resolve("a.jpg").apply { writeText("a") }

    @Test fun onlyRunsOfTheLastDayStay() {
        val root = folder.newFolder()
        run(root, now - 25 * hour)
        run(root, now - 23 * hour)
        run(root, now + hour)
        // Begun while the old ones are removed.
        run(root, now + 10)
        File(root, "stray").writeText("a")
        File(root, "other").mkdir()
        removeOldRuns(root, now)
        assertEquals(setOf("${now - 23 * hour}", "${now + 10}"), root.list()!!.toSet())
    }

    @Test fun aMissingShareDirectoryIsNoProblem() {
        removeOldRuns(File(folder.root, "none"), now)
    }

    private suspend fun runWith(result: suspend (File) -> Prepared): File {
        val root = folder.newFolder()
        runCatching { inRun(root, now) { run(root, now); result(it) } }
        return File(root, "$now")
    }

    @Test fun aRunStaysOnlyWithSomethingToSend() = runTest {
        assertTrue(runWith { Prepared(listOf(shared(three[0])), emptyList(), 1) }.exists())
        assertTrue(!runWith { Prepared(emptyList(), three, 0) }.exists())
        assertTrue(!runWith { Prepared(emptyList(), emptyList(), 0, noSpace = true) }.exists())
        assertTrue(!runWith { throw IOException() }.exists())
        assertTrue(!runWith { throw CancellationException() }.exists())
    }

    @Test fun aResultThatNoLongerArrivesLeavesNoRun() = runTest {
        val root = folder.newFolder()
        var arrived = false
        lateinit var job: Job
        job = launch {
            inRun(root, now) {
                run(root, now)
                job.cancel()
                Prepared(listOf(shared(three[0])), emptyList(), 0)
            }
            arrived = true
        }
        job.join()
        assertTrue(!arrived)
        assertTrue(!File(root, "$now").exists())
    }

    @Test fun anItemThatFailsLeavesNothing() = runTest {
        val directory = folder.newFolder()
        val failure = NotCleanable("broken")
        val thrown = runCatching {
            orNothingLeft(directory) { File(directory, "half").writeText("a"); throw failure }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertTrue(!directory.exists())
    }

    @Test fun aCleanedCopyIsNamedByItsContent() {
        val directory = File(folder.newFolder(), "0")
        val source = jpeg(exifSegment(tiff(null))).inputStream()
        val copy = cleanCopy(source, directory, "../IMG_1.heic") {}
        assertEquals(File(directory, "_IMG_1.jpg"), copy)
        assertEquals(listOf("_IMG_1.jpg"), directory.list()!!.toList())
        assertTrue(SECRET !in copy.readBytes())
    }

    @Test fun whatCannotBeCleanedHasNoCopy() {
        val directory = File(folder.newFolder(), "0")
        val thrown = runCatching { cleanCopy("nonsense".byteInputStream(), directory, "a.jpg") {} }.exceptionOrNull()
        assertTrue(thrown is NotCleanable)
        assertEquals(emptyList<String>(), directory.list()!!.toList())
    }

    private val photo = item(1, 1)
    private val video = item(2, 2, kind = Kind.VIDEO)

    /** The steps taken for [item], and the file that goes out. */
    private suspend fun steps(item: MediaItem, options: ShareOptions, small: File? = File("small")): Pair<List<String>, File?> {
        val steps = mutableListOf<String>()
        val copy = copyFor(
            item, options,
            shrink = { steps += "shrink"; small },
            cleanOriginal = { steps += "clean"; File("clean") },
            cleanSmall = { steps += "clean ${it.name}"; File("clean small") },
        )
        return steps to copy
    }

    private val small = ShareOptions(size = ShareSize.SMALL)

    @Test fun aShrunkPhotoIsCleanedToo() = runTest {
        assertEquals(listOf("shrink", "clean small") to File("clean small"), steps(photo, small))
        assertEquals(listOf("shrink") to File("small"), steps(photo, small.copy(clean = false)))
    }

    /** The outcome for a photo that is to be smaller, with steps that may throw. */
    private suspend fun outcome(clean: Boolean, shrink: () -> File?, cleanOriginal: () -> File = { File("clean") }) =
        prepareInOrder(
            listOf(photo), { null }, { 0 }, { true }, {},
            isNoSpace = { false },
            onFailure = {},
        ) { _, item ->
            val copy = copyFor(item, small.copy(clean = clean), shrink, cleanOriginal) { error("Nothing is small") }
            Shared(item, copy?.name ?: "as it is")
        }

    @Test fun aPictureThatCannotBeDecodedKeepsItsSize() = runTest {
        val undecodable = { throw NotDecodable() }
        assertEquals(Prepared(listOf(Shared(photo, "clean")), emptyList(), 0), outcome(clean = true, undecodable))
        assertEquals(Prepared(listOf(Shared(photo, "as it is")), emptyList(), 0), outcome(clean = false, undecodable))
        // Asked about, not sent.
        val broken = outcome(clean = true, undecodable) { throw NotCleanable("unknown format") }
        assertEquals(Prepared(emptyList(), listOf(photo), 0), broken)
    }

    @Test fun whatCannotBeReadOrTakesTooMuchMemoryFails() = runTest {
        for (clean in listOf(true, false)) {
            assertEquals(Prepared(emptyList(), emptyList(), 1), outcome(clean, { throw IOException() }))
            assertEquals(Prepared(emptyList(), emptyList(), 1), outcome(clean, { throw OutOfMemoryError() }))
        }
    }

    @Test fun whatIsNotShrunkIsCleanedOrGoesAsItIs() = runTest {
        assertEquals(listOf("shrink", "clean") to File("clean"), steps(photo, small, small = null))
        assertEquals(listOf("shrink") to null, steps(photo, small.copy(clean = false), small = null))
        assertEquals(listOf("clean") to File("clean"), steps(video, small))
        assertEquals(listOf("clean") to File("clean"), steps(photo, ShareOptions()))
        val (none, copy) = steps(video, small.copy(clean = false))
        assertEquals(emptyList<String>(), none)
        assertNull(copy)
    }
}
