package de.sprachnotizen.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Tagesüberschriften wie auf dem Rekorder: „Heute · 29.11.“, „Gestern · 28.11.“, „Freitag, 27.11.2026“ */
object DayGroup {
    val ZONE: ZoneId = ZoneId.of("Europe/Berlin")
    private val dm = DateTimeFormatter.ofPattern("dd.MM.")
    private val full = DateTimeFormatter.ofPattern("EEEE, dd.MM.yyyy", Locale.GERMAN)
    private val time = DateTimeFormatter.ofPattern("HH:mm")

    fun day(unix: Long, zone: ZoneId = ZONE): LocalDate = Instant.ofEpochSecond(unix).atZone(zone).toLocalDate()

    fun label(unix: Long, nowUnix: Long, zone: ZoneId = ZONE): String {
        val d = day(unix, zone)
        return when (ChronoUnit.DAYS.between(d, day(nowUnix, zone))) {
            0L -> "Heute · " + d.format(dm)
            1L -> "Gestern · " + d.format(dm)
            else -> d.format(full)
        }
    }

    fun time(unix: Long, zone: ZoneId = ZONE): String = Instant.ofEpochSecond(unix).atZone(zone).format(time)

    fun duration(ms: Long): String {
        val s = (ms + 500) / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }
}
