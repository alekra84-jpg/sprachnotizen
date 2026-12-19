package de.sprachnotizen.app.organizer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * Datenbank am Gerät, nur im Speicher – die echten Einträge bleiben unberührt.
 * Nicht mit connectedAndroidTest starten: das deinstalliert danach die App samt Notizen.
 */
@RunWith(AndroidJUnit4::class)
class OrganizerDbTest {
    private val db = OrganizerDb(InstrumentationRegistry.getInstrumentation().targetContext, null)
    private var clock = 1_000_000L
    private val calendar = SqliteCalendarRepository(db, { clock })
    private val shopping = SqliteShoppingRepository(db, { clock })
    private val importer = NoteImporter(db, calendar, shopping)
    private fun active() = db.items("deleted = 0")

    @Test fun einkaufUebernehmenAbhakenAufraeumen() {
        assertTrue(importer.import("n1", "Einkauf", "Milch, Brot und zwei Gurken", 0))
        assertFalse(importer.import("n1", "Einkauf", "Milch, Eier", 0))
        assertEquals(1, shopping.addLabels(listOf("milch", "Eier")))
        assertEquals(4, active().size)
        val milk = active().first { it.label == "Milch" }
        assertEquals("n1", milk.sourceNoteId)
        shopping.setChecked(milk.syncId, true)
        clock += ShoppingRules.KEEP_CHECKED_MS - 1
        shopping.clearChecked()
        assertEquals(4, active().size)
        clock += 1
        shopping.clearChecked()
        assertEquals(3, active().size)
        assertEquals(1, db.items("deleted = 1 AND deleted_at = $clock").size)
    }

    @Test fun korrekturWirdGemerkt() {
        shopping.addLabels(listOf("Brot"))
        val b = active().single()
        shopping.setCategory(b.syncId, ShoppingCategory.TK)
        shopping.softDeleteItem(b.syncId)
        shopping.addLabels(listOf("Zwei Brot"))
        assertEquals(ShoppingCategory.TK, active().single().category)
    }

    @Test fun abteilungBeimEingebenGilt() {
        shopping.addLabels(listOf("Chunks"))
        assertEquals(ShoppingCategory.SONSTIGES, active().single().category)
        assertEquals(0, shopping.addLabels(listOf("Chunks"), category = ShoppingCategory.KUEHLUNG))
        assertEquals(ShoppingCategory.KUEHLUNG, active().single().category)
        importer.import("n9", "Einkauf", "Vegane Chunks", 0)
        assertEquals(2, active().count { it.category == ShoppingCategory.KUEHLUNG })
    }

    /** Datenbanken aus 0.9.0 (Version 1) und 0.10.0 (Version 2) öffnen: Einträge bleiben erhalten */
    @Test fun aktualisierungVonVersion1() = upgradeFrom(1) {}
    @Test fun aktualisierungVonVersion2() = upgradeFrom(2) { it.execSQL("CREATE TABLE alexa_links (sync_id TEXT PRIMARY KEY)") }

    private fun upgradeFrom(version: Int, prepare: (android.database.sqlite.SQLiteDatabase) -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "organizer-test.db"
        ctx.deleteDatabase(name)
        try {
            OrganizerDb(ctx, name).use { d ->
                SqliteShoppingRepository(d, { clock }).addLabels(listOf("Milch"))
                prepare(d.writableDatabase)
                d.writableDatabase.version = version
            }
            OrganizerDb(ctx, name).use { d ->
                assertEquals(listOf("Milch"), d.items("deleted = 0").map { it.label })
                assertEquals(3, d.readableDatabase.version)
                d.readableDatabase.rawQuery("SELECT 1 FROM sqlite_master WHERE name = 'alexa_links'", null).use { assertEquals(0, it.count) }
            }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun entwurfVerwerfenKommtNichtWieder() {
        assertTrue(importer.import("n2", "Termin", "Zahnarzt am 24.12. um 10 Uhr", clock / 1000))
        val e = calendar.activeEvents().single()
        assertEquals(EventStatus.PENDING, e.status)
        calendar.upsertEvent(e.copy(status = EventStatus.CONFIRMED, reminderMinutesBefore = 60))
        assertEquals(60L, calendar.activeEvents().single().reminderMinutesBefore)
        calendar.softDeleteEvent(e.syncId)
        assertFalse(importer.import("n2", "Termin", "Zahnarzt am 24.12. um 10 Uhr", clock / 1000))
        assertTrue(calendar.activeEvents().isEmpty())
    }

    @Test fun abgleichUebernimmtNurNeueres() {
        val sync = SqliteSyncPayloadProvider(db, calendar, shopping)
        shopping.addLabels(listOf("Milch"))
        calendar.upsertEvent(CalendarEvent("Ski", EventCategory.URLAUB, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 5)))
        val out = sync.export()
        assertEquals(0, sync.import(out))
        assertEquals(1, sync.import(SyncPayload(items = out.items.map { it.copy(deleted = true, updatedAt = clock + 1) })))
        assertTrue(active().isEmpty())
        assertEquals(1, sync.export(clock).items.size)
        assertEquals(0, sync.export(clock).events.size)
    }
}
