package de.sprachnotizen.app.organizer

/** Regeln der Einkaufskiste, ohne Android (testbar). */
object ShoppingRules {
    /** Abgehaktes verschwindet nach 5 Minuten */
    const val KEEP_CHECKED_MS = 5 * 60 * 1000L

    private val SPACES = Regex("\\s+")
    fun normalize(label: String) = label.trim().replace(SPACES, " ").lowercase()

    /** Neue Einträge ohne das, was schon offen auf der Liste steht (auch untereinander eindeutig). */
    fun newLabels(existing: List<ShoppingItem>, labels: List<String>): List<String> {
        val seen = existing.filter { !it.checked && !it.deleted }.mapTo(HashSet()) { normalize(it.label) }
        return labels.map { it.trim() }.filter { it.isNotEmpty() && seen.add(normalize(it)) }
    }

    fun check(i: ShoppingItem, on: Boolean, now: Long) =
        i.copy(checked = on, checkedAtMillis = if (on) now else null, updatedAt = stamp(i.updatedAt, now))

    fun isExpired(i: ShoppingItem, now: Long) =
        i.checked && !i.deleted && i.checkedAtMillis != null && now - i.checkedAtMillis >= KEEP_CHECKED_MS

    fun softDelete(i: ShoppingItem, now: Long) =
        i.copy(deleted = true, deletedAtMillis = now, updatedAt = stamp(i.updatedAt, now))

    fun shareText(items: List<ShoppingItem>) =
        items.filter { !it.deleted && !it.checked }.sortedBy { it.category.ordinal }.joinToString("\n") { "• ${it.label}" }
}
