package de.sprachnotizen.app.organizer

/*
 * Vorbereitung für einen späteren eigenen Server. In dieser Fassung gibt es keinen Netzwerk-Code.
 * id und sourceNoteId gelten nur auf diesem Handy und werden nicht übertragen.
 */

interface Syncable { val syncId: String; val updatedAt: Long; val deleted: Boolean }

data class EventDto(
    override val syncId: String, override val updatedAt: Long, override val deleted: Boolean, val deletedAtMillis: Long?,
    val title: String, val category: String, val startEpochDay: Long, val endEpochDay: Long,
    val startTimeMillis: Long?, val endTimeMillis: Long?, val reminderMinutesBefore: Long?, val status: String,
) : Syncable

data class ShoppingItemDto(
    override val syncId: String, override val updatedAt: Long, override val deleted: Boolean, val deletedAtMillis: Long?,
    val label: String, val category: String, val checked: Boolean, val checkedAtMillis: Long?, val createdAt: Long,
    val stores: String? = null,
) : Syncable

data class SyncPayload(val events: List<EventDto> = emptyList(), val items: List<ShoppingItemDto> = emptyList())

object LastWriteWins {
    /**
     * Die neuere Änderung gewinnt, auch gegen eine Löschung. Bei gleicher Zeit gewinnt die Löschung, sonst
     * entscheidet der Inhalt – so kommen beide Geräte unabhängig von der Reihenfolge zum selben Ergebnis.
     */
    fun <T : Syncable> pick(a: T, b: T): T {
        require(a.syncId == b.syncId)
        val c = compareValuesBy(a, b, { it.updatedAt }, { it.deleted }, { it.toString() })
        return if (c >= 0) a else b
    }

    fun <T : Syncable> merge(local: List<T>, remote: List<T>): List<T> =
        (local + remote).groupBy { it.syncId }.map { (_, same) -> same.reduce { a, b -> pick(a, b) } }
}

interface SyncPayloadProvider {
    /** Alle Änderungen nach [since], einschließlich Löschungen */
    fun export(since: Long = 0): SyncPayload
    /** Fremde Änderungen zusammenführen; liefert die Zahl der übernommenen Einträge */
    fun import(remote: SyncPayload): Int
}

interface RemoteSyncClient {
    /** Tauscht Änderungen aus; null = kein Server eingerichtet */
    suspend fun exchange(local: SyncPayload): SyncPayload?
}

object NoRemoteSyncClient : RemoteSyncClient {
    override suspend fun exchange(local: SyncPayload): SyncPayload? = null
}
