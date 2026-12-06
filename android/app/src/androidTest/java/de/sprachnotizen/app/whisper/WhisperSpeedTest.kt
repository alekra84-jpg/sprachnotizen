package de.sprachnotizen.app.whisper

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Phase 4, Schritt 1: Whisper mit test_de.wav (androidTest/assets) und jedem vorhandenen Modell
 * aus getExternalFilesDir(null)/models/ messen. Ergebnis im Log (Tag WhisperSpeed) und als
 * Instrumentation-Status (sichtbar bei `adb shell am instrument -w -r …`).
 */
@RunWith(AndroidJUnit4::class)
class WhisperSpeedTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun report(msg: String) {
        Log.i("WhisperSpeed", msg)
        inst.sendStatus(0, Bundle().apply { putString("stream", msg + "\n") })
    }

    @Test
    fun measureModels() {
        val app = inst.targetContext
        val wav = File(app.cacheDir, "test_de.wav")
        inst.context.assets.open("test_de.wav").use { i -> wav.outputStream().use { i.copyTo(it) } }
        val models = ModelStore.installed(app)
        assumeTrue("Kein Modell in ${ModelStore.dir(app)}", models.isNotEmpty())

        report("CPU: ${WhisperLib.systemInfo()}")
        val threadOptions = (InstrumentationRegistry.getArguments().getString("threads")
            ?: WhisperTranscriber.defaultThreads().toString()).split(",").map { it.trim().toInt() }
        for (m in models) for (th in threadOptions) {
            val tLoad = System.nanoTime()
            WhisperTranscriber(m, th).use { t ->
                val loadMs = (System.nanoTime() - tLoad) / 1_000_000
                t.transcribe(wav)                       // Aufwärmen (Caches, Speicher)
                val text = t.transcribe(wav)
                val rtf = t.lastComputeMs.toDouble() / t.lastAudioMs
                report(
                    "${m.name}: Threads $th, Laden ${loadMs} ms, Audio ${t.lastAudioMs} ms, " +
                        "Rechnen ${t.lastComputeMs} ms = %.2f× Echtzeit\n  Text: %s".format(rtf, text)
                )
                assertNotEquals(AudioPrep.NOTHING, text)
            }
        }
    }
}
