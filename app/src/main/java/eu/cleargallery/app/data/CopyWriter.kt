package eu.cleargallery.app.data

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What copying has achieved. [failed] counts what could not be copied, and [noSpace] says that nothing
 * was, because it does not all fit. [withoutPlace] says that the copies lack the place, [stale] that
 * nothing more was copied because the library's version is no longer the one of the items. What was
 * not reached, because the copying was cancelled or stale, is in none of them.
 */
data class CopyResult(
    val done: List<MediaItem>,
    val failed: Int,
    val noSpace: Boolean = false,
    val withoutPlace: Boolean = false,
    val stale: Boolean = false,
)

private const val TAG = "CopyWriter"
private const val BLOCK = 1024 * 1024

/**
 * Android's side of one copy, so that the order of the steps can be tested. [T] is the address of the
 * copy, which nobody else sees until it is published.
 */
internal interface CopyTarget<T : Any> {
    fun create(): T
    fun write(uri: T)

    /** False if the date could not be set. */
    fun setModified(uri: T, seconds: Long): Boolean
    fun publish(uri: T)

    /** Deletes the unfinished copy. */
    fun discard(uri: T)
}

/**
 * Makes one copy that keeps the date [modifiedAt], in seconds. Throws if that failed or was cancelled,
 * and nothing is left then. Once the copy is published it stays, also if it is cancelled meanwhile.
 */
internal suspend fun <T : Any> copyOne(modifiedAt: Long, target: CopyTarget<T>) {
    val uri = target.create()
    try {
        target.write(uri)
        // Before it is published: Android reads the date then. A copy with a wrong date is still a copy.
        target.setModified(uri, modifiedAt)
        currentCoroutineContext().ensureActive()
        target.publish(uri)
    } catch (e: Throwable) {
        // Does not suspend, so it also runs to its end in a cancelled coroutine.
        try {
            target.discard(uri)
        } catch (left: Exception) {
            e.addSuppressed(left)
        }
        throw e
    }
}

/**
 * Copies [items] one by one with [copy], or none of them if they take more than [freeSpace], which is
 * null if it is unknown. [holds] turns false once the numbers of the items can stand for other files;
 * nothing is copied after that. [onDone] is told how many copies are made, first 0. If the coroutine
 * is cancelled, the result still says what was done by then.
 */
internal suspend fun copyInOrder(
    items: List<MediaItem>,
    freeSpace: () -> Long?,
    sizeOf: (MediaItem) -> Long,
    holds: suspend () -> Boolean,
    onDone: (Int) -> Unit = {},
    // Only the kind of failure: its message could tell the name of the file.
    onFailure: (Exception) -> Unit = { Log.w(TAG, "Copying an item failed: ${it.javaClass.simpleName}") },
    copy: suspend (MediaItem) -> Unit,
): CopyResult {
    val done = ArrayList<MediaItem>()
    var failed = 0
    val free = freeSpace()
    if (free != null && items.sumOf(sizeOf) > free) return CopyResult(done, failed, noSpace = true)
    try {
        onDone(0)
        for (item in items) {
            currentCoroutineContext().ensureActive()
            // Asked each time: copying can take long.
            if (!holds()) return CopyResult(done, failed, stale = true)
            try {
                copy(item)
                done += item
            } catch (e: Exception) {
                // What was cancelled has not failed.
                currentCoroutineContext().ensureActive()
                onFailure(e)
                failed++
            }
            onDone(done.size)
        }
    } catch (_: CancellationException) {
        // Falls through to what was done.
    }
    return CopyResult(done, failed)
}

