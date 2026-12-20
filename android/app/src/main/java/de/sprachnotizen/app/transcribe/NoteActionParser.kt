package de.sprachnotizen.app.transcribe

import android.content.Intent
import android.provider.CalendarContract
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters

/** Ein Eintrag einer Einkaufsliste; [key] dient zum Merken des Häkchens. */
data class ChecklistItem(val text: String) {
    val key: String get() = text.lowercase()
}

/** Aus einem Termin oder einer Erinnerung erkannt. Ohne Uhrzeit: ganztägig. */
data class ExtractedEvent(
    val title: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val hasTime: Boolean,
)

/**
 * Aktionen zu Notizen (App 0.7.9): Einkauf → Liste zum Abhaken, Termin/Erinnerung → Kalender-Eintrag.
 * Reine Textverarbeitung, läuft nur beim Öffnen einer Notiz. Das Stichwort („Einkauf“, „Termin“ …)
 * hat der [Categorizer] meist schon entfernt; steht es noch da, wird es hier übergangen.
 */
object NoteActionParser {

    private val I = RegexOption.IGNORE_CASE

    // ---------- Einkauf ----------

    private val SHOP_PREFIX = Regex("""^(einkaufsliste|einkaufen|einkauf|kaufen|kauf)\b[\s:,.-]*(bitte\s+)?""", I)
    private val SHOP_SPLIT = Regex("""\s*(?:[,;\n]|\b(?:und|sowie|außerdem)\b)\s*""", I)
    private val SHOP_FILLER = Regex("""^(?:bitte|noch|auch|dann|außerdem)\s+""", I)

    fun parseShoppingList(raw: String): List<ChecklistItem> {
        val cleaned = raw.trim().replace(SHOP_PREFIX, "").trim().trimEnd('.', '!', '?')
        if (cleaned.isBlank()) return emptyList()
        return cleaned.split(SHOP_SPLIT)
            .map { var s = it.trim(); while (true) { val t = s.replace(SHOP_FILLER, ""); if (t == s) break; s = t }; s.trim(' ', '.', '!', '?', '-', ':') }
            .filter { it.length >= 2 }
            .map { ChecklistItem(it.replaceFirstChar { c -> c.uppercaseChar() }) }
            .distinctBy { it.key }
    }

    /** Zum Teilen als Text, abgehakte Einträge durchgestrichen markiert. */
    fun shoppingText(items: List<ChecklistItem>, checked: Set<String>) =
        items.joinToString("\n") { (if (it.key in checked) "✓ " else "• ") + it.text }

    // ---------- Termin / Erinnerung ----------

    private val EVENT_PREFIX = Regex("""^(termin|erinnerung|erinnere\s+mich(\s+daran)?)\b[\s:,.-]*""", I)
    private val MONTHS = listOf("januar", "februar", "märz", "april", "mai", "juni", "juli", "august",
        "september", "oktober", "november", "dezember")
    private val NUMBER_WORDS = mapOf(
        "ein" to 1, "eine" to 1, "einem" to 1, "einer" to 1, "eins" to 1, "zwei" to 2, "drei" to 3, "vier" to 4,
        "fünf" to 5, "sechs" to 6, "sieben" to 7, "acht" to 8, "neun" to 9, "zehn" to 10, "elf" to 11, "zwölf" to 12,
    )
    private const val NUM = """(\d{1,2}|ein|eine|einem|einer|eins|zwei|drei|vier|fünf|sechs|sieben|acht|neun|zehn|elf|zwölf)"""
    private val WEEKDAYS = Regex("""\b(?:am\s+|nächsten\s+|kommenden\s+)?(montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonnabend|sonntag)\b""", I)

    // „15.12.“, „15.12.2026“, „15. 12. 26“ – nicht direkt nach „um“ (das wäre eine Uhrzeit wie „um 10.12.“)
    // Whisper schreibt „23.12., 16 Uhr“ auch als „23.12.16 Uhr“: Dann ist die letzte Zahl die Uhrzeit, nicht das Jahr
    private const val CLOCK = """(?:\s*uhr|[:.]\d{2}(?!\d))"""
    private val DATE_NUM = Regex("""(?<!um\s)\b(?:am\s+|den\s+)?(\d{1,2})\.\s?(\d{1,2})\.(?:(\d{4}|\d{2}(?!$CLOCK))(?!\d)|(?=\d{1,2}$CLOCK)|(?!\d))""", I)
    // „15. Dezember“, „am 3. März 2027“
    private val DATE_WORD = Regex("""\b(?:am\s+|den\s+)?(\d{1,2})\.?\s+(${MONTHS.joinToString("|")})(?:\s+(\d{4}))?\b""", I)

