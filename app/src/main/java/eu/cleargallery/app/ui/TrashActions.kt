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
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.StoredFile
import eu.cleargallery.app.core.batches
import eu.cleargallery.app.core.isStoredAs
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
 * did not, and [unchecked] what they agreed to but what could not be looked up afterwards. Items that
 * were gone before are in none of them.
 */
data class TrashResult(
    val done: List<MediaItem>,
    val declined: Boolean,
    val failed: Int = 0,
    val unchecked: Int = 0,
)

/** Before a check is tried a second time. */
private const val RETRY_MS = 300L

/**
 * Moves [items] batch by batch. [inState] tells what MediaStore has of a batch in the trash or
 * outside it, [ask] puts the request to the user and tells whether they agreed. Their agreement alone
 * proves nothing: Android reports it also for files it then fails to move. [holds] turns false once
 * the numbers of the items can stand for other files.
 */
internal suspend fun moveInBatches(
    items: List<MediaItem>,
    trashed: Boolean,
    size: Int = 2000,
    onFailure: (Exception) -> Unit = { Log.w(TAG, "Moving to or from the trash failed", it) },
    holds: suspend () -> Boolean = { true },
    inState: suspend (List<MediaItem>, Boolean) -> List<StoredFile>,
    ask: suspend (List<MediaItem>) -> Boolean,
): TrashResult {
    val done = ArrayList<MediaItem>()
    var failed = 0
    val batches = batches(items, size)
    fun after(index: Int) = batches.drop(index + 1).sumOf { it.size }

    /** The numbers that are now where they were asked to be, null if that cannot be told. */
    suspend fun moved(request: List<MediaItem>): Set<Long>? {
        repeat(2) { attempt ->
            try {
                return inState(request, trashed).mapTo(HashSet()) { it.id }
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
            // What has vanished meanwhile, or is another file by now, is left out.
            val there = inState(batch, !trashed).associateBy { it.id }
            request = batch.filter { item -> there[item.id]?.let(item::isStoredAs) == true }
            if (request.isEmpty()) continue
            if (!holds()) {
                failed += request.size + after(index)
                break
            }
            if (!ask(request)) return TrashResult(done, declined = true, failed = failed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure(e)
            failed += request.size + after(index)
            break
        }
        val moved = moved(request)
        // Without a check nothing more is asked for.
        if (moved == null || !holds()) {
            return TrashResult(done, declined = false, failed = failed + after(index), unchecked = request.size)
        }
        val confirmed = request.filter { it.id in moved }
        done += confirmed
        failed += request.size - confirmed.size
    }
    return TrashResult(done, declined = false, failed = failed)
}

/** What moving to the trash needs from Android. */
interface TrashAccess {
    suspend fun setTrashed(items: List<MediaItem>, trashed: Boolean, holds: suspend () -> Boolean = { true }): TrashResult

    /** Whether Android moves to the trash without asking. */
    fun managesMedia(): Boolean

    /**
     * Opens Android's page for the media management access and returns once the user is back,
     * whatever they chose there. False at once if the phone has no such page.
     */
    suspend fun openMediaAccessSettings(): Boolean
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
class TrashRequests(activity: ComponentActivity) : TrashAccess {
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

    /** Works off the main thread and shows Android's dialog from it. */
    override suspend fun setTrashed(
        items: List<MediaItem>,
        trashed: Boolean,
        holds: suspend () -> Boolean,
    ): TrashResult = pending.one.withLock {
        withContext(Dispatchers.Default) {
            moveInBatches(items, trashed, holds = holds, inState = ::inState) { batch ->
                val request: PendingIntent =
                    MediaStore.createTrashRequest(context.contentResolver, batch.map { it.uri() }, trashed)
                val result = withContext(Dispatchers.Main.immediate) {
                    val launcher = checkNotNull(pending.trashLauncher) { "No activity" }
                    pending.await { launcher.launch(IntentSenderRequest.Builder(request.intentSender).build()) }
                }
                result.resultCode == Activity.RESULT_OK
            }
        }
    }

    /** What MediaStore has of [items], either in the trash or outside it. */
    private suspend fun inState(items: List<MediaItem>, trashed: Boolean): List<StoredFile> =
        withContext(Dispatchers.IO) {
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, items.joinToString(",", "_id IN (", ")") { "${it.id}" })
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
            }
            val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            val columns = arrayOf(
                FileColumns._ID,
                FileColumns.VOLUME_NAME,
                FileColumns.RELATIVE_PATH,
                FileColumns.DISPLAY_NAME,
                FileColumns.SIZE,
            )
            val cursor = context.contentResolver.query(uri, columns, args, null)
            checkNotNull(cursor) { "No cursor from MediaStore" }.use {
                val found = ArrayList<StoredFile>(it.count)
                while (it.moveToNext()) {
                    // Missing values are read as the library reads them.
                    found += StoredFile(
                        id = it.getLong(0),
                        volume = it.getString(1) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY,
                        relativePath = it.getString(2).orEmpty(),
                        name = it.getString(3).orEmpty(),
                        size = it.getLong(4),
                    )
                }
                found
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
            Log.w(TAG, "No page for the media management access", e)
            false
        }
    }
}
