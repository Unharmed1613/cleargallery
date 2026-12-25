package eu.cleargallery.app.backup

import eu.cleargallery.app.core.Favorite
import eu.cleargallery.app.core.FolderKey
import eu.cleargallery.app.core.UNRESOLVED
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ArchiveTest {
    private val data = AppData(
        listOf(Favorite(7, "external_primary", "Pictures/Ä \"b\"/", "a🙂.jpg", 3_000_000_000)),
        setOf(FolderKey("external_primary", "DCIM/x:y/")),
        5,
    )
    private val stored = data.copy(favorites = data.favorites.map { it.copy(id = UNRESOLVED) })
    private val path = MediaPath("external_primary", "DCIM/Camera/", "1.jpg")

    private fun zip(block: ArchiveWriter.() -> Unit) =
        ByteArrayOutputStream().also { out -> ArchiveWriter(out).use(block) }.toByteArray()

    private fun data(bytes: ByteArray): AppData? {
        var read: AppData? = null
        ArchiveReader(ByteArrayInputStream(bytes)).read({ read = it }, { _, _ -> })
        return read
    }

    @Test
    fun dataSurvivesWithoutTheNumbers() = assertEquals(stored, decode(encode(data)))

    @Test
    fun missingSizeOfTilesStaysMissing() = assertNull(decode(encode(data.copy(perRow = null))).perRow)

    @Test
    fun otherFilesAreRefused() {
        for (text in listOf("", "{}", "[]", """{"app":"clearhabits","format":1}""", """{"app":"cleargallery","format":1}""")) {
            assertThrows(NotABackup::class.java) { decode(text) }
        }
        assertThrows(NewerBackup::class.java) { decode("""{"app":"cleargallery","format":2}""") }
        assertThrows(NotABackup::class.java) { data(ByteArray(0)) }
        assertThrows(NotABackup::class.java) { data("no zip".toByteArray()) }
    }

    @Test
    fun photosKeepBytesSizeAndDate() {
        val photo = ByteArray(700_000) { it.toByte() }
        val entry = MediaEntry(path, photo.size.toLong(), 1_700_000_001)
        val bytes = zip {
            data(data)
            media(entry) { it.write(photo) }
        }
        val read = ArrayList<Pair<MediaEntry, ByteArray>>()
        ArchiveReader(ByteArrayInputStream(bytes)).read({ assertEquals(stored, it) }) { e, input ->
            read += e to input.readBytes()
        }
        assertEquals(entry, read.single().first)
        assertArrayEquals(photo, read.single().second)
    }

    @Test
    fun skippedAndBrokenPhotosDoNotHideTheNextOne() {
        val next = MediaEntry(path.copy(name = "2.jpg"), 2, 5)
        val bytes = zip {
            data(data)
            assertThrows(IOException::class.java) {
                media(MediaEntry(path, 10, 5)) {
                    it.write(1)
                    throw IOException()
                }
            }
            media(next) { it.write(byteArrayOf(1, 2)) }
        }
        val seen = ArrayList<MediaEntry>()
        ArchiveReader(ByteArrayInputStream(bytes)).read({}) { e, input ->
            seen += e
            if (e == next) {
                assertEquals(2, input.readBytes().size)
            } else {
                assertThrows(IOException::class.java) { copyExactly(input, ByteArrayOutputStream(), e.size) {} }
            }
        }
        assertEquals(2, seen.size)
    }

    @Test
    fun dataAloneIsABackupToo() = assertEquals(stored, data(encode(data).toByteArray()))

    @Test
    fun pathsOutsideTheFolderOfPhotosAreLeftOut() {
        assertEquals(path, MediaPath.parse(path.toString()))
        assertEquals(MediaPath("v", "", "a.jpg"), MediaPath.parse("photos/v/a.jpg"))
        for (bad in listOf("photos/v/../a.jpg", "other/v/a.jpg", "photos/a.jpg", "photos/v/", "/photos/v/a.jpg")) {
            assertNull(bad, MediaPath.parse(bad))
        }
    }

    @Test
    fun namesTellTheTime() {
        val at = LocalDateTime.of(2026, 12, 24, 23, 5, 9)
        assertEquals("cleargallery-backup-2026-12-24-230509", backupName(at))
        assertEquals(at, backupTime(backupName(at) + ".json"))
        assertNull(backupTime("cleargallery-backup-2026-13-24-230509.json"))
        assertNull(backupTime("photo.jpg"))
    }
}
