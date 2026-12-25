package eu.cleargallery.app.backup

import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.core.MediaItem
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SyncTest {
    private class FakeCloud(vararg files: RemoteFile) : Cloud {
        val files = files.toMutableList()
        val sent = ArrayList<String>()
        var failure: (String) -> IOException? = { null }

        override fun account() = ""
        override fun list(all: Boolean) = files.toList()
        override fun put(file: LocalFile, old: RemoteFile?, onSent: (Long) -> Unit) {
            failure(file.path)?.let { throw it }
            onSent(file.size)
            files.remove(old)
            files += RemoteFile(file.path, file.size, file.modifiedAt, file.path)
            sent += file.path.substringAfterLast('/')
        }
        override fun <T> get(file: RemoteFile, read: (InputStream) -> T): T = error("Not used")
        override fun abort() = Unit
    }

    private fun item(name: String, size: Long = 5, modified: Long = 100) =
        MediaItem(1, "external_primary", Kind.PHOTO, 0, modified, "DCIM/Camera/", name, "image/jpeg", size, 1, 1, 0)

    private fun remote(name: String, size: Long = 5, modified: Long = 100) =
        RemoteFile("photos/external_primary/DCIM/Camera/$name", size, modified, name)

    private val steps = ArrayList<Progress>()

    private fun sync(cloud: Cloud, vararg items: MediaItem, checkActive: () -> Unit = {}) =
        uploadMissing(cloud, items.toList(), checkActive, steps::add) {
            LocalFile(it.backupPath.toString(), it.size, it.modifiedAt) { error("Not read") }
        }

    @Test
    fun onlyWhatIsMissingOrChangedGoesUp() {
        val cloud = FakeCloud(remote("SAME.jpg"), remote("edited.jpg", modified = 99), remote("cut.jpg", size = 4), remote("later.jpg", modified = 200))
        val result = sync(cloud, item("same.jpg"), item("edited.jpg"), item("cut.jpg"), item("later.jpg"), item("new.jpg"))
        assertEquals(listOf("edited.jpg", "cut.jpg", "new.jpg"), cloud.sent)
        assertEquals(MediaResult(done = 3, present = 2), result)
        assertEquals(5, cloud.files.size)
        assertEquals(Progress(3, 3, 1f), steps.last())
    }

    @Test
    fun secondRunHasNothingToDo() {
        val cloud = FakeCloud()
        sync(cloud, item("a.jpg"), item("b.jpg"))
        assertEquals(MediaResult(present = 2), sync(cloud, item("a.jpg"), item("b.jpg")))
    }

    @Test
    fun onePhotoThatFailsDoesNotEndIt() {
        val cloud = FakeCloud()
        cloud.failure = {
            when (it.substringAfterLast('/')) {
                "unreadable.jpg" -> SourceFailure(IOException())
                "refused.jpg" -> CloudFailure(Trouble.REFUSED)
                else -> null
            }
        }
        assertEquals(MediaResult(done = 1, failed = 2), sync(cloud, item("unreadable.jpg"), item("refused.jpg"), item("a.jpg")))
    }

    @Test
    fun troubleWithTheServiceEndsItAndTheNextRunGoesOn() {
        val cloud = FakeCloud()
        cloud.failure = { if (it.endsWith("b.jpg")) CloudFailure(Trouble.FULL) else null }
        assertThrows(CloudFailure::class.java) { sync(cloud, item("a.jpg"), item("b.jpg"), item("c.jpg")) }
        assertEquals(listOf("a.jpg"), cloud.sent)
        cloud.failure = { null }
        assertEquals(MediaResult(done = 2, present = 1), sync(cloud, item("a.jpg"), item("b.jpg"), item("c.jpg")))
    }

    @Test
    fun stopEndsItBetweenTwoPhotos() {
        val cloud = FakeCloud()
        assertThrows(CancellationException::class.java) {
            sync(cloud, item("a.jpg"), item("b.jpg")) { if (cloud.sent.size == 1) throw CancellationException() }
        }
        assertEquals(1, cloud.sent.size)
    }

    @Test
    fun problemsKeepTheirReason() {
        assertEquals(Problem.CLOUD_FULL, problemOf(CloudFailure(Trouble.FULL)))
        assertEquals(Problem.NEWER, problemOf(NewerBackup()))
        assertEquals(Problem.NOT_A_BACKUP, problemOf(NotABackup()))
        assertEquals(Problem.FILE, problemOf(IOException()))
    }
}
