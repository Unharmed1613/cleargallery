package eu.cleargallery.app.ui

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ForeignFilesTest {
    private val released = CountDownLatch(1)
    private val stalled = AtomicInteger()

    /** Like a pipe nobody writes to. */
    private val silent = object : InputStream() {
        override fun read(): Int {
            stalled.incrementAndGet()
            released.await()
            return -1
        }

        override fun read(b: ByteArray, off: Int, len: Int) = read()
    }

    @After fun release() = released.countDown()

    /** Whether [count] blocking tasks run on [dispatcher] at the same time. */
    private suspend fun runsAtOnce(dispatcher: CoroutineDispatcher, count: Int): Boolean {
        val all = CyclicBarrier(count + 1)
        val scope = CoroutineScope(dispatcher)
        repeat(count) { scope.launch { runCatching { all.await(5, TimeUnit.SECONDS) } } }
        return runCatching { all.await(5, TimeUnit.SECONDS) }.isSuccess
    }

    @Test fun stalledFilesLeaveTheSharedThreadsToTheLibrary() = runBlocking {
        val cores = Runtime.getRuntime().availableProcessors()
        val pages = List(maxOf(cores, FOREIGN_READS) + 8) {
            launch(Dispatchers.Unconfined) {
                readForeign(HeapStore(), 1000) { ForeignFile(-1, silent) }
            }
        }
        withTimeout(10_000) { while (stalled.get() < FOREIGN_READS) delay(10) }
        assertEquals("on Default", true, runsAtOnce(Dispatchers.Default, maxOf(cores, 2)))
        assertEquals("on IO", true, runsAtOnce(Dispatchers.IO, 64))
        assertEquals(FOREIGN_READS, stalled.get())
        pages.forEach { it.cancel() }
    }

    @Test fun filesThatWereLeftWhileTheyStalledDoNotHoldUpTheNext() = runBlocking {
        val before = 20
        repeat(before) { i ->
            val page = launch(Dispatchers.Unconfined) { readForeign(HeapStore(), 1000) { ForeignFile(-1, silent) } }
            withTimeout(10_000) { while (stalled.get() <= i) delay(10) }
            page.cancelAndJoin()
        }
        val file = byteArrayOf(1, 2, 3)
        val read = withTimeoutOrNull(5_000) {
            readForeign(HeapStore(), 1000) { ForeignFile(-1, ByteArrayInputStream(file)) }
        }
        assertArrayEquals(file, read)
    }

    @Test fun aStalledFileCanBeLeft() = runBlocking {
        val store = HeapStore()
        val page = launch(Dispatchers.Unconfined) { readForeign(store, 1000) { ForeignFile(-1, silent) } }
        withTimeout(10_000) { while (stalled.get() == 0) delay(10) }
        assertNotNull(withTimeoutOrNull(5_000) { page.cancelAndJoin() })
        // The read still hangs, but what came before it is gone.
        assertTrue(store.discarded)
    }

    /** Hands out one piece at a time, each only when the test lets it. */
    private class Trickle : InputStream() {
        val pieces = Semaphore(0)
        val reads = AtomicInteger()
        val closed = CountDownLatch(1)

        override fun read(): Int = error("not used")

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            reads.incrementAndGet()
            check(pieces.tryAcquire(20, TimeUnit.SECONDS))
            return 10
        }

        override fun close() = closed.countDown()
    }

    @Test fun aLeftFileThatTricklesFreesItsThreadAtTheNextPiece() = runBlocking {
        val file = Trickle()
        val page = launch(Dispatchers.Unconfined) { readForeign(HeapStore(), 1000) { ForeignFile(-1, file) } }
        file.pieces.release()
        withTimeout(10_000) { while (file.reads.get() < 2) delay(10) }
        page.cancelAndJoin()
        file.pieces.release(5)
        assertTrue(file.closed.await(5, TimeUnit.SECONDS))
        assertEquals(2, file.reads.get())
    }

    @Test fun aFileThatWasLeftWhileItOpenedIsNotRead() = runBlocking {
        val file = Trickle().apply { pieces.release(5) }
        val opening = CountDownLatch(1)
        val opened = CountDownLatch(1)
        val page = launch(Dispatchers.Unconfined) {
            readForeign(HeapStore(), 1000) {
                opening.countDown()
                opened.await()
                ForeignFile(-1, file)
            }
        }
        assertTrue(opening.await(5, TimeUnit.SECONDS))
        page.cancelAndJoin()
        opened.countDown()
        assertTrue(file.closed.await(5, TimeUnit.SECONDS))
        assertEquals(0, file.reads.get())
    }

    @Test fun aFileIsReadInFull() = runBlocking {
        val file = ByteArray(200_000) { it.toByte() }
        // Whatever smaller size it claims to have.
        for (announced in listOf(-1L, 10L, 200_000L)) {
            val read = readForeign(HeapStore(), 200_000) { ForeignFile(announced, ByteArrayInputStream(file)) }
            assertArrayEquals(file, read)
        }
    }

    /** Gives up by itself in the end, so that a test without a limit fails instead of hanging. */
    private class Endless(private val end: Long) : InputStream() {
        var handedOut = 0L

        override fun read(): Int = error("not used")

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (handedOut >= end) -1 else len.also { handedOut += it }
    }

    @Test fun aFileThatNeverEndsStopsAtTheLimit() {
        val limit = 1_000_000L
        // Also if it claims to be small.
        for (announced in listOf(-1L, 10L)) {
            val file = Endless(end = 10 * limit)
            val store = HeapStore()
            assertThrows(IOException::class.java) {
                runBlocking { readForeign(store, limit) { ForeignFile(announced, file) } }
            }
            assertTrue("${file.handedOut}", file.handedOut <= limit + 64 * 1024)
            assertTrue(store.discarded)
        }
    }

    @Test fun aFileThatIsAnnouncedTooLargeIsNotRead() {
        val file = Endless(end = 10_000)
        assertThrows(IOException::class.java) {
            runBlocking { readForeign(HeapStore(), 1000) { ForeignFile(1001, file) } }
        }
        assertEquals(0, file.handedOut)
    }

    @Test fun anEmptyFileIsNoPhoto() {
        assertThrows(IOException::class.java) {
            runBlocking { readForeign(HeapStore(), 1000) { ForeignFile(0, ByteArrayInputStream(ByteArray(0))) } }
        }
    }

    @Test fun aFailureToOpenReachesTheCaller() {
        assertThrows(SecurityException::class.java) {
            runBlocking { readForeign(HeapStore(), 1000) { throw SecurityException() } }
        }
    }
}

private class HeapStore : Store<ByteArray> {
    private val bytes = ByteArrayOutputStream()

    @Volatile var discarded = false

    override fun write(bytes: ByteArray, count: Int) = this.bytes.write(bytes, 0, count)
    override fun finish(): ByteArray = bytes.toByteArray()
    override fun discard() {
        discarded = true
    }
}
