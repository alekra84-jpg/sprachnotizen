package de.sprachnotizen.app.transcribe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class NoteActionParserTest {

    // Aufnahme: Montag, 14.12.2026, 08:00
    private val rec = LocalDateTime.of(2026, 12, 14, 8, 0)
    private fun ev(s: String) = NoteActionParser.parseEvent(s, rec)
    private fun at(d: Int, m: Int, h: Int, min: Int = 0, y: Int = 2026) = LocalDateTime.of(y, m, d, h, min)

    @Test fun einkaufListe() {
        val items = NoteActionParser.parseShoppingList("Milch, Brot und noch zwei Gurken sowie bitte Käse.")
        assertEquals(listOf("Milch", "Brot", "Zwei Gurken", "Käse"), items.map { it.text })
    }

    @Test fun einkaufStichwortUndDoppelte() {
        val items = NoteActionParser.parseShoppingList("Einkaufsliste: Eier, eier; außerdem Butter")
        assertEquals(listOf("Eier", "Butter"), items.map { it.text })
        assertTrue(NoteActionParser.parseShoppingList("  .").isEmpty())
    }

    @Test fun datumOhneJahr() {
        val e = ev("Zahnarzt am 15.12. um 10 Uhr")
        assertEquals(at(15, 12, 10), e.start)
        assertTrue(e.hasTime)
        assertEquals("Zahnarzt", e.title)
    }

    /** Whisper lässt zwischen Datum und Uhrzeit gern das Komma weg */
    @Test fun uhrzeitDirektNachDemDatum() {
        assertEquals(at(23, 12, 16), ev("23.12.16 Uhr, MRT.").start)
        assertEquals("MRT", ev("23.12.16 Uhr, MRT.").title)
        val e = ev("23.12.11 Uhr beim Orthopäden.")
        assertEquals(at(23, 12, 11), e.start)
        assertTrue(e.hasTime)
        assertEquals(at(23, 12, 9), ev("MRT am 23.12.9 Uhr").start)
        assertEquals(at(23, 12, 16, 30), ev("MRT am 23.12.16:30 Uhr").start)
        assertEquals(at(23, 12, 16, 30), ev("MRT am 23.12.16.30 Uhr").start)
        // Echte Jahreszahlen bleiben Jahreszahlen
        assertEquals(at(23, 12, 16, y = 2027), ev("MRT am 23.12.27 um 16 Uhr").start)
        assertEquals(at(23, 12, 16, y = 2027), ev("MRT am 23.12.2027 16 Uhr").start)
        assertEquals(LocalDate.of(2027, 12, 23), ev("MRT am 23.12.27.").start.toLocalDate())
    }

    @Test fun datumVergangenGiltNaechstesJahr() {
        assertEquals(LocalDate.of(2027, 1, 3), ev("Steuer am 3.1.").start.toLocalDate())
        assertEquals(LocalDate.of(2027, 12, 1), ev("Steuer am 1.12.").start.toLocalDate())
    }

    @Test fun datumMitMonatsnamen() {
        val e = ev("Geburtstag Oma am 20. Dezember")
        assertEquals(LocalDate.of(2026, 12, 20), e.start.toLocalDate())
        assertFalse(e.hasTime)
        assertEquals("Geburtstag Oma", e.title)
    }

    @Test fun uhrzeitMitPunkt() {
        assertEquals(LocalTime.of(14, 30), ev("Meeting morgen um 14.30 Uhr").start.toLocalTime())
        assertEquals(at(15, 12, 14, 30), ev("Meeting morgen um 14:30").start)
        assertEquals(LocalTime.of(14, 30), ev("Meeting um 14 Uhr 30").start.toLocalTime())
    }

    @Test fun heuteMorgenBleibtHeute() {
        val e = ev("heute Morgen Bericht abgeben")
        assertEquals(rec.toLocalDate(), e.start.toLocalDate())
        assertEquals("Bericht abgeben", e.title)
    }

    @Test fun morgenAbAufnahme() {
        assertEquals(LocalDate.of(2026, 12, 15), ev("morgen Paket abholen").start.toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 15), ev("Morgen Paket abholen").start.toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 16), ev("übermorgen Paket abholen").start.toLocalDate())
    }

    @Test fun wochentagUndRelativ() {
        assertEquals(LocalDate.of(2026, 12, 18), ev("Freitag Team-Essen").start.toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 21), ev("am Montag Abgabe").start.toLocalDate())  // heute Montag -> nächste Woche
        assertEquals(LocalDate.of(2026, 12, 28), ev("in zwei Wochen Rückruf").start.toLocalDate())
        assertEquals(at(14, 12, 10), ev("in zwei Stunden Herd prüfen").start)
    }

    @Test fun nachmittagsUndZahlwort() {
        assertEquals(LocalTime.of(15, 0), ev("Friseur morgen um drei Uhr nachmittags").start.toLocalTime())
        assertEquals(LocalTime.of(19, 0), ev("Kino heute Abend um 7 Uhr").start.toLocalTime())
    }

    @Test fun wochentagMitDatum() {
        val e = ev("Termin: Montag, den 21.12. um 9 Uhr Werkstatt")
        assertEquals(at(21, 12, 9), e.start)
        assertEquals("Werkstatt", e.title)
    }

    @Test fun ohneAngabenHeuteGanztaegig() {
        val e = ev("Mama anrufen")
        assertEquals(rec.toLocalDate(), e.start.toLocalDate())
        assertFalse(e.hasTime)
        assertEquals("Mama anrufen", e.title)
        assertEquals("Mo 14.12. ganztägig", NoteActionParser.label(e))
    }

    @Test fun beschriftung() {
        assertEquals("Di 15.12. 14:30", NoteActionParser.label(ev("Meeting morgen um 14:30")))
    }
}
