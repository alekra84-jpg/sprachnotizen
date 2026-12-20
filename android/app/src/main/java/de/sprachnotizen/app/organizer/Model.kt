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
    OBST("Obst"), GEMUESE("Gemüse"), NUDELN_REIS("Nudeln, Reis, Trockenwaren"), GEWUERZE("Gewürze"), OELE("Öle"),
    KONSERVEN("Konserven"), KAFFEE_TEE("Kaffee/Tee"), GETRAENKE("Getränke"), DROGERIE("Drogerie"),
    TIERBEDARF("Tierbedarf"), KUEHLUNG("Kühlung"), TK("Tiefkühl"), SONSTIGES("Sonstiges")
}

/** Geschäfte der Kiste, in der Reihenfolge der Reiter */
enum class Store(val label: String) {
    ALDI("Aldi"), KAUFLAND("Kaufland"), ROSSMANN("Rossmann"), REWE("Rewe"), KONSUM("Konsum"), DM("DM"),
    LIDL("Lidl"), GOASIA("GoAsia"), PENNY("Penny");

    companion object {
        /** In der Datenbank durch Komma getrennt; ein einzelner Name (App 0.11.0) passt ebenso */
        fun parse(s: String?): Set<Store> = s.orEmpty().split(',').filter { it.isNotEmpty() }.map(::valueOf).toSet()
        fun format(stores: Set<Store>): String? = stores.sorted().joinToString(",") { it.name }.ifEmpty { null }
    }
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
    /** Geschäfte, in denen es das gibt; leer = noch nicht zugeordnet. Einmal abgehakt ist überall erledigt. */
    val stores: Set<Store> = emptySet(),
)

/** Neuer Änderungszeitpunkt: jetzt, aber immer später als der vorige (auch wenn die Uhr zurückgestellt wurde). */
fun stamp(previous: Long, now: Long) = maxOf(now, previous + 1)
