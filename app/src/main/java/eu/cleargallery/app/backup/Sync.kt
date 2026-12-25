package eu.cleargallery.app.backup

import eu.cleargallery.app.core.MediaItem

/** How far a backup is. [total] is null if it is unknown, [fraction] is by bytes. */
data class Progress(val done: Int, val total: Int?, val fraction: Float?)

/** What became of the photos. [present] were there already. */
data class MediaResult(val done: Int = 0, val present: Int = 0, val failed: Int = 0)

/** Counts items and bytes for the user to see, but not for each little block. */
internal class Meter(private val items: Int?, private val bytes: Long, private val tell: (Progress) -> Unit) {
    private var done = 0
    private var before = 0L
    private var told = -1

    init {
        now(0)
    }

    /** [sent] bytes of the current item are through. */
    fun now(sent: Long, always: Boolean = false) {
        val part = if (bytes > 0) ((before + sent).toDouble() / bytes).coerceIn(0.0, 1.0).toFloat() else null
        val step = ((part ?: 0f) * 1000).toInt()
        if (step == told && !always) return
        told = step
        tell(Progress(done, items, part))
    }

    fun next(size: Long) {
        done++
        before += size
        now(0, always = true)
    }
}

internal val MediaItem.backupPath get() = MediaPath(volume, relativePath, name)

/** Whether the cloud has the file as it is now. A changed photo is newer, even if its size is the same. */
internal fun RemoteFile.isCurrent(item: MediaItem) = size == item.size && modifiedAt >= item.modifiedAt

/**
 * Puts up those of [items] the [cloud] does not have yet, so that a run that broke off goes on where it
 * was. Nothing is ever deleted there. A photo that fails is counted, trouble with the cloud ends it all.
 */
internal fun uploadMissing(
    cloud: Cloud,
    items: List<MediaItem>,
    checkActive: () -> Unit,
    tell: (Progress) -> Unit,
    local: (MediaItem) -> LocalFile,
): MediaResult {
    // Neither Android nor Dropbox tells names apart by case.
    val there = cloud.list(all = true).associateBy { it.path.lowercase() }
    val missing = items.filter { there[it.backupPath.toString().lowercase()]?.isCurrent(it) != true }
    val meter = Meter(missing.size, missing.sumOf { it.size }, tell)
    var failed = 0
    for (item in missing) {
        checkActive()
        try {
            val file = local(item)
            cloud.put(file, there[file.path.lowercase()]) {
                checkActive()
                meter.now(it)
            }
        } catch (_: SourceFailure) {
            failed++
        } catch (e: CloudFailure) {
            // The service does not take this one file, for example because of its name.
            if (e.trouble != Trouble.REFUSED) throw e
            failed++
        }
        meter.next(item.size)
    }
    return MediaResult(missing.size - failed, items.size - missing.size, failed)
}
