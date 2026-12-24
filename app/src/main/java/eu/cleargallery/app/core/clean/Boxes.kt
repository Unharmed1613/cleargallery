package eu.cleargallery.app.core.clean

import java.io.RandomAccessFile

private const val BUFFER = 64 * 1024

/** No real file has nearly as many boxes side by side. */
private const val MAX_BOXES = 100_000

internal class Box(val type: String, val start: Long, val header: Int, val end: Long) { // end is exclusive
    val payload get() = start + header
}

/** Reads and empties the boxes that MP4 and HEIF files are made of. Nothing in the file moves. */
internal class BoxFile(private val file: RandomAccessFile, private val checkActive: () -> Unit = {}) {
    private val zeros = ByteArray(BUFFER)

    /** The box at [at], or null if there is none that fits in front of [to]. */
    fun next(at: Long, to: Long): Box? {
        if (to - at < 8) return null
        checkActive()
        val start = Fields(at, minOf(to, at + 16))
        var size = start.number(4)
        val type = start.text(4)
        var header = 8
        if (size == 1L) {
            if (to - at < 16) return null
            header = 16
            size = start.signed()
        } else if (size == 0L) {
            size = to - at
        }
        return if (size < header || size > to - at) null else Box(type, at, header, at + size)
    }

    /** What is between [from] and [to]. Fewer than 8 bytes at the end are accepted if they are zero. */
    fun children(from: Long, to: Long): List<Box> {
        val boxes = mutableListOf<Box>()
        var at = from
        while (at < to) {
            if (to - at < 8 && Fields(at, to).signed((to - at).toInt()) == 0L) break
            val box = next(at, to) ?: throw NotCleanable("a box does not fit")
            boxes.addLimited(box)
            at = box.end
        }
        return boxes
    }

    fun children(box: Box) = children(box.payload, box.end)

    /**
     * The boxes of the whole file, which starts with its only `ftyp`. What follows on all of
     * [required] and is no box is cut off, and with [cutSecond] so is another file that follows.
     * Files made of fragments are refused.
     */
    fun topLevel(vararg required: String, cutSecond: Boolean): List<Box> {
        val boxes = mutableListOf<Box>()
        val end = file.length()
        var at = 0L
        while (at < end) {
            val box = next(at, end)
            val second = at > 0 && box?.type == "ftyp"
            if (second && !cutSecond || at == 0L && box?.type != "ftyp") throw NotCleanable("not one file")
            if (box == null || second) {
                if (required.any { type -> boxes.none { it.type == type } }) throw NotCleanable("a box does not fit")
                file.setLength(at)
                break
            }
            if (box.type == "moof") throw NotCleanable("fragments")
            boxes.addLimited(box)
            at = box.end
        }
        return boxes
    }

    private fun MutableList<Box>.addLimited(box: Box) {
        if (size == MAX_BOXES) throw NotCleanable("too many boxes")
        add(box)
    }

    /** The type becomes "free", the payload zeros. */
    fun blank(box: Box) {
        write(box.start + 4, "free".toByteArray(Charsets.ISO_8859_1))
        zero(box.payload, box.end)
    }

    /** Blanks all [boxes] of other types than [kept]. */
    fun blankOthers(boxes: List<Box>, kept: Set<String>) = boxes.forEach { if (it.type !in kept) blank(it) }

    fun zero(from: Long, to: Long) {
        if (from >= to) return
        file.seek(from)
        var left = to - from
        while (left > 0) {
            checkActive()
            val step = minOf(left, BUFFER.toLong()).toInt()
            file.write(zeros, 0, step)
            left -= step
        }
    }

    fun write(at: Long, bytes: ByteArray) {
        file.seek(at)
        file.write(bytes)
    }

    /** The payload of [box] without its first [skip] bytes. */
    fun fields(box: Box, skip: Int = 0) = Fields(box.payload + skip, box.end)

    /** The entries of a list with a version and a count in front. */
    fun entries(box: Box, countSize: Int = 4): List<Box> {
        val start = fields(box, 4)
        val count = start.number(countSize)
        val entries = children(start.position, box.end)
        if (entries.size.toLong() != count) throw NotCleanable("another number of entries")
        return entries
    }

    /** Reads what is between [from] and [to] in blocks. If it ends too early, that is [NotCleanable]. */
    inner class Fields(from: Long, private val to: Long) {
        private var read = from
        private var buffer = ByteArray(0)
        private var next = 0

        /** Where the next byte is in the file. */
        val position get() = read - (buffer.size - next)

        private fun byte(): Int {
            if (next == buffer.size) {
                checkActive()
                if (read >= to) throw NotCleanable("a box is too short")
                buffer = ByteArray(minOf(to - read, BUFFER.toLong()).toInt())
                next = 0
                file.seek(read)
                file.readFully(buffer)
                read += buffer.size
            }
            return buffer[next++].toInt() and 0xFF
        }

        fun signed(size: Int = 8): Long {
            var value = 0L
            repeat(size) { value = value shl 8 or byte().toLong() }
            return value
        }

        /** An unsigned number of [size] bytes, 0 if that is 0. */
        fun number(size: Int): Long = signed(size).also { if (it < 0) throw NotCleanable("number too large") }

        fun text(size: Int) = String(ByteArray(size) { byte().toByte() }, Charsets.ISO_8859_1)

        fun skip(size: Int) = repeat(size) { byte() }

        fun atEnd() = position >= to
    }
}

internal fun List<Box>.single(type: String): Box =
    filter { it.type == type }.singleOrNull() ?: throw NotCleanable("not exactly one $type")
