package eu.cleargallery.app.data

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThumbnailsTest {
    private val failures = mutableListOf<Throwable>()

    @Test fun aFailedDecodingIsReportedAlsoWhenMemoryRunsOut() = runTest {
        val causes = listOf(IOException(), OutOfMemoryError())
        for (cause in causes) assertNull(decodedOrNull<String>(failures::add) { throw cause })
        assertEquals(causes, failures)
        assertEquals("picture", decodedOrNull(failures::add) { "picture" })
    }

    @Test fun aCancelledDecodingIsNotAFailure() = runTest {
        val load = launch { decodedOrNull<String>(failures::add) { awaitCancellation() } }
        runCurrent()
        load.cancel()
        load.join()
        assertEquals(emptyList<Throwable>(), failures)
    }
}
