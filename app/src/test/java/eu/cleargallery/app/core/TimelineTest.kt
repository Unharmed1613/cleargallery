package eu.cleargallery.app.core

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val DAY: LocalDate = LocalDate.of(2026, 7, 15)

class TimelineTest {
    private fun timeline(vararg items: MediaItem, zone: ZoneId = BERLIN) = buildTimeline(items.toList(), 4, zone)

    private fun days(timeline: Timeline) = timeline.rows.filterIsInstance<Row.Header>().map { it.day }

    @Test fun columnsGrowWithTheWidthButNeverFallBelowFour() {
        assertEquals(4, columnsFor(320f))
        assertEquals(4, columnsFor(360f))
        assertEquals(4, columnsFor(411f))
        assertEquals(8, columnsFor(915f))
    }

    @Test fun rowsHoldAHeaderPerDayAndAtMostTheColumnsPerRow() {
        val items = (1L..5L).map { item(it, millis("2026-07-15T12:00")) } + item(6, millis("2026-07-14T12:00"))
        val timeline = buildTimeline(items, 4, BERLIN)

        assertEquals(
            listOf(
                Row.Header(DAY), Row.Items(0, 4), Row.Items(4, 1),
                Row.Header(DAY.minusDays(1)), Row.Items(5, 1),
            ),
            timeline.rows,
        )
        assertEquals(listOf(1, 1, 1, 1, 2, 4), (0..5).map(timeline::rowOf))
    }

    @Test(expected = IndexOutOfBoundsException::class)
    fun rowOfAnUnknownItemFails() {
        timeline(item(1, millis("2026-07-15T12:00"))).rowOf(1)
    }

    @Test fun newestFirstAndHigherIdFirstOnTheSameInstant() {
        val noon = millis("2026-07-15T12:00")
        val timeline = timeline(item(1, noon), item(3, noon - 1), item(2, noon))

        assertEquals(listOf(2L, 1L, 3L), timeline.items.map { it.id })
    }

    @Test fun emptyListHasNoRows() {
        val timeline = timeline()

        assertTrue(timeline.rows.isEmpty())
        assertTrue(timeline.months.isEmpty())
        assertNull(timeline.monthAt(0))
    }

    @Test fun midnightSeparatesDaysInTheGivenZone() {
        val before = item(1, millis("2026-07-15T23:59"))
        val after = item(2, millis("2026-07-16T00:01"))

        assertEquals(listOf(DAY.plusDays(1), DAY), days(timeline(before, after)))
        assertEquals(listOf(DAY), days(timeline(before, after, zone = ZoneId.of("UTC"))))
    }

    @Test fun theRepeatedHourInAutumnStaysOnOneDay() {
        val first = Instant.parse("2026-10-25T00:30:00Z").toEpochMilli() // 02:30 summer time
        val second = Instant.parse("2026-10-25T01:30:00Z").toEpochMilli() // 02:30 winter time
        val timeline = timeline(item(1, first), item(2, second))

        assertEquals(listOf(LocalDate.of(2026, 10, 25)), days(timeline))
        assertEquals(listOf(2L, 1L), timeline.items.map { it.id })
    }

    @Test fun aDayThatStartsWithoutMidnightKeepsItsItems() {
        // Santiago skips from 00:00 to 01:00 on 6 September 2026.
        val zone = ZoneId.of("America/Santiago")
        val last = item(1, millis("2026-09-05T23:59", zone))
        val first = item(2, millis("2026-09-06T01:00", zone))
        val later = item(3, millis("2026-09-06T23:00", zone))

        assertEquals(
            listOf(Row.Header(LocalDate.of(2026, 9, 6)), Row.Items(0, 2), Row.Header(LocalDate.of(2026, 9, 5)), Row.Items(2, 1)),
            timeline(last, first, later, zone = zone).rows,
        )
    }

    @Test fun veryOldAndFutureDatesKeepTheirOwnDays() {
        val timeline = timeline(
            item(1, millis("1970-01-01T12:00")),
            item(2, millis("2026-07-15T12:00")),
            item(3, millis("2099-12-31T12:00")),
        )

        assertEquals(listOf(LocalDate.of(2099, 12, 31), DAY, LocalDate.of(1970, 1, 1)), days(timeline))
    }

    @Test fun oneMarkPerMonthAtItsFirstHeader() {
        val timeline = timeline(
            item(1, millis("2026-07-15T12:00")),
            item(2, millis("2026-07-01T12:00")),
            item(3, millis("2026-06-30T12:00")),
            item(4, millis("2025-07-15T12:00")),
        )
        val july = YearMonth.of(2026, 7)
        val june = YearMonth.of(2026, 6)
        val lastJuly = YearMonth.of(2025, 7)

        assertEquals(listOf(MonthMark(july, 0), MonthMark(june, 4), MonthMark(lastJuly, 6)), timeline.months)
        assertEquals(
            listOf(july, july, july, july, june, june, lastJuly, lastJuly),
            timeline.rows.indices.map(timeline::monthAt),
        )
    }

    @Test fun fiftyThousandItemsAreBuiltInUnderHalfASecond() {
        val newest = Instant.parse("2026-07-15T12:00:00Z")
        // Spread over 3,000 days, in no particular order.
        val items = (0L until 50_000L).map {
            val daysAgo = (it * 7_919) % 3_000
            item(it, newest.atZone(ZoneOffset.UTC).minusDays(daysAgo).toInstant().toEpochMilli() + it % 1_000)
        }

        val start = System.nanoTime()
        val timeline = buildTimeline(items, 4, BERLIN)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        assertEquals(3_000, days(timeline).size)
        assertEquals(50_000, timeline.rows.filterIsInstance<Row.Items>().sumOf { it.count })
        assertTrue("took $elapsedMs ms", elapsedMs < 500)
    }
}
