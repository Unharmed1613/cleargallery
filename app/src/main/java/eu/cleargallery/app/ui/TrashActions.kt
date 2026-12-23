package eu.cleargallery.app.ui

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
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
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.batches
import eu.cleargallery.app.data.uri
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What a move to the trash, or back, has achieved. [done] holds what MediaStore shows as moved,
 * [declined] says that the user refused a request, [failed] counts what could not be moved although
 * they did not. Items that were gone before are in neither.
 */
data class TrashResult(val done: List<MediaItem>, val declined: Boolean, val failed: Int = 0)

/**
 * Moves [items] batch by batch. [inState] tells which of a batch are in the trash or not, [ask]
 * puts the request to the user and tells whether they agreed. Their agreement alone proves nothing:
 * Android reports it also for files it then fails to move.
 */
internal suspend fun moveInBatches(
    items: List<MediaItem>,
    trashed: Boolean,
    size: Int = 2000,
    onFailure: (Exception) -> Unit = { Log.w(TAG, "Moving to or from the trash failed", it) },
    inState: suspend (List<MediaItem>, Boolean) -> Set<Long>,
    ask: suspend (List<MediaItem>) -> Boolean,
): TrashResult {
    val done = ArrayList<MediaItem>()
    var failed = 0
    val batches = batches(items, size)
    for ((index, batch) in batches.withIndex()) {
        var request = batch
        try {
            // What has vanished meanwhile is left out, so that it cannot spoil the batch.
            val there = inState(batch, !trashed)
            request = batch.filter { it.id in there }
            if (request.isEmpty()) continue
            if (!ask(request)) return TrashResult(done, declined = true, failed = failed)
            val moved = inState(request, trashed)
            val confirmed = request.filter { it.id in moved }
            done += confirmed
            failed += request.size - confirmed.size
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure(e)
            failed += request.size + batches.drop(index + 1).sumOf { it.size }
            break
        }
    }
    return TrashResult(done, declined = false, failed = failed)
}

private const val TAG = "TrashRequests"

/** What is waiting for another screen. It outlives the activity when the phone is turned. */
internal class PendingRequests : ViewModel() {
    var trashLauncher: ActivityResultLauncher<IntentSenderRequest>? = null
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
 * Asks Android to move items to its trash or back, which is the only way this app changes the
 * library. Create it in onCreate, so that a result finds its way back after a rotation.
 *
 * If the process ends while Android's screen is in front, Android still does what the user chose
 * there, the further batches are not asked for and nothing is reported.
 */
class TrashRequests(activity: ComponentActivity) {
    private val context: Context = activity.applicationContext
    private val pending = ViewModelProvider(activity)[PendingRequests::class.java]

    init {
        val trash = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            pending.answer?.complete(it)
        }
        val settings = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            pending.answer?.complete(it)
        }
        pending.trashLauncher = trash
        pending.settingsLauncher = settings
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (pending.trashLauncher === trash) {
                    pending.trashLauncher = null
                    pending.settingsLauncher = null
                }
            }
        })
    }

    /** Call on the main thread. */
    suspend fun setTrashed(items: List<MediaItem>, trashed: Boolean): TrashResult = pending.one.withLock {
        moveInBatches(items, trashed, inState = ::inState) { batch ->
            val request: PendingIntent =
                MediaStore.createTrashRequest(context.contentResolver, batch.map { it.uri() }, trashed)
            val launcher = checkNotNull(pending.trashLauncher) { "No activity" }
            val result = pending.await { launcher.launch(IntentSenderRequest.Builder(request.intentSender).build()) }
            result.resultCode == android.app.Activity.RESULT_OK
        }
    }

    /** Which of [items] exist and are in the trash, or exist and are not. */
    private suspend fun inState(items: List<MediaItem>, trashed: Boolean): Set<Long> = withContext(Dispatchers.IO) {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, items.joinToString(",", "_id IN (", ")") { "${it.id}" })
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
        }
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val columns = arrayOf(MediaStore.Files.FileColumns._ID)
        val cursor = context.contentResolver.query(uri, columns, args, null)
        checkNotNull(cursor) { "No cursor from MediaStore" }.use {
            val found = HashSet<Long>(it.count * 2)
            while (it.moveToNext()) found += it.getLong(0)
            found
        }
    }

    /** Whether Android moves to the trash without asking. */
    fun managesMedia(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MediaStore.canManageMedia(context)

    /**
     * Opens Android's page for the media management access and returns once the user is back,
     * whatever they chose there. At once if the phone has no such page.
     */
    suspend fun openMediaAccessSettings(): Unit = pending.one.withLock {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val launcher = pending.settingsLauncher ?: return
        val intent = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, "package:${context.packageName}".toUri())
        try {
            pending.await { launcher.launch(intent) }
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No page for the media management access", e)
        }
    }
}
