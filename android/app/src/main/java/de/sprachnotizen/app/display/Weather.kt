package de.sprachnotizen.app.display

import android.content.Context
import android.util.Log
import de.sprachnotizen.app.data.Prefs
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

/**
 * Wetter für das Display von Open-Meteo (Vorhersage des DWD, kostenlos, ohne Konto). Nur wenn der Nutzer einen Ort gewählt
 * hat, und nur wenn das Display abgleicht. Übertragen wird allein der auf rund 1 km gerundete Ort, kein Standort des Handys.
 */
object Weather {
    private const val TAG = "Weather"
    private const val FRESH_S = 30 * 60
    private const val MAX_AGE_S = 24 * 3600
    private const val HOURS = 24

    data class Place(val name: String, val lat: Double, val lon: Double) {
        fun format() = String.format(Locale.ROOT, "%.2f;%.2f;%s", lat, lon, name)
        companion object {
            fun parse(s: String?): Place? {
                val p = s?.split(';', limit = 3)?.takeIf { it.size == 3 } ?: return null
                return Place(p[2], p[0].toDoubleOrNull() ?: return null, p[1].toDoubleOrNull() ?: return null)
            }
        }
    }

    /** Gespeicherte Vorhersage, höchstens einen Tag alt */
    fun cached(prefs: Prefs, nowMs: Long): JSONObject? = prefs.weather?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?.takeIf { nowMs / 1000 - it.getLong("updated_ts") in -FRESH_S..MAX_AGE_S }

    fun isFresh(w: JSONObject?, nowMs: Long) = w != null && abs(nowMs / 1000 - w.getLong("updated_ts")) < FRESH_S

    /** Lädt und speichert; null bei jedem Fehler. Nicht im Haupt-Thread. */
    fun refresh(ctx: Context): JSONObject? {
        val prefs = Prefs(ctx)
        val place = Place.parse(prefs.weatherPlace) ?: return null
        return try {
            val w = forecast(get("https://api.open-meteo.com/v1/forecast?" + String.format(Locale.ROOT, "latitude=%.2f&longitude=%.2f", place.lat, place.lon) +
                "&models=icon_seamless&current=temperature_2m,wind_speed_10m,weather_code" +
                "&hourly=temperature_2m,precipitation_probability,wind_speed_10m&timeformat=unixtime&forecast_hours=$HOURS"))
            // Ort inzwischen geändert oder Wetter ausgeschaltet: verwerfen
            if (Place.parse(prefs.weatherPlace) != place) null else w.also { prefs.weather = it.toString() }
        } catch (e: IOException) { Log.w(TAG, "Wetter: ${e.message}"); null }
        catch (e: JSONException) { Log.w(TAG, "Wetter: ${e.message}"); null }
    }

    /** Orte zu einem Namen, der wahrscheinlichste zuerst. Nicht im Haupt-Thread. */
    @Throws(IOException::class, JSONException::class)
    fun search(name: String): List<Place> =
        places(get("https://geocoding-api.open-meteo.com/v1/search?count=5&language=de&format=json&name=" + URLEncoder.encode(name, "UTF-8")))

    fun places(json: String): List<Place> {
        val a = JSONObject(json).optJSONArray("results") ?: return emptyList()
        return List(a.length()) { a.getJSONObject(it) }.map { o ->
            val more = listOf(o.optString("admin1"), o.optString("country")).filter { it.isNotEmpty() && it != o.getString("name") }
            Place((listOf(o.getString("name")) + more).joinToString(", "), o.getDouble("latitude"), o.getDouble("longitude"))
        }
    }

    /** Antwort von Open-Meteo in das Modul weather24h des Display-Protokolls umsetzen */
    fun forecast(json: String): JSONObject {
        val o = JSONObject(json)
        val now = o.getJSONObject("current")
        val h = o.getJSONObject("hourly")
        fun column(name: String): JSONArray = h.getJSONArray(name).also { if (it.length() != HOURS) throw JSONException("$name: ${it.length()} Werte") }
        // Index 0 muss die Stunde sein, in der die aktuellen Werte liegen
        val updated = now.getLong("time")
        if (updated - column("time").getLong(0) !in 0 until 3600) throw JSONException("Stunden passen nicht zur aktuellen Zeit")
        val t = column("temperature_2m")
        val r = column("precipitation_probability")
        val w = column("wind_speed_10m")
        return JSONObject().put("source", "open-meteo-dwd").put("updated_ts", updated)
            .put("temp_c", now.getDouble("temperature_2m")).put("wind_kmh", now.getDouble("wind_speed_10m").coerceAtLeast(0.0))
            .put("icon", now.getInt("weather_code").coerceIn(0, 99)).put("hours", HOURS)
            .put("t", JSONArray(List(HOURS) { t.getDouble(it) }))
            .put("r", JSONArray(List(HOURS) { r.optInt(it, 0).coerceIn(0, 100) }))      // selten ohne Wert
            .put("w", JSONArray(List(HOURS) { w.getDouble(it).coerceAtLeast(0.0) }))
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000
            c.readTimeout = 8_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0")      // ohne Handymodell
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes().decodeToString() }
        } finally { c.disconnect() }
    }
}
