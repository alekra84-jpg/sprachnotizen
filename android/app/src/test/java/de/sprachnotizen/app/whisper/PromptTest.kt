package de.sprachnotizen.app.whisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptTest {
    @Test fun enthaeltFachbegriffe() {
        val p = WhisperTranscriber.buildPrompt("")
        assertTrue(p.contains("Bluetooth"))
        assertTrue(p.endsWith("Rekorder."))
    }

    @Test fun eigeneWoerterWerdenBereinigtAngehaengt() {
        val p = WhisperTranscriber.buildPrompt(" Kasimir ,, ESP32;\nLVGL ")
        assertTrue(p.endsWith("Rekorder, Kasimir, ESP32, LVGL."))
    }

    @Test fun leerzeichenAllein() {
        assertEquals(WhisperTranscriber.buildPrompt(""), WhisperTranscriber.buildPrompt("  ,  "))
    }
}
