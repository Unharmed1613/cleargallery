package eu.cleargallery.app.core.clean

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BoxesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun <T> with(data: ByteArray, block: BoxFile.() -> T): T =
        RandomAccessFile(File(folder.root, "file").apply { writeBytes(data) }, "rw").use { BoxFile(it).block() }

    private fun children(data: ByteArray) =
        with(data) { children(0, data.size.toLong()) }.map { listOf(it.type, it.start, it.header, it.end) }

    @Test fun sizesOf32And64BitsAndUpToTheEnd() {
        val data = join(box("free", ByteArray(4)), largeBox("mdat", ByteArray(5)), be32(0), ascii("skip"), ByteArray(7))
        assertEquals(
            listOf(listOf("free", 0L, 8, 12L), listOf("mdat", 12L, 16, 33L), listOf("skip", 33L, 8, 48L)),
            children(data),
        )
        assertEquals(emptyList<Any>(), children(ByteArray(0)))
    }

    @Test fun aBoxThatDoesNotFitIsRefused() {
        val broken = listOf(
            join(be32(7), ascii("free"), ByteArray(8)),
            join(be32(17), ascii("free"), ByteArray(8)),
            join(be32(-1), ascii("free"), ByteArray(8)),
            join(be32(1), ascii("free"), be64(15), ByteArray(8)),
            join(be32(1), ascii("free"), be64(25), ByteArray(8)),
            join(be32(1), ascii("free"), be64(-1), ByteArray(8)),
            join(be32(1), ascii("free")),
            join(box("free"), ByteArray(6), bytes(1)),
        )
        for (data in broken) assertThrows(NotCleanable::class.java) { children(data) }
    }

    @Test fun aFewZerosAtTheEndAreAccepted() {
        for (count in 1..7) assertEquals(1, children(join(box("free"), ByteArray(count))).size)
    }

    @Test fun anAbsurdNumberOfBoxesIsRefused() {
        val box = box("free")
        assertThrows(NotCleanable::class.java) { children(ByteArray(8 * 200_000) { box[it % 8] }) }
    }

    @Test fun blankingKeepsTheSizeAndNothingElse() {
        val data = join(box("mdat", ascii("a")), largeBox("uuid", ByteArray(200_000) { 1 }), box("mdat", ascii("b")))
        with(data) { blank(children(0, data.size.toLong())[1]) }
        assertArrayEquals(
            join(box("mdat", ascii("a")), largeBox("free", ByteArray(200_000)), box("mdat", ascii("b"))),
            File(folder.root, "file").readBytes(),
        )
    }
}
