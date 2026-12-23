package eu.cleargallery.app.core

import java.time.LocalDate

/** How the heading of a day is worded. */
enum class Heading { TODAY, YESTERDAY, DATE, DATE_WITH_YEAR }

fun headingFor(day: LocalDate, today: LocalDate): Heading = when {
    day == today -> Heading.TODAY
    day == today.minusDays(1) -> Heading.YESTERDAY
    day.year == today.year -> Heading.DATE
    else -> Heading.DATE_WITH_YEAR
}
