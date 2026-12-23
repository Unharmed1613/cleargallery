package eu.cleargallery.app.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.util.Log
import android.util.LruCache
import android.util.Size
import eu.cleargallery.app.core.MediaItem
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private const val TAG = "Thumbnails"
private const val AT_ONCE = 4

/** Loads the small pictures of the items and keeps them, at most [maxBytes] of them. */
class Thumbnails(private val resolver: ContentResolver, maxBytes: Int) {
    /** A file that was written again is another picture. */
    private data class Key(val volume: String, val id: Long, val modifiedAt: Long)

    private class Entry(val bitmap: Bitmap, val sizePx: Int)

    private val cache = object : LruCache<Key, Entry>(maxBytes) {
        override fun sizeOf(key: Key, value: Entry) = value.bitmap.allocationByteCount
    }

    /** What could not be decoded, so that it is not tried again and again. */
    private val broken: MutableSet<Key> = ConcurrentHashMap.newKeySet()
    private val free = Semaphore(AT_ONCE)

    private fun key(item: MediaItem) = Key(item.volume, item.id, item.modifiedAt)

    fun cached(item: MediaItem): Bitmap? = cache.get(key(item))?.bitmap

    /** Null if the file is broken or gone, or memory is short. Cancelling the caller cancels the decoding. */
    suspend fun load(item: MediaItem, sizePx: Int): Bitmap? {
        val key = key(item)
        // A picture that was loaded for a smaller tile is loaded again.
        cache.get(key)?.let { if (it.sizePx >= sizePx) return it.bitmap }
        if (key in broken) return null
        return free.withPermit {
            val signal = CancellationSignal()
            val bitmap = decodedOrNull(
                onFailure = {
                    Log.w(TAG, "No thumbnail for item ${item.id}: ${it.javaClass.simpleName}")
                    // Too little memory says nothing about the file either.
                    if (it !is OutOfMemoryError) broken += key
                },
            ) {
                cancellable(signal::cancel) { resolver.loadThumbnail(item.uri(), Size(sizePx, sizePx), signal) }
            }
            bitmap?.also { cache.put(key, Entry(it, sizePx)) }
        }
    }
}

/** What [decode] returns, null if it fails or runs out of memory. */
internal suspend fun <T : Any> decodedOrNull(onFailure: (Throwable) -> Unit, decode: suspend () -> T): T? {
    val failure = try {
        return decode()
    } catch (e: Exception) {
        e
    } catch (e: OutOfMemoryError) {
        e
    }
    // A cancelled load says nothing about the file.
    currentCoroutineContext().ensureActive()
    onFailure(failure)
    return null
}
