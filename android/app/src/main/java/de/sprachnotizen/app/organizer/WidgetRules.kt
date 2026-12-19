package de.sprachnotizen.app.organizer

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Termin, wie ihn das Widget zeigt; [until] = ab dann ist er vorbei */
data class WidgetEvent(val title: String, val day: LocalDate, val time: String?, val color: Int, val start: Long, val until: Long)

/** Was das Widget zeigt, ohne Android (testbar). */
object WidgetRules {
    private val TIME = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY = DateTimeFormatter.ofPattern("EE dd.MM.", Locale.GERMAN)
    private val SHORT = DateTimeFormatter.ofPattern("dd.MM.")

    /** Die nächsten [max] Termine: bestätigt, noch nicht vorbei, je Tag Ganztägiges zuerst; Serien nur einmal. */
    fun upcoming(own: List<CalendarEvent>, system: List<SystemEvent>, color: (EventCategory) -> Int, now: Long, zone: ZoneId,
                 max: Int = 2): List<WidgetEvent> {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        fun endOf(day: LocalDate) = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        fun startOf(day: LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli()
        fun clock(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(TIME)
        /** Mehrtägiges nennt das Ende, sobald es läuft oder bevorsteht */
        fun span(first: LocalDate, last: LocalDate) = if (first == last) null else "bis ${last.format(SHORT)}"

        val a = own.filter { !it.deleted && it.status == EventStatus.CONFIRMED }.map { e ->
            val first = if (e.category.yearly) EventRules.nextOccurrence(e, today) else e.startDate
            val last = if (e.category.yearly) first else e.endDate
            val start = e.startTimeMillis
            if (start != null) WidgetEvent(e.title, maxOf(first, today), clock(start), color(e.category), start, e.endTimeMillis ?: endOf(last))
            else WidgetEvent(e.title, maxOf(first, today), span(first, last), color(e.category), startOf(maxOf(first, today)), endOf(last))
        }
        val b = system.sortedBy { it.begin }.map { e ->
            val day = maxOf(e.firstDay, today)
            e.eventId to if (e.allDay) WidgetEvent(e.title, day, span(e.firstDay, e.lastDay), e.color, startOf(day), endOf(e.lastDay))
            else WidgetEvent(e.title, day, clock(e.begin), e.color, e.begin, e.end)
        }.filter { it.second.until > now }.distinctBy { it.first }.map { it.second }
        return (a.filter { it.until > now } + b).sortedWith(compareBy({ it.day }, { it.start })).take(max)
    }

    fun label(e: WidgetEvent, today: LocalDate): String {
        val day = when (e.day) {
            today -> "Heute"
            today.plusDays(1) -> "Morgen"
            else -> e.day.format(DAY)
        }
        return if (e.time == null) day else "$day ${e.time}"
    }

    /** Zeilen der Kiste: Offenes nach Abteilung; nur wenn Platz bleibt, auch frisch Abgehaktes (zum Zurücknehmen). */
    data class Rows(val items: List<ShoppingItem>, val more: Int)

    fun rows(items: List<ShoppingItem>, lines: Int): Rows {
        val active = items.filter { !it.deleted }
        val open = active.filter { !it.checked }.sortedBy { it.category.ordinal }
        val n = lines.coerceAtLeast(1)
        // „+ X weitere“ braucht selbst eine Zeile
        if (open.size > n) return (n - 1).let { Rows(open.take(it), open.size - it) }
        return Rows((open + active.filter { it.checked }.sortedByDescending { it.checkedAtMillis }).take(n), 0)
    }

    /** Wann sich ohne jede Änderung etwas am Inhalt ändert: Termin vorbei, Mitternacht oder Abgehaktes abgelaufen */
    fun nextRefresh(events: List<WidgetEvent>, items: List<ShoppingItem>, now: Long, zone: ZoneId): Long {
        val midnight = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val expiry = items.filter { it.checked && !it.deleted }.mapNotNull { it.checkedAtMillis?.plus(ShoppingRules.KEEP_CHECKED_MS) }
        return (events.map { it.until } + expiry + midnight).filter { it > now }.min()
    }
}
