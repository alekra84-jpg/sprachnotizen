package de.sprachnotizen.app.organizer

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Termin aus dem Kalender-Speicher des Handys (z. B. Google); bei Serien ein einzelnes Vorkommen */
data class SystemEvent(
    val eventId: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean, val color: Int,
    val firstDay: LocalDate, val lastDay: LocalDate,
) {
    fun occursOn(day: LocalDate) = day in firstDay..lastDay
}

data class SystemCalendarInfo(val id: Long, val name: String, val account: String, val color: Int, val visible: Boolean)

/** Reine Regeln ohne Android, damit sie testbar bleiben */
object SystemEventRules {
    /** Erster und letzter Tag. Ganztägiges speichert Android in UTC; das Ende zählt nicht mehr mit. */
    fun days(begin: Long, end: Long, allDay: Boolean, zone: ZoneId): Pair<LocalDate, LocalDate> {
        val z = if (allDay) ZoneOffset.UTC else zone
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(z).toLocalDate()
        return day(begin) to day(maxOf(begin, end - 1))
    }

    /** Ohne Termine, die es schon als eigenen Eintrag gibt (z. B. nach „In System-Kalender exportieren“) */
    fun withoutDuplicates(system: List<SystemEvent>, own: List<CalendarEvent>): List<SystemEvent> {
        val byTitle = own.groupBy { it.title.trim().lowercase() }
        return system.filter { s ->
            byTitle[s.title.trim().lowercase()].orEmpty().none { o ->
                if (s.allDay) o.isAllDay && EventRules.occursOn(o, s.firstDay) else o.startTimeMillis == s.begin
            }
        }
    }

    /** Je Termin (Serien nur einmal) das nächste Vorkommen in den 30 Tagen nach [day] */
    fun upcoming(events: List<SystemEvent>, day: LocalDate): List<SystemEvent> =
        events.filter { it.firstDay > day && it.firstDay <= day.plusDays(30) }.sortedBy { it.begin }.distinctBy { it.eventId }
}

/** Liest nur. Den Abgleich mit Google macht das Handy selbst, die App braucht dafür kein Netz. */
object SystemCalendar {
    private const val TAG = "SystemCalendar"

    fun canRead(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun calendars(ctx: Context): List<SystemCalendarInfo> = query(ctx, Calendars.CONTENT_URI,
        arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.CALENDAR_COLOR, Calendars.VISIBLE),
        "${Calendars.SYNC_EVENTS} = 1", "${Calendars.ACCOUNT_NAME}, ${Calendars.CALENDAR_DISPLAY_NAME}") { c ->
        SystemCalendarInfo(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), opaque(c.getInt(3)), c.getInt(4) == 1)
    }

    /** Vorkommen im Zeitraum aus den Kalendern, die nicht in [hidden] stehen; Abgesagtes und Abgelehntes fehlt */
    fun events(ctx: Context, from: LocalDate, to: LocalDate, hidden: Set<Long>): List<SystemEvent> {
        val zone = ZoneId.systemDefault()
        // Ein Tag Reserve auf beiden Seiten, weil Ganztägiges in UTC gespeichert ist
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            ContentUris.appendId(it, to.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli())
        }.build()
        return query(ctx, uri,
            arrayOf(Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.DISPLAY_COLOR,
                Instances.CALENDAR_ID, Instances.STATUS, Instances.SELF_ATTENDEE_STATUS), null, "${Instances.BEGIN}, ${Instances.TITLE}") { c ->
            val cancelled = !c.isNull(7) && c.getInt(7) == Instances.STATUS_CANCELED
            val declined = c.getInt(8) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED
            if (cancelled || declined || c.getLong(6) in hidden) return@query null
            val allDay = c.getInt(4) == 1
            val (first, last) = SystemEventRules.days(c.getLong(2), c.getLong(3), allDay, zone)
            SystemEvent(c.getLong(0), c.getString(1)?.ifBlank { null } ?: "(Ohne Titel)", c.getLong(2), c.getLong(3), allDay,
                opaque(c.getInt(5)), first, last).takeIf { last >= from && first <= to }
        }
    }

    /** Meldet sich bei jeder Änderung im Kalender-Speicher, solange jemand zuhört */
    fun changes(ctx: Context): Flow<Unit> = callbackFlow {
        val o = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        ctx.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, o)
        awaitClose { ctx.contentResolver.unregisterContentObserver(o) }
    }

    /** Öffnet den Termin in der Kalender-App; Beginn und Ende bestimmen bei Serien das Vorkommen */
    fun openIntent(e: SystemEvent): Intent =
        Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.eventId))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.begin).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.end)

    private fun opaque(color: Int) = color or 0xFF000000.toInt()

    private fun <T : Any> query(ctx: Context, uri: Uri, columns: Array<String>, where: String?, order: String,
                                map: (android.database.Cursor) -> T?): List<T> {
        if (!canRead(ctx)) return emptyList()
        return try {
            ctx.contentResolver.query(uri, columns, where, null, order)?.use { c ->
                buildList { while (c.moveToNext()) map(c)?.let(::add) }
            } ?: emptyList()
        } catch (e: RuntimeException) {   // Berechtigung gerade entzogen oder Kalender-Speicher defekt
            Log.w(TAG, "Kalender nicht lesbar", e)
            emptyList()
        }
    }
}
