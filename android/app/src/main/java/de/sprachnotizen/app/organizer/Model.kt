package de.sprachnotizen.app.organizer

import java.time.LocalDate
import java.util.UUID

/*
 * Kalender und Einkaufskiste (App 0.8.0, nur Profil Privat). Dieses Paket kennt weder Rekorder noch Whisper;
 * die Verbindung zu den Notizen läuft nur über sourceNoteId und NoteImporter.
 */

enum class EventCategory(val label: String) {
    GEBURTSTAG("Geburtstag"), URLAUB("Urlaub"), JAHRESTAG("Jahrestag"), TERMIN("Termin");

    val allDay get() = this != TERMIN
    /** Wiederholt sich jedes Jahr am selben Tag */
    val yearly get() = this == GEBURTSTAG || this == JAHRESTAG
}

/** PENDING = Entwurf aus einer Notiz, erinnert erst nach dem Bestätigen. */
enum class EventStatus { PENDING, CONFIRMED, DONE }

data class CalendarEvent(
    val title: String,
    val category: EventCategory,
    val startDate: LocalDate,
    val endDate: LocalDate = startDate,
    val startTimeMillis: Long? = null,
    val endTimeMillis: Long? = null,
    val isAllDay: Boolean = category.allDay,
    val reminderMinutesBefore: Long? = null,
    val sourceNoteId: String? = null,
    val status: EventStatus = EventStatus.CONFIRMED,
    val id: Long = 0,
    val syncId: String = UUID.randomUUID().toString(),
    val updatedAt: Long = 0,
    val deleted: Boolean = false,
    val deletedAtMillis: Long? = null,
)

/** Reihenfolge = Weg durch den Supermarkt, Tiefkühlware zuletzt. */
enum class ShoppingCategory(val label: String) {
    OBST("Obst"), GEMUESE("Gemüse"), NUDELN_REIS("Nudeln, Reis, Trockenwaren"), KONSERVEN("Konserven"),
    GETRAENKE("Getränke"), KUEHLUNG("Kühlung"), TK("Tiefkühl"), SONSTIGES("Sonstiges")
}

data class ShoppingItem(
    val label: String,
    val category: ShoppingCategory,
    val checked: Boolean = false,
    val checkedAtMillis: Long? = null,
    val sourceNoteId: String? = null,
    val createdAt: Long = 0,
    val id: Long = 0,
    val syncId: String = UUID.randomUUID().toString(),
    val updatedAt: Long = 0,
    val deleted: Boolean = false,
    val deletedAtMillis: Long? = null,
)

/** Neuer Änderungszeitpunkt: jetzt, aber immer später als der vorige (auch wenn die Uhr zurückgestellt wurde). */
fun stamp(previous: Long, now: Long) = maxOf(now, previous + 1)
