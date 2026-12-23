package eu.cleargallery.app.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.util.Log
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.effectiveDate
import eu.cleargallery.app.core.timelineOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What has been read from the library, in no particular order. While [complete] is false, [items]
 * may lack any number of them: nothing may be concluded from an item not being there.
 *
 * [version] is MediaStore's version the items were read under, null if unknown. [full] says that the
 * app might read the whole library, otherwise [complete] only covers the photos that were selected.
 */
data class MediaList(
    val items: List<MediaItem>,
    val complete: Boolean,
    val version: String? = null,
    val full: Boolean = false,
)

/** What a list is read under. */
internal data class ReadState(val version: String? = null, val full: Boolean = false)

data class TrashedItem(val item: MediaItem, val expiresAtS: Long)

/** The address of the item. Never one of MediaStore.Files, which other apps cannot open. */
fun MediaItem.uri(): Uri = ContentUris.withAppendedId(
    when (kind) {
        Kind.PHOTO -> MediaStore.Images.Media.getContentUri(volume)
        Kind.VIDEO -> MediaStore.Video.Media.getContentUri(volume)
    },
    id,
)

private const val TAG = "MediaRepository"
private const val FIRST_ITEMS = 200
private const val SETTLE_MS = 500L

private val PROJECTION = arrayOf(
    FileColumns._ID,
    FileColumns.VOLUME_NAME,
    FileColumns.MEDIA_TYPE,
    FileColumns.DATE_TAKEN,
    FileColumns.DATE_MODIFIED,
    FileColumns.RELATIVE_PATH,
    FileColumns.DISPLAY_NAME,
    FileColumns.MIME_TYPE,
    FileColumns.SIZE,
    FileColumns.WIDTH,
    FileColumns.HEIGHT,
    FileColumns.DURATION,
)

private const val PHOTOS_AND_VIDEOS =
    "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"

// The same rule as effectiveDate.
private const val HAS_DATE_TAKEN = "${FileColumns.DATE_TAKEN} > 0"
private const val NO_DATE_TAKEN = "(${FileColumns.DATE_TAKEN} IS NULL OR ${FileColumns.DATE_TAKEN} <= 0)"

/**
 * Reads the photos and videos from MediaStore and follows its changes.
 *
 * [grant] stands for what the app may read at the moment: a new value forces a new read. Null means
 * that it can change without the value doing so (the user picks other photos), so every [refresh] reads.
 * [fullAccess] tells whether the app may read the whole library.
 */
