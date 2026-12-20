package de.sprachnotizen.app.organizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class OrganizerTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun ms(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0) = EventRules.millis(LocalDateTime.of(y, m, d, h, min), zone)
    private fun event(c: EventCategory, d: LocalDate, reminder: Long? = null, start: Long? = null) =
        EventRules.normalize(CalendarEvent("Test", c, d, startTimeMillis = start, reminderMinutesBefore = reminder), zone)

    // ---------- Einkauf ----------

    @Test fun doppelteNurGegenOffene() {
        val have = listOf(
            ShoppingItem("Milch", ShoppingCategory.GETRAENKE),
            ShoppingItem("Brot", ShoppingCategory.SONSTIGES, checked = true, checkedAtMillis = 1),
            ShoppingItem("Käse", ShoppingCategory.KUEHLUNG, deleted = true),
        )
        assertEquals(listOf("Brot", "Käse"), ShoppingRules.newLabels(have, listOf("MILCH", "Brot", " brot ", "Käse", "")))
    }

    @Test fun abteilungen() {
        val expected = mapOf(
            "Äpfel" to ShoppingCategory.OBST, "Erdbeeren" to ShoppingCategory.OBST, "Wassermelone" to ShoppingCategory.OBST,
            "Zwei Gurken" to ShoppingCategory.GEMUESE, "Spinat" to ShoppingCategory.GEMUESE,
            "Reis" to ShoppingCategory.NUDELN_REIS, "Haferflocken" to ShoppingCategory.NUDELN_REIS, "Olivenöl" to ShoppingCategory.OELE,
            "Dose Tomaten" to ShoppingCategory.KONSERVEN, "Passierte Tomaten" to ShoppingCategory.KONSERVEN,
            "Kichererbsen" to ShoppingCategory.KONSERVEN, "Mais" to ShoppingCategory.KONSERVEN, "Tomatenmark" to ShoppingCategory.KONSERVEN,
            "Apfelsaft" to ShoppingCategory.GETRAENKE, "Hafermilch" to ShoppingCategory.GETRAENKE, "Dose Cola" to ShoppingCategory.GETRAENKE,
            "Eistee" to ShoppingCategory.GETRAENKE, "Joghurt Erdbeere" to ShoppingCategory.KUEHLUNG, "Butter" to ShoppingCategory.KUEHLUNG,
            "Eis" to ShoppingCategory.TK, "Spinat TK" to ShoppingCategory.TK, "TK-Beeren" to ShoppingCategory.TK, "Erbsen" to ShoppingCategory.TK,
            "Spülmittel" to ShoppingCategory.DROGERIE, "Essigreiniger" to ShoppingCategory.DROGERIE,
            "Salz" to ShoppingCategory.GEWUERZE, "Paprikapulver" to ShoppingCategory.GEWUERZE, "Paprika" to ShoppingCategory.GEMUESE,
            "Essig" to ShoppingCategory.OELE, "Kaffee" to ShoppingCategory.KAFFEE_TEE, "Grüner Tee" to ShoppingCategory.KAFFEE_TEE,
            "Kaffeesahne" to ShoppingCategory.KUEHLUNG, "Katzenfutter" to ShoppingCategory.TIERBEDARF,
            "Dose Katzenfutter" to ShoppingCategory.TIERBEDARF, "Studentenfutter" to ShoppingCategory.NUDELN_REIS,
            "Hundert Gramm Käse" to ShoppingCategory.KUEHLUNG, "Brot" to ShoppingCategory.SONSTIGES,
        )
        assertEquals(expected, expected.mapValues { ShoppingCategoryMapper.categorize(it.key) })
    }

    @Test fun korrekturHatVorrangAuchMitAnzahl() {
        val saved = mapOf("gurken" to ShoppingCategory.KONSERVEN)
        assertEquals(ShoppingCategory.KONSERVEN, ShoppingCategoryMapper.categorize("Zwei Gurken", saved::get))
        assertEquals(ShoppingCategory.KONSERVEN, ShoppingCategoryMapper.categorize("3 x Gurken", saved::get))
    }

    @Test fun gelerntesWortGiltAuchInLaengerenEintraegen() {
        val saved = mapOf("chunks" to ShoppingCategory.KUEHLUNG, "tomaten" to ShoppingCategory.OBST)
        assertEquals(ShoppingCategory.SONSTIGES, ShoppingCategoryMapper.categorize("Chunks"))
        for (l in listOf("Chunks", "chunks", "Zwei Chunks", "Vegane Chunks", "2 Packungen Chunks"))
            assertEquals(l, ShoppingCategory.KUEHLUNG, ShoppingCategoryMapper.categorize(l, saved::get))
        assertEquals(ShoppingCategory.KONSERVEN, ShoppingCategoryMapper.categorize("Passierte Tomaten", saved::get))
        assertEquals(ShoppingCategory.TK, ShoppingCategoryMapper.categorize("TK Chunks", saved::get))
    }

    @Test fun teilenNachGeschaeftUndAbteilung() {
        val all = listOf(
            ShoppingItem("Brot", ShoppingCategory.SONSTIGES), ShoppingItem("Shampoo", ShoppingCategory.DROGERIE, stores = setOf(Store.DM)),
            ShoppingItem("Eis", ShoppingCategory.TK, stores = setOf(Store.ALDI)), ShoppingItem("Äpfel", ShoppingCategory.OBST, stores = setOf(Store.ALDI)),
            ShoppingItem("Birnen", ShoppingCategory.OBST, stores = setOf(Store.ALDI)),
            ShoppingItem("Salz", ShoppingCategory.GEWUERZE, checked = true, stores = setOf(Store.PENNY)),
        )
        assertEquals("🛒 Aldi\nObst:\n• Äpfel\n• Birnen\nTiefkühl:\n• Eis\n\n🛒 DM\nDrogerie:\n• Shampoo\n\n🛒 Ohne Geschäft\nSonstiges:\n• Brot",
            ShoppingRules.shareText(all))
        assertEquals("Sonstiges:\n• Brot", ShoppingRules.shareText(all.take(1)))
        // In mehreren Geschäften: bei jedem, mit Hinweis
        val milk = listOf(ShoppingItem("Milch", ShoppingCategory.GETRAENKE, stores = setOf(Store.REWE, Store.ALDI)))
        assertEquals("🛒 Aldi\nGetränke:\n• Milch (auch Rewe)\n\n🛒 Rewe\nGetränke:\n• Milch (auch Aldi)", ShoppingRules.shareText(milk))
        assertEquals("🛒 Rewe\nGetränke:\n• Milch (auch Aldi)", ShoppingRules.shareText(milk, Store.REWE))
    }

    @Test fun geschaefteSpeichern() {
        assertEquals("ALDI,REWE", Store.format(setOf(Store.REWE, Store.ALDI)))
        assertEquals(setOf(Store.ALDI, Store.REWE), Store.parse("ALDI,REWE"))
        assertEquals(setOf(Store.DM), Store.parse("DM"))   // so gespeichert von App 0.11.0
        assertNull(Store.format(emptySet()))
        assertTrue(Store.parse(null).isEmpty())
    }

    @Test fun abhakenUndAufraeumenNachFuenfMinuten() {
        val i = ShoppingRules.check(ShoppingItem("Milch", ShoppingCategory.GETRAENKE, updatedAt = 500), true, 1000)
        assertEquals(1000L, i.checkedAtMillis)
        assertEquals(1000L, i.updatedAt)
        assertFalse(ShoppingRules.isExpired(i, 1000 + 299_999))
        assertTrue(ShoppingRules.isExpired(i, 1000 + 300_000))
        val gone = ShoppingRules.softDelete(i, 301_000)
        assertTrue(gone.deleted)
        assertEquals(301_000L, gone.deletedAtMillis)
        assertEquals(301_000L, gone.updatedAt)
        assertFalse(ShoppingRules.isExpired(gone, 999_999))
        val undo = ShoppingRules.check(i, false, 2000)
        assertNull(undo.checkedAtMillis)
        assertFalse(ShoppingRules.isExpired(undo, 999_999))
        assertEquals(1001L, ShoppingRules.check(i, false, 10).updatedAt)   // Uhr zurückgestellt: trotzdem neuer
    }

    // ---------- Zusammenführen ----------

    private fun dto(at: Long, deleted: Boolean = false, label: String = "Milch", id: String = "a") =
        ShoppingItemDto(id, at, deleted, null, label, "GETRAENKE", false, null, 0)

    @Test fun neuereAenderungGewinnt() {
        assertEquals("Neu", LastWriteWins.pick(dto(1), dto(2, label = "Neu")).label)
        assertTrue(LastWriteWins.pick(dto(1), dto(2, deleted = true)).deleted)
        assertFalse(LastWriteWins.pick(dto(3), dto(2, deleted = true)).deleted)
        assertTrue(LastWriteWins.pick(dto(2), dto(2, deleted = true)).deleted)
        assertTrue(LastWriteWins.pick(dto(2, deleted = true), dto(2)).deleted)
        assertEquals(LastWriteWins.pick(dto(2, label = "A"), dto(2, label = "B")), LastWriteWins.pick(dto(2, label = "B"), dto(2, label = "A")))
    }

    @Test fun mergeVereinigtBeideSeiten() {
        val m = LastWriteWins.merge(listOf(dto(1), dto(5, id = "b")), listOf(dto(2, label = "Neu"), dto(1, id = "c")))
        assertEquals(mapOf("a" to 2L, "b" to 5L, "c" to 1L), m.associate { it.syncId to it.updatedAt })
    }

    @Test fun dtoHinUndZurueck() {
        val e = event(EventCategory.TERMIN, LocalDate.of(2026, 12, 24), 30, ms(2026, 12, 24, 15)).copy(id = 7, sourceNoteId = "n1")
        assertEquals(e, e.toDto().toEvent(e))
        val i = ShoppingItem("Milch", ShoppingCategory.GETRAENKE, id = 3, sourceNoteId = "n2", createdAt = 5, stores = setOf(Store.REWE))
        assertEquals(i, i.toDto().toItem(i))
    }

    // ---------- Kalender ----------

    @Test fun ganztaegigAutomatisch() {
        val d = LocalDate.of(2026, 12, 24)
        val b = EventRules.normalize(CalendarEvent(" ", EventCategory.GEBURTSTAG, d, d.plusDays(3), startTimeMillis = 5, isAllDay = false), zone)
        assertTrue(b.isAllDay)
        assertEquals(d, b.endDate)
        assertNull(b.startTimeMillis)
        assertEquals("Geburtstag", b.title)
        val t = event(EventCategory.TERMIN, d, start = ms(2026, 12, 24, 15))
        assertFalse(t.isAllDay)
        assertEquals(ms(2026, 12, 24, 16), t.endTimeMillis)
    }

    @Test fun urlaubUeberAlleTage() {
        val d = LocalDate.of(2026, 12, 30)
        val u = EventRules.normalize(CalendarEvent("Ski", EventCategory.URLAUB, d, d.plusDays(4)), zone)
        assertTrue(EventRules.occursOn(u, LocalDate.of(2027, 1, 1)))
        assertFalse(EventRules.occursOn(u, LocalDate.of(2027, 1, 4)))
        assertEquals(d, EventRules.normalize(u.copy(endDate = d.minusDays(2)), zone).endDate)
    }

    @Test fun jaehrlichAuchAmSchalttag() {
        val b = event(EventCategory.GEBURTSTAG, LocalDate.of(2024, 2, 29))
        assertTrue(EventRules.occursOn(b, LocalDate.of(2027, 2, 28)))
        assertTrue(EventRules.occursOn(b, LocalDate.of(2028, 2, 29)))
        assertFalse(EventRules.occursOn(b, LocalDate.of(2028, 2, 28)))
        assertFalse(EventRules.occursOn(b, LocalDate.of(2023, 2, 28)))
    }

    @Test fun seitenJeAnsicht() {
        val origin = LocalDate.of(2026, 12, 19)
        for (v in CalendarView.entries) for (d in listOf(origin, LocalDate.of(2027, 1, 1), LocalDate.of(1955, 3, 31), LocalDate.of(2028, 2, 29))) {
            val first = v.dayOf(v.page(d, origin), origin)
            assertEquals(v.first(d), first)
            assertTrue(d in first..v.last(d))
            assertEquals(v.page(d, origin) + 1, v.page(v.move(d, 1), origin))
        }
        assertEquals(LocalDate.of(2026, 12, 14), CalendarView.WOCHE.first(origin))
        assertEquals(LocalDate.of(2027, 2, 28), CalendarView.MONAT.move(LocalDate.of(2027, 1, 31), 1))
    }

    @Test fun markierungenWieEinzeltage() {
        val events = listOf(event(EventCategory.GEBURTSTAG, LocalDate.of(1980, 2, 29)), event(EventCategory.JAHRESTAG, LocalDate.of(2027, 6, 1)),
            EventRules.normalize(CalendarEvent("Ski", EventCategory.URLAUB, LocalDate.of(2026, 12, 30), LocalDate.of(2027, 1, 3)), zone),
            event(EventCategory.TERMIN, LocalDate.of(2027, 1, 2), start = ms(2027, 1, 2, 10)))
        val from = LocalDate.of(2026, 12, 28); val to = LocalDate.of(2028, 3, 1)
        val marks = EventRules.marks(events, from, to)
        var d = from
        while (d <= to) {
            assertEquals("$d", events.filter { EventRules.occursOn(it, d) }.map { it.category }.sorted(), marks[d].orEmpty())
            d = d.plusDays(1)
        }
    }

    @Test fun naechstesVorkommen() {
        val b = event(EventCategory.GEBURTSTAG, LocalDate.of(1980, 12, 19))
        assertEquals(LocalDate.of(2026, 12, 19), EventRules.nextOccurrence(b, LocalDate.of(2026, 12, 19)))
        assertEquals(LocalDate.of(2027, 12, 19), EventRules.nextOccurrence(b, LocalDate.of(2026, 12, 20)))
    }

    @Test fun erinnerungGanztaegigUmNeun() {
        val u = event(EventCategory.URLAUB, LocalDate.of(2026, 12, 24), 1440)
        assertEquals(ms(2026, 12, 23, 9), EventRules.nextAlarm(u, 0, zone)?.at)
        assertEquals(ms(2026, 12, 24, 8, 30), EventRules.nextAlarm(u.copy(reminderMinutesBefore = 30), 0, zone)?.at)
        assertNull(EventRules.nextAlarm(u, ms(2026, 12, 23, 9), zone))
    }

    @Test fun erinnerungTerminUndZeitumstellung() {
        val t = event(EventCategory.TERMIN, LocalDate.of(2027, 3, 28), 1440, ms(2027, 3, 28, 15))   // Umstellung am 28.3.
        assertEquals(ms(2027, 3, 27, 15), EventRules.nextAlarm(t, 0, zone)?.at)
        assertEquals(ms(2027, 3, 28, 14), EventRules.nextAlarm(t.copy(reminderMinutesBefore = 60), 0, zone)?.at)
    }

    @Test fun erinnerungJaehrlichUeberJahreswechsel() {
        val b = event(EventCategory.GEBURTSTAG, LocalDate.of(1990, 1, 10), 43200)
        val a = EventRules.nextAlarm(b, ms(2026, 12, 1), zone)
        assertEquals(ms(2026, 12, 11, 9), a?.at)
        assertEquals(LocalDate.of(2027, 1, 10), a?.day)
        assertEquals(ms(2027, 12, 11, 9), EventRules.nextAlarm(b, ms(2026, 12, 11, 9), zone)?.at)
    }

    @Test fun keineErinnerungFuerEntwurfErledigtGeloescht() {
        val t = event(EventCategory.TERMIN, LocalDate.of(2026, 12, 24), 30)
        assertNotNull(EventRules.nextAlarm(t, 0, zone))
        assertNull(EventRules.nextAlarm(t.copy(status = EventStatus.PENDING), 0, zone))
        assertNull(EventRules.nextAlarm(t.copy(status = EventStatus.DONE), 0, zone))
        assertNull(EventRules.nextAlarm(t.copy(deleted = true), 0, zone))
        assertNull(EventRules.nextAlarm(t.copy(reminderMinutesBefore = null), 0, zone))
    }

    @Test fun entwurfAusNotiz() {
        val rec = LocalDateTime.of(2026, 12, 14, 8, 0)
        val t = NoteImporter.draft("n1", "Zahnarzt morgen um 14.30 Uhr", rec, zone)
        assertEquals(EventStatus.PENDING, t.status)
        assertEquals(EventCategory.TERMIN, t.category)
        assertEquals(ms(2026, 12, 15, 14, 30), t.startTimeMillis)
        assertEquals("n1", t.sourceNoteId)
        val b = NoteImporter.draft("n2", "Geburtstag Oma am 20. Dezember", rec, zone)
        assertEquals(EventCategory.GEBURTSTAG, b.category)
        assertEquals(LocalDate.of(2026, 12, 20), b.startDate)
        assertEquals(EventCategory.TERMIN, NoteImporter.draft("n3", "Geburtstagsgeschenk kaufen", rec, zone).category)
    }

    // ---------- Termine aus Google ----------

    private fun sys(title: String, begin: Long, end: Long, allDay: Boolean = false, id: Long = 1): SystemEvent {
        val (a, b) = SystemEventRules.days(begin, end, allDay, zone)
        return SystemEvent(id, title, begin, end, allDay, 0, a, b)
    }
    private fun utc(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test fun googleTage() {
        val d = LocalDate.of(2026, 12, 24)
        val one = sys("Heiligabend", utc(2026, 12, 24), utc(2026, 12, 25), allDay = true)
        assertEquals(d to d, one.firstDay to one.lastDay)
        val week = sys("Ski", utc(2026, 12, 24), utc(2026, 12, 27), allDay = true)
        assertEquals(LocalDate.of(2026, 12, 26), week.lastDay)
        val midnight = sys("Feier", ms(2026, 12, 24, 20), ms(2026, 12, 25))
        assertEquals(d to d, midnight.firstDay to midnight.lastDay)
        val night = sys("Feier", ms(2026, 12, 24, 20), ms(2026, 12, 25, 1))
        assertEquals(d.plusDays(1), night.lastDay)
        val point = sys("Punkt", ms(2026, 12, 24), ms(2026, 12, 24))
        assertEquals(d to d, point.firstDay to point.lastDay)
    }

    @Test fun googleDoppelteAusgeblendet() {
        val own = listOf(event(EventCategory.TERMIN, LocalDate.of(2026, 12, 24), start = ms(2026, 12, 24, 15)).copy(title = "Zahnarzt"),
            event(EventCategory.GEBURTSTAG, LocalDate.of(1980, 12, 24)).copy(title = "Oma"))
        val system = listOf(sys("zahnarzt ", ms(2026, 12, 24, 15), ms(2026, 12, 24, 16), id = 1),
            sys("Zahnarzt", ms(2026, 12, 24, 17), ms(2026, 12, 24, 18), id = 2),
            sys("Oma", utc(2027, 12, 24), utc(2027, 12, 25), allDay = true, id = 3),
            sys("Opa", utc(2027, 12, 24), utc(2027, 12, 25), allDay = true, id = 4))
        assertEquals(listOf(2L, 4L), SystemEventRules.withoutDuplicates(system, own).map { it.eventId })
    }

    @Test fun googleSerieNurEinmalInDerVorschau() {
        val series = (19..25).map { sys("Sport", ms(2026, 12, it, 18), ms(2026, 12, it, 19), id = 7) }
        val late = sys("Später", ms(2027, 2, 1, 8), ms(2027, 2, 1, 9), id = 8)
        assertEquals(listOf(LocalDate.of(2026, 12, 21)), SystemEventRules.upcoming(series + late, LocalDate.of(2026, 12, 20)).map { it.firstDay })
    }

    // ---------- Widget ----------

    private val now = ms(2026, 12, 20, 12)
    private fun next(own: List<CalendarEvent>, system: List<SystemEvent> = emptyList(), max: Int = 2) =
        WidgetRules.upcoming(own, system, { it.ordinal }, now, zone, max)

    @Test fun widgetNaechsteTermine() {
        val today = LocalDate.of(2026, 12, 20)
        val own = listOf(
            event(EventCategory.TERMIN, today, start = ms(2026, 12, 20, 9)).copy(title = "Vorbei"),
            event(EventCategory.TERMIN, today, start = ms(2026, 12, 20, 11, 30)).copy(title = "Läuft"),
            event(EventCategory.TERMIN, today, start = ms(2026, 12, 20, 13)).copy(title = "Entwurf", status = EventStatus.PENDING),
            event(EventCategory.TERMIN, today, start = ms(2026, 12, 20, 14)).copy(title = "Erledigt", status = EventStatus.DONE),
            event(EventCategory.TERMIN, today, start = ms(2026, 12, 20, 15)).copy(title = "Gelöscht", deleted = true),
            event(EventCategory.GEBURTSTAG, LocalDate.of(1980, 12, 21)).copy(title = "Oma"),
            event(EventCategory.GEBURTSTAG, LocalDate.of(1980, 12, 19)).copy(title = "Nächstes Jahr"),
        )
        assertEquals(listOf("Läuft", "Oma"), next(own).map { it.title })
        assertEquals(listOf("Läuft", "Oma", "Nächstes Jahr"), next(own, max = 9).map { it.title })
        assertEquals(listOf("Heute 11:30", "Morgen", "So. 19.12."), next(own, max = 9).map { WidgetRules.label(it, today) })
        assertEquals(EventCategory.GEBURTSTAG.ordinal, next(own)[1].color)
    }

    @Test fun widgetLaufenderUrlaubUndGoogleSerie() {
        val today = LocalDate.of(2026, 12, 20)
        val u = EventRules.normalize(CalendarEvent("Ski", EventCategory.URLAUB, today.minusDays(2), today.plusDays(3)), zone)
        val series = (19..25).map { sys("Sport", ms(2026, 12, it, 10), ms(2026, 12, it, 11), id = 7) }
        val r = next(listOf(u), series, 9)
        assertEquals(listOf("Heute bis 23.12.", "Morgen 10:00"), r.map { WidgetRules.label(it, today) })
        assertEquals(ms(2026, 12, 24), r[0].until)
    }

    @Test fun widgetZeilenDerKiste() {
        val items = listOf(ShoppingItem("Eis", ShoppingCategory.TK), ShoppingItem("Äpfel", ShoppingCategory.OBST), ShoppingItem("Birnen", ShoppingCategory.OBST),
            ShoppingItem("Milch", ShoppingCategory.GETRAENKE), ShoppingItem("Reis", ShoppingCategory.NUDELN_REIS, checked = true, checkedAtMillis = 5))
        fun show(free: Int): String = WidgetRules.lines(items, free.toFloat(), 36f, 22f).joinToString(" ") {
            when (it) {
                is WidgetRules.Line.Header -> "[${it.text}]"
                is WidgetRules.Line.Item -> it.item.label
                is WidgetRules.Line.More -> "+${it.count}"
            }
        }
        val all = "[Obst] Äpfel Birnen [Getränke] Milch [Tiefkühl] Eis"   // 4 × 36 + 3 × 22 = 210
        assertEquals(all, show(210))
        assertEquals(all, show(267))
        assertEquals("$all [Abgehakt] Reis", show(268))
        assertEquals("[Obst] Äpfel Birnen [Getränke] Milch +1", show(209))
        assertEquals("[Obst] Äpfel Birnen +2", show(116))
        assertEquals("[Obst] Äpfel +3", show(80))
        assertEquals("+4", show(79))
        assertEquals("+4", show(0))
        assertTrue(WidgetRules.lines(emptyList(), 200f, 36f, 22f).isEmpty())
    }

    @Test fun widgetNaechsteAktualisierung() {
        assertEquals(ms(2026, 12, 21), WidgetRules.nextRefresh(emptyList(), emptyList(), now, zone))
        val t = next(listOf(event(EventCategory.TERMIN, LocalDate.of(2026, 12, 20), start = ms(2026, 12, 20, 13))))
        assertEquals(ms(2026, 12, 20, 14), WidgetRules.nextRefresh(t, emptyList(), now, zone))
        val milk = ShoppingItem("Milch", ShoppingCategory.GETRAENKE, checked = true, checkedAtMillis = now - 60_000)
        assertEquals(now + 240_000, WidgetRules.nextRefresh(t, listOf(milk), now, zone))
    }
}
