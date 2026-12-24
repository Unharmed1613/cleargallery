package eu.cleargallery.app.core.clean

/** 16 bytes each, and some more while they are sorted. */
private const val MAX_RANGES = 500_000

/** Parts of the file. */
internal class Ranges {
    private var starts = LongArray(64)
    private var ends = LongArray(64)

    var size = 0
        private set

    fun start(index: Int) = starts[index]
    fun end(index: Int) = ends[index]

    fun add(from: Long, to: Long) {
        if (from >= to) return
        if (size > 0 && ends[size - 1] == from) {
            ends[size - 1] = to
            return
        }
        if (size == MAX_RANGES) throw NotCleanable("too many parts")
        if (size == starts.size) {
            starts = starts.copyOf(size * 2)
            ends = ends.copyOf(size * 2)
        }
        starts[size] = from
        ends[size++] = to
    }

    /** The same bytes in the order of the file, each only once. */
    fun merged(): Ranges {
        // The starts and the ends can be sorted on their own: a gap is where as many have ended as began.
        val from = starts.copyOf(size).apply { sort() }
        val to = ends.copyOf(size).apply { sort() }
        val merged = Ranges()
        var first = 0
        for (index in 0 until size) {
            if (index + 1 == size || from[index + 1] > to[index]) {
                merged.add(from[first], to[index])
                first = index + 1
            }
        }
        return merged
    }
}

/** The [boxes] that hold the data of samples and items, in the order of the file. */
internal class MediaData(private val boxes: List<Box>) {
    private val kept = Ranges()
    private val removed = Ranges()

    fun keep(from: Long, size: Long) = kept.add(from, end(from, size))
    fun remove(from: Long, size: Long) = removed.add(from, end(from, size))

    /** All of it has to be in one of the boxes. */
    private fun end(from: Long, size: Long): Long {
        val found = boxes.binarySearch { it.start.compareTo(from) }
        // Without a match this is the last box that starts in front of it.
        val box = boxes.getOrNull(if (found >= 0) found else -found - 2)
        if (box == null || from !in box.payload..box.end || size > box.end - from) throw NotCleanable("data in an unknown place")
        return from + size
    }

    /** Empties every byte that nothing kept has named. What is kept and removed at once is refused. */
    fun clear(file: BoxFile) {
        val kept = kept.merged()
        val removed = removed.merged()
        var index = 0
        for (gone in 0 until removed.size) {
            while (index < kept.size && kept.end(index) <= removed.start(gone)) index++
            if (index < kept.size && kept.start(index) < removed.end(gone)) throw NotCleanable("shared data")
        }
        index = 0
        for (box in boxes) {
            var at = box.payload
            while (index < kept.size && kept.start(index) < box.end) {
                file.zero(at, kept.start(index))
                at = kept.end(index++)
            }
            file.zero(at, box.end)
        }
    }
}