class MediaRepository(
    context: Context,
    private val scope: CoroutineScope,
    private val fullAccess: () -> Boolean,
    private val grant: () -> Any?,
) {
    private val context = context.applicationContext
    private val resolver: ContentResolver = this.context.contentResolver

    private val _items = MutableStateFlow<MediaList?>(null)

    /** Null while nothing has been loaded yet. */
    val items: StateFlow<MediaList?> = _items.asStateFlow()

    // One at a time: guards the three fields below.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val confined = Dispatchers.IO.limitedParallelism(1)
    private var run: Job? = null

    /** What the running or last successful read covers. */
    private var covered: LibraryStamp? = null
    private var lastGrant: Any? = null

    init {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            private var pending: Job? = null

            override fun onChange(selfChange: Boolean) {
                pending?.cancel()
                pending = scope.launch {
                    delay(SETTLE_MS)
                    refresh()
                }
            }
        }
        resolver.registerContentObserver(MediaStore.AUTHORITY_URI, true, observer)
    }

    /** Reads the library again unless nothing has changed. A newer read replaces a running one. */
    fun refresh() {
        scope.launch(confined) {
            val granted = grant()
            val stamp = readStamp(granted)
            if (stamp != null && isCurrent(stamp, covered)) return@launch
            run?.cancel()
            covered = stamp
            // What was read with other rights is not the whole library under the new ones.
            if (granted != lastGrant) _items.update { it?.copy(complete = false) }
            lastGrant = granted
            run = scope.launch(confined) { load() }
        }
    }

    /** The items in Android's trash. Throws if they cannot be read, so that it never looks empty by mistake. */
    suspend fun loadTrash(): List<TrashedItem> {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, PHOTOS_AND_VIDEOS)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        return query(PROJECTION + FileColumns.DATE_EXPIRES, args) { cursor ->
            val item = itemReader(cursor)
            val expires = cursor.getColumnIndexOrThrow(FileColumns.DATE_EXPIRES)
            return@query { TrashedItem(item(), cursor.getLong(expires)) }
        }
    }

    private suspend fun load() {
        try {
            val versioned = publishLibrary(_items, ::readState, ::queryItems)
            currentCoroutineContext().ensureActive()
            // Without a version nothing can be deleted, so such a list is read again next time.
            if (!versioned) covered = null
        } catch (e: Exception) {
            // A replaced read ends here too: it must neither log nor touch what the newer one covers.
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Reading the library failed", e)
            covered = null
        }
    }

    /** MediaStore's version at this moment, null if it cannot be read. */
    fun version(): String? = try {
        MediaStore.getVersion(context)
    } catch (e: Exception) {
        Log.w(TAG, "Reading the library version failed", e)
        null
    }

    private fun readState() = ReadState(version(), fullAccess())

    private fun readStamp(granted: Any?): LibraryStamp? = try {
        LibraryStamp(
            granted,
            MediaStore.getExternalVolumeNames(context).associateWith {
                VolumeStamp(MediaStore.getVersion(context, it), MediaStore.getGeneration(context, it))
            },
        )
    } catch (e: Exception) {
        // A card can disappear between listing and asking. Then read without comparing.
        Log.w(TAG, "Reading the library version failed", e)
        null
    }

    /** All items, or only the [limit] newest by the date they are shown at. */
    private suspend fun queryItems(limit: Int?): List<MediaItem> {
        if (limit == null) return query(PROJECTION, selection(PHOTOS_AND_VIDEOS), ::itemReader)
        // MediaStore cannot sort by the effective date, so both kinds of date are asked for on their own.
        val dated = query(PROJECTION, newest(HAS_DATE_TAKEN, FileColumns.DATE_TAKEN, limit), ::itemReader)
        val undated = query(PROJECTION, newest(NO_DATE_TAKEN, FileColumns.DATE_MODIFIED, limit), ::itemReader)
        return newestOf(dated, undated, limit)
    }

    private fun selection(where: String) = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
    }

    private fun newest(where: String, column: String, limit: Int) =
        selection("$PHOTOS_AND_VIDEOS AND $where").apply {
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(column))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }

    /** [reader] looks up the columns once and returns what reads the current row. */
    private suspend fun <T> query(
        projection: Array<String>,
        args: Bundle,
        reader: (Cursor) -> () -> T,
    ): List<T> {
        val signal = CancellationSignal()
        return cancellable(signal::cancel) {
            val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            val cursor = checkNotNull(resolver.query(uri, projection, args, signal)) { "No cursor from MediaStore" }
            cursor.use {
                val read = reader(it)
                val rows = ArrayList<T>(it.count)
                while (it.moveToNext()) {
                    signal.throwIfCanceled()
                    rows += read()
                }
                rows
            }
        }
    }

    private fun itemReader(cursor: Cursor): () -> MediaItem {
        val id = cursor.getColumnIndexOrThrow(FileColumns._ID)
        val volume = cursor.getColumnIndexOrThrow(FileColumns.VOLUME_NAME)
        val mediaType = cursor.getColumnIndexOrThrow(FileColumns.MEDIA_TYPE)
        val dateTaken = cursor.getColumnIndexOrThrow(FileColumns.DATE_TAKEN)
        val dateModified = cursor.getColumnIndexOrThrow(FileColumns.DATE_MODIFIED)
        val relativePath = cursor.getColumnIndexOrThrow(FileColumns.RELATIVE_PATH)
        val name = cursor.getColumnIndexOrThrow(FileColumns.DISPLAY_NAME)
        val mimeType = cursor.getColumnIndexOrThrow(FileColumns.MIME_TYPE)
        val size = cursor.getColumnIndexOrThrow(FileColumns.SIZE)
        val width = cursor.getColumnIndexOrThrow(FileColumns.WIDTH)
        val height = cursor.getColumnIndexOrThrow(FileColumns.HEIGHT)
        val duration = cursor.getColumnIndexOrThrow(FileColumns.DURATION)
        return {
            mediaItem(
                id = cursor.getLong(id),
                volume = cursor.getString(volume),
                mediaType = cursor.getInt(mediaType),
                dateTaken = if (cursor.isNull(dateTaken)) null else cursor.getLong(dateTaken),
                dateModified = cursor.getLong(dateModified),
                relativePath = cursor.getString(relativePath),
                name = cursor.getString(name),
                mimeType = cursor.getString(mimeType),
                size = cursor.getLong(size),
                width = cursor.getInt(width),
                height = cursor.getInt(height),
                duration = cursor.getLong(duration),
            )
        }
    }
}

