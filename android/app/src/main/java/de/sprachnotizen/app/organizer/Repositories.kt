package de.sprachnotizen.app.organizer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.LocalDate
import java.time.ZoneId

interface CalendarRepository {
    /** Alle nicht gelöschten Einträge, auch Entwürfe */
    fun observeActiveEvents(): Flow<List<CalendarEvent>>
    fun activeEvents(): List<CalendarEvent>
    fun upsertEvent(e: CalendarEvent)
    fun softDeleteEvent(syncId: String)
}

interface ShoppingRepository {
    fun observeActiveItems(): Flow<List<ShoppingItem>>
    /**
     * Neue Einträge; was schon offen ist, wird ausgelassen. Liefert die Anzahl. Ohne [category] wird die Abteilung
     * automatisch bestimmt, sonst gilt die gewählte und wird gemerkt (auch für schon offene gleiche Einträge).
     * Mit [store] kommt das Geschäft dazu, auch bei gleichen Einträgen, die schon offen sind.
     */
    fun addLabels(labels: List<String>, sourceNoteId: String? = null, category: ShoppingCategory? = null, store: Store? = null): Int
    /** Abteilung, die ein neuer Eintrag automatisch bekäme */
    fun suggest(label: String): ShoppingCategory
    fun upsertItem(i: ShoppingItem)
    fun setChecked(syncId: String, checked: Boolean)
    /** Abteilung ändern und für künftige Einkäufe merken */
    fun setCategory(syncId: String, category: ShoppingCategory)
    /** Geschäfte hinzufügen und entfernen; die übrigen Zuordnungen bleiben */
    fun changeStores(syncIds: Set<String>, add: Set<Store>, remove: Set<Store>)
    fun softDeleteItem(syncId: String)
    /** Löscht Abgehaktes: nur Abgelaufenes (5 Minuten) oder mit [all] alles */
    fun clearChecked(all: Boolean = false)
}

class SqliteCalendarRepository(
    private val db: OrganizerDb,
    private val now: () -> Long = System::currentTimeMillis,
    private val changed: () -> Unit = {},
) : CalendarRepository {
    private val revision = MutableStateFlow(0)

    override fun observeActiveEvents(): Flow<List<CalendarEvent>> = revision.map { activeEvents() }.flowOn(Dispatchers.IO)
    override fun activeEvents() = db.events("deleted = 0 ORDER BY start_date, start_ms, title")

    override fun upsertEvent(e: CalendarEvent) {
        val old = db.events("sync_id = ?", e.syncId).firstOrNull()
        db.save(EventRules.normalize(e, ZoneId.systemDefault()).copy(updatedAt = stamp(old?.updatedAt ?: 0, now())))
        notifyChanged()
    }

    override fun softDeleteEvent(syncId: String) {
        val e = db.events("sync_id = ? AND deleted = 0", syncId).firstOrNull() ?: return
        val t = now()
        db.save(e.copy(deleted = true, deletedAtMillis = t, updatedAt = stamp(e.updatedAt, t)))
        notifyChanged()
    }

    fun notifyChanged() { revision.update { it + 1 }; changed() }
}

