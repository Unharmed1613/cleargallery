package eu.cleargallery.app.core

import kotlin.math.roundToInt

/**
 * The row the list shows first when the scroller handle is at [fraction] of its way down.
 * [lastFirstRow] is the first visible row of a list scrolled to its end.
 */
fun rowAtFraction(fraction: Float, lastFirstRow: Int, rowCount: Int): Int {
    if (rowCount == 0) return 0
    // At the very end the last row is asked for, so the list goes as far as it can.
    if (fraction >= 1f) return rowCount - 1
    return (fraction * lastFirstRow).roundToInt().coerceIn(0, rowCount - 1)
}

/** Where the handle stands, from 0 at the top to 1 at the end. */
fun fractionAt(firstRow: Int, lastFirstRow: Int): Float =
    if (lastFirstRow <= 0) 0f else (firstRow.toFloat() / lastFirstRow).coerceIn(0f, 1f)

/** Where the month before or after the one at [row] begins, null if there is none. */
fun monthStepRow(timeline: Timeline, row: Int, newer: Boolean, atEnd: Boolean = false): Int? {
    // At the end the list cannot bring an older heading to the top, so the step would not be one.
    if (!newer && atEnd) return null
    val month = timeline.monthAt(row) ?: return null
    val current = timeline.months.indexOfFirst { it.month == month }
    // The list runs from new to old.
    return timeline.months.getOrNull(if (newer) current - 1 else current + 1)?.row
}
