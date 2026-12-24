package eu.cleargallery.app.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.saket.telephoto.subsamplingimage.SubSamplingImageSource
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import okio.Buffer

/**
 * How many reads from other apps run at once. The rest waits. Only one file is on screen, so all others
 * are ones that were left while their app did not answer. There is room for many of them, since such a
 * read keeps its thread until that app ends, but nothing of what it has read.
 */
internal const val FOREIGN_READS = 64

/** No photo of another app is read any further, so that a stream without an end does not fill the memory. */
internal const val MAX_FOREIGN_BYTES = 256 * 1024 * 1024L

private const val TAG = "ForeignFiles"

private const val CHUNK = 64 * 1024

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

/** An open file of another app. [announced] is the size it claims to have, negative if it does not say. */
internal class ForeignFile(val announced: Long, val input: InputStream)

/** [signal] stops an app that listens to it, for example one that is still fetching the file. */
internal fun openForeign(resolver: ContentResolver, uri: Uri, signal: CancellationSignal): ForeignFile {
    val file = resolver.openAssetFileDescriptor(uri, "r", signal) ?: throw FileNotFoundException()
    try {
        return ForeignFile(file.length, file.createInputStream())
    } catch (e: IOException) {
        file.close()
        throw e
    }
}

/** A picture of the video at [uri], which fits into a square of [size] pixels. Null if there is none to be had. */
internal suspend fun foreignStill(resolver: ContentResolver, uri: Uri, size: Int): Bitmap? {
    val signal = CancellationSignal()
    return try {
        ForeignReads.leavable {
            resolver.openAssetFileDescriptor(uri, "r", signal)?.use { file ->
                MediaMetadataRetriever().use {
                    if (file.declaredLength < 0) {
                        it.setDataSource(file.fileDescriptor)
                    } else {
                        it.setDataSource(file.fileDescriptor, file.startOffset, file.declaredLength)
                    }
                    // Android picks the frame itself, as for the pictures of the library.
                    it.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
                }
            }
        }
    } catch (e: CancellationException) {
        signal.cancel()
        throw e
    } catch (e: Exception) {
        // The player may still be able to play it.
        Log.w(TAG, "No picture of a video: ${e.javaClass.simpleName}")
        null
    }
}

/** Takes in a file piece by piece. */
internal interface Store<T> {
    fun write(bytes: ByteArray, count: Int)

    /** All that was written. */
    fun finish(): T

    /** Gives the memory free, also while another thread still reads. What it writes later is dropped. */
    fun discard()
}

/**
 * Reads the file from [open] into [store]. An empty one and one of more than [limit] bytes are an
 * [IOException]. When the caller leaves, the thread is free as soon as the call it waits in returns,
 * and what was read so far is given up at once.
 */
internal suspend fun <T> readForeign(store: Store<T>, limit: Long, open: () -> ForeignFile): T = try {
    ForeignReads.leavable {
        val file = open()
        file.input.use { input ->
            // Only believed where it says too much. What says less is still counted.
            if (file.announced > limit) throw IOException("Too large")
            val chunk = ByteArray(CHUNK)
            var size = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(chunk)
                currentCoroutineContext().ensureActive()
                if (count < 0) break
                size += count
                if (size > limit) throw IOException("Too large")
                store.write(chunk, count)
            }
            if (size == 0L) throw IOException("Empty")
        }
        store.finish()
    }
} catch (e: Throwable) {
    store.discard()
    throw e
}

/**
 * Keeps a file in memory outside the heap of the app, which is too small for large photos. It never is
 * on the disk, so nothing is left behind, however the app ends.
 */
internal class MemoryStore : Store<ByteBuffer> {
    private var file: FileDescriptor? = Os.memfd_create("photo", OsConstants.MFD_CLOEXEC)
    private var size = 0L

    @Synchronized
    override fun write(bytes: ByteArray, count: Int) {
        val file = file ?: return
        var done = 0
        while (done < count) done += Os.write(file, bytes, done, count - done)
        size += count
    }

    /** The memory lives as long as the buffer. */
    @Synchronized
    override fun finish(): ByteBuffer {
        val bytes = FileInputStream(file ?: throw IOException("Given up")).channel
            .map(FileChannel.MapMode.READ_ONLY, 0, size)
        discard()
        return bytes
    }

    @Synchronized
    override fun discard() {
        file?.let(Os::close)
        file = null
    }
}

/** Whether a photo can be shown in parts, for which telephoto needs it in the heap for a moment. */
internal fun fitsInHeap(bytes: ByteBuffer): Boolean = bytes.remaining() <= Runtime.getRuntime().maxMemory() / 4

/**
 * A photo of another app that has been read. Telephoto would open the address again itself, on threads
 * the library shares, so it only gets to see the bytes.
 */
internal class ForeignSource(private val bytes: ByteBuffer) : SubSamplingImageSource {
    override val preview = null

    override suspend fun decoder() = ImageRegionDecoder.Factory { params ->
        // A view of its own: reading moves the position.
        val copy = withContext(Dispatchers.Default) { Buffer().apply { write(bytes.duplicate()) } }
        // The decoders keep a copy of their own, so this one is not needed after this.
        SubSamplingImageSource.rawSource({ copy }).use { it.decoder().create(params) }
    }
}
