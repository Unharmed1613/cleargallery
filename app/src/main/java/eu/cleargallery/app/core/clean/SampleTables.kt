package eu.cleargallery.app.core.clean

/**
 * How many bytes [count] samples really have. [common] is the size the table gives for all samples,
 * or 0 if each has its own, and [named] what they have together by the table.
 */
internal fun interface SampleRule {
    fun bytes(count: Long, common: Long, named: Long): Long
}

/** Goes through the chunks of a track by the tables in [table]: where each starts and its size. */
internal fun BoxFile.forEachChunk(table: List<Box>, rule: SampleRule, action: (Long, Long) -> Unit) {
    val sizes = SampleSizes(this, table)
    val offsetBox = table.filter { it.type == "stco" || it.type == "co64" }.singleOrNull()
        ?: throw NotCleanable("no single table of chunks")
    val width = if (offsetBox.type == "co64") 8 else 4
    val offsets = fields(offsetBox, 4)
    // Each run names its first chunk, the samples in each of its chunks, and their description.
    val runs = fields(table.single("stsc"), 4)
    var runsLeft = runs.number(4)
    var nextRun = if (runsLeft > 0) runs.number(4) else 0
    var samples = 0L
    for (chunk in 1..offsets.number(4)) {
        if (runsLeft > 0 && chunk == nextRun) {
            samples = runs.number(4)
            runs.skip(4)
            runsLeft--
            if (runsLeft > 0) nextRun = runs.number(4)
        }
        if (samples == 0L) throw NotCleanable("a chunk without samples")
        action(offsets.number(width), rule.bytes(samples, sizes.common, sizes.next(samples)))
    }
    if (runsLeft > 0 || sizes.left > 0) throw NotCleanable("samples without a chunk")
}

internal fun times(first: Long, second: Long): Long {
    if (second > 0 && first > Long.MAX_VALUE / second) throw NotCleanable("samples too large")
    return first * second
}

/** Reads `stsz` or `stz2`. */
private class SampleSizes(boxes: BoxFile, table: List<Box>) {
    private val fields: BoxFile.Fields

    /** The size of all samples; 0 if each has its own. */
    val common: Long
    private val bits: Int
    private var half = -1L
    var left: Long
        private set

    init {
        val box = table.filter { it.type == "stsz" || it.type == "stz2" }.singleOrNull() ?: throw NotCleanable("no single table of sizes")
        fields = boxes.fields(box, 4)
        val first = fields.number(4)
        if (box.type == "stsz") {
            common = first
            bits = 32
        } else {
            common = 0
            bits = (first and 0xFF).toInt()
            if (bits != 4 && bits != 8 && bits != 16) throw NotCleanable("unknown size of the sizes")
        }
        left = fields.number(4)
    }

    /** The next [count] samples together. */
    fun next(count: Long): Long {
        if (count > left) throw NotCleanable("more samples than sizes")
        left -= count
        if (common > 0) return times(count, common)
        var sum = 0L
        for (index in 0 until count) sum += if (bits == 4) nibble() else fields.number(bits / 8)
        return sum
    }

    private fun nibble(): Long {
        if (half >= 0) return half.also { half = -1 }
        val both = fields.number(1)
        half = both and 0xF
        return both shr 4
    }
}
