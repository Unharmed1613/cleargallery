package eu.cleargallery.app.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import eu.cleargallery.app.core.Change
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.batches
import eu.cleargallery.app.core.folder
import eu.cleargallery.app.core.isSameAs
import eu.cleargallery.app.core.temporaryNames
import eu.cleargallery.app.data.CopyResult
import eu.cleargallery.app.data.CopyWriter
import eu.cleargallery.app.data.uri
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What a change of folder or name has achieved. [declined] says that the user refused a request,
 * [failed] counts what Android did not change although they did not, and [stale] says that nothing
 * more was touched because the library's version is no longer the one of the items. What was not
 * reached, because the change was declined, cancelled or stale, is in none of them.
 */
data class ChangeResult(
    val done: List<Change>,
    val declined: Boolean,
    val failed: Int = 0,
    val stale: Boolean = false,
)

private const val TAG = "ChangeRequests"

/**
 * Makes [changes] batch by batch. [mayWrite] tells what Android lets the app change already; for the
 * rest of a batch [ask] puts the request to the user and tells whether they agreed. [apply] makes one
 * change and tells whether it worked. [holds] turns false once the numbers of the items can stand for
 * other files; nothing is asked for or changed after that.
 *
 * [onDone] is told how many changes are made: first when Android has agreed to a batch, then after
 * each change. If the coroutine is cancelled, the result still says what was done by then. A change
 * that is under way is finished first.
 */
