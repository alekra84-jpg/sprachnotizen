package de.sprachnotizen.app.whisper

import java.io.File

/** Whisper-Erkennung (Deutsch, Greedy, ohne Zeitstempel). Ein Kontext je Modell, nicht threadsicher. */
class WhisperTranscriber(modelFile: File, private val threads: Int, extraWords: String = "") : Transcriber {
    private val prompt = buildPrompt(extraWords)

    private var ctx: Long = WhisperLib.initContext(modelFile.absolutePath)

    init {
        if (ctx == 0L) throw IllegalStateException("Whisper-Modell konnte nicht geladen werden: ${modelFile.name}")
    }

    /** Dauer der letzten reinen Whisper-Rechnung und Länge des Audios (für „× Echtzeit“). */
    var lastComputeMs = 0L; private set
    var lastAudioMs = 0L; private set

    override fun transcribe(wav: File): String {
        val samples = AudioPrep.readWav(wav)
        lastAudioMs = samples.size * 1000L / AudioPrep.SAMPLE_RATE
        val speech = AudioPrep.trimForSpeech(samples)
        if (speech == null) { lastComputeMs = 0; return AudioPrep.NOTHING }
        val t0 = System.nanoTime()
        val raw = WhisperLib.transcribe(ctx, speech, threads, "de", prompt)
            ?: throw IllegalStateException("Whisper-Fehler")
        lastComputeMs = (System.nanoTime() - t0) / 1_000_000
        return AudioPrep.cleanText(raw)
    }

    override fun close() {
        if (ctx != 0L) { WhisperLib.freeContext(ctx); ctx = 0 }
    }

    companion object {
        const val PROMPT = "Kurze Sprachnotiz auf Deutsch mit korrekter Zeichensetzung."

        /** Englische Fachwörter, die im deutschen Satz sonst eingedeutscht werden („Brutusverbindung“, 10.12.). */
        const val TERMS = "Bluetooth, USB, WLAN, App, Update, Display, Akku, E-Mail, Laptop, Smartphone, Tablet, " +
            "Meeting, Call, Online, Download, Upload, Backup, Cloud, Link, Team, Feedback, Deadline, Rekorder"

        /** Whisper nimmt den Prompt als vorausgehenden Text: Schreibweisen daraus werden bevorzugt. */
        fun buildPrompt(extraWords: String): String {
            val extra = extraWords.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
            return "$PROMPT Begriffe: $TERMS" + (if (extra.isNotEmpty()) ", $extra." else ".")
        }

        /** Anzahl großer CPU-Kerne (höchster Takt über dem kleinsten), mindestens 2, höchstens 6. */
        fun defaultThreads(): Int {
            val freqs = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i ->
                runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
            }
            val big = if (freqs.isEmpty()) 4 else { val min = freqs.min(); freqs.count { it > min }.takeIf { it > 0 } ?: freqs.size }
            return big.coerceIn(2, 6)
        }
    }
}
