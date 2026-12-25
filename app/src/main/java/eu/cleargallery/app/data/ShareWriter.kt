package eu.cleargallery.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.core.content.FileProvider
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.ShareOptions
import eu.cleargallery.app.core.ShareSize
import eu.cleargallery.app.core.clean.NotCleanable
import eu.cleargallery.app.core.clean.clean
import eu.cleargallery.app.core.clean.formatOf
import eu.cleargallery.app.core.sharedName
import eu.cleargallery.app.core.spaceNeeded
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** What goes out for [item]: the address of a copy of this app, or of the item itself. */
data class Shared(val item: MediaItem, val uri: String)

/**
 * [notClean] could not be cleaned and is not in [ready]. [failed] could not be read or written at all.
 * With [noSpace], because it does not all fit, or [stale], because the library's version is no longer
 * the one of the items, nothing is ready.
 */
data class Prepared(
    val ready: List<Shared>,
    val notClean: List<MediaItem>,
    val failed: Int,
    val noSpace: Boolean = false,
    val stale: Boolean = false,
)

private const val TAG = "ShareWriter"

/** How long the copies of a run stay: the app they went to may read them late. */
private const val KEPT_MS = 24 * 60 * 60 * 1000L

/** A run this little ahead of the clock was begun while the old ones are removed. */
private const val AHEAD_MS = 60 * 1000L

/**
 * One item's work, so that the order and the counting can be tested. [prepare] throws NotCleanable or
 * any other Exception. [sizeOf] is what an item takes of [freeSpace], which is null if it is unknown.
 * [holds] turns false once the numbers of the items can stand for other files. [onDone] is told how
 * many items have been dealt with, first 0. Cancelling is passed on: nothing is shared then.
 */
