package eu.cleargallery.app.backup

import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import android.webkit.MimeTypeMap
import eu.cleargallery.app.ClearGalleryApp
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.data.MediaList
import eu.cleargallery.app.data.NewMedia
import eu.cleargallery.app.data.copyOne
import eu.cleargallery.app.data.mayReadPlace
import eu.cleargallery.app.data.openMedia
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

private const val TAG = "Backup"

/** A backup or a restore the user has asked for. */
sealed interface Task {
    val photos: Boolean

    data class ToFile(val file: Uri, override val photos: Boolean) : Task
    data class FromFile(val file: Uri, override val photos: Boolean) : Task
    data class ToCloud(val service: Service, override val photos: Boolean) : Task
    data class FromCloud(val service: Service, val backup: RemoteFile, override val photos: Boolean) : Task
}

val Task.restores: Boolean get() = this is Task.FromFile || this is Task.FromCloud

/** [withoutPlace] says that the photos lack the place, [partial] that the app could not see all of them. */
data class Success(
    val task: Task,
    val media: MediaResult,
    val withoutPlace: Boolean = false,
    val partial: Boolean = false,
)

/** The phone has no room left. */
class PhoneFull(cause: Throwable) : IOException(cause)

internal fun isNoSpace(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.take(10).any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

/** Does the work of a [Task]. It blocks, so not for the main thread. */
class BackupWork(private val app: ClearGalleryApp, private val services: Services) {
    private val resolver = app.contentResolver

    suspend fun run(task: Task, cloud: Cloud?, tell: (Progress) -> Unit): Success = when (task) {
        is Task.ToFile -> toFile(task, tell)
        is Task.FromFile -> fromFile(task, tell)
        is Task.ToCloud -> toCloud(task, checkNotNull(cloud), tell)
        is Task.FromCloud -> fromCloud(task, checkNotNull(cloud), tell)
    }

    private suspend fun library(): MediaList {
        app.media.refresh()
        return app.media.items.filterNotNull().first { it.complete }
    }

    private suspend fun appData(): AppData {
        val (hidden, perRow) = app.settings.stored()
        return AppData(app.favorites.stored(), hidden, perRow)
    }

    /** The photo as it is now, whose size can be another one than MediaStore says. */
    private fun local(item: MediaItem, original: Boolean): LocalFile {
        fun <T> own(block: () -> T): T = try {
            block()
        } catch (e: IOException) {
            throw SourceFailure(e)
        } catch (e: RuntimeException) {
            // MediaStore throws several kinds, for example without the right to the original.
            throw SourceFailure(IOException(e))
        }
        val size = own { resolver.openMedia(item, original).use { it.length } }
        if (size < 0) throw SourceFailure(IOException("Unknown size"))
        return LocalFile(item.backupPath.toString(), size, item.modifiedAt) {
            own { resolver.openMedia(item, original).createInputStream() }
        }
    }

    private suspend fun toFile(task: Task.ToFile, tell: (Progress) -> Unit): Success {
        val coroutine = currentCoroutineContext()
        var whole = false
        try {
            val library = if (task.photos) library() else null
            val items = library?.items.orEmpty()
            val original = mayReadPlace(app)
            var failed = 0
            val output = resolver.openOutputStream(task.file, "wt") ?: throw IOException("No file to write")
            ArchiveWriter(output).use { archive ->
                archive.data(appData())
                val meter = Meter(items.size, items.sumOf { it.size }, tell)
                for (item in items) {
                    coroutine.ensureActive()
                    try {
                        val file = local(item, original)
                        file.open().use { input ->
                            archive.media(MediaEntry(item.backupPath, file.size, file.modifiedAt)) { out ->
                                var sent = 0L
                                val source = SourceStream(input)
                                copyExactly(source, out, file.size) {
                                    coroutine.ensureActive()
                                    sent += it
                                    meter.now(sent)
                                }
                            }
                        }
                    } catch (e: SourceFailure) {
                        Log.w(TAG, "An item was left out: ${e.cause?.javaClass?.simpleName}")
                        failed++
                    }
                    meter.next(item.size)
                }
            }
            whole = true
            return Success(
                task,
                MediaResult(items.size - failed, 0, failed),
                withoutPlace = items.isNotEmpty() && !original,
                partial = library?.full == false,
            )
        } finally {
            // Half a backup must not look like one.
            if (!whole) discard(task.file)
        }
    }

    private fun discard(file: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, file)
        } catch (e: Exception) {
            Log.w(TAG, "The unfinished file is left: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun toCloud(task: Task.ToCloud, cloud: Cloud, tell: (Progress) -> Unit): Success {
        val coroutine = currentCoroutineContext()
        val data = encode(appData()).toByteArray()
        val name = backupName(LocalDateTime.now()) + ".json"
        cloud.put(LocalFile(name, data.size.toLong(), System.currentTimeMillis() / 1000) { data.inputStream() }, null) {}
        val library = if (task.photos) library() else null
        val original = mayReadPlace(app)
        val result = if (library == null) {
            MediaResult()
        } else {
            uploadMissing(cloud, library.items, coroutine::ensureActive, tell) { local(it, original) }
        }
        services.noteBackup(task.service)
        return Success(task, result, withoutPlace = result.done > 0 && !original, partial = library?.full == false)
    }

    private suspend fun fromFile(task: Task.FromFile, tell: (Progress) -> Unit): Success {
        val coroutine = currentCoroutineContext()
        val size = resolver.openAssetFileDescriptor(task.file, "r")?.use { it.length } ?: 0
        val stream = resolver.openInputStream(task.file) ?: throw IOException("No file to read")
        val restore = Restore(if (task.photos) library().items else emptyList(), coroutine[Job])
        val counted = CountingStream(stream)
        var data: AppData? = null
        ArchiveReader(counted).use { reader ->
            reader.read({ data = it }) { entry, input ->
                coroutine.ensureActive()
                if (!task.photos) return@read
                restore.item(entry, tries = 1) { write -> write(input) }
                tell(Progress(restore.result.done, null, if (size > 0) (counted.count.toFloat() / size).coerceIn(0f, 1f) else null))
            }
        }
        putBack(data ?: throw NotABackup(), restore)
        return Success(task, restore.result)
    }

    private suspend fun fromCloud(task: Task.FromCloud, cloud: Cloud, tell: (Progress) -> Unit): Success {
        val coroutine = currentCoroutineContext()
        var data: AppData? = null
        cloud.get(task.backup) { input -> ArchiveReader(input).read({ data = it }) { _, _ -> } }
        val restore = Restore(if (task.photos) library().items else emptyList(), coroutine[Job])
        if (task.photos) {
            val files = cloud.list(all = true).mapNotNull { file -> MediaPath.parse(file.path)?.let { it to file } }
            val meter = Meter(files.size, files.sumOf { it.second.size }, tell)
            for ((path, file) in files) {
                coroutine.ensureActive()
                restore.item(MediaEntry(path, file.size, file.modifiedAt), tries = 3) { write -> cloud.get(file, write) }
                meter.next(file.size)
            }
        }
        putBack(data ?: throw NotABackup(), restore)
        return Success(task, restore.result)
    }

    /** Adds to what is there. Only the size of the tiles takes the place of the one before. */
    private suspend fun putBack(data: AppData, restore: Restore) {
        app.favorites.restore(restore.plan.favorites(data.favorites))
        if (!app.settings.hide(data.hidden)) throw IOException("The settings could not be stored")
        data.perRow?.let(app.perRow::choose)
        app.media.refresh()
    }

    /** Puts photos back into the phone, unless they are there. */
    private inner class Restore(items: List<MediaItem>, private val job: Job?) {
        private val primary = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val plan = RestorePlan(items, MediaStore.getExternalVolumeNames(app), primary)
        var result = MediaResult()
            private set

        /** [read] hands the content to the function it is given, at each of the [tries] from the start. */
        fun item(entry: MediaEntry, tries: Int, read: ((InputStream) -> Unit) -> Unit) {
            val extension = entry.path.name.substringAfterLast('.', "").lowercase()
            val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension).orEmpty()
            val kind = when (type.substringBefore('/')) {
                "image" -> Kind.PHOTO
                "video" -> Kind.VIDEO
                else -> {
                    result = result.copy(failed = result.failed + 1)
                    return
                }
            }
            val folder = plan.folderFor(entry, kind)
            if (folder == null) {
                result = result.copy(present = result.present + 1)
                return
            }
            for (attempt in 1..tries) {
                try {
                    val target = Restored(entry, kind, type, folder, read)
                    // Nothing in there suspends.
                    runBlocking { copyOne(entry.modifiedAt, target) }
                    val (where, name) = target.place ?: (folder to entry.path.name)
                    plan.restored(entry, where, name)
                    result = result.copy(done = result.done + 1)
                    return
                } catch (e: Exception) {
                    job?.ensureActive()
                    if (isNoSpace(e)) throw PhoneFull(e)
                    if (e is CloudFailure && e.trouble != Trouble.REFUSED) throw e
                    Log.w(TAG, "An item was not restored: ${e.javaClass.simpleName}")
                }
            }
            result = result.copy(failed = result.failed + 1)
        }

        private inner class Restored(
            private val entry: MediaEntry,
            kind: Kind,
            type: String,
            to: FolderKey,
            private val read: ((InputStream) -> Unit) -> Unit,
        ) : NewMedia(resolver, kind, entry.path.name, type, to) {
            /** Where Android has put it, and under which name. */
            var place: Pair<FolderKey, String>? = null
                private set

            override fun write(uri: Uri) = read { input ->
                val output = resolver.openOutputStream(uri, "w") ?: throw IOException("No file to write")
                output.use { copyExactly(input, it, entry.size) { job?.ensureActive() } }
            }

            override fun publish(uri: Uri) {
                super.publish(uri)
                val columns = arrayOf(MediaColumns.VOLUME_NAME, MediaColumns.RELATIVE_PATH, MediaColumns.DISPLAY_NAME)
                place = resolver.query(uri, columns, null, null, null)?.use {
                    if (it.moveToFirst()) FolderKey(it.getString(0), it.getString(1)) to it.getString(2) else null
                }
            }
        }
    }
}

/** Tells failures of reading a photo apart from those of writing the backup. */
private class SourceStream(private val input: InputStream) : InputStream() {
    override fun read(): Int = input.read()
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val count = try {
            input.read(b, off, len)
        } catch (e: IOException) {
            throw SourceFailure(e)
        }
        if (count < 0) throw SourceFailure(IOException("The file is shorter than it should be"))
        return count
    }
}

private class CountingStream(private val input: InputStream) : InputStream() {
    var count = 0L
        private set

    override fun read(): Int = input.read().also { if (it >= 0) count++ }
    override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) count += it }
    override fun close() = input.close()
}
