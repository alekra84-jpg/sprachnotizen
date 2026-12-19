package de.sprachnotizen.app.organizer

import de.sprachnotizen.app.transcribe.Categorizer
import de.sprachnotizen.app.transcribe.NoteActionParser
import java.time.LocalDateTime
import java.time.ZoneId

/** Übernimmt Notizen aus Einkauf, Termin und Erinnerung – jede nur einmal. */
class NoteImporter(
    private val db: OrganizerDb,
    private val calendar: CalendarRepository,
    private val shopping: ShoppingRepository,
) {
    fun isImported(noteId: String) = db.isImported(noteId)

    /** Liefert true, wenn die Notiz übernommen wurde. */
    fun import(noteId: String, category: String, text: String, created: Long): Boolean = db.transaction {
        if (text.isBlank() || db.isImported(noteId)) return@transaction false
        when (category) {
            Categorizer.SHOPPING -> {
                val items = NoteActionParser.parseShoppingList(text)
                if (items.isEmpty()) return@transaction false
                shopping.addLabels(items.map { it.text }, noteId)
            }
            Categorizer.APPOINTMENT, Categorizer.REMINDER ->
                calendar.upsertEvent(draft(noteId, text, NoteActionParser.recordedAt(created), ZoneId.systemDefault()))
            else -> return@transaction false
        }
        db.markImported(noteId)
        true
    }

    companion object {
        private val BIRTHDAY = Regex("""(?<!\p{L})geburtstag(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val ANNIVERSARY = Regex("""(?<!\p{L})(?:jahrestag|hochzeitstag)(?!\p{L})""", RegexOption.IGNORE_CASE)

        /** Entwurf zum Bestätigen. Nennt der Text einen Geburtstag oder Jahrestag (ohne Uhrzeit), passt die Kategorie gleich. */
        fun draft(noteId: String, text: String, recorded: LocalDateTime, zone: ZoneId): CalendarEvent {
            val p = NoteActionParser.parseEvent(text, recorded)
            val cat = when {
                p.hasTime -> EventCategory.TERMIN
                BIRTHDAY.containsMatchIn(text) -> EventCategory.GEBURTSTAG
                ANNIVERSARY.containsMatchIn(text) -> EventCategory.JAHRESTAG
                else -> EventCategory.TERMIN
            }
            return EventRules.normalize(CalendarEvent(
                title = p.title, category = cat, startDate = p.start.toLocalDate(),
                startTimeMillis = EventRules.millis(p.start, zone), sourceNoteId = noteId, status = EventStatus.PENDING,
            ), zone)
        }
    }
}
