package eu.cleargallery.app.ui

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import eu.cleargallery.app.core.ItemKey
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.batches
import eu.cleargallery.app.core.key
import eu.cleargallery.app.data.uri
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What a move to the trash, or back, has achieved. [done] holds what MediaStore shows as moved,
 * [declined] says that the user refused a request, [failed] counts what was not moved although they
 * did not, and [unchecked] what they agreed to but what could not be looked up afterwards. [stale]
 * says that no further request was made because the library's version is no longer the one of the
 * items. [already] counts what was where it should be before anything was asked. Items that were gone
 * before are in none of them.
 */
data class TrashResult(
    val done: List<MediaItem>,
    val declined: Boolean,
    val failed: Int = 0,
    val unchecked: Int = 0,
    val stale: Boolean = false,
    val already: Int = 0,
)

/** Before a check is tried a second time. */
private const val RETRY_MS = 300L

/** Which of a request are where they were asked to be, and which are still where they were. */
private class Check(val moved: Set<ItemKey>, val left: Set<ItemKey>)

/**
 * Moves [items] batch by batch. [inState] tells which of a batch MediaStore has in the trash or
 * outside it, [ask] puts the request to the user and tells whether they agreed. Their agreement alone
 * proves nothing: Android reports it also for files it then fails to move. [holds] turns false once
 * the numbers of the items can stand for other files; it is asked right before each request.
 */
internal suspend fun moveInBatches(
    items: List<MediaItem>,
    trashed: Boolean,
    size: Int = 2000,
    onFailure: (Exception) -> Unit = { Log.w(TAG, "Moving to or from the trash failed: ${it.javaClass.simpleName}") },
    holds: suspend () -> Boolean = { true },
    inState: suspend (List<MediaItem>, Boolean) -> Set<ItemKey>,
    ask: suspend (List<MediaItem>) -> Boolean,
): TrashResult {
    val done = ArrayList<MediaItem>()
    var failed = 0
    var unchecked = 0
    var already = 0
    val batches = batches(items, size)
    fun after(index: Int) = batches.drop(index + 1).sumOf { it.size }

    /** Where the items of an agreed request are now, null if that cannot be told. */
    suspend fun check(request: List<MediaItem>): Check? {
        repeat(2) { attempt ->
            try {
                val moved = inState(request, trashed)
                val rest = request.filter { it.key !in moved }
                return Check(moved, if (rest.isEmpty()) emptySet() else inState(rest, !trashed))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(e)
                if (attempt == 0) delay(RETRY_MS)
            }
        }
        return null
    }

    for ((index, batch) in batches.withIndex()) {
        var request = batch
        try {
            // What has vanished meanwhile is left out.
            val there = inState(batch, !trashed)
            if (!holds()) return TrashResult(done, declined = false, failed, unchecked, stale = true, already)
            request = batch.filter { it.key in there }
            if (request.size < batch.size) {
                val missing = batch.filter { it.key !in there }
                val arrived = inState(missing, trashed)
                already += missing.count { it.key in arrived }
            }
            if (request.isEmpty()) continue
            if (!ask(request)) return TrashResult(done, declined = true, failed, unchecked, already = already)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure(e)
            failed += request.size + after(index)
            break
        }
        val check = check(request)
        // Without a check nothing more is asked for.
        if (check == null || !holds()) {
            val open = unchecked + request.size
            return TrashResult(done, declined = false, failed + after(index), open, already = already)
        }
        for (item in request) {
            when (item.key) {
                in check.moved -> done += item
                in check.left -> failed++
                // Android may hide what is in the trash, so nothing is known about it.
                else -> unchecked++
            }
        }
    }
    return TrashResult(done, declined = false, failed, unchecked, already = already)
}

/** The media management access, with which Android no longer asks before each change. */
interface MediaAccess {
    /** Whether Android changes items without asking. */
    fun managesMedia(): Boolean

    /**
     * Opens Android's page for the media management access and returns once the user is back,
     * whatever they chose there. False at once if the phone has no such page.
     */
    suspend fun openMediaAccessSettings(): Boolean
}

/** What moving to the trash needs from Android. */
interface TrashAccess : MediaAccess {
    suspend fun setTrashed(items: List<MediaItem>, trashed: Boolean, holds: suspend () -> Boolean = { true }): TrashResult