/** Runs the blocking [block] off the main thread and calls [cancel] when the coroutine is cancelled meanwhile. */
internal suspend fun <T> cancellable(cancel: () -> Unit, block: () -> T): T = coroutineScope {
    val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            cancel()
        }
    }
    try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: OperationCanceledException) {
        // A RuntimeException, which would fail a caller that was merely cancelled.
        currentCoroutineContext().ensureActive()
        throw e
    } finally {
        canceller.cancel()
    }
}

/** One row of MediaStore as an item. Columns without a value are null or 0. */
internal fun mediaItem(
    id: Long,
    volume: String?,
    mediaType: Int,
    dateTaken: Long?,
    dateModified: Long,
    relativePath: String?,
    name: String?,
    mimeType: String?,
    size: Long,
    width: Int,
    height: Int,
    duration: Long,
) = MediaItem(
    id = id,
    volume = volume ?: MediaStore.VOLUME_EXTERNAL_PRIMARY,
    kind = if (mediaType == FileColumns.MEDIA_TYPE_VIDEO) Kind.VIDEO else Kind.PHOTO,
    takenAt = effectiveDate(dateTaken, dateModified),
    modifiedAt = dateModified,
    relativePath = relativePath.orEmpty(),
    name = name.orEmpty(),
    mimeType = mimeType.orEmpty(),
    size = size,
    width = width,
    height = height,
    durationMs = duration,
)

internal data class VolumeStamp(val version: String, val generation: Long)

internal data class LibraryStamp(val grant: Any?, val volumes: Map<String, VolumeStamp>)

/** Whether a read that covers [covered] still holds at [now]. */
internal fun isCurrent(now: LibraryStamp, covered: LibraryStamp?): Boolean = now.grant != null && now == covered

/**
 * The [limit] newest by effective date, out of the newest [dated] items by date taken and the newest
 * [undated] ones by modification date.
 */
internal fun newestOf(dated: List<MediaItem>, undated: List<MediaItem>, limit: Int): List<MediaItem> =
    (dated + undated).sortedWith(timelineOrder).take(limit)

/**
 * Reads the library into [state]. While there is nothing to show yet, the newest items come first.
 * A failing [query] leaves [state] as it was. False if the list that was read has no version.
 */
internal suspend fun publishLibrary(
    state: MutableStateFlow<MediaList?>,
    readState: () -> ReadState = { ReadState() },
    query: suspend (limit: Int?) -> List<MediaItem>,
): Boolean {
    suspend fun read(limit: Int?): MediaList {
        val before = readState()
        val items = query(limit)
        val after = readState()
        // Only what held for the whole read counts for the list.
        return MediaList(
            items,
            complete = limit == null,
            version = before.version.takeIf { it == after.version },
            full = before.full && after.full,
        )
    }
    if (state.value == null) state.value = read(FIRST_ITEMS)
    val all = read(null)
    state.value = all
    return all.version != null
}
