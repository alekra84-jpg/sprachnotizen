package de.sprachnotizen.app.transcribe

/**
 * Kategorie per erstem Wort (nach Whisper): „Idee“, „Aufgabe“/„Todo“/„erledigen“, „Einkauf“/„einkaufen“/
 * „Einkaufsliste“, „Termin“, „Erinnerung“/„erinnere mich“, „Notiz“ – sonst „Sonstiges“. Unempfindlich gegen Satzzeichen und Groß-/Kleinschreibung
 * („Idee:“, „Idee,“, „idee.“). Das Schlüsselwort wird entfernt, der Rest beginnt groß.
 */
object Categorizer {
    const val IDEA = "Idee"
    const val TASK = "Aufgabe"
    const val SHOPPING = "Einkauf"
    const val APPOINTMENT = "Termin"
    const val REMINDER = "Erinnerung"
    const val NOTE = "Notiz"
    const val HANI = "Hani"
    const val IMPORTANT = "Wichtig"
    const val OTHER = "Sonstiges"

    val ALL = listOf(HANI, IMPORTANT, IDEA, TASK, SHOPPING, APPOINTMENT, REMINDER, NOTE, OTHER)
    /** Profil „Arbeit“: nur vier Kategorien; Notizen ohne Schlüsselwort werden Aufgaben (12.12.) */
    val WORK = listOf(IMPORTANT, APPOINTMENT, TASK, IDEA)

    fun isWork(profile: String?) = profile == "work"
    fun categoriesFor(profile: String?) = if (isWork(profile)) WORK else ALL
    fun fallbackFor(profile: String?) = if (isWork(profile)) TASK else OTHER

    private val KEYWORDS = mapOf(
        "idee" to IDEA, "ide" to IDEA,   // Whisper verschluckt gern das zweite e
        "aufgabe" to TASK, "todo" to TASK, "erledigen" to TASK,
        "einkauf" to SHOPPING, "einkaufen" to SHOPPING, "einkaufsliste" to SHOPPING,
        "termin" to APPOINTMENT,
        "wichtig" to IMPORTANT,
        "erinnerung" to REMINDER, "erinneremich" to REMINDER,
        "notiz" to NOTE,
        /* Name: Whisper schreibt ihn je nach Aussprache verschieden */
        "hani" to HANI, "hanni" to HANI, "hanny" to HANI, "hany" to HANI, "honey" to HANI, "hannie" to HANI,
    )
    /**
     * Erstes Wort; „To do“ / „To-do“ (so schreibt Whisper „Todo“ gern) und „erinnere mich“ zählen als ein Wort.
     * Davor dürfen bis zu zwei Füll- oder Artikelwörter stehen – Whisper ergänzt gern „Die Idee …“,
     * „Eine neue Aufgabe …“, „Also, Termin …“. Die werden mit entfernt.
     */
    private val FIRST = Regex(
        """^(?:(?:äh|ähm|also|okay|ok|und|der|die|das|ein|eine|einen|mein|meine|neue|neuer|neuen|noch)[\s,.:!-]+){0,2}(to[\s-]do|erinnere\s+mich|\p{L}+)""",
        RegexOption.IGNORE_CASE
    )
    /** Wird nach dem Schlüsselwort entfernt (Leerraum und Satzzeichen) */
    private fun isPunct(c: Char) = c.isWhitespace() || c in ":,.;!?-–—"

    data class Result(val category: String, val text: String)

    /** Erhöhen, wenn sich die Erkennung ändert: vorhandene „Sonstiges“-Notizen werden dann neu eingeordnet. */
    const val VERSION = 6

    fun categorize(raw: String, profile: String? = null): Result {
        val text = raw.trim()
        if (text == de.sprachnotizen.app.whisper.AudioPrep.NOTHING) return Result("", text)   // Stille: keine Kategorie
        val other = fallbackFor(profile)
        val m = FIRST.find(text) ?: return Result(other, text)
        val key = m.groupValues[1].lowercase().replace(Regex("""[\s-]"""), "")
        val cat = KEYWORDS[key]?.takeIf { it in categoriesFor(profile) } ?: return Result(other, text)
        // Satzzeichen und Leerraum nach dem Schlüsselwort entfernen
        val rest = text.substring(m.range.last + 1).trimStart(::isPunct)
        if (rest.isEmpty()) return Result(cat, text)       // nur das Schlüsselwort: Text so lassen
        return Result(cat, rest.replaceFirstChar { it.uppercaseChar() })
    }
}
