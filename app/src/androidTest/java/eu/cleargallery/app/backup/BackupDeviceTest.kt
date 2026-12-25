package eu.cleargallery.app.backup

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.test.platform.app.InstrumentationRegistry
import eu.cleargallery.app.ClearGalleryApp
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.data.openMedia
import eu.cleargallery.app.data.uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

private const val ALBUM = "Pictures/cleargallery-backup-test/"
private const val DOWNLOADS = "Download/cleargallery-backup-test/"
private const val TAKEN_BACK = "Pictures/cleargallery-backup-test/"
private const val OLD = 1_600_000_000L

/**
 * Backups against the real MediaStore. Needs access to all photos and videos. It reads what is there,
 * but writes and deletes only its own pictures. It changes favorites, hidden folders and the connection
 * to Koofr, so it runs only in a build with a package name of its own: -PdebugSuffix=.devicetest
 */
class BackupDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ClearGalleryApp
    private val resolver = app.contentResolver
    private val work = BackupWork(app, app.backups.services)
    private val zip = File(app.cacheDir, "test.zip")
    private val folder = File(app.cacheDir, "cloud")

    /** A service that keeps the files in a folder. */
    private inner class FolderCloud : Cloud {
        var sent = 0
        override fun account() = "test"
        override fun list(all: Boolean) = folder.walk().filter { it.isFile }.map {
            RemoteFile(it.relativeTo(folder).invariantSeparatorsPath, it.length(), it.lastModified() / 1000, it.path)
        }.filter { all || '/' !in it.path }.toList()

        override fun put(file: LocalFile, old: RemoteFile?, onSent: (Long) -> Unit) {
            val target = File(folder, file.path).apply { parentFile!!.mkdirs() }
            file.open().use { input -> target.outputStream().use { copyExactly(input, it, file.size) {} } }
            target.setLastModified(file.modifiedAt * 1000)
            onSent(file.size)
            sent++
        }

        override fun <T> get(file: RemoteFile, read: (InputStream) -> T): T = File(file.id).inputStream().use(read)
        override fun abort() = Unit
    }

    private fun own(where: String = "$ALBUM%"): List<Uri> {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val query = "${MediaColumns.RELATIVE_PATH} LIKE ?"
        return resolver.query(files, arrayOf(MediaColumns._ID), query, arrayOf(where), null)!!.use {
            List(it.count) { i -> it.moveToPosition(i); Uri.withAppendedPath(files, it.getString(0)) }
        }
    }

    private fun deleteOwn() = (own() + own("$DOWNLOADS%")).forEach { resolver.delete(it, null, null) }

    private fun picture(name: String, path: String, color: Int) {
        val collection = if (path.startsWith("Download")) {
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaColumns.RELATIVE_PATH, path)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)!!
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        resolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        @Suppress("DEPRECATION")
        val file = resolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }
        assertTrue(File(file).setLastModified(OLD * 1000))
        resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
    }

    private fun bytes(item: MediaItem) = resolver.openMedia(item, original = true).use { it.createInputStream().readBytes() }

    /** The pictures of the test by name, once the library has [count] of them. */
    private suspend fun mine(count: Int): Map<String, MediaItem> = withTimeout(30_000) {
        app.media.refresh()
        app.media.items.filterNotNull().first { list -> list.complete && list.items.count(::isMine) == count }
            .items.filter(::isMine).associateBy { it.name }
    }

    private fun isMine(item: MediaItem) = item.relativePath.startsWith(ALBUM) || item.relativePath.startsWith(DOWNLOADS)

    @Before
    fun prepare() = runBlocking {
        assumeTrue(app.packageName.endsWith(".devicetest"))
        clean()
        picture("a.jpg", ALBUM, Color.RED)
        picture("Käse & 100%.jpg", "${ALBUM}Unter/", Color.GREEN)
        picture("c.jpg", DOWNLOADS, Color.BLUE)
        val pictures = mine(3)
        app.favorites.set(listOf(pictures.getValue("a.jpg"), pictures.getValue("c.jpg")), on = true)
        app.settings.hide(setOf(hidden))
        Unit
    }

    private val hidden = FolderKey("external_primary", "${ALBUM}Unter/")

    @After
    fun clean() = runBlocking {
        if (!app.packageName.endsWith(".devicetest")) return@runBlocking
        deleteOwn()
        zip.delete()
        folder.deleteRecursively()
        mine(0)
        app.favorites.set(app.media.items.value!!.items, on = false)
        app.settings.setHidden(hidden, false)
    }

    /** Deletes everything the backup is to bring back. */
    private suspend fun lose(before: Map<String, MediaItem>) {
        app.favorites.set(before.values.toList(), on = false)
        app.settings.setHidden(hidden, false)
        deleteOwn()
        mine(0)
    }

    private suspend fun assertBack(before: Map<String, MediaItem>, content: Map<String, ByteArray>, restored: MediaResult) {
        assertEquals(3, restored.done)
        assertEquals(0, restored.failed)
        val after = mine(3)
        assertEquals(before.keys, after.keys)
        for ((name, item) in after) {
            assertArrayEquals(name, content.getValue(name), bytes(item))
            assertEquals(name, OLD, item.modifiedAt)
        }
        assertEquals(ALBUM, after.getValue("a.jpg").relativePath)
        assertEquals("${ALBUM}Unter/", after.getValue("Käse & 100%.jpg").relativePath)
        // Android lets no app put a photo into Download.
        assertEquals(TAKEN_BACK, after.getValue("c.jpg").relativePath)
        val marked = withTimeout(10_000) { app.favorites.marked.first { it.ids.size == 2 } }.ids
        assertEquals(setOf(after.getValue("a.jpg").id, after.getValue("c.jpg").id), marked)
        assertTrue(hidden in app.settings.stored().first)
    }

    @Test
    fun aFileBringsEverythingBackOnce() = runBlocking {
        val before = mine(3)
        val content = before.mapValues { bytes(it.value) }
        val file = Uri.fromFile(zip)
        val saved = work.run(Task.ToFile(file, photos = true), null) {}
        assertEquals(0, saved.media.failed)
        assertFalse(saved.withoutPlace)
        assertFalse(saved.partial)
        lose(before)

        assertBack(before, content, work.run(Task.FromFile(file, photos = true), null) {}.media)

        val again = work.run(Task.FromFile(file, photos = true), null) {}.media
        assertEquals(0, again.done)
        assertEquals(0, again.failed)
        assertEquals(3, mine(3).size)
    }

    @Test
    fun theCloudBringsEverythingBackAndTakesOnlyWhatIsMissing() = runBlocking {
        val before = mine(3)
        val content = before.mapValues { bytes(it.value) }
        val cloud = FolderCloud()
        val task = Task.ToCloud(Service.KOOFR, photos = true)
        val first = work.run(task, cloud) {}.media
        assertEquals(0, first.failed)
        assertTrue(first.done >= 3)
        cloud.sent = 0
        assertEquals(0, work.run(task, cloud) {}.media.done)
        // Only the data of the app.
        assertEquals(1, cloud.sent)
        lose(before)

        val backup = cloud.list(all = false).first { backupTime(it.path) != null }
        assertBack(before, content, work.run(Task.FromCloud(Service.KOOFR, backup, photos = true), cloud) {}.media)
        app.backups.services.disconnect(Service.KOOFR)
    }

    @Test
    fun withoutPhotosTheFileIsSmallAndTouchesNone() = runBlocking {
        val before = mine(3)
        work.run(Task.ToFile(Uri.fromFile(zip), photos = false), null) {}
        assertTrue(zip.length() < 20_000)
        app.favorites.set(before.values.toList(), on = false)
        assertEquals(MediaResult(), work.run(Task.FromFile(Uri.fromFile(zip), photos = false), null) {}.media)
        assertEquals(2, withTimeout(10_000) { app.favorites.marked.first { it.ids.size == 2 } }.ids.size)
    }

    @Test
    fun aDamagedFileIsRefusedAndLeavesNothingHalf() = runBlocking {
        val before = mine(3)
        work.run(Task.ToFile(Uri.fromFile(zip), photos = true), null) {}
        lose(before)
        zip.writeBytes(zip.readBytes().let { it.copyOf(it.size / 2) })
        try {
            work.run(Task.FromFile(Uri.fromFile(zip), photos = true), null) {}
            throw AssertionError("Half a file was taken for a whole one")
        } catch (_: IOException) {
        }
        val pending = MediaStore.setIncludePending(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY))
        val half = resolver.query(pending, null, "${MediaColumns.IS_PENDING} = 1 AND ${MediaColumns.RELATIVE_PATH} LIKE '$ALBUM%'", null, null)
        assertEquals(0, half!!.use { it.count })
    }

    @Test
    fun secretsAreKeptEncrypted() {
        val secrets = PhoneSecrets(app)
        secrets.write("test", "geheim")
        assertEquals("geheim", PhoneSecrets(app).read("test"))
        val stored = app.getSharedPreferences("cloud", 0).getString("test", null)!!
        assertFalse("geheim" in stored)
        // Moved under another name it is worth nothing.
        app.getSharedPreferences("cloud", 0).edit().putString("other", stored).commit()
        assertNull(secrets.read("other"))
        secrets.write("test", null)
        secrets.write("other", null)
        assertNull(secrets.read("test"))
    }

    @Test
    fun theRunnerTellsHowItEnded() = runBlocking {
        val runner = app.backups
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runner.start(Task.ToFile(Uri.fromFile(zip), photos = true))
        }
        val end = withTimeout(60_000) { runner.state.first { it !is BackupState.Running } }
        assertTrue("$end", end is BackupState.Done)
        runner.dismiss()

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runner.start(Task.ToFile(Uri.fromFile(zip), photos = true))
            runner.stop()
        }
        val stopped = withTimeout(60_000) { runner.state.first { it !is BackupState.Running } }
        assertEquals(Problem.STOPPED, (stopped as BackupState.Failed).problem)
        runner.dismiss()
    }
}