internal suspend fun prepareInOrder(
    items: List<MediaItem>,
    freeSpace: () -> Long?,
    sizeOf: (MediaItem) -> Long,
    holds: suspend () -> Boolean,
    onDone: (Int) -> Unit,
    isNoSpace: (Exception) -> Boolean,
    // Only the kind of failure: its message could tell the name of the file.
    onFailure: (Throwable) -> Unit = { Log.w(TAG, "Preparing an item failed: ${it.javaClass.simpleName}") },
    prepare: suspend (index: Int, MediaItem) -> Shared,
): Prepared {
    val full = Prepared(emptyList(), emptyList(), 0, noSpace = true)
    val stale = Prepared(emptyList(), emptyList(), 0, stale = true)
    val free = freeSpace()
    if (free != null && items.sumOf(sizeOf) > free) return full
    val ready = ArrayList<Shared>()
    val notClean = ArrayList<MediaItem>()
    var failed = 0
    onDone(0)
    for ((index, item) in items.withIndex()) {
        currentCoroutineContext().ensureActive()
        if (!holds()) return stale
        try {
            ready += prepare(index, item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // What was cancelled has not failed.
            currentCoroutineContext().ensureActive()
            when {
                isNoSpace(e) -> return full
                e is NotCleanable -> notClean += item
                else -> {
                    onFailure(e)
                    failed++
                }
            }
        } catch (e: OutOfMemoryError) {
            onFailure(e)
            failed++
        }
        onDone(index + 1)
    }
    currentCoroutineContext().ensureActive()
    // Once more: the last item was read after it was asked.
    if (!holds()) return stale
    return Prepared(ready, notClean, failed)
}

/** Removes the runs older than 24 hours from [directory], and whatever else is in it. */
internal fun removeOldRuns(directory: File, now: Long) {
    for (entry in directory.listFiles().orEmpty()) {
        // A run is a directory named after the time it was begun.
        val begun = entry.name.toLongOrNull()?.takeIf { entry.isDirectory }
        if (begun == null || now - begun !in -AHEAD_MS..KEPT_MS) entry.deleteRecursively()
    }
}

/**
 * Gives [work], run on [io], the directory of a run begun at [now]. It stays only if there is something
 * to send and the caller still gets to hear of it.
 */
internal suspend fun inRun(
    root: File,
    now: Long,
    io: CoroutineContext = Dispatchers.IO,
    work: suspend (File) -> Prepared,
): Prepared {
    val run = File(root, now.toString())
    var keep = false
    try {
        // A caller cancelled meanwhile gets an exception here, also if the work is done.
        return withContext(io) { work(run) }.also { keep = it.ready.isNotEmpty() }
    } finally {
        if (!keep) withContext(NonCancellable + io) { run.deleteRecursively() }
    }
}

/** Runs [work], and deletes [directory] with all in it if that fails or is cancelled. */
internal suspend fun <T> orNothingLeft(directory: File, work: suspend () -> T): T {
    var done = false
    try {
        return work().also { done = true }
    } finally {
        if (!done) directory.deleteRecursively()
    }
}

/**
 * The copy that goes out for [item], null if the item goes out as it is. [shrink] gives null if a
 * photo is to keep its size, and one that is [NotDecodable] keeps it as well. With cleaning on, every
 * copy is a cleaned one.
 */
internal suspend fun copyFor(
    item: MediaItem,
    options: ShareOptions,
    shrink: suspend () -> File?,
    cleanOriginal: () -> File,
    cleanSmall: (File) -> File,
): File? {
    if (options.size == ShareSize.SMALL && item.kind == Kind.PHOTO) {
        val small = try {
            shrink()
        } catch (_: NotDecodable) {
            null
        }
        if (small != null) return if (options.clean) cleanSmall(small) else small
    }
    return if (options.clean) cleanOriginal() else null
}

/**
 * Cleans [source] into [directory], under [name] with the extension of what is in it. Throws like
 * [clean], and leaves no file then.
 */
internal fun cleanCopy(source: InputStream, directory: File, name: String, checkActive: () -> Unit): File {
    makeDirectory(directory)
    // Without an extension, so no name of an item can be the same.
    val copy = File(directory, "copy")
    clean(source, copy, checkActive)
    val start = ByteArray(12)
    val length = copy.inputStream().use { it.read(start) }
    val format = formatOf(start.copyOf(length.coerceAtLeast(0))) ?: throw NotCleanable("unknown format")
    val named = File(directory, sharedName(name, format))
    if (!copy.renameTo(named)) throw IOException("The copy cannot be named")
    return named
}

internal fun makeDirectory(directory: File) {
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No directory")
}

private fun isNoSpace(e: Exception): Boolean =
    generateSequence<Throwable>(e) { it.cause }.take(10).any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

/** Makes the copies that go out when sharing, below `cacheDir/share`. The originals are only read. */
class ShareWriter(private val context: Context) {
    private val resolver = context.contentResolver
    private val root = File(context.cacheDir, "share")

    /** Prepares [items] as [options] ask, see [prepareInOrder]. */
    suspend fun prepare(
        items: List<MediaItem>,
        options: ShareOptions,
        holds: suspend () -> Boolean,
        onDone: (Int) -> Unit,
    ): Prepared = inRun(root, System.currentTimeMillis()) { run ->
        tidy()
        val coroutine = currentCoroutineContext()
        val sizeToWrite = { item: MediaItem -> spaceNeeded(item, options) { sizeOf(item) } }
        prepareInOrder(items, ::freeSpace, sizeToWrite, holds, onDone, ::isNoSpace) { index, item ->
            // Each in its own, so that equal names do not meet.
            val directory = File(run, index.toString())
            orNothingLeft(directory) { share(item, options, directory) { coroutine.ensureActive() } }
        }
    }

    /** Removes what old runs have left. Blocks, so not for the main thread. */
    fun tidy() = removeOldRuns(root, System.currentTimeMillis())

    private suspend fun share(item: MediaItem, options: ShareOptions, directory: File, checkActive: () -> Unit): Shared {
        val small = File(directory, "small")
        val copy = copyFor(
            item, options,
            shrink = { shrink(context, item, small, keepMetadata = !options.clean) },
            cleanOriginal = { cleanOriginal(item, directory, checkActive) },
            cleanSmall = { shrunk ->
                val cleaned = shrunk.inputStream().use { cleanCopy(it, directory, shrunk.name, checkActive) }
                small.deleteRecursively()
                cleaned
            },
        )
        val uri = copy?.let { FileProvider.getUriForFile(context, "${context.packageName}.share", it) } ?: item.uri()
        return Shared(item, uri.toString())
    }

    /** Read without the original place, which is to go anyway. */
    private fun cleanOriginal(item: MediaItem, directory: File, checkActive: () -> Unit): File {
        val options = Bundle().apply {
            // Android could otherwise convert a video for apps that do not name the formats they play.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true)
            }
        }
        val file = resolver.openTypedAssetFileDescriptor(item.uri(), "*/*", options) ?: throw IOException("No file to read")
        return file.use { descriptor ->
            descriptor.createInputStream().use { cleanCopy(it, directory, item.name, checkActive) }
        }
    }

    /** Of the cache. Null if it cannot be told. */
    @SuppressLint("UsableSpace") // Only what is free now: other apps keep their caches.
    private fun freeSpace(): Long? = context.cacheDir.let { if (it.totalSpace > 0) it.usableSpace else null }

    /** The size of the file. MediaStore does not know it for every item. */
    private fun sizeOf(item: MediaItem): Long {
        if (item.size > 0) return item.size
        return try {
            resolver.openFileDescriptor(item.uri(), "r")?.use { it.statSize }?.coerceAtLeast(0) ?: 0
        } catch (e: Exception) {
            // Reading it will fail as well, and that is counted there.
            Log.w(TAG, "No size for item ${item.id}: ${e.javaClass.simpleName}")
            0
        }
    }
}