/** Copies items into folders as new files of this app. The originals are only read. */
class CopyWriter(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    /** Copies [items] to the folder [to], see [copyInOrder]. Blocks, so not for the main thread. */
    suspend fun copy(
        items: List<MediaItem>,
        to: FolderKey,
        holds: suspend () -> Boolean,
        onDone: (Int) -> Unit,
    ): CopyResult {
        val original = mayReadPlace(context)
        val coroutine = currentCoroutineContext()
        // One for all, as they are copied one after the other.
        val buffer = ByteArray(BLOCK)
        val result = copyInOrder(items, { freeSpace(to.volume) }, ::sizeOf, holds, onDone) { item ->
            copyOne(item.modifiedAt, MediaStoreCopy(resolver, item, to, original, buffer) { coroutine.ensureActive() })
        }
        return result.copy(withoutPlace = !original)
    }

    /** Null if it cannot be told, for example because the card is gone. */
    @SuppressLint("UsableSpace") // Only what is free now: other apps keep their caches.
    private fun freeSpace(volume: String): Long? {
        val volumes = context.getSystemService(StorageManager::class.java).storageVolumes
        val directory = volumes.find { it.mediaStoreVolumeName == volume }?.directory ?: return null
        // A directory that is gone has no size at all, which is not the same as being full.
        return if (directory.totalSpace > 0) directory.usableSpace else null
    }

    /** The size of the file. MediaStore does not know it for every item. */
    private fun sizeOf(item: MediaItem): Long {
        if (item.size > 0) return item.size
        return try {
            resolver.openFileDescriptor(item.uri(), "r")?.use { it.statSize }?.coerceAtLeast(0) ?: 0
        } catch (e: Exception) {
            // Copying it will fail as well, and that is counted there.
            Log.w(TAG, "No size for item ${item.id}: ${e.javaClass.simpleName}")
            0
        }
    }
}

/** The file of [item]. With [original] it is read as it is, otherwise Android leaves out the place. */
internal fun ContentResolver.openMedia(item: MediaItem, original: Boolean): AssetFileDescriptor {
    val source = if (original) MediaStore.setRequireOriginal(item.uri()) else item.uri()
    val options = Bundle().apply {
        // Android could otherwise convert a video for apps that do not name the formats they play.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true)
        }
    }
    return openTypedAssetFileDescriptor(source, "*/*", options) ?: throw IOException("No file to read")
}

/** One copy of [item] in MediaStore, see [openMedia]. [checkActive] throws once the copying is cancelled. */
private class MediaStoreCopy(
    private val resolver: ContentResolver,
    private val item: MediaItem,
    to: FolderKey,
    private val original: Boolean,
    private val buffer: ByteArray,
    private val checkActive: () -> Unit,
) : NewMedia(resolver, item.kind, item.name, item.mimeType, to) {
    override fun write(uri: Uri) {
        resolver.openMedia(item, original).use {
            it.createInputStream().use { input ->
                val output = resolver.openOutputStream(uri, "w") ?: throw IOException("No file to write")
                output.use {
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
        }
    }
}

/** A new photo or video in the folder [to]. */
internal abstract class NewMedia(
    private val resolver: ContentResolver,
    private val kind: Kind,
    private val name: String,
    private val mimeType: String,
    private val to: FolderKey,
) : CopyTarget<Uri> {
    /** If the name is taken there, Android adds a number to it. */
    override fun create(): Uri {
        val collection = when (kind) {
            Kind.PHOTO -> MediaStore.Images.Media.getContentUri(to.volume)
            Kind.VIDEO -> MediaStore.Video.Media.getContentUri(to.volume)
        }
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            // Without a type Android goes by the name.
            if (mimeType.isNotEmpty()) put(MediaColumns.MIME_TYPE, mimeType)
            put(MediaColumns.RELATIVE_PATH, to.relativePath)
            put(MediaColumns.IS_PENDING, 1)
        }
        return resolver.insert(collection, values) ?: throw IOException("No new entry")
    }

    @Suppress("DEPRECATION") // The path is the only way to the date of the file.
    override fun setModified(uri: Uri, seconds: Long): Boolean {
        if (seconds <= 0) return false
        val path = resolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val dated = path != null && File(path).setLastModified(seconds * 1000)
        if (!dated) Log.w(TAG, "A new item has a new date")
        return dated
    }

    override fun publish(uri: Uri) {
        val values = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
        if (resolver.update(uri, values, null, null) != 1) throw IOException("The copy is gone")
    }

    /** Only while it is pending: whatever went wrong, a finished file is never deleted. */
    override fun discard(uri: Uri) {
        val deleted = resolver.delete(uri, "${MediaColumns.IS_PENDING} = 1", null)
        if (deleted != 1) Log.w(TAG, "No unfinished item to delete")
    }
}
