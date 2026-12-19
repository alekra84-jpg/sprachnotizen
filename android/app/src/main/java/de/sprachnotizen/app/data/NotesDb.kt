package de.sprachnotizen.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Verarbeitungsstand einer Notiz (Phase 4). */
object NoteStatus {
    const val WAITING = "WARTET"            // Audio auf dem Handy, Umwandlung steht aus
    const val WORKING = "IN_ARBEIT"         // Whisper läuft gerade
    const val DONE = "FERTIG"               // Text liegt vor, noch nicht beim Rekorder
    const val SENT = "ZURUECKGESENDET"      // Rekorder hat den Text bestätigt
    const val FAILED = "FEHLER"             // z. B. falsches Audioformat; Audio bleibt erhalten

    fun hasText(s: String) = s == DONE || s == SENT
}

/**
 * Notizen auf dem Handy. id = Notiz-ID des Rekorders (recorderNoteId), created = Aufnahmezeit (recordedAt).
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
    val error: String = "",
    val computeMs: Long = 0,    // reine Whisper-Rechenzeit
)

class NotesDb private constructor(context: Context) : SQLiteOpenHelper(context, "notes.db", null, 5) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE notes (
                id TEXT PRIMARY KEY, created INTEGER NOT NULL, duration_ms INTEGER NOT NULL,
                profile TEXT NOT NULL, status TEXT NOT NULL, category TEXT NOT NULL DEFAULT '',
                text TEXT NOT NULL DEFAULT '', source TEXT NOT NULL, audio_path TEXT,
                read INTEGER NOT NULL DEFAULT 0, updated INTEGER NOT NULL,
                error TEXT NOT NULL DEFAULT '', compute_ms INTEGER NOT NULL DEFAULT 0,
                edited INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX notes_created ON notes(created DESC)")
        createDeletions(db)
        createChecks(db)
    }

    /** Abgehakte Einträge von Einkaufslisten (0.7.9), nur am Handy */
    private fun createChecks(db: SQLiteDatabase) =
        db.execSQL("CREATE TABLE IF NOT EXISTS checks (note_id TEXT NOT NULL, item TEXT NOT NULL, PRIMARY KEY (note_id, item))")

    /** Am Handy gelöscht, Rekorder muss noch nachziehen (DELETE beim nächsten Abgleich) */
    private fun createDeletions(db: SQLiteDatabase) =
        db.execSQL("CREATE TABLE IF NOT EXISTS deletions (id TEXT PRIMARY KEY, profile TEXT NOT NULL)")

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Phase 3 -> 4: Statuswerte umbenennen, Fehlertext und Rechenzeit ergänzen
            db.execSQL("ALTER TABLE notes ADD COLUMN error TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE notes ADD COLUMN compute_ms INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE notes SET status = '${NoteStatus.WAITING}' WHERE status IN ('audio', 'transcribing')")
            db.execSQL("UPDATE notes SET status = '${NoteStatus.DONE}' WHERE status = 'done'")
        }
        if (oldVersion < 3) {
            // Am Handy bearbeitet, Änderung muss noch zum Rekorder (PUT_UPDATE, Phase 5)
            db.execSQL("ALTER TABLE notes ADD COLUMN edited INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 4) createDeletions(db)
        if (oldVersion < 5) createChecks(db)
    }

    fun upsert(n: Note) {
        val v = ContentValues().apply {
            put("id", n.id); put("created", n.created); put("duration_ms", n.durationMs)
            put("profile", n.profile); put("status", n.status); put("category", n.category)
            put("text", n.text); put("source", n.source); put("audio_path", n.audioPath)
            put("read", if (n.read) 1 else 0); put("updated", n.updated)
            put("error", n.error); put("compute_ms", n.computeMs)
        }
        writableDatabase.insertWithOnConflict("notes", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Löscht die Notiz am Handy (samt Audio). Stammt sie vom Rekorder, wird das Löschen dort
     * beim nächsten Abgleich nachgeholt.
     */
    fun delete(id: String) {
        val n = get(id) ?: return
        writableDatabase.beginTransaction()
        try {
            if (n.source == "recorder") writableDatabase.insertWithOnConflict(
                "deletions", null, ContentValues().apply { put("id", id); put("profile", n.profile) }, SQLiteDatabase.CONFLICT_REPLACE
            )
            writableDatabase.delete("notes", "id = ?", arrayOf(id))
            writableDatabase.delete("checks", "note_id = ?", arrayOf(id))
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        n.audioPath?.let { java.io.File(it).delete() }
    }

    /** Am Rekorder gelöscht: hier ebenfalls weg, ohne Rückmeldung an den Rekorder. */
    fun deleteFromRecorder(id: String): Boolean {
        val path = get(id)?.audioPath
        val gone = writableDatabase.delete("notes", "id = ?", arrayOf(id)) > 0
        writableDatabase.delete("deletions", "id = ?", arrayOf(id))
        writableDatabase.delete("checks", "note_id = ?", arrayOf(id))
        path?.let { java.io.File(it).delete() }
        return gone
    }

    fun checkedItems(id: String): Set<String> =
        readableDatabase.rawQuery("SELECT item FROM checks WHERE note_id = ?", arrayOf(id))
            .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    fun setChecked(id: String, item: String, on: Boolean) {
        if (on) writableDatabase.insertWithOnConflict("checks", null,
            ContentValues().apply { put("note_id", id); put("item", item) }, SQLiteDatabase.CONFLICT_IGNORE)
        else writableDatabase.delete("checks", "note_id = ? AND item = ?", arrayOf(id, item))
    }

    fun pendingDeletions(profile: String): List<String> =
        readableDatabase.rawQuery("SELECT id FROM deletions WHERE profile = ?", arrayOf(profile))
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    fun deletionSent(id: String) { writableDatabase.delete("deletions", "id = ?", arrayOf(id)) }

    /** Gesendete Texte, die danach am Handy geändert wurden (PUT_UPDATE). */
    fun unsentUpdates(profile: String): List<Note> =
        query("WHERE profile = ? AND status = ? AND edited = 1 ORDER BY created ASC", arrayOf(profile, NoteStatus.SENT))

    fun updateSent(id: String) = writableDatabase.execSQL("UPDATE notes SET edited = 0 WHERE id = ?", arrayOf(id))

    fun exists(id: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM notes WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }

    fun get(id: String): Note? = query("WHERE id = ?", arrayOf(id)).firstOrNull()

    fun all(profile: String): List<Note> = query("WHERE profile = ? ORDER BY created DESC", arrayOf(profile))

    /** Älteste wartende Notiz (gleich welches Profil). */
    fun nextWaiting(): Note? = query("WHERE status = ? ORDER BY created ASC LIMIT 1", arrayOf(NoteStatus.WAITING)).firstOrNull()

    fun count(vararg status: String): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM notes WHERE status IN (${status.joinToString(",") { "?" }})", status.map { it }.toTypedArray()
        ).use { it.moveToFirst(); it.getInt(0) }

    /** Fertige Texte des Profils, die noch an den Rekorder müssen (Warteschlange für PUT_TEXT). */
    fun unsent(profile: String): List<Note> =
        query("WHERE profile = ? AND status = ? AND source = 'recorder' ORDER BY created ASC", arrayOf(profile, NoteStatus.DONE))

    fun setStatus(id: String, status: String, error: String = "") = update(id, ContentValues().apply {
        put("status", status); put("error", error)
    })

    fun setText(id: String, text: String, category: String, computeMs: Long) = update(id, ContentValues().apply {
        put("status", NoteStatus.DONE); put("text", text); put("category", category)
        put("compute_ms", computeMs); put("error", "")
    })

    /** Kategorie neu bestimmen (nach verbesserter Erkennung): nur Notizen mit „Sonstiges“ oder ohne Kategorie. */
    fun recategorize(f: (Note) -> Pair<String, String>): Int {
        var n = 0
        for (note in query("WHERE status IN (?, ?) AND category IN ('Sonstiges', '')", arrayOf(NoteStatus.DONE, NoteStatus.SENT))) {
            val (cat, text) = f(note)
            if (cat != note.category || text != note.text) {
                update(note.id, ContentValues().apply {
                    put("category", cat); put("text", text)
                    if (note.status == NoteStatus.SENT) put("edited", 1)   // Rekorder bekommt die neue Fassung (PUT_UPDATE)
                }); n++
            }
        }
        return n
    }

    /**
     * Text/Kategorie am Handy geändert. Noch nicht gesendete Texte gehen mit PUT_TEXT in neuer Fassung;
     * schon gesendete werden für PUT_UPDATE vorgemerkt.
     */
    fun edit(id: String, text: String, category: String) = update(id, ContentValues().apply {
        put("text", text); put("category", category)
        if (this@NotesDb.get(id)?.status == NoteStatus.SENT) put("edited", 1)
    })

    /** Nach Absturz/Neustart: halb bearbeitete Notizen wieder einreihen. */
    fun resetWorking() = writableDatabase.execSQL(
        "UPDATE notes SET status = ? WHERE status = ?", arrayOf(NoteStatus.WAITING, NoteStatus.WORKING)
    )

    /** Rekorder hat den Text bestätigt: Status setzen, WAV-Kopie löschen. */
    fun markSent(id: String) {
        get(id)?.audioPath?.let { java.io.File(it).delete() }
        update(id, ContentValues().apply { put("status", NoteStatus.SENT); putNull("audio_path") })
    }

    private fun update(id: String, v: ContentValues) {
        v.put("updated", System.currentTimeMillis())
        writableDatabase.update("notes", v, "id = ?", arrayOf(id))
    }

    private fun query(where: String, args: Array<String>): List<Note> =
        readableDatabase.rawQuery(
            "SELECT id, created, duration_ms, profile, status, category, text, source, audio_path, read, updated, error, compute_ms " +
                "FROM notes $where", args
        ).use { c -> buildList { while (c.moveToNext()) add(c.toNote()) } }

    private fun Cursor.toNote() = Note(
        getString(0), getLong(1), getLong(2), getString(3), getString(4), getString(5), getString(6), getString(7),
        getString(8), getInt(9) != 0, getLong(10), getString(11), getLong(12)
    )

    companion object {
        @Volatile private var instance: NotesDb? = null
        /** Eine gemeinsame Instanz für Oberfläche, Abgleich und Umwandlung. */
        fun get(ctx: Context): NotesDb = instance ?: synchronized(this) {
            instance ?: NotesDb(ctx.applicationContext).also { instance = it }
        }
    }
}
