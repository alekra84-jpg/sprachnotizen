package de.sprachnotizen.app.whisper

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

class WavFormatException(message: String) : Exception(message)

/**
 * Audio-Vorverarbeitung für Whisper: WAV prüfen, in Float wandeln, Stille an den Rändern abschneiden,
 * zu leise / zu kurze Aufnahmen erkennen und bekannte erfundene Floskeln verwerfen.
 * Reines Kotlin ohne Android – per Unit-Test prüfbar.
 */
object AudioPrep {
    const val SAMPLE_RATE = 16000
    const val NOTHING = "(nichts erkannt)"

    private const val FRAME = SAMPLE_RATE / 50          // 20 ms
    private const val MIN_SPEECH_S = 0.5
    private const val PAD_FRAMES = 10                   // 200 ms Rand stehen lassen
    /** Mindest-Lautstärke (RMS) eines Sprach-Rahmens; darunter gilt er als Stille. */
    private const val SPEECH_RMS_MIN = 0.006f
    /** Lautester Rahmen muss mindestens so laut sein, sonst ist die ganze Aufnahme Stille/Rauschen. */
    private const val PEAK_RMS_MIN = 0.02f

    /** Prüft den Kopf (16 kHz, mono, 16 Bit PCM) und liefert die Samples als Float (−1…1). */
    fun readWav(bytes: ByteArray): FloatArray {
        if (bytes.size < 12 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) throw WavFormatException("Keine WAV-Datei")
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var fmtOk = false
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val len = b.getInt(pos + 4)
            val body = pos + 8
            if (len < 0) break
            when (id) {
                "fmt " -> {
                    if (len < 16) throw WavFormatException("WAV-Kopf beschädigt")
                    val format = b.getShort(body).toInt() and 0xFFFF
                    val channels = b.getShort(body + 2).toInt()
                    val rate = b.getInt(body + 4)
                    val bits = b.getShort(body + 14).toInt()
                    if (format != 1 || channels != 1 || rate != SAMPLE_RATE || bits != 16)
                        throw WavFormatException(
                            "Falsches Audioformat: $rate Hz, $channels Kanal/Kanäle, $bits Bit (erwartet 16000 Hz, mono, 16 Bit)"
                        )
                    fmtOk = true
                }
                "data" -> {
                    if (!fmtOk) throw WavFormatException("WAV ohne Formatangabe")
                    val n = minOf(len, bytes.size - body) / 2
                    val out = FloatArray(n)
                    for (i in 0 until n) out[i] = b.getShort(body + 2 * i) / 32768f
                    return out
                }
            }
            pos = body + len + (len and 1)
        }
        throw WavFormatException("WAV ohne Audiodaten")
    }

    fun readWav(file: File): FloatArray = readWav(file.readBytes())

    private fun frameRms(s: FloatArray): FloatArray {
        val n = s.size / FRAME
        return FloatArray(n) { f ->
            var sum = 0.0
            for (i in f * FRAME until (f + 1) * FRAME) sum += s[i] * s[i]
            sqrt(sum / FRAME).toFloat()
        }
    }

    /**
     * Schneidet Stille am Anfang und Ende ab. Liefert null, wenn keine Sprache zu erwarten ist
     * (zu leise oder nach dem Schneiden kürzer als 0,5 s) – dann Whisper gar nicht aufrufen.
     */
    fun trimForSpeech(s: FloatArray): FloatArray? {
        val rms = frameRms(s)
        if (rms.isEmpty()) return null
        if (rms.max() < PEAK_RMS_MIN) return null
        // Schwelle über dem Grundrauschen (10-%-Quantil), mindestens SPEECH_RMS_MIN
        val noise = rms.sortedArray()[rms.size / 10]
        val thr = maxOf(SPEECH_RMS_MIN, noise * 3f)
        val first = rms.indexOfFirst { it >= thr }
        val last = rms.indexOfLast { it >= thr }
        if (first < 0) return null
        val voiced = rms.count { it >= thr }
        if (voiced * FRAME < MIN_SPEECH_S * SAMPLE_RATE) return null
        val from = maxOf(0, first - PAD_FRAMES) * FRAME
        val to = minOf(s.size, (last + 1 + PAD_FRAMES) * FRAME)
        return s.copyOfRange(from, to)
    }

    /** Sätze, die Whisper bei Stille/Rauschen erfindet (Untertitel-Abspann aus den Trainingsdaten). Werden überall entfernt. */
    private val PHANTOM_SENTENCES = setOf(
        "vielen dank fürs zuschauen", "vielen dank für ihre aufmerksamkeit", "danke fürs zuschauen",
        "danke für's zuschauen", "vielen dank fürs zuhören", "danke fürs zuhören", "bis zum nächsten mal",
        "abonniert den kanal", "copyright wdr",
        "kurze sprachnotiz auf deutsch mit korrekter zeichensetzung",
    )
    private val PHANTOM_PREFIXES = listOf(
        "untertitel im auftrag", "untertitel von", "untertitel der", "untertitelung", "copyright", "©",
    )
    /** Kurze Floskeln: nur verworfen, wenn sie der ganze Text sind (in echten Notizen dürfen sie vorkommen). */
    private val PHANTOM_WHOLE = setOf("danke", "vielen dank", "tschüss", "amen", "swr", "zdf", "ard", "musik", "applaus")

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}.' -]"), " ")
        .replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ')

    /** Entfernt erfundene Floskeln. Bleibt nichts übrig: [NOTHING]. */
    fun cleanText(raw: String): String {
        val sentences = raw.trim().split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        val kept = sentences.filter { s ->
            val n = norm(s)
            n.isNotEmpty() && n !in PHANTOM_SENTENCES && PHANTOM_PREFIXES.none { n.startsWith(it) }
        }
        val text = kept.joinToString(" ").trim()
        if (text.isEmpty() || norm(text) in PHANTOM_WHOLE) return NOTHING
        return text
    }
}
