package de.sprachnotizen.app.display

import de.sprachnotizen.app.display.HudProtocol.Command
import de.sprachnotizen.app.organizer.ShoppingCategory
import de.sprachnotizen.app.organizer.ShoppingItem
import de.sprachnotizen.app.organizer.WidgetEvent
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class HudProtocolTest {
    private val day = LocalDate.of(2026, 12, 25)
    private fun item(id: Long, label: String, c: ShoppingCategory, at: Long? = null) =
        ShoppingItem(label, c, checked = at != null, checkedAtMillis = at, id = id)

    @Test fun befehle() {
        assertEquals(Command.Sync, HudProtocol.parse("SYNC"))
        assertEquals(Command.Media("VOL+"), HudProtocol.parse("SP:VOL+"))
        assertEquals(Command.Check(41, true), HudProtocol.parse("SHOP:CHK 41"))
        assertEquals(Command.Check(41, false), HudProtocol.parse("SHOP:UNC 41"))
        for (s in listOf("", "sync", "SYNC ", "SHOP:CHK", "SHOP:CHK 0", "SHOP:CHK -1", "SHOP:CHK 99999999999", "SP:STOP"))
            assertEquals(s, Command.Unknown, HudProtocol.parse(s))
    }

    @Test fun framesLassenSichZusammensetzen() {
        for (mtu in listOf(128, 185, 247, 512, 517)) for (size in listOf(1, mtu - 9, mtu - 8, 5000, HudProtocol.MAX_MESSAGE)) {
            val json = ByteArray(size) { (it * 31).toByte() }
            val f = HudProtocol.frames(HudProtocol.SYNC, 255, json, mtu)
            assertTrue(f.size <= 255)
            f.forEachIndexed { i, b ->
                assertArrayEquals(byteArrayOf(1, 1, -1, 0, i.toByte(), f.size.toByte()), b.copyOf(6))
                assertTrue(b.size <= minOf(mtu - 3, 512))
                if (i < f.size - 1) assertEquals(f[0].size, b.size)
            }
            assertArrayEquals(json, f.map { it.drop(6) }.flatten().toByteArray())
        }
    }

    @Test fun termine() {
        val a = HudProtocol.events(listOf(
            WidgetEvent("Arzt", day, "10:00", 0xFF3B6E8C.toInt(), 1000_000, 2000_000),
            WidgetEvent("Offen", day, "11:00", 0xFF000001.toInt(), 1500_000, 9000_000, hasEnd = false),
            WidgetEvent("Urlaub", day, "bis 27.12.", 0, 3000_000, 6000_000, allDay = true)))
        assertEquals(2000, a.getJSONObject(0).getInt("end_ts"))
        assertEquals("#3B6E8C", a.getJSONObject(0).getString("color_rgb"))
        assertFalse(a.getJSONObject(0).has("all_day"))
        assertEquals("#000001", a.getJSONObject(1).getString("color_rgb"))
        assertFalse(a.getJSONObject(1).has("end_ts"))
        assertTrue(a.getJSONObject(2).getBoolean("all_day"))
        assertEquals(6000, a.getJSONObject(2).getInt("end_ts"))
        assertEquals(8, HudProtocol.events(List(12) { WidgetEvent("T$it", day, null, 0, 0, 1) }).length())
    }

    @Test fun kiste() {
        val o = HudProtocol.shopping(listOf(
            item(1, "Milch", ShoppingCategory.KUEHLUNG), item(2, "Butter", ShoppingCategory.KUEHLUNG, 100),
            item(3, "Äpfel", ShoppingCategory.OBST), item(4, "Eis", ShoppingCategory.TK, 200)))
        val items = o.getJSONArray("items")
        assertEquals(listOf(3, 1, 4, 2), (0 until 4).map { items.getJSONObject(it).getInt("id") })
        assertEquals(listOf("Obst", "Kühlung", "Tiefkühl"), o.getJSONArray("cats").let { a -> List(a.length()) { a.getString(it) } })
        assertEquals(1, items.getJSONObject(1).getInt("c"))
        assertTrue(items.getJSONObject(3).getBoolean("done"))
        val many = HudProtocol.shopping(List(45) { item(it + 1L, "E$it", ShoppingCategory.OBST) })
        assertEquals(40, many.getJSONArray("items").length())
        assertEquals(5, many.getInt("more"))
        assertEquals(0, HudProtocol.shopping(emptyList()).getJSONArray("items").length())
    }

    @Test fun texte() {
        assertEquals("a b", HudProtocol.text("a\nb\u0007", 10))
        assertEquals("abc…", HudProtocol.text("abcdef", 4))
        assertEquals("😀😀…", HudProtocol.text("😀😀😀😀", 3))
        assertEquals("spotify_unavailable", JSONObject(HudProtocol.err("spotify_unavailable", "SP:PLAY")).getString("err"))
    }

    private val song = HudProtocol.Song(true, "Modern Jazz", "Blue in Green", "Miles Davis", 94_000, 327_000, 65)

    @Test fun spotify() {
        val o = HudProtocol.spotify(song.copy(playlist = null))
        assertFalse(o.has("playlist"))
        assertEquals(94_000, o.getInt("pos_ms"))
        // Das Display zählt selbst weiter: nur Sprünge und echte Änderungen schicken
        assertTrue(song.copy(posMs = 104_500).matches(song, 10_000))
        assertFalse(song.copy(posMs = 150_000).matches(song, 10_000))
        assertFalse(song.copy(vol = 60).matches(song, 0))
        val paused = song.copy(playing = false)
        assertTrue(paused.matches(paused, 60_000))
        assertFalse(song.matches(null, 0))
    }

    @Test fun lautstaerke() {
        assertEquals(11, HudProtocol.volume(10, 25, true))
        assertEquals(9, HudProtocol.volume(10, 25, false))
        assertEquals(1, HudProtocol.volume(0, 15, true))
        assertEquals(25, HudProtocol.volume(25, 25, true))
        assertEquals(0, HudProtocol.volume(0, 25, false))
        assertEquals(55, HudProtocol.volume(50, 100, true))
        assertEquals(40, HudProtocol.percent(10, 25))
        assertEquals(0, HudProtocol.percent(1, 0))
    }

    private fun meteo(first: Long = 1798218000, hours: Int = 24, rain: String = "5") = """{"current":{"time":1798218900,"interval":900,
        "temperature_2m":-6.4,"wind_speed_10m":8.6,"weather_code":3},"hourly":{"time":[${List(hours) { first + it * 3600 }.joinToString()}],
        "temperature_2m":[${List(hours) { -5 + it * 0.5 }.joinToString()}],"precipitation_probability":[${List(hours) { rain }.joinToString()}],
        "wind_speed_10m":[${List(hours) { 7.5 }.joinToString()}]}}"""

    @Test fun wetter() {
        val w = Weather.forecast(meteo())
        assertEquals(1798218900, w.getInt("updated_ts"))
        assertEquals(-6.4, w.getDouble("temp_c"), 0.0)
        assertEquals(6.5, w.getJSONArray("t").getDouble(23), 0.0)
        assertEquals(5, w.getJSONArray("r").getInt(0))
        assertEquals(0, Weather.forecast(meteo(rain = "null")).getJSONArray("r").getInt(3))
        for (bad in listOf(meteo(hours = 23), meteo(first = 1798214400), "{}", "kaputt"))
            assertTrue(bad.take(20), runCatching { Weather.forecast(bad) }.exceptionOrNull() is org.json.JSONException)
        assertTrue(Weather.isFresh(w, 1798219000_000))
        assertFalse(Weather.isFresh(w, 1798221000_000))
        assertFalse(Weather.isFresh(null, 0))
    }

    @Test fun orte() {
        val p = Weather.places("""{"results":[{"name":"Berlin","latitude":52.52437,"longitude":13.41053,"country":"Deutschland","admin1":"Land Berlin"},
            {"name":"Hamburg","latitude":-1.5,"longitude":10,"country":"Deutschland","admin1":"Hamburg"}]}""")
        assertEquals(listOf("Berlin, Land Berlin, Deutschland", "Hamburg, Deutschland"), p.map { it.name })
        assertEquals("52.52;13.41;Berlin, Land Berlin, Deutschland", p[0].format())
        assertEquals(-1.5, Weather.Place.parse(p[1].format())!!.lat, 0.0)
        assertEquals("A;B", Weather.Place.parse("1.00;2.00;A;B")!!.name)
        for (s in listOf(null, "", "x;y;z", "1;2")) assertEquals(null, Weather.Place.parse(s))
        assertTrue(Weather.places("""{"generationtime_ms":0.1}""").isEmpty())
    }

    /** Größter Fall: passt in eine Nachricht. Die Dateien prüft zusätzlich der Parser des Displays (PC-Test). */
    @Test fun groessterSync() {
        val ev = HudProtocol.events(List(8) { WidgetEvent("Ü".repeat(200), day, null, -1, 1798160400_000, 1798164000_000) })
        val shop = HudProtocol.shopping(List(60) { item(2147483000L + it, "ß€".repeat(60), ShoppingCategory.entries[it % 13]) })
        val full = HudProtocol.sync(1798156140_000, 60, 82, HudProtocol.spotify(song.copy(playlist = "ß".repeat(200), title = "€".repeat(200))),
            Weather.forecast(meteo()), ev, shop)
        assertTrue(full.toByteArray().size < HudProtocol.MAX_MESSAGE)
        val small = HudProtocol.sync(1798156140_000, 60, null, null, null, null, null)
        assertFalse(JSONObject(small).has("events") || JSONObject(small).has("phone_battery"))
        val dir = File("build/hud").apply { mkdirs() }
        File(dir, "sync_full.json").writeText(full)
        File(dir, "sync_small.json").writeText(small)
        File(dir, "spotify.json").writeText(HudProtocol.spotify(song).toString())
        File(dir, "ack.json").writeText(HudProtocol.ack("SHOP:CHK 41"))
        File(dir, "err.json").writeText(HudProtocol.err("unknown_item", "SHOP:CHK 41"))
    }
}
