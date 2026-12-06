package de.sprachnotizen.app.whisper

import java.io.File

/** Gemeinsame Schnittstelle, damit das Erkennungsmodell austauschbar bleibt. */
interface Transcriber : AutoCloseable {
    /** Liefert den erkannten Text oder [AudioPrep.NOTHING] bei Stille. Wirft [WavFormatException] bei falschem Format. */
    fun transcribe(wav: File): String
}