class SqliteShoppingRepository(
    private val db: OrganizerDb,
    private val now: () -> Long = System::currentTimeMillis,
    private val changed: () -> Unit = {},
) : ShoppingRepository {
    private val revision = MutableStateFlow(0)

    override fun observeActiveItems(): Flow<List<ShoppingItem>> = revision.map { active() }.flowOn(Dispatchers.IO)
    private fun active() = db.items("deleted = 0 ORDER BY created_at, id")

    override fun suggest(label: String) = ShoppingCategoryMapper.categorize(label, db::override)

    override fun addLabels(labels: List<String>, sourceNoteId: String?, category: ShoppingCategory?, store: Store?): Int {
        var moved = false
        val added = db.transaction {
            val t = now()
            val open = active()
            if (category != null) {
                val keys = labels.filter { it.isNotBlank() }.map(ShoppingCategoryMapper::overrideKey).toSet()
                for (k in keys) db.setOverride(k, category, t)
                for (i in open) if (!i.checked && i.category != category && ShoppingCategoryMapper.overrideKey(i.label) in keys)
                    db.save(i.copy(category = category, updatedAt = stamp(i.updatedAt, t)))
            }
            val wanted = labels.map(ShoppingRules::normalize).toSet()
            if (store != null) for (i in active()) if (!i.checked && store !in i.stores && ShoppingRules.normalize(i.label) in wanted) {
                db.save(i.copy(stores = i.stores + store, updatedAt = stamp(i.updatedAt, t)))
                moved = true
            }
            val new = ShoppingRules.newLabels(open, labels)
            for (l in new) db.save(ShoppingItem(l, category ?: suggest(l), sourceNoteId = sourceNoteId, createdAt = t, updatedAt = t,
                stores = setOfNotNull(store)))
            new.size
        }
        if (added > 0 || moved || category != null) notifyChanged()
        return added
    }

    override fun upsertItem(i: ShoppingItem) {
        val t = now()
        val old = db.items("sync_id = ?", i.syncId).firstOrNull()
        db.save(i.copy(updatedAt = stamp(old?.updatedAt ?: 0, t), createdAt = if (i.createdAt == 0L) t else i.createdAt))
        notifyChanged()
    }

    override fun setChecked(syncId: String, checked: Boolean) = change(syncId) { ShoppingRules.check(it, checked, now()) }

    override fun setCategory(syncId: String, category: ShoppingCategory) = change(syncId) {
        db.setOverride(ShoppingCategoryMapper.overrideKey(it.label), category, now())
        it.copy(category = category, updatedAt = stamp(it.updatedAt, now()))
    }

    override fun changeStores(syncIds: Set<String>, add: Set<Store>, remove: Set<Store>) {
        val t = now()
        val changes = active().filter { it.syncId in syncIds }.mapNotNull { i ->
            (i.stores - remove + add).takeIf { it != i.stores }?.let { i.copy(stores = it, updatedAt = stamp(i.updatedAt, t)) }
        }
        if (changes.isEmpty()) return
        db.transaction { for (i in changes) db.save(i) }
        notifyChanged()
    }

    override fun softDeleteItem(syncId: String) = change(syncId) { ShoppingRules.softDelete(it, now()) }

    override fun clearChecked(all: Boolean) {
        val t = now()
        val gone = db.items("deleted = 0 AND checked = 1").filter { all || ShoppingRules.isExpired(it, t) }
        if (gone.isEmpty()) return
        db.transaction { for (i in gone) db.save(ShoppingRules.softDelete(i, t)) }
        notifyChanged()
    }

    private fun change(syncId: String, f: (ShoppingItem) -> ShoppingItem) {
        val i = db.items("sync_id = ? AND deleted = 0", syncId).firstOrNull() ?: return
        db.save(f(i))
        notifyChanged()
    }

    fun notifyChanged() { revision.update { it + 1 }; changed() }
}

/** Liefert und übernimmt Änderungen für einen späteren Abgleich. */
class SqliteSyncPayloadProvider(
    private val db: OrganizerDb,
    private val calendar: SqliteCalendarRepository,
    private val shopping: SqliteShoppingRepository,
) : SyncPayloadProvider {

    override fun export(since: Long) = SyncPayload(
        db.events("updated_at > CAST(? AS INTEGER)", since.toString()).map { it.toDto() },
        db.items("updated_at > CAST(? AS INTEGER)", since.toString()).map { it.toDto() },
    )

    override fun import(remote: SyncPayload): Int {
        val n = db.transaction {
            var n = 0
            for (r in remote.events) {
                val old = db.events("sync_id = ?", r.syncId).firstOrNull()
                if (old != null && LastWriteWins.pick(old.toDto(), r) == old.toDto()) continue
                db.save(r.toEvent(old)); n++
            }
            for (r in remote.items) {
                val old = db.items("sync_id = ?", r.syncId).firstOrNull()
                if (old != null && LastWriteWins.pick(old.toDto(), r) == old.toDto()) continue
                db.save(r.toItem(old)); n++
            }
            n
        }
        if (n > 0) { calendar.notifyChanged(); shopping.notifyChanged() }
        return n
    }
}

fun CalendarEvent.toDto() = EventDto(syncId, updatedAt, deleted, deletedAtMillis, title, category.name, startDate.toEpochDay(),
    endDate.toEpochDay(), startTimeMillis, endTimeMillis, reminderMinutesBefore, status.name)

fun EventDto.toEvent(old: CalendarEvent?): CalendarEvent {
    val c = EventCategory.valueOf(category)
    return CalendarEvent(title, c, LocalDate.ofEpochDay(startEpochDay), LocalDate.ofEpochDay(endEpochDay), startTimeMillis,
        endTimeMillis, c.allDay, reminderMinutesBefore, old?.sourceNoteId, EventStatus.valueOf(status), old?.id ?: 0,
        syncId, updatedAt, deleted, deletedAtMillis)
}

fun ShoppingItem.toDto() = ShoppingItemDto(syncId, updatedAt, deleted, deletedAtMillis, label, category.name, checked,
    checkedAtMillis, createdAt, Store.format(stores))

fun ShoppingItemDto.toItem(old: ShoppingItem?) = ShoppingItem(label, ShoppingCategory.valueOf(category), checked,
    checkedAtMillis, old?.sourceNoteId, createdAt, old?.id ?: 0, syncId, updatedAt, deleted, deletedAtMillis, Store.parse(stores))
