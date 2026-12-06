package de.sprachnotizen.app.whisper

import android.content.Context
import android.util.Log
import de.sprachnotizen.app.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Geschwindigkeitstest mit der mitgelieferten 10-s-Test-WAV (assets/speedtest_de.wav).
 * Misst jedes installierte Modell mit mehreren Thread-Zahlen und merkt sich je Modell die schnellste.
 * Regel (Projektbeschreibung 4.3): small schneller als 1,5× Echtzeit → small, sonst base vorschlagen.
 */
object SpeedTest {
    const val SMALL_LIMIT = 1.5

    data class Ui(val running: Boolean = false, val status: String = "", val suggestBase: Boolean = false)

    val ui = MutableStateFlow(Ui())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start(ctx: Context) {
        if (ui.value.running) return
        val app = ctx.applicationContext
        scope.launch {
            val prefs = Prefs(app)
            ui.value = Ui(running = true, status = "Messe …")
            try {
                val wav = File(app.cacheDir, "speedtest_de.wav")
                app.assets.open("speedtest_de.wav").use { i -> wav.outputStream().use { i.copyTo(it) } }
                val auto = WhisperTranscriber.defaultThreads()
                val candidates = listOf(2, 4, auto, 6).distinct().sorted()
                val models = ModelStore.installed(app)
                if (models.isEmpty()) { ui.value = Ui(status = "Kein Modell installiert"); return@launch }
                for (m in models) {
                    var best = Double.MAX_VALUE; var bestThreads = auto
                    for (th in candidates) {
                        ui.value = ui.value.copy(status = "Messe ${m.name} mit $th Threads …")
                        WhisperTranscriber(m, th).use { w ->
                            if (th == candidates.first()) w.transcribe(wav)      // Aufwärmen
                            w.transcribe(wav)
                            val rtf = w.lastComputeMs.toDouble() / w.lastAudioMs
                            Log.i("SpeedTest", "${m.name} $th Threads: %.2f× Echtzeit".format(rtf))
                            if (rtf < best) { best = rtf; bestThreads = th }
                        }
                    }
                    prefs.setSpeed(m.name, best, bestThreads)
                }
                // Threads: schnellste Zahl des verwendeten Modells übernehmen (nur wenn „Automatisch“)
                val small = prefs.speed(ModelStore.SMALL)
                val suggestBase = small != null && small.first >= SMALL_LIMIT &&
                    models.any { it.name == ModelStore.BASE } && prefs.model != ModelStore.BASE
                ui.value = Ui(status = "Messung fertig", suggestBase = suggestBase)
            } catch (e: Exception) {
                Log.w("SpeedTest", "Messung", e)
                ui.value = Ui(status = "Messung fehlgeschlagen: ${e.message}")
            }
        }
    }

    fun dismissSuggestion() { ui.value = ui.value.copy(suggestBase = false) }
}
