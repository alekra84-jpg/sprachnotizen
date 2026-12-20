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

    fun byCategory(items: List<ShoppingItem>) = items.groupBy { it.category }.toList().sortedBy { it.first.ordinal }

    /**
     * Offenes nach Geschäft und darin nach Abteilung, ohne Geschäft zuletzt; mit [only] nur dieses eine Geschäft.
     * Was es in mehreren Geschäften gibt, steht bei jedem, mit Hinweis auf die anderen (damit es nicht doppelt gekauft wird).
     * Überschriften für Geschäfte nur, wenn überhaupt etwas zugeordnet ist.
     */
    fun shareText(items: List<ShoppingItem>, only: Store? = null): String {
        val open = items.filter { !it.deleted && !it.checked }
        val groups = (if (only != null) listOf(only) else Store.entries + null)
            .map { s -> s to open.filter { if (s == null) it.stores.isEmpty() else s in it.stores } }
            .filter { it.second.isNotEmpty() }
        val named = groups.any { it.first != null }
        return groups.joinToString("\n\n") { (s, list) ->
            val parts = byCategory(list).map { (cat, l) ->
                "${cat.label}:\n" + l.joinToString("\n") { i ->
                    val others = (i.stores - setOfNotNull(s)).sorted()
                    "• ${i.label}" + if (others.isEmpty()) "" else " (auch ${others.joinToString { it.label }})"
                }
            }
            ((if (named) listOf("🛒 ${s?.label ?: "Ohne Geschäft"}") else emptyList()) + parts).joinToString("\n")
        }
    }
}
