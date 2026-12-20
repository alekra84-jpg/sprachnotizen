package de.sprachnotizen.app.organizer

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate

/** Eigene Datei, getrennt von den Notizen (notes.db). [name] null = nur im Speicher (Tests). */
class OrganizerDb(ctx: Context, name: String? = "organizer.db") : SQLiteOpenHelper(ctx, name, null, 4) {

    override fun onCreate(db: SQLiteDatabase) {
        val sync = "id INTEGER PRIMARY KEY AUTOINCREMENT, sync_id TEXT NOT NULL UNIQUE, updated_at INTEGER NOT NULL, " +
            "deleted INTEGER NOT NULL DEFAULT 0, deleted_at INTEGER, source_note_id TEXT"
        db.execSQL("CREATE TABLE events ($sync, title TEXT NOT NULL, category TEXT NOT NULL, all_day INTEGER NOT NULL, " +
            "start_date INTEGER NOT NULL, end_date INTEGER NOT NULL, start_ms INTEGER, end_ms INTEGER, " +
            "reminder_min INTEGER, status TEXT NOT NULL)")
        db.execSQL("CREATE TABLE shopping_items ($sync, label TEXT NOT NULL, category TEXT NOT NULL, " +
            "checked INTEGER NOT NULL DEFAULT 0, checked_at INTEGER, created_at INTEGER NOT NULL, store TEXT)")
        db.execSQL("CREATE TABLE shopping_category_overrides (label TEXT PRIMARY KEY, category TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        // Schon übernommene Notizen: Verworfenes und Neu-Umgewandeltes kommt nicht noch einmal
        db.execSQL("CREATE TABLE imported_notes (note_id TEXT PRIMARY KEY)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 2 gab es nur in App 0.10.0 (Alexa-Abgleich, wieder entfernt)
        db.execSQL("DROP TABLE IF EXISTS alexa_links")
        if (oldVersion < 4) db.execSQL("ALTER TABLE shopping_items ADD COLUMN store TEXT")   // App 0.11.0: Geschäfte
    }

    fun <T> transaction(f: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val r = f()
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }

    fun isImported(noteId: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM imported_notes WHERE note_id = ?", arrayOf(noteId)).use { it.moveToFirst() }

    fun markImported(noteId: String) {
        writableDatabase.insertWithOnConflict("imported_notes", null,
            ContentValues().apply { put("note_id", noteId) }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    // ---------- Einträge lesen und schreiben ----------

    fun events(where: String, vararg args: String): List<CalendarEvent> =
        readableDatabase.rawQuery("SELECT * FROM events WHERE $where", args).use { c ->
            buildList {
                while (c.moveToNext()) add(CalendarEvent(
                    id = c.long("id"), syncId = c.str("sync_id"), updatedAt = c.long("updated_at"),
                    deleted = c.long("deleted") != 0L, deletedAtMillis = c.longOrNull("deleted_at"),
                    sourceNoteId = c.strOrNull("source_note_id"), title = c.str("title"),
                    category = EventCategory.valueOf(c.str("category")), isAllDay = c.long("all_day") != 0L,
                    startDate = LocalDate.ofEpochDay(c.long("start_date")), endDate = LocalDate.ofEpochDay(c.long("end_date")),
                    startTimeMillis = c.longOrNull("start_ms"), endTimeMillis = c.longOrNull("end_ms"),
                    reminderMinutesBefore = c.longOrNull("reminder_min"), status = EventStatus.valueOf(c.str("status")),
                ))
            }
        }

    fun save(e: CalendarEvent) = save("events", e.syncId, ContentValues().apply {
        put("updated_at", e.updatedAt); put("deleted", e.deleted); put("deleted_at", e.deletedAtMillis)
        put("source_note_id", e.sourceNoteId); put("title", e.title); put("category", e.category.name)
        put("all_day", e.isAllDay); put("start_date", e.startDate.toEpochDay()); put("end_date", e.endDate.toEpochDay())
        put("start_ms", e.startTimeMillis); put("end_ms", e.endTimeMillis)
        put("reminder_min", e.reminderMinutesBefore); put("status", e.status.name)
    })

    fun items(where: String, vararg args: String): List<ShoppingItem> =
        readableDatabase.rawQuery("SELECT * FROM shopping_items WHERE $where", args).use { c ->
            buildList {
                while (c.moveToNext()) add(ShoppingItem(
                    id = c.long("id"), syncId = c.str("sync_id"), updatedAt = c.long("updated_at"),
                    deleted = c.long("deleted") != 0L, deletedAtMillis = c.longOrNull("deleted_at"),
                    sourceNoteId = c.strOrNull("source_note_id"), label = c.str("label"),
                    category = ShoppingCategory.valueOf(c.str("category")), checked = c.long("checked") != 0L,
                    checkedAtMillis = c.longOrNull("checked_at"), createdAt = c.long("created_at"),
                    stores = Store.parse(c.strOrNull("store")),
                ))
            }
        }

    fun save(i: ShoppingItem) = save("shopping_items", i.syncId, ContentValues().apply {
        put("updated_at", i.updatedAt); put("deleted", i.deleted); put("deleted_at", i.deletedAtMillis)
        put("source_note_id", i.sourceNoteId); put("label", i.label); put("category", i.category.name)
        put("checked", i.checked); put("checked_at", i.checkedAtMillis); put("created_at", i.createdAt)
        put("store", Store.format(i.stores))
    })

    private fun save(table: String, syncId: String, v: ContentValues) {
        if (writableDatabase.update(table, v, "sync_id = ?", arrayOf(syncId)) > 0) return
        v.put("sync_id", syncId)
        writableDatabase.insertOrThrow(table, null, v)
    }

    fun override(key: String): ShoppingCategory? =
        readableDatabase.rawQuery("SELECT category FROM shopping_category_overrides WHERE label = ?", arrayOf(key))
            .use { if (it.moveToFirst()) ShoppingCategory.valueOf(it.getString(0)) else null }

    fun setOverride(key: String, category: ShoppingCategory, now: Long) {
        writableDatabase.insertWithOnConflict("shopping_category_overrides", null, ContentValues().apply {
            put("label", key); put("category", category.name); put("updated_at", now)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun Cursor.str(n: String): String = getString(getColumnIndexOrThrow(n))
    private fun Cursor.long(n: String): Long = getLong(getColumnIndexOrThrow(n))
    private fun Cursor.strOrNull(n: String): String? = getColumnIndexOrThrow(n).let { if (isNull(it)) null else getString(it) }
    private fun Cursor.longOrNull(n: String): Long? = getColumnIndexOrThrow(n).let { if (isNull(it)) null else getLong(it) }
}
