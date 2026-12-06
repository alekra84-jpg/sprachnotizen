package de.sprachnotizen.app.whisper

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class AudioPrepTest {
    private fun wav(samples: ShortArray, rate: Int = 16000, channels: Int = 1, bits: Int = 16): ByteArray {
        val data = samples.size * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate)
            .putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
        b.put("data".toByteArray()).putInt(data)
        samples.forEach { b.putShort(it) }
        return b.array()
    }

    private fun silence(s: Double) = ShortArray((s * 16000).toInt())
    private fun noise(s: Double, amp: Int) = Random(1).let { r -> ShortArray((s * 16000).toInt()) { (r.nextInt(-amp, amp + 1)).toShort() } }
    /** Sprachähnlich: 200-Hz-Ton mit Silben-Hüllkurve (4 Hz). */
    private fun voice(s: Double, amp: Double = 6000.0) = ShortArray((s * 16000).toInt()) { i ->
        val t = i / 16000.0
        (amp * (0.5 + 0.5 * sin(2 * PI * 4 * t)) * sin(2 * PI * 200 * t)).toInt().toShort()
    }

    @Test fun readsValidWav() {
        val f = AudioPrep.readWav(wav(shortArrayOf(0, 16384, -32768)))
        assertArrayEquals(floatArrayOf(0f, 0.5f, -1f), f, 1e-6f)
    }

    @Test fun rejectsWrongFormat() {
        for (w in listOf(wav(silence(0.1), rate = 44100), wav(silence(0.1), channels = 2), "nix".toByteArray())) {
            assertThrows(WavFormatException::class.java) { AudioPrep.readWav(w) }
        }
    }

    @Test fun skipsExtraChunks() {
        val base = wav(shortArrayOf(1000, 2000))
        // LIST-Chunk zwischen fmt und data einschieben
        val list = ByteBuffer.allocate(8 + 4).order(ByteOrder.LITTLE_ENDIAN).put("LIST".toByteArray()).putInt(4).putInt(0).array()
        val w = base.copyOfRange(0, 36) + list + base.copyOfRange(36, base.size)
        assertEquals(2, AudioPrep.readWav(w).size)
    }

    @Test fun silenceGivesNothing() {
        assertNull(AudioPrep.trimForSpeech(AudioPrep.readWav(wav(silence(5.0)))))
    }

    @Test fun noiseGivesNothing() {
        assertNull(AudioPrep.trimForSpeech(AudioPrep.readWav(wav(noise(5.0, 300)))))
    }

    @Test fun tooShortGivesNothing() {
        assertNull(AudioPrep.trimForSpeech(AudioPrep.readWav(wav(silence(1.0) + voice(0.3) + silence(1.0)))))
    }

    @Test fun speechIsTrimmed() {
        val s = AudioPrep.readWav(wav(silence(2.0) + voice(3.0) + silence(2.0)))
        val t = AudioPrep.trimForSpeech(s)!!
        assertTrue("zu lang: ${t.size}", t.size < 3.6 * 16000)
        assertTrue("zu kurz: ${t.size}", t.size > 2.8 * 16000)
    }

    @Test fun speechOverNoiseIsKept() {
        assertNotNull(AudioPrep.trimForSpeech(AudioPrep.readWav(wav(noise(1.0, 200) + voice(2.0)))))
    }

    @Test fun phantomPhrasesAreDropped() {
        assertEquals(AudioPrep.NOTHING, AudioPrep.cleanText(" Vielen Dank fürs Zuschauen!"))
        assertEquals(AudioPrep.NOTHING, AudioPrep.cleanText("Untertitel im Auftrag des ZDF, 2021"))
        assertEquals(AudioPrep.NOTHING, AudioPrep.cleanText("Danke."))
        assertEquals(AudioPrep.NOTHING, AudioPrep.cleanText("   "))
        assertEquals(
            "Milch und Brot kaufen.",
            AudioPrep.cleanText(" Milch und Brot kaufen. Untertitel der Amara.org-Community")
        )
    }

    @Test fun realTextIsKept() {
        assertEquals("Anruf bei Max. Danke.", AudioPrep.cleanText(" Anruf bei Max. Danke."))
        assertEquals("Idee: Lieferung prüfen.", AudioPrep.cleanText("Idee: Lieferung prüfen."))
    }
}
