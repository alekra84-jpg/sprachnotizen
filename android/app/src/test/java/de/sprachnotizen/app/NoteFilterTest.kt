package de.sprachnotizen.app

import de.sprachnotizen.app.data.Note
import de.sprachnotizen.app.data.NoteFilter
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteFilterTest {
    private fun n(id: String, cat: String, text: String) = Note(id, 0, 0, "private", "FERTIG", cat, text)
    private val notes = listOf(
        n("1", "Idee", "Zweites Lager in Hamburg bauen."),
        n("2", "Einkauf", "Milch, Brot und Eier."),
        n("3", "Aufgabe", "Fahrer in Hamburg anrufen."),
        n("4", "", "(nichts erkannt)"),
    )
    private fun ids(cat: String?, q: String) = NoteFilter.apply(notes, cat, q).map { it.id }

    @Test fun all() = assertEquals(listOf("1", "2", "3", "4"), ids(null, ""))
    @Test fun byCategory() = assertEquals(listOf("2"), ids("Einkauf", ""))
    @Test fun searchIgnoresCase() = assertEquals(listOf("1", "3"), ids(null, "hamburg"))
    @Test fun searchAllWords() = assertEquals(listOf("3"), ids(null, "  Hamburg   fahrer "))
    @Test fun categoryAndSearch() = assertEquals(listOf("1"), ids("Idee", "Hamburg"))
    @Test fun nothingFound() = assertEquals(emptyList<String>(), ids("Termin", ""))
}