    // „heute Morgen“ = heute (Morgen als Tageszeit), sonst „morgen“ = nächster Tag
    private val TODAY_PART = Regex("""\bheute\s+(?:morgen|früh|vormittag|mittag|nachmittag|abend|nacht)\b""", I)
    private val DAY_AFTER = Regex("""(?<!\p{L})übermorgen\b""", I)   // \b greift vor „ü“ nicht
    private val TOMORROW_LOWER = Regex("""(?<![\p{L}])morgen\b""")                       // klein: Adverb
    private val TOMORROW_START = Regex("""(?:^|[.!?]\s+)Morgen\b""")                     // Satzanfang
    private val TODAY = Regex("""\bheute\b""", I)
    private val IN_DAYS = Regex("""\bin\s+$NUM\s+(tag|tagen|woche|wochen)\b""", I)

    private val TIME_COLON = Regex("""\b(?:um\s+)?(\d{1,2})[:.](\d{2})(?!\.\d)(?:\s*uhr)?\b""", I)
    private val TIME_UHR = Regex("""\b(?:um\s+)?$NUM\s*uhr(?:\s+(\d{1,2})\b)?""", I)
    private val IN_HOURS = Regex("""\bin\s+$NUM\s+(stunde|stunden|minute|minuten)\b""", I)
    private val AFTERNOON = Regex("""\b(nachmittags|abends|am\s+nachmittag|am\s+abend|heute\s+abend|heute\s+nachmittag)\b""", I)

    private val EDGE_WORDS = Regex("""^(?:(?:am|um|an|den|der|die|das|ist|bis|für|zum|zur|und|,)\s+)+|(?:\s+(?:am|um|an|den|der|die|das|ist|bis|für|zum|zur|und))+$""", I)

