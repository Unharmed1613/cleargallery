package eu.cleargallery.app.ui

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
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
import me.saket.telephoto.subsamplingimage.ImageBitmapOptions
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ForeignFilesTest {
    private val params = object : ImageRegionDecoder.FactoryParams {
        override val imageOptions = ImageBitmapOptions.Default
    }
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
        val pages = List(maxOf(cores, 64) + 8) {
            launch(Dispatchers.Unconfined) {
                ForeignSource { foreignBytes(1000) { silent } }.decoder().create(params)
            }
        }
        withTimeout(10_000) { while (stalled.get() < FOREIGN_READS) delay(10) }
        assertEquals("on Default", true, runsAtOnce(Dispatchers.Default, maxOf(cores, 2)))
        assertEquals("on IO", true, runsAtOnce(Dispatchers.IO, 64))
        assertEquals(FOREIGN_READS, stalled.get())
        pages.forEach { it.cancel() }
    }

    @Test fun aStalledFileCanBeLeft() = runBlocking {
        val page = launch(Dispatchers.Unconfined) { foreignBytes(1000) { silent } }
        withTimeout(10_000) { while (stalled.get() == 0) delay(10) }
        assertNotNull(withTimeoutOrNull(5_000) { page.cancelAndJoin() })
    }

    @Test fun aFileIsReadInFull() = runBlocking {
        val file = ByteArray(200_000) { it.toByte() }
        assertArrayEquals(file, foreignBytes(200_000) { ByteArrayInputStream(file) }.readByteArray())
    }

    @Test fun aFileThatNeverEndsIsGivenUp() {
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len
        }
        assertThrows(IOException::class.java) { runBlocking { foreignBytes(1_000_000) { endless } } }
    }

    @Test fun aFailureToOpenReachesTheCaller() {
        assertThrows(SecurityException::class.java) {
            runBlocking { foreignBytes(1000) { throw SecurityException() } }
        }
    }
}
