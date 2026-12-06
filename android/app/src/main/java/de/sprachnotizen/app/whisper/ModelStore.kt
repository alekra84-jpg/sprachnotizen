package de.sprachnotizen.app.whisper

import android.content.Context
import java.io.File

/**
 * Ablage der Whisper-Modelle: getExternalFilesDir(null)/models/.
 * Der Ordner muss von der App selbst angelegt werden – per adb/MTP angelegte Ordner gehören sonst
 * nicht der App und sind für sie unsichtbar. Darum beim Start [dir] aufrufen.
 */
object ModelStore {
    const val SMALL = "ggml-small-q5_1.bin"
    const val BASE = "ggml-base-q5_1.bin"

    fun dir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "models").apply { mkdirs() }

    fun installed(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.isFile && f.name.startsWith("ggml-") && f.name.endsWith(".bin") }
            ?.sortedBy { it.length() }.orEmpty()
}
