package de.sprachnotizen.app.whisper

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Ablage der Whisper-Modelle: getExternalFilesDir(null)/models/.
 * Der Ordner muss von der App selbst angelegt werden – per adb/MTP angelegte Ordner gehören sonst
 * nicht der App und sind für sie unsichtbar. Darum beim Start [dir] aufrufen.
 */
object ModelStore {
    const val SMALL = "ggml-small-q5_1.bin"
    const val BASE = "ggml-base-q5_1.bin"

    data class ModelInfo(val file: String, val label: String, val bytes: Long, val sha256: String)

    /** Prüfsummen laut Hugging Face (ggerganov/whisper.cpp), am 06.12.2026 nachgeprüft */
    val KNOWN = listOf(
        ModelInfo(SMALL, "small (genauer)", 190_085_487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb"),
        ModelInfo(BASE, "base (schneller)", 59_707_625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
    )
    private const val URL_BASE = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

    fun dir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "models").apply { mkdirs() }

    fun installed(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.isFile && f.name.startsWith("ggml-") && f.name.endsWith(".bin") }
            ?.sortedBy { it.length() }.orEmpty()

    // ---------- einmaliger Download (einziger Internetzugriff der App) ----------

    data class DownloadUi(val file: String? = null, val done: Long = 0, val total: Long = 0, val message: String = "", val error: Boolean = false)

    val download = MutableStateFlow(DownloadUi())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    fun startDownload(ctx: Context, info: ModelInfo) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        job = scope.launch {
            download.value = DownloadUi(info.file, 0, info.bytes, "Lade ${info.label} …")
            try {
                val target = File(dir(app), info.file)
                val part = File(dir(app), info.file + ".part")
                fetch(info, part)
                download.value = download.value.copy(message = "Prüfe Prüfsumme …")
                val sha = sha256(part)
                if (!sha.equals(info.sha256, ignoreCase = true)) {
                    part.delete()
                    throw IllegalStateException("Prüfsumme stimmt nicht – Datei verworfen, bitte erneut laden")
                }
                target.delete()
                if (!part.renameTo(target)) throw IllegalStateException("Datei konnte nicht abgelegt werden")
                download.value = DownloadUi(message = "✓ ${info.label} installiert")
            } catch (e: Exception) {
                Log.w("ModelStore", "Download ${info.file}", e)
                download.value = DownloadUi(message = "Download fehlgeschlagen: ${e.message}", error = true)
            }
        }
    }

    fun cancelDownload() { job?.cancel(); download.value = DownloadUi(message = "Download abgebrochen (wird beim nächsten Mal fortgesetzt)") }

    /** Lädt mit Fortsetzung (Range), falls schon ein Teil da ist. */
    private fun CoroutineScope.fetch(info: ModelInfo, part: File) {
        var have = if (part.exists()) part.length() else 0L
        if (have >= info.bytes) { part.delete(); have = 0 }
        var url = URL(URL_BASE + info.file)
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {        // Hugging Face leitet auf ein CDN um
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000; readTimeout = 30_000
                if (have > 0) setRequestProperty("Range", "bytes=$have-")
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects++ < 5) {
                url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue
            }
            if (code == 200) have = 0                     // Server liefert alles neu
            else if (code != 206) throw IllegalStateException("Server antwortet $code")
            break
        }
        RandomAccessFile(part, "rw").use { raf ->
            raf.setLength(have); raf.seek(have)
            conn.inputStream.use { inp ->
                val buf = ByteArray(64 * 1024)
                var done = have
                while (isActive) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    raf.write(buf, 0, n)
                    done += n
                    download.value = download.value.copy(done = done)
                }
            }
        }
        conn.disconnect()
        if (part.length() != info.bytes) throw IllegalStateException("Download unvollständig (${part.length() / 1_000_000} von ${info.bytes / 1_000_000} MB)")
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
