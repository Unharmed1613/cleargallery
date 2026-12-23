package eu.cleargallery.app.ui

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.saket.telephoto.subsamplingimage.ImageBitmapOptions
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GuardedDecoderTest {
    private val params = object : ImageRegionDecoder.FactoryParams {
        override val imageOptions = ImageBitmapOptions.Default
    }
    private val region = IntRect(0, 0, 10, 10)
    private val failures = mutableListOf<Throwable>()

    private fun decoder(decode: suspend () -> Nothing) = object : ImageRegionDecoder {
        override val imageSize = IntSize(30, 20)
        override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageRegionDecoder.DecodeResult = decode()
        override fun close() = Unit
    }

    private fun TestScope.guarded(create: suspend () -> ImageRegionDecoder): ImageRegionDecoder.Factory =
        ImageRegionDecoder.Factory { create() }.guarded(StandardTestDispatcher(testScheduler)) { failures += it }

    private suspend fun thrownBy(block: suspend () -> Unit): Throwable? =
        try {
            block()
            null
        } catch (e: Throwable) {
            e
        }

    @Test fun aFailureToOpenBecomesTheOneKindTheLibraryCatches() = runTest {
        for (failure in listOf(SecurityException(), IllegalStateException(), OutOfMemoryError())) {
            val thrown = thrownBy { guarded { throw failure }.create(params) }
            assertTrue("$failure gave $thrown", thrown is IOException)
            assertSame(failure, thrown?.cause)
        }
    }

    @Test fun anIoFailureToOpenStaysAsItIs() = runTest {
        val failure = IOException()
        assertSame(failure, thrownBy { guarded { throw failure }.create(params) })
    }

    @Test fun aCancelledOpeningStaysCancelled() = runTest {
        val thrown = thrownBy { guarded { throw CancellationException() }.create(params) }
        assertTrue(thrown is CancellationException)
    }

    @Test fun aWorkingDecoderPassesThrough() = runTest {
        val open = guarded { decoder { error("not asked for") } }.create(params)
        assertEquals(IntSize(30, 20), open.imageSize)
        assertTrue(failures.isEmpty())
    }

    @Test fun aTileThatFailsIsReportedAndNeverReturns() = runTest {
        for (failure in listOf(NullPointerException(), IllegalStateException(), OutOfMemoryError())) {
            failures.clear()
            val open = guarded { decoder { throw failure } }.create(params)
            val tile = launch { open.decodeRegion(region, 1) }
            runCurrent()
            assertEquals(listOf(failure), failures)
            // Waits for the page to be replaced, which cancels it.
            assertTrue(tile.isActive)
            tile.cancelAndJoin()
        }
    }

    @Test fun aCancelledTileIsNoFailure() = runTest {
        val open = guarded { decoder { throw CancellationException() } }.create(params)
        val tile = async { open.decodeRegion(region, 1) }
        runCurrent()
        assertTrue(tile.isCancelled)
        assertTrue(failures.isEmpty())
    }
}
