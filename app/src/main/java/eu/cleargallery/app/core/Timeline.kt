package eu.cleargallery.app.core

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

sealed interface Row {
    data class Header(val day: LocalDate) : Row

    /** A row of tiles: [count] items from index [first] in [Timeline.items]. */
    data class Items(val first: Int, val count: Int) : Row
}

/** Where a month begins: the index of its first header in [Timeline.rows]. */
data class MonthMark(val month: YearMonth, val row: Int)

/** All items ordered by date and cut into rows. Every header is followed by at least one row of items. */
class Timeline(val items: List<MediaItem>, val rows: List<Row>, val months: List<MonthMark>) {
    /** The row that shows the item at [itemIndex]. */
    fun rowOf(itemIndex: Int): Int {
        var low = 0
        var high = rows.lastIndex
        while (low <= high) {
            val middle = (low + high) ushr 1
            val index = if (rows[middle] is Row.Header) middle + 1 else middle
            val row = rows[index] as Row.Items
            when {
                itemIndex < row.first -> high = middle - 1
                itemIndex >= row.first + row.count -> low = index + 1
                else -> return index
            }
        }
        throw IndexOutOfBoundsException("No item $itemIndex among ${items.size}")
    }

    /** The month shown at [row], null if there is none. */
    fun monthAt(row: Int): YearMonth? {
        val found = months.binarySearchBy(row) { it.row }
        // Not a first header: the month that started before it.
        return months.getOrNull(if (found >= 0) found else -found - 2)?.month
    }
}

/** Newest first. The higher id first for items of the same instant, so the order never wavers. */
internal val timelineOrder: Comparator<MediaItem> =
    compareByDescending<MediaItem> { it.takenAt }.thenByDescending { it.id }

fun buildTimeline(items: List<MediaItem>, columns: Int, zone: ZoneId): Timeline {
    val sorted = items.sortedWith(timelineOrder)
    val rows = ArrayList<Row>(sorted.size / columns + 16)
    val months = ArrayList<MonthMark>()

    var first = 0
    while (first < sorted.size) {
        val day = Instant.ofEpochMilli(sorted[first].takenAt).atZone(zone).toLocalDate()
        // Comparing with the start of the day is much faster than a date per item, and it gives
        // every day exactly one header even where a zone's clock once went back across midnight.
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        var end = first + 1
        while (end < sorted.size && sorted[end].takenAt >= start) end++

        val month = YearMonth.from(day)
        if (months.lastOrNull()?.month != month) months += MonthMark(month, rows.size)
        rows += Row.Header(day)
        for (from in first until end step columns) rows += Row.Items(from, minOf(columns, end - from))
        first = end
    }
    return Timeline(sorted, rows, months)
}

/** Tiles per row: about 110 dp each, but never fewer than four. */
fun columnsFor(widthDp: Float): Int = maxOf(4, (widthDp / 110).toInt())
