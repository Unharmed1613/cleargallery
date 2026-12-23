package eu.cleargallery.app.ui

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.saket.telephoto.subsamplingimage.SubSamplingImageSource
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import okio.Buffer
import okio.source

/** How many reads from other apps run at once. The rest waits. */
internal const val FOREIGN_READS = 4

/**
 * The only threads that wait for other apps. Such an app can let a read hang for as long as it likes,
 * and the library must not run out of threads over it.
 */
internal val ForeignReads: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(FOREIGN_READS)

/**
 * Runs the blocking [block] here. A caller that is cancelled goes on at once: a call into another app
 * cannot be stopped, only be left behind.
 */
internal suspend fun <T> CoroutineDispatcher.leavable(block: suspend () -> T): T {
    val work = CoroutineScope(this).async { block() }
    try {
        return work.await()
    } finally {
        work.cancel()
    }
}

/** The whole file at [uri] of another app, for a photo that is shown in parts. */
internal suspend fun foreignBytes(resolver: ContentResolver, uri: Uri): Buffer {
    val signal = CancellationSignal()
    try {
        // Larger ones are decoded as a whole, which needs no copy of the file.
        return foreignBytes(limit = Runtime.getRuntime().maxMemory() / 4) {
            resolver.openAssetFileDescriptor(uri, "r", signal)?.createInputStream() ?: throw FileNotFoundException()
        }
    } catch (e: CancellationException) {
        signal.cancel()
        throw e
    }
}

/** What the stream from [open] holds. More than [limit] bytes are an [IOException]. */
internal suspend fun foreignBytes(limit: Long, open: () -> InputStream): Buffer = ForeignReads.leavable {
    open().source().use { source ->
        val bytes = Buffer()
        while (source.read(bytes, CHUNK) != -1L) {
            // Nobody may be waiting any more.
            currentCoroutineContext().ensureActive()
            if (bytes.size > limit) throw IOException("Too large to keep in memory")
        }
        bytes
    }
}

private const val CHUNK = 64 * 1024L

/**
 * A photo of another app, read in one go by [read] when it is needed. Telephoto would open the address
 * itself, on threads the library shares, so it only gets to see the bytes.
 */
internal class ForeignSource(private val read: suspend () -> Buffer) : SubSamplingImageSource {
    override val preview = null

    override suspend fun decoder() = ImageRegionDecoder.Factory { params ->
        val bytes = read()
        val source = SubSamplingImageSource.rawSource({ bytes })
        // The decoders keep a copy of their own, so the bytes are not needed after this.
        source.use { it.decoder().create(params) }
    }
}
