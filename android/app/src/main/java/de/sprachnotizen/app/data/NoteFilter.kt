package de.sprachnotizen.app.data

/** Filter der Notizliste: Kategorie (null = alle) und Suchtext (Groß/klein egal, alle Wörter müssen vorkommen). */
object NoteFilter {
    fun apply(notes: List<Note>, category: String?, query: String): List<Note> {
        val words = query.trim().lowercase().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        return notes.filter { n ->
            (category == null || n.category == category) &&
                words.all { w -> n.text.lowercase().contains(w) }
        }
    }
}
