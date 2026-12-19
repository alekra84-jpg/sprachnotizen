package de.sprachnotizen.app.organizer

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Regeln für Kalender-Einträge, ohne Android (testbar). */
object EventRules {

    const val HOUR = 3_600_000L
    /** Ganztägige Einträge erinnern bezogen auf diese Uhrzeit */
    val ALL_DAY_TIME: LocalTime = LocalTime.of(9, 0)

    val REMINDERS: List<Pair<Long?, String>> = listOf(
        null to "Keine", 30L to "30 Min.", 60L to "1 Std.", 1440L to "1 Tag", 2880L to "2 Tage",
        10080L to "1 Woche", 20160L to "2 Wochen", 43200L to "1 Monat",
    )

    /** Felder passend zur Kategorie: ganztägig ohne Uhrzeit, nur Urlaub mit Enddatum, Termin mit Start und Ende. */
    fun normalize(e: CalendarEvent, zone: ZoneId): CalendarEvent {
        val title = e.title.trim().ifEmpty { e.category.label }
        if (e.category.allDay) return e.copy(
            title = title, isAllDay = true, startTimeMillis = null, endTimeMillis = null,
            endDate = if (e.category == EventCategory.URLAUB) maxOf(e.startDate, e.endDate) else e.startDate,
        )
        val start = e.startTimeMillis ?: millis(e.startDate.atTime(ALL_DAY_TIME), zone)
        val day = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        return e.copy(
            title = title, isAllDay = false, startDate = day, endDate = day, startTimeMillis = start,
            endTimeMillis = e.endTimeMillis?.takeIf { it > start } ?: (start + HOUR),
        )
    }

    /** Tag im angegebenen Jahr; der 29.2. fällt in normalen Jahren auf den 28.2. */
    private fun inYear(e: CalendarEvent, year: Int): LocalDate = e.startDate.withYear(year)

    fun occursOn(e: CalendarEvent, day: LocalDate): Boolean = when {
        e.category.yearly -> !day.isBefore(e.startDate) && inYear(e, day.year) == day
        else -> !day.isBefore(e.startDate) && !day.isAfter(e.endDate)
    }

    /** Nächstes Vorkommen ab [from] eines jährlichen Eintrags */
    fun nextOccurrence(e: CalendarEvent, from: LocalDate): LocalDate {
        val year = maxOf(e.startDate.year, from.year)
        return inYear(e, year).takeIf { !it.isBefore(from) } ?: inYear(e, year + 1)
    }

    /** Kategorien je Tag im Zeitraum, für die Markierungen in Woche, Monat und Jahr */
    fun marks(events: List<CalendarEvent>, from: LocalDate, to: LocalDate): Map<LocalDate, List<EventCategory>> {
        val m = HashMap<LocalDate, MutableSet<EventCategory>>()
        fun mark(d: LocalDate, e: CalendarEvent) { m.getOrPut(d) { sortedSetOf() }.add(e.category) }
        for (e in events) {
            if (e.category.yearly) {
                for (y in from.year..to.year) inYear(e, y).let { if (it in from..to && !it.isBefore(e.startDate)) mark(it, e) }
            } else {
                var d = maxOf(from, e.startDate)
                while (d <= minOf(to, e.endDate)) { mark(d, e); d = d.plusDays(1) }
            }
        }
        return m.mapValues { it.value.toList() }
    }

    data class Alarm(val at: Long, val day: LocalDate)

    /** Nächste Erinnerung nach [after]; null ohne Erinnerung, für Entwürfe, Erledigtes und Gelöschtes. */
    fun nextAlarm(e: CalendarEvent, after: Long, zone: ZoneId): Alarm? {
        val before = e.reminderMinutesBefore ?: return null
        if (e.deleted || e.status != EventStatus.CONFIRMED) return null
        fun alarm(day: LocalDate): Alarm {
            val start = if (e.isAllDay || e.startTimeMillis == null) day.atTime(ALL_DAY_TIME)
                else LocalDateTime.ofInstant(Instant.ofEpochMilli(e.startTimeMillis), zone)
            // Ganze Tage in Ortszeit zurückrechnen (Zeitumstellung), Minuten in echter Zeit
            val at = if (before % 1440 == 0L) millis(start.minusDays(before / 1440), zone)
                else millis(start, zone) - before * 60_000
            return Alarm(at, day)
        }
        if (!e.category.yearly) return alarm(e.startDate).takeIf { it.at > after }
        val from = maxOf(e.startDate.year, Instant.ofEpochMilli(after).atZone(zone).year)
        return (from..from + 2).map { alarm(inYear(e, it)) }.firstOrNull { it.at > after }
    }

    fun millis(t: LocalDateTime, zone: ZoneId): Long = t.atZone(zone).toInstant().toEpochMilli()
}
