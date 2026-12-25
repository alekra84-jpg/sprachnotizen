package de.sprachnotizen.app.display

import de.sprachnotizen.app.organizer.ShoppingItem
import de.sprachnotizen.app.organizer.WidgetEvent
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Nachrichten an das Companion-Display (Protokoll v1, docs/ble-protocol.md im Projekt esp32_s3), ohne Android (testbar).
 * Vom Display kommen kurze Textbefehle, zurück geht JSON, verteilt auf Frames mit 6 Byte Kopf.
 */
object HudProtocol {
    const val VERSION = 1
    const val SYNC = 1
    const val SPOTIFY = 2
    const val WEATHER = 3
    const val EVENTS = 4
    const val ACK = 5
    const val ERR = 6
    const val SHOPPING = 7

    const val HEADER = 6
    const val MIN_MTU = 128
    const val MAX_MESSAGE = 24576
    const val MAX_EVENTS = 8
    private const val MAX_ITEMS = 40
    private const val MAX_CATS = 20

    sealed interface Command {
        data object Sync : Command
        data class Media(val action: String) : Command
        data class Check(val id: Long, val on: Boolean) : Command
        data object Unknown : Command
    }

    private val SHOP = Regex("SHOP:(CHK|UNC) ([1-9][0-9]{0,9})")
    private val MEDIA = Regex("SP:(PLAY|NEXT|PREV|VOL\\+|VOL-)")

    fun parse(cmd: String): Command {
        if (cmd == "SYNC") return Command.Sync
        MEDIA.matchEntire(cmd)?.let { return Command.Media(it.groupValues[1]) }
        SHOP.matchEntire(cmd)?.let { return Command.Check(it.groupValues[2].toLong(), it.groupValues[1] == "CHK") }
        return Command.Unknown
    }

    /** Alle Frames außer dem letzten sind voll; ein Schnitt mitten in einem Zeichen ist erlaubt. */
    fun frames(type: Int, msgId: Int, json: ByteArray, mtu: Int): List<ByteArray> {
        require(mtu >= MIN_MTU) { "MTU $mtu zu klein" }
        require(json.isNotEmpty() && json.size <= MAX_MESSAGE) { "Nachricht mit ${json.size} Bytes" }
        val chunk = minOf(mtu - 3, 512) - HEADER
        val total = (json.size + chunk - 1) / chunk
        return List(total) { i ->
            byteArrayOf(VERSION.toByte(), type.toByte(), msgId.toByte(), 0, i.toByte(), total.toByte()) +
                json.copyOfRange(i * chunk, minOf(json.size, (i + 1) * chunk))
        }
    }

    fun ack(cmd: String) = JSONObject().put("v", VERSION).put("cmd", cmd).toString()

    fun err(code: String, cmd: String? = null, msg: String? = null): String {
        val o = JSONObject().put("v", VERSION).put("err", code)
        if (msg != null) o.put("msg", text(msg, 120))
        if (cmd != null) o.put("cmd", text(cmd, 32))
        return o.toString()
    }

    data class Song(val playing: Boolean, val playlist: String?, val title: String, val artist: String,
                    val posMs: Long, val durMs: Long, val vol: Int) {
        /** Zeigt das Display nach [ms] ohne neue Nachricht noch dasselbe? Die Position zählt es selbst weiter. */
        fun matches(o: Song?, ms: Long) = o != null && copy(posMs = 0) == o.copy(posMs = 0) &&
            abs(posMs - (o.posMs + if (o.playing) ms else 0)) < 2_000
    }

    fun spotify(s: Song): JSONObject {
        val o = JSONObject().put("playing", s.playing).put("title", text(s.title, 120)).put("artist", text(s.artist, 120))
            .put("pos_ms", s.posMs).put("dur_ms", s.durMs).put("vol", s.vol)
        if (!s.playlist.isNullOrBlank()) o.put("playlist", text(s.playlist, 80))
        return o
    }

    fun percent(v: Int, max: Int) = if (max <= 0) 0 else (v * 100f / max).roundToInt().coerceIn(0, 100)

    /** 5 Prozentpunkte lauter oder leiser, mindestens aber eine Stufe des Handys */
    fun volume(v: Int, max: Int, up: Boolean): Int {
        val step = (max * 0.05f).roundToInt().coerceAtLeast(1)
        return (if (up) v + step else v - step).coerceIn(0, max)
    }

    /** [spotify], [weather], [events] und [shopping] = null: das Modul fehlt, das Display zeigt dann weiter seinen bisherigen Stand */
    fun sync(nowMs: Long, tzOffsetMin: Int, battery: Int?, spotify: JSONObject?, weather: JSONObject?, events: JSONArray?, shopping: JSONObject?): String {
        val o = JSONObject().put("v", VERSION).put("ts", nowMs / 1000).put("tz_offset_min", tzOffsetMin)
        if (battery != null && battery in 0..100) o.put("phone_battery", battery)
        if (spotify != null) o.put("spotify", spotify)
        if (weather != null) o.put("weather", weather)
        if (events != null) o.put("events", events)
        if (shopping != null) o.put("shopping", shopping)
        return o.toString()
    }

    fun events(list: List<WidgetEvent>): JSONArray = JSONArray().also { a ->
        for (e in list.take(MAX_EVENTS)) {
            val o = JSONObject().put("start_ts", e.start / 1000).put("title", text(e.title, 80))
                .put("color_rgb", "#%06X".format(e.color and 0xFFFFFF))
            if (e.allDay) o.put("all_day", true)
            if (e.allDay || e.hasEnd) o.put("end_ts", e.until / 1000)
            a.put(o)
        }
    }

    /** Offenes in der Reihenfolge der Abteilungen, danach Abgehaktes, das neueste zuerst */
    fun shopping(items: List<ShoppingItem>): JSONObject {
        val active = items.filter { !it.deleted && it.id in 1..Int.MAX_VALUE }
        val sorted = active.filter { !it.checked }.sortedBy { it.category.ordinal } +
            active.filter { it.checked }.sortedByDescending { it.checkedAtMillis }
        val shown = sorted.take(MAX_ITEMS)
        val cats = shown.map { it.category }.distinct().sortedBy { it.ordinal }
        check(cats.size <= MAX_CATS)
        return JSONObject()
            .put("cats", JSONArray(cats.map { text(it.label, 40) }))
            .put("items", JSONArray(shown.map {
                JSONObject().put("id", it.id).put("label", text(it.label, 60)).put("c", cats.indexOf(it.category)).put("done", it.checked)
            }))
            .put("more", sorted.size - shown.size)
    }

    /** Ohne Steuerzeichen und höchstens [max] Zeichen, ohne ein Emoji zu zerschneiden */
    fun text(s: String, max: Int): String {
        val clean = s.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        return if (clean.codePointCount(0, clean.length) <= max) clean
        else clean.substring(0, clean.offsetByCodePoints(0, max - 1)).trimEnd() + "…"
    }
}