    /**
     * [reference] = Aufnahmezeit der Notiz: „morgen“ gilt ab dem Tag der Aufnahme, nicht ab dem Abgleich.
     */
    fun parseEvent(raw: String, reference: LocalDateTime): ExtractedEvent {
        var text = raw.trim().replace(EVENT_PREFIX, "")
        val today = reference.toLocalDate()
        var date: LocalDate? = null

        fun take(m: MatchResult) { text = text.removeRange(m.range) }

        // 1) Datum als Zahl oder mit Monatsnamen
        DATE_NUM.findAll(text).firstNotNullOfOrNull { m ->
            val y = m.groupValues[3]
            dateOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), y, today)?.let { it to m }
        }?.let { (d, m) -> date = d; take(m) }
        if (date == null) DATE_WORD.find(text)?.let { m ->
            dateOf(m.groupValues[1].toInt(), MONTHS.indexOf(m.groupValues[2].lowercase()) + 1, m.groupValues[3], today)
                ?.let { date = it; take(m) }
        }
        if (date != null) WEEKDAYS.find(text)?.let { take(it) }       // „Montag, den 15.12.“: Wochentag nur entfernen

        // 2) heute / morgen / übermorgen
        val afternoon = AFTERNOON.containsMatchIn(text)
        if (date == null) {
            TODAY_PART.find(text)?.let { date = today; take(it) }
                ?: DAY_AFTER.find(text)?.let { date = today.plusDays(2); take(it) }
                ?: (TOMORROW_LOWER.find(text) ?: TOMORROW_START.find(text))?.let { date = today.plusDays(1); take(it) }
                ?: TODAY.find(text)?.let { date = today; take(it) }
        }
        // 3) in X Tagen / Wochen
        if (date == null) IN_DAYS.find(text)?.let { m ->
            val n = number(m.groupValues[1]).toLong()
            date = if (m.groupValues[2].lowercase().startsWith("woche")) today.plusWeeks(n) else today.plusDays(n)
            take(m)
        }
        // 4) Wochentag: nächstes Vorkommen (heute Montag + „Montag“ = in einer Woche)
        if (date == null) WEEKDAYS.find(text)?.let { m ->
            weekday(m.groupValues[1])?.let { date = today.with(TemporalAdjusters.next(it)); take(m) }
        }

        // 5) Uhrzeit
        var time: LocalTime? = null
        (TIME_COLON.find(text)?.let { m -> timeOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), afternoon)?.let { it to m } }
            ?: TIME_UHR.find(text)?.let { m ->
                timeOf(number(m.groupValues[1]), m.groupValues[2].toIntOrNull() ?: 0, afternoon)?.let { it to m }
            })?.let { (t, m) -> time = t; take(m) }

        // 6) in X Stunden / Minuten (ab Aufnahme)
        var start: LocalDateTime? = null
        IN_HOURS.find(text)?.let { m ->
            val n = number(m.groupValues[1]).toLong()
            start = if (m.groupValues[2].lowercase().startsWith("stund")) reference.plusHours(n) else reference.plusMinutes(n)
            take(m)
        }
        if (afternoon) text = text.replace(AFTERNOON, "")

        val hasTime = start != null || time != null
        val begin = start ?: LocalDateTime.of(date ?: today, time ?: LocalTime.of(9, 0))
        return ExtractedEvent(cleanTitle(text, raw), begin, if (hasTime) begin.plusHours(1) else begin, hasTime)
    }

    private fun cleanTitle(text: String, raw: String): String {
        var t = text.replace(Regex("""\s+([,.!?])"""), "$1").replace(Regex("""([,.])\s*[,.]+"""), "$1")
            .replace(Regex("""\s+"""), " ").trim(' ', ',', '.', '-', ':', '!', '?')
        while (true) { val n = t.replace(EDGE_WORDS, "").trim(' ', ',', '.', '-', ':'); if (n == t) break; t = n }
        return t.replaceFirstChar { it.uppercaseChar() }.ifBlank { raw.trim() }
    }

    private fun dateOf(day: Int, month: Int, yearRaw: String, today: LocalDate): LocalDate? = runCatching {
        val year = when (yearRaw.length) { 4 -> yearRaw.toInt(); 2 -> 2000 + yearRaw.toInt(); else -> today.year }
        val d = LocalDate.of(year, month, day)
        if (yearRaw.isEmpty() && d.isBefore(today)) d.plusYears(1) else d   // ohne Jahr: nächstes Vorkommen
    }.getOrNull()

    private fun timeOf(h: Int, min: Int, afternoon: Boolean): LocalTime? {
        val hour = if (afternoon && h in 1..11) h + 12 else h
        return if (hour in 0..23 && min in 0..59) LocalTime.of(hour, min) else null
    }

    private fun number(s: String) = NUMBER_WORDS[s.lowercase()] ?: s.toIntOrNull() ?: 1

    private fun weekday(name: String): DayOfWeek? = when (name.lowercase()) {
        "montag" -> DayOfWeek.MONDAY; "dienstag" -> DayOfWeek.TUESDAY; "mittwoch" -> DayOfWeek.WEDNESDAY
        "donnerstag" -> DayOfWeek.THURSDAY; "freitag" -> DayOfWeek.FRIDAY
        "samstag", "sonnabend" -> DayOfWeek.SATURDAY; "sonntag" -> DayOfWeek.SUNDAY
        else -> null
    }

    /** Aufnahmezeit (Unix-Sekunden) als lokale Zeit. */
    fun recordedAt(created: Long): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochSecond(created), ZoneId.systemDefault())

    /**
     * Öffnet die Kalender-App mit vorausgefülltem Eintrag (offline, ohne Kalender-Berechtigung; gespeichert wird
     * erst dort). Ganztägige Einträge erwartet Android in UTC-Mitternacht.
     */
    fun calendarIntent(e: ExtractedEvent, description: String): Intent {
        val (begin, end) = if (e.hasTime) {
            val z = ZoneId.systemDefault()
            e.start.atZone(z).toInstant().toEpochMilli() to e.end.atZone(z).toInstant().toEpochMilli()
        } else {
            val d = e.start.toLocalDate()
            d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() to d.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        }
        return Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, e.title)
            putExtra(CalendarContract.Events.DESCRIPTION, description)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, !e.hasTime)
        }
    }

    private val WD_SHORT = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

    /** „Mo 15.12. 14:30“ bzw. „Mo 15.12. ganztägig“ */
    fun label(e: ExtractedEvent): String {
        val d = e.start
        val day = "${WD_SHORT[d.dayOfWeek.value - 1]} ${"%02d.%02d.".format(d.dayOfMonth, d.monthValue)}"
        return if (e.hasTime) "$day ${"%02d:%02d".format(d.hour, d.minute)}" else "$day ganztägig"
    }
}
