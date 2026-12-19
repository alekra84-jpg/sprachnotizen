package de.sprachnotizen.app.organizer

import de.sprachnotizen.app.data.Prefs

/** Farben der Kategorien, gemeinsam für Kalender und Widget */
object EventColors {
    /** Kontrastreich auf schwarzem Grund */
    val PALETTE = listOf(0xFF26A69A, 0xFFFFCA28, 0xFF43A047, 0xFFE53935, 0xFF42A5F5, 0xFFAB47BC, 0xFFFF7043, 0xFFEC407A, 0xFF9CCC65, 0xFFFFFFFF)
        .map { it.toInt() }

    private val DEFAULTS = mapOf(
        EventCategory.GEBURTSTAG to PALETTE[0], EventCategory.URLAUB to PALETTE[2],
        EventCategory.JAHRESTAG to PALETTE[3], EventCategory.TERMIN to PALETTE[4],
    )

    fun of(prefs: Prefs, c: EventCategory) = prefs.eventColor(c.name, DEFAULTS.getValue(c))
}
