package eu.cleargallery.app.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

private val TODAY: LocalDate = LocalDate.of(2026, 12, 23)

class HeadingTest {
    @Test fun todayAndYesterdayHaveTheirOwnWords() {
        assertEquals(Heading.TODAY, headingFor(TODAY, TODAY))
        assertEquals(Heading.YESTERDAY, headingFor(TODAY.minusDays(1), TODAY))
    }

    @Test fun yesterdayAlsoAcrossTheTurnOfTheYear() {
        assertEquals(Heading.YESTERDAY, headingFor(LocalDate.of(2025, 12, 31), LocalDate.of(2026, 1, 1)))
    }

    @Test fun otherDaysOfThisYearShowNoYear() {
        assertEquals(Heading.DATE, headingFor(TODAY.minusDays(2), TODAY))
        assertEquals(Heading.DATE, headingFor(LocalDate.of(2026, 1, 1), TODAY))
        assertEquals(Heading.DATE, headingFor(TODAY.plusDays(1), TODAY))
    }

    @Test fun otherYearsShowTheYear() {
        assertEquals(Heading.DATE_WITH_YEAR, headingFor(LocalDate.of(2025, 12, 23), TODAY))
        assertEquals(Heading.DATE_WITH_YEAR, headingFor(LocalDate.of(2099, 1, 1), TODAY))
    }
}
