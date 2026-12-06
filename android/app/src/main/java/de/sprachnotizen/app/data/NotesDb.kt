package de.sprachnotizen.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Notizen auf dem Handy. Das Handy ist die führende Quelle (Phase 5: Änderungen gehen zum Rekorder).
 *
 * status: "audio"        – Aufnahme vom Rekorder geholt, Transkription steht aus (Phase 4)
 *         "transcribing" – wird gerade abgeschrieben
 *         "done"         – Text liegt vor
 * source: "recorder" | "phone"
 */
data class Note(
    val id: String,
    val created: Long,          // Unix-Zeit in Sekunden
    val durationMs: Long,
    val profile: String,        // "work" / "private"
    val status: String,
    val category: String = "",
    val text: String = "",
    val source: String = "recorder",
    val audioPath: String? = null,
    val read: Boolean = false,
    val updated: Long = System.currentTimeMillis(),
)

class NotesDb(context: Context) : SQLiteOpenHelper(context, "notes.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE notes (
                id TEXT PRIMARY KEY, created INTEGER NOT NULL, duration_ms INTEGER NOT NULL,
                profile TEXT NOT NULL, status TEXT NOT NULL, category TEXT NOT NULL DEFAULT '',
                text TEXT NOT NULL DEFAULT '', source TEXT NOT NULL, audio_path TEXT,
                read INTEGER NOT NULL DEFAULT 0, updated INTEGER NOT NULL)"""
        )
        db.execSQL("CREATE INDEX notes_created ON notes(created DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun upsert(n: Note) {
        val v = ContentValues().apply {
            put("id", n.id); put("created", n.created); put("duration_ms", n.durationMs)
            put("profile", n.profile); put("status", n.status); put("category", n.category)
            put("text", n.text); put("source", n.source); put("audio_path", n.audioPath)
            put("read", if (n.read) 1 else 0); put("updated", n.updated)
        }
        writableDatabase.insertWithOnConflict("notes", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Löscht die Notiz nur auf dem Handy (samt Audio). Der Rekorder behält seine Kopie (bis Phase 5). */
    fun delete(id: String) {
        val path = readableDatabase.rawQuery("SELECT audio_path FROM notes WHERE id = ?", arrayOf(id))
            .use { if (it.moveToFirst()) it.getString(0) else null }
        writableDatabase.delete("notes", "id = ?", arrayOf(id))
        path?.let { java.io.File(it).delete() }
    }

    fun exists(id: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM notes WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }

    fun all(profile: String): List<Note> =
        readableDatabase.rawQuery(
            "SELECT id, created, duration_ms, profile, status, category, text, source, audio_path, read, updated " +
                "FROM notes WHERE profile = ? ORDER BY created DESC", arrayOf(profile)
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    Note(
                        c.getString(0), c.getLong(1), c.getLong(2), c.getString(3), c.getString(4),
                        c.getString(5), c.getString(6), c.getString(7), c.getString(8), c.getInt(9) != 0, c.getLong(10)
                    )
                )
            }
        }
}
