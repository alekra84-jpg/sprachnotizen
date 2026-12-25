package de.sprachnotizen.app.data

import android.content.Context
import android.util.Base64
import java.security.SecureRandom
import java.util.UUID

/** Profil dieses Handys (Arbeit/Privat) und Kopplungsdaten. Liegt in der privaten App-Ablage. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("sprachnotizen", Context.MODE_PRIVATE)

    /** "work" oder "private"; null = Einrichtung noch nicht erfolgt */
    var profile: String?
        get() = sp.getString("profile", null)
        set(v) = sp.edit().putString("profile", v).apply()

    val isPrivate: Boolean get() = profile == "private"

    /** Geräte-ID dieses Handys (bleibt dauerhaft gleich) */
    val deviceId: String
        get() = sp.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString("device_id", it).apply()
        }

    /** 32-Byte-Geheimnis für die Anmeldung am Rekorder */
    val secret: ByteArray
        get() {
            sp.getString("secret", null)?.let { return Base64.decode(it, Base64.NO_WRAP) }
            val s = ByteArray(32).also { SecureRandom().nextBytes(it) }
            sp.edit().putString("secret", Base64.encodeToString(s, Base64.NO_WRAP)).apply()
            return s
        }

    /** Seriennummer des gekoppelten Rekorders (leer = nicht gekoppelt) */
    var pairedRecorder: String
        get() = sp.getString("paired_recorder", "") ?: ""
        set(v) = sp.edit().putString("paired_recorder", v).apply()

    /** Bluetooth-Adresse des eingerichteten Rekorders (null = nur USB) */
    var bleAddress: String?
        get() = sp.getString("ble_address", null)
        set(v) = sp.edit().putString("ble_address", v).apply()

    /** Bluetooth-Adresse des Companion-Displays (null = keins eingerichtet) */
    var displayAddress: String?
        get() = sp.getString("display_address", null)
        set(v) = sp.edit().putString("display_address", v).apply()

    /** Wann das Display zuletzt alle Daten bekommen hat (Epoch-Millis) */
    var displaySync: Long
        get() = sp.getLong("display_sync", 0)
        set(v) = sp.edit().putLong("display_sync", v).apply()

    /** Ort für das Wetter am Display (Weather.Place); null = Wetter aus, kein Internet-Zugriff */
    var weatherPlace: String?
        get() = sp.getString("weather_place", null)
        set(v) = sp.edit().putString("weather_place", v).remove("weather").apply()

    /** Zuletzt geladene Vorhersage (JSON) */
    var weather: String?
        get() = sp.getString("weather", null)
        set(v) = sp.edit().putString("weather", v).apply()

    /** Eigene Wörter für die Erkennung (Komma-getrennt), z. B. Namen oder Fachbegriffe */
    var vocabulary: String
        get() = sp.getString("vocabulary", "") ?: ""
        set(v) = sp.edit().putString("vocabulary", v).apply()

    /** Kalender und Kiste anzeigen (wirkt nur im Profil Privat) */
    var organizer: Boolean
        get() = sp.getBoolean("organizer", true)
        set(v) = sp.edit().putBoolean("organizer", v).apply()

    /** Termine aus dem Kalender-Speicher des Handys (Google) einblenden */
    var systemCalendar: Boolean
        get() = sp.getBoolean("system_calendar", false)
        set(v) = sp.edit().putBoolean("system_calendar", v).apply()

    /** Ausgeblendete Kalender; neu hinzukommende sind damit sichtbar */
    var hiddenCalendars: Set<Long>
        get() = sp.getStringSet("hidden_calendars", null).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
        set(v) = sp.edit().putStringSet("hidden_calendars", v.map { it.toString() }.toSet()).apply()
    val hiddenCalendarsSet get() = sp.contains("hidden_calendars")

    /** Zuletzt gewählte Kalender-Ansicht */
    var calendarView: String
        get() = sp.getString("calendar_view", "") ?: ""
        set(v) = sp.edit().putString("calendar_view", v).apply()

    /** Bis wann fällige Erinnerungen schon geprüft sind (Epoch-Millis) */
    var reminderCheck: Long
        get() = sp.getLong("reminder_check", 0)
        set(v) = sp.edit().putLong("reminder_check", v).apply()

    fun eventColor(category: String, default: Int) = sp.getInt("event_color_$category", default)
    fun setEventColor(category: String, color: Int) = sp.edit().putInt("event_color_$category", color).apply()

    var lastSync: Long
        get() = sp.getLong("last_sync", 0)
        set(v) = sp.edit().putLong("last_sync", v).apply()

    /** Gewähltes Whisper-Modell (Dateiname); null = automatisch (small, sonst base, sonst das erste vorhandene) */
    var model: String?
        get() = sp.getString("model", null)
        set(v) = sp.edit().putString("model", v).apply()

    /** Stand der Kategorie-Erkennung, mit dem die gespeicherten Notizen eingeordnet sind */
    var categorizerVersion: Int
        get() = sp.getInt("categorizer_version", 1)
        set(v) = sp.edit().putInt("categorizer_version", v).apply()

    /** Whisper-Threads; 0 = automatisch (Anzahl großer CPU-Kerne, 2–6) */
    var threads: Int
        get() = sp.getInt("threads", 0)
        set(v) = sp.edit().putInt("threads", v).apply()

    /** Ergebnis des Geschwindigkeitstests je Modell: Echtzeitfaktor und schnellste Thread-Zahl */
    fun setSpeed(model: String, rtf: Double, threads: Int) =
        sp.edit().putFloat("rtf_$model", rtf.toFloat()).putInt("rtf_threads_$model", threads).apply()

    fun speed(model: String): Pair<Double, Int>? =
        if (!sp.contains("rtf_$model")) null else sp.getFloat("rtf_$model", 0f).toDouble() to sp.getInt("rtf_threads_$model", 4)
}