    /** MediaStore's version at this moment, null if it cannot be read. */
    suspend fun libraryVersion(): String?
}

private const val TAG = "TrashRequests"

/** What is waiting for another screen. It outlives the activity when the phone is turned. */
internal class PendingRequests : ViewModel() {
    var requestLauncher: ActivityResultLauncher<IntentSenderRequest>? = null
    var settingsLauncher: ActivityResultLauncher<Intent>? = null
    var answer: CompletableDeferred<ActivityResult>? = null

    // One screen of Android at a time.
    val one = Mutex()

    /** Starts a screen and waits for its result, on the main thread. */
    suspend fun await(start: () -> Unit): ActivityResult {
        val result = CompletableDeferred<ActivityResult>()
        answer = result
        start()
        return result.await()
    }
}

/**
 * Asks Android to move items to its trash or back. Create it in onCreate, so that a result finds its
 * way back after a rotation.
 *
 * If the process ends while Android's screen is in front, Android still does what the user chose
 * there, the further batches are not asked for and nothing is reported.
 */
class TrashRequests(activity: ComponentActivity) : TrashAccess {
    private val context: Context = activity.applicationContext
    private val pending = ViewModelProvider(activity)[PendingRequests::class.java]

    init {
        val request = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            pending.answer?.complete(it)
        }
        val settings = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            pending.answer?.complete(it)
        }
        pending.requestLauncher = request
        pending.settingsLauncher = settings
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (pending.requestLauncher === request) {
                    pending.requestLauncher = null
                    pending.settingsLauncher = null
                }
            }
        })
    }

    /** Works off the main thread and shows Android's dialog from it. */
    override suspend fun setTrashed(
        items: List<MediaItem>,
        trashed: Boolean,
        holds: suspend () -> Boolean,
    ): TrashResult = pending.one.withLock {
        withContext(Dispatchers.Default) {
            moveInBatches(items, trashed, holds = holds, inState = ::inState) { batch ->
                confirm(MediaStore.createTrashRequest(context.contentResolver, batch.map { it.uri() }, trashed))
            }
        }
    }

    /**
     * Puts [request] to the user, unless Android goes without, and tells whether they agreed. The
     * caller holds [PendingRequests.one].
     */
    internal suspend fun confirm(request: PendingIntent): Boolean {
        val result = withContext(Dispatchers.Main.immediate) {
            val launcher = checkNotNull(pending.requestLauncher) { "No activity" }
            pending.await { launcher.launch(IntentSenderRequest.Builder(request.intentSender).build()) }
        }
        return result.resultCode == Activity.RESULT_OK
    }

    /** Which of [items] MediaStore has, either in the trash or outside it. */
    private suspend fun inState(items: List<MediaItem>, trashed: Boolean): Set<ItemKey> =
        withContext(Dispatchers.IO) {
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, items.joinToString(",", "_id IN (", ")") { "${it.id}" })
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
            }
            val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            val columns = arrayOf(FileColumns._ID, FileColumns.VOLUME_NAME, FileColumns.MEDIA_TYPE)
            val cursor = context.contentResolver.query(uri, columns, args, null)
            checkNotNull(cursor) { "No cursor from MediaStore" }.use {
                val found = HashSet<ItemKey>(it.count * 2)
                while (it.moveToNext()) {
                    // Read as the library reads them.
                    found += ItemKey(
                        id = it.getLong(0),
                        volume = it.getString(1) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY,
                        kind = if (it.getInt(2) == FileColumns.MEDIA_TYPE_VIDEO) Kind.VIDEO else Kind.PHOTO,
                    )
                }
                found
            }
        }

    override suspend fun libraryVersion(): String? = withContext(Dispatchers.IO) {
        try {
            MediaStore.getVersion(context)
        } catch (e: Exception) {
            Log.w(TAG, "Reading the library version failed: ${e.javaClass.simpleName}")
            null
        }
    }

    override fun managesMedia(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MediaStore.canManageMedia(context)

    override suspend fun openMediaAccessSettings(): Boolean = pending.one.withLock {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val launcher = pending.settingsLauncher ?: return false
        val intent = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, "package:${context.packageName}".toUri())
        try {
            pending.await { launcher.launch(intent) }
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No page for the media management access: ${e.javaClass.simpleName}")
            false
        }
    }
}