internal suspend fun changeInBatches(
    changes: List<Change>,
    size: Int = 2000,
    holds: suspend () -> Boolean,
    onDone: (Int) -> Unit = {},
    onFailure: (Exception) -> Unit = { Log.w(TAG, "Changing the library failed", it) },
    mayWrite: suspend (MediaItem) -> Boolean,
    ask: suspend (List<MediaItem>) -> Boolean,
    apply: suspend (Change) -> Boolean,
): ChangeResult {
    val done = ArrayList<Change>()
    var failed = 0
    fun result(declined: Boolean = false, stale: Boolean = false) = ChangeResult(done, declined, failed, stale)

    /** Whether the app may change all of [batch] now. */
    suspend fun allowed(batch: List<Change>): Boolean {
        val request = batch.map { it.item }.filterNot { mayWrite(it) }
        return request.isEmpty() || ask(request)
    }

    var reached = 0
    try {
        for (batch in batches(changes, size)) {
            if (!holds()) return result(stale = true)
            val agreed = try {
                allowed(batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(e)
                failed += changes.size - reached
                return result()
            }
            if (!agreed) return result(declined = true)
            onDone(done.size)
            for (change in batch) {
                if (!currentCoroutineContext().isActive) return result()
                // Asked each time: the user can take long to agree, and many changes take long too.
                if (!holds()) return result(stale = true)
                val applied = try {
                    // Whether a change was made must be known also if it is cancelled meanwhile.
                    withContext(NonCancellable) { apply(change) }
                } catch (e: Exception) {
                    onFailure(e)
                    false
                }
                if (applied) done += change else failed++
                reached++
                onDone(done.size)
            }
        }
    } catch (_: CancellationException) {
        // Falls through to what was done.
    }
    return result()
}

/**
 * Makes [change] and tells whether it worked. [update] asks Android for the folder of the change and
 * the name it is given.
 *
 * Android reports a new name that differs from the old one only in case as made, but keeps the old one.
 * So that goes over a name that [isFree] in the folder. If the wanted name is not there afterwards, as
 * [nameNow] tells, the old one comes back, and should that fail too, the file keeps the one in between.
 * Nothing here can be cancelled, so the two steps stay together.
 */
internal fun makeChange(
    change: Change,
    update: (name: String) -> Boolean,
    nameNow: () -> String?,
    isFree: (name: String) -> Boolean,
    onFailure: (Exception) -> Unit = { Log.w(TAG, "Renaming in two steps failed", it) },
): Boolean {
    val (item, to, wanted) = change
    val onlyCase = item.folder isSameAs to && wanted != item.name && wanted.equals(item.name, ignoreCase = true)
    if (!onlyCase) return update(wanted)

    fun tried(step: () -> Boolean): Boolean = try {
        step()
    } catch (e: Exception) {
        onFailure(e)
        false
    }

    // A hundred taken ones in a row do not happen by chance.
    val temporary = temporaryNames(item.name).take(100).firstOrNull(isFree) ?: return false
    if (!update(temporary)) return false
    tried { update(wanted) }
    // Android's answer says nothing here, so the name is looked at.
    if (tried { nameNow() == wanted }) return true
    tried { update(item.name) }
    return false
}

/**
 * Runs [block] in [context]. Other than with withContext, a caller that was cancelled meanwhile still
 * gets what [block] has returned.
 */
internal suspend fun <T : Any> resultOn(context: CoroutineContext, block: suspend () -> T): T {
    var result: T? = null
    try {
        withContext(context) { result = block() }
    } catch (e: CancellationException) {
        return result ?: throw e
    }
    return checkNotNull(result)
}

/** What copying items and changing their folder or name needs from Android. */
interface ChangeAccess : MediaAccess {
    /** Makes [changes], see [changeInBatches]: also a cancelled caller learns what was done. */
    suspend fun change(changes: List<Change>, holds: suspend () -> Boolean, onDone: (Int) -> Unit): ChangeResult

    /**
     * Copies [items] to the folder [to] without asking for anything, see [CopyWriter.copy]: also a
     * cancelled caller learns what was done.
     */
    suspend fun copy(
        items: List<MediaItem>,
        to: FolderKey,
        holds: suspend () -> Boolean,
        onDone: (Int) -> Unit,
    ): CopyResult

    /** MediaStore's version at this moment, null if it cannot be read. */
    suspend fun libraryVersion(): String?
}

/**
 * Copies items and changes their folder and name, never what is in them. Android's question goes
 * through [trash], which shares its screens with this.
 */
class ChangeRequests(
    activity: ComponentActivity,
    private val trash: TrashRequests,
) : ChangeAccess, MediaAccess by trash {
    private val context: Context = activity.applicationContext
    private val pending = ViewModelProvider(activity)[PendingRequests::class.java]
    private val copies = CopyWriter(context)

    override suspend fun change(
        changes: List<Change>,
        holds: suspend () -> Boolean,
        onDone: (Int) -> Unit,
    ): ChangeResult = pending.one.withLock {
        resultOn(Dispatchers.IO) {
            changeInBatches(changes, holds = holds, onDone = onDone, mayWrite = ::mayWrite, ask = ::ask, apply = ::apply)
        }
    }

    override suspend fun copy(
        items: List<MediaItem>,
        to: FolderKey,
        holds: suspend () -> Boolean,
        onDone: (Int) -> Unit,
    ): CopyResult = resultOn(Dispatchers.IO) { copies.copy(items, to, holds, onDone) }

    override suspend fun libraryVersion(): String? = trash.libraryVersion()

    /** Android keeps what the user agreed to, so an undo does not have to ask again. */
    private fun mayWrite(item: MediaItem): Boolean = context.checkUriPermission(
        item.uri(),
        Process.myPid(),
        Process.myUid(),
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED

    private suspend fun ask(items: List<MediaItem>): Boolean =
        trash.confirm(MediaStore.createWriteRequest(context.contentResolver, items.map { it.uri() }))

    private fun apply(change: Change): Boolean = makeChange(
        change = change,
        update = { name -> update(change.item, change.to, name) },
        nameNow = { nameOf(change.item) },
        isFree = { name -> isFree(change.to, name) },
    )

    /** If the name is taken there, Android adds a number to it and overwrites nothing. */
    private fun update(item: MediaItem, to: FolderKey, name: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, to.relativePath)
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        }
        return context.contentResolver.update(item.uri(), values, null) == 1
    }

    private fun nameOf(item: MediaItem): String? = context.contentResolver
        .query(item.uri(), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }

    /** Whether the app sees no file of this name in [folder]. Android does not tell names apart by case. */
    private fun isFree(folder: FolderKey, name: String): Boolean {
        val files = context.contentResolver.query(
            MediaStore.Files.getContentUri(folder.volume),
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(folder.relativePath),
            null,
        )
        return checkNotNull(files) { "No cursor from MediaStore" }.use { cursor ->
            val rows = generateSequence { cursor.takeIf { it.moveToNext() } }
            rows.none { name.equals(it.getString(0), ignoreCase = true) }
        }
    }
}
