package de.sprachnotizen.app.organizer

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Ansichten des Kalenders. Jede Seite beim Wischen ist ein Zeitraum dieser Länge. */
enum class CalendarView(val label: String, private val unit: ChronoUnit) {
    TAG("Tag", ChronoUnit.DAYS), WOCHE("Woche", ChronoUnit.WEEKS), MONAT("Monat", ChronoUnit.MONTHS), JAHR("Jahr", ChronoUnit.YEARS);

    /** Erster Tag des Zeitraums, in dem [day] liegt */
    fun first(day: LocalDate): LocalDate = when (this) {
        TAG -> day
        WOCHE -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        MONAT -> day.withDayOfMonth(1)
        JAHR -> day.withDayOfYear(1)
    }

    fun last(day: LocalDate): LocalDate = move(first(day), 1).minusDays(1)

    fun move(day: LocalDate, periods: Long): LocalDate = day.plus(periods, unit)

    /** Seite zu einem Tag; [origin] liegt auf der mittleren Seite */
    fun page(day: LocalDate, origin: LocalDate): Int =
        (MIDDLE + unit.between(first(origin), first(day))).coerceIn(0, PAGES - 1L).toInt()

    /** Beliebiger Tag im Zeitraum der Seite (der erste) */
    fun dayOf(page: Int, origin: LocalDate): LocalDate = move(first(origin), page - MIDDLE)

    companion object {
        const val PAGES = 100_000
        private const val MIDDLE = 50_000L
    }
}
