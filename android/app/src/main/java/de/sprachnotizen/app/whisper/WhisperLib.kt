package de.sprachnotizen.app.whisper

/** JNI-Brücke zu whisper.cpp (src/main/cpp/whisper_jni.cpp). */
object WhisperLib {
    init { System.loadLibrary("whisper_jni") }

    /** Lädt ein ggml-Modell. Rückgabe 0 = Fehler. */
    external fun initContext(modelPath: String): Long

    /** Erkennt Text in 16-kHz-Mono-Samples (−1…1). null = Fehler. */
    external fun transcribe(ctx: Long, samples: FloatArray, threads: Int, language: String, prompt: String?): String?

    external fun freeContext(ctx: Long)

    /** CPU-Merkmale, die ggml nutzt (NEON, DOTPROD, FP16 …) – für die Diagnose. */
    external fun systemInfo(): String
}
