package de.sprachnotizen.app

import de.sprachnotizen.app.data.DayGroup
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class DayGroupTest {
    private val z = ZoneId.of("Europe/Berlin")
    private fun t(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(z).toEpochSecond()

    @Test fun labels() {
        val now = t(2026, 11, 29, 12, 0)
        assertEquals("Heute · 29.11.", DayGroup.label(t(2026, 11, 29, 0, 0), now))
        assertEquals("Heute · 29.11.", DayGroup.label(t(2026, 11, 29, 23, 59), now))
        assertEquals("Gestern · 28.11.", DayGroup.label(t(2026, 11, 28, 23, 59), now))
        assertEquals("Freitag, 27.11.2026", DayGroup.label(t(2026, 11, 27, 9, 0), now))
        assertEquals("Mittwoch, 31.12.2025", DayGroup.label(t(2025, 12, 31, 9, 0), now))
        assertEquals("Gestern · 31.12.", DayGroup.label(t(2026, 12, 31, 22, 0), t(2027, 1, 1, 0, 30)))
    }

    @Test fun dstBoundaries() {
        // Sommerzeit 29.03.2026, Winterzeit 25.10.2026
        assertEquals("Gestern · 28.03.", DayGroup.label(t(2026, 3, 28, 23, 30), t(2026, 3, 29, 3, 30)))
        assertEquals("Heute · 25.10.", DayGroup.label(t(2026, 10, 25, 1, 30), t(2026, 10, 25, 23, 50)))
    }

    @Test fun formats() {
        assertEquals("09:05", DayGroup.time(t(2026, 11, 23, 9, 5)))
        assertEquals("0:23", DayGroup.duration(23000))
        assertEquals("1:02", DayGroup.duration(61500))
    }
}
