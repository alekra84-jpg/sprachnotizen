package de.sprachnotizen.app.organizer

import android.content.Context
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.widget.OrganizerWidgets

/** Gemeinsamer Zugang für Oberfläche, Übernahme und Erinnerungen. */
class Organizer private constructor(ctx: Context) {
    private val db = OrganizerDb(ctx)
    private val sqlCalendar = SqliteCalendarRepository(db, changed = { Reminders.replanAsync(ctx); OrganizerWidgets.refreshAsync(ctx) })
    private val sqlShopping = SqliteShoppingRepository(db, changed = { OrganizerWidgets.refreshAsync(ctx) })
    val calendar: CalendarRepository = sqlCalendar
    val shopping: ShoppingRepository = sqlShopping
    val sync: SyncPayloadProvider = SqliteSyncPayloadProvider(db, sqlCalendar, sqlShopping)
    val importer = NoteImporter(db, calendar, shopping)

    companion object {
        @Volatile private var instance: Organizer? = null
        fun get(ctx: Context): Organizer = instance ?: synchronized(this) {
            instance ?: Organizer(ctx.applicationContext).also { instance = it }
        }

        /** Nur im Profil Privat und nur, wenn in den Einstellungen nicht abgeschaltet */
        fun enabled(prefs: Prefs) = prefs.isPrivate && prefs.organizer
    }
}
