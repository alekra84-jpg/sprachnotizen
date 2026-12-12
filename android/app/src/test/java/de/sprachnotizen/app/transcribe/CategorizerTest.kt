package de.sprachnotizen.app.transcribe

import org.junit.Assert.assertEquals
import org.junit.Test

/** Typische Whisper-Ausgaben (mit Satzzeichen nach dem Schlüsselwort, Groß/klein gemischt). */
class CategorizerTest {
    private fun check(input: String, cat: String, text: String) {
        val r = Categorizer.categorize(input)
        assertEquals("Kategorie für „$input“", cat, r.category)
        assertEquals("Text für „$input“", text, r.text)
    }

    @Test fun idea() {
        check("Idee. Morgen früh die Lieferung prüfen.", "Idee", "Morgen früh die Lieferung prüfen.")
        check(" Idee: neue Verpackung testen.", "Idee", "Neue Verpackung testen.")
        check("idee, man könnte die Tour teilen.", "Idee", "Man könnte die Tour teilen.")
    }

    @Test fun task() {
        check("Todo: Reifen wechseln.", "Aufgabe", "Reifen wechseln.")
        check("To do. Rechnung schreiben.", "Aufgabe", "Rechnung schreiben.")
        check("To-do, Fahrer anrufen.", "Aufgabe", "Fahrer anrufen.")
        check("Erledigen: Paket abholen.", "Aufgabe", "Paket abholen.")
        check("Aufgabe – Ölwechsel planen.", "Aufgabe", "Ölwechsel planen.")
    }

    @Test fun shopping() {
        check("Einkaufen: Milch, Brot und Eier.", "Einkauf", "Milch, Brot und Eier.")
        check("Einkaufsliste. Kaffee.", "Einkauf", "Kaffee.")
    }

    @Test fun appointment() {
        check("Termin am Dienstag um 10 Uhr beim Zahnarzt.", "Termin", "Am Dienstag um 10 Uhr beim Zahnarzt.")
    }

    @Test fun reminderAndNote() {
        check("Erinnerung: Mama anrufen.", "Erinnerung", "Mama anrufen.")
        check("Hani, bitte Brot mitbringen.", "Hani", "Bitte Brot mitbringen.")
        check("Ide, wir testen, ob alles funktioniert.", "Idee", "Wir testen, ob alles funktioniert.")
        check("Hanni: Termin beim Zahnarzt.", "Hani", "Termin beim Zahnarzt.")
        check("Honey. Wir brauchen Milch.", "Hani", "Wir brauchen Milch.")
        check("Erinnere mich, morgen den Müll rauszustellen.", "Erinnerung", "Morgen den Müll rauszustellen.")
        check("Eine Erinnerung. Reifen ab Oktober.", "Erinnerung", "Reifen ab Oktober.")
        check("Notiz. Kundennummer 4711.", "Notiz", "Kundennummer 4711.")
        check("Die Notiz: Code für das Tor ist 1234.", "Notiz", "Code für das Tor ist 1234.")
        check("Notizen durchsehen.", "Sonstiges", "Notizen durchsehen.")      // „Notizen“ ist nicht „Notiz“
        check("Erinnern wir uns an früher.", "Sonstiges", "Erinnern wir uns an früher.")
    }

    @Test fun other() {
        check("Morgen früh die Lieferung prüfen.", "Sonstiges", "Morgen früh die Lieferung prüfen.")
        check("Ideen sammeln für das Fest.", "Sonstiges", "Ideen sammeln für das Fest.")    // „Ideen“ ist nicht „Idee“
        check("Termine abstimmen.", "Sonstiges", "Termine abstimmen.")
        check("(nichts erkannt)", "", "(nichts erkannt)")       // Stille bekommt keine Kategorie
        check("Die Lieferung kommt morgen.", "Sonstiges", "Die Lieferung kommt morgen.")
        check("Dienstag Termin beim Arzt.", "Sonstiges", "Dienstag Termin beim Arzt.")
        check("", "Sonstiges", "")
    }

    @Test fun articlesAndFillersBeforeKeyword() {
        check("Die Idee, wir bauen ein zweites Lager.", "Idee", "Wir bauen ein zweites Lager.")
        check("Eine neue Aufgabe: Fahrer einweisen.", "Aufgabe", "Fahrer einweisen.")
        check("Also, Termin am Freitag.", "Termin", "Am Freitag.")
        check("Äh, einkaufen Butter.", "Einkauf", "Butter.")
    }

    @Test fun keywordOnlyKeepsText() {
        check("Idee.", "Idee", "Idee.")
    }

    @Test
    fun arbeitNurVierKategorien() {
        fun w(input: String) = Categorizer.categorize(input, "work")
        assertEquals("Wichtig", w("Wichtig: Angebot bis Freitag.").category)
        assertEquals("Angebot bis Freitag.", w("Wichtig: Angebot bis Freitag.").text)
        assertEquals("Termin", w("Termin Montag 10 Uhr mit Herrn Maier.").category)
        assertEquals("Idee", w("Ide, Ablauf vereinfachen.").category)
        // Ohne (Arbeits-)Schlüsselwort: Aufgabe, Text unverändert
        assertEquals("Aufgabe", w("Server neu starten.").category)
        assertEquals("Aufgabe", w("Einkauf: Toner bestellen.").category)
        assertEquals("Einkauf: Toner bestellen.", w("Einkauf: Toner bestellen.").text)
        assertEquals("Aufgabe", w("Hani, bitte anrufen.").category)
        // Privat: Wichtig gibt es auch, sonst wie bisher
        assertEquals("Wichtig", Categorizer.categorize("Wichtig. Pass verlängern.", "private").category)
        assertEquals("Sonstiges", Categorizer.categorize("Server neu starten.", "private").category)
    }
}
