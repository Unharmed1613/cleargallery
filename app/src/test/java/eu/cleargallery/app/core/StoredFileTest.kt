package eu.cleargallery.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class StoredFileTest {
    private val held = item(7, 1000)
    private val stored = StoredFile(7, held.volume, held.relativePath, held.name, held.size)

    @Test fun theSameFile() = assertEquals(true, held.isStoredAs(stored))

    @Test fun anotherFileUnderTheSameNumber() {
        assertEquals(false, held.isStoredAs(stored.copy(name = "other.jpg")))
        assertEquals(false, held.isStoredAs(stored.copy(relativePath = "DCIM/Other/")))
        assertEquals(false, held.isStoredAs(stored.copy(volume = "1234-5678")))
        assertEquals(false, held.isStoredAs(stored.copy(size = 2)))
        assertEquals(false, held.isStoredAs(stored.copy(id = 8)))
    }

    // In the trash the file is called ".trashed-<10 digits>-name", and Android cuts the middle out
    // of what would be longer than 255 bytes.
    @Test fun aVeryLongNameKeepsOnlyItsEndsInTheTrash() {
        val long = held.copy(name = "a".repeat(120) + "b".repeat(120) + ".jpg")
        val cut = "a".repeat(100) + "..." + "b".repeat(100) + ".jpg"
        assertEquals(true, long.isStoredAs(stored.copy(name = cut)))
        assertEquals(false, long.isStoredAs(stored.copy(name = "c" + cut.drop(1))))
        assertEquals(false, long.isStoredAs(stored.copy(name = cut.dropLast(5) + "c.jpg")))
    }

    @Test fun aShortNameIsNeverCut() =
        assertEquals(false, held.copy(name = "abcdef.jpg").isStoredAs(stored.copy(name = "ab...ef.jpg")))
}
