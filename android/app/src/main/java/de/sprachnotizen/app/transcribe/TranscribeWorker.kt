package de.sprachnotizen.app.transcribe

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.sprachnotizen.app.data.NoteStatus
import de.sprachnotizen.app.data.NotesDb
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.organizer.Organizer
import de.sprachnotizen.app.whisper.ModelStore
import de.sprachnotizen.app.whisper.WavFormatException
import de.sprachnotizen.app.whisper.WhisperTranscriber
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Fortschritt der Umwandlung für die Oberfläche */
data class TranscribeUi(val running: Boolean = false, val current: String? = null, val done: Int = 0, val total: Int = 0, val revision: Int = 0)

object TranscribeState {
    val ui = MutableStateFlow(TranscribeUi())
    internal fun update(f: (TranscribeUi) -> TranscribeUi) { ui.value = f(ui.value) }
}

/**
 * Wandelt alle wartenden Notizen nacheinander mit Whisper in Text um – als Vordergrund-Arbeit,
 * damit Android sie nicht abbricht. Abbruch, Neustart, Absturz: offene Einträge werden beim
 * nächsten Start fortgesetzt (IN_ARBEIT -> WARTET).
 */
class TranscribeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    private val db = NotesDb.get(ctx)
    private val prefs = Prefs(ctx)

    override suspend fun doWork(): Result {
        db.resetWorking()
        val model = Transcription.modelFile(applicationContext, prefs)
        if (model == null) {
            Log.w(TAG, "Kein Whisper-Modell – Umwandlung wartet")
            return Result.success()
        }
        var done = 0
        var total = db.count(NoteStatus.WAITING)
        if (total == 0) return Result.success()
        TranscribeState.update { it.copy(running = true, done = 0, total = total) }
        foreground(1, total)

        // Automatisch: schnellste Zahl aus dem Geschwindigkeitstest, sonst Anzahl großer Kerne
        val threads = prefs.threads.takeIf { it > 0 } ?: prefs.speed(model.name)?.second ?: WhisperTranscriber.defaultThreads()
        try {
            WhisperTranscriber(model, threads, prefs.vocabulary).use { w ->
                while (!isStopped) {
                    val n = db.nextWaiting() ?: break
                    total = done + db.count(NoteStatus.WAITING)
                    foreground(done + 1, total)
                    db.setStatus(n.id, NoteStatus.WORKING)
                    TranscribeState.update { it.copy(current = n.id, done = done, total = total, revision = it.revision + 1) }
                    try {
                        val f = n.audioPath?.let(::File)
                        if (f == null || !f.exists()) throw WavFormatException("Audiodatei fehlt")
                        val c = Categorizer.categorize(w.transcribe(f), n.profile)
                        db.setText(n.id, c.text, c.category, w.lastComputeMs)
                        // Einkauf/Termin/Erinnerung übernehmen; ein Fehler dort darf die Notiz nicht betreffen
                        if (n.profile == "private" && Organizer.enabled(prefs)) runCatching {
                            Organizer.get(applicationContext).importer.import(n.id, c.category, c.text, n.created)
                        }.onFailure { Log.w(TAG, "Übernahme ${n.id} fehlgeschlagen", it) }
                        Log.i(TAG, "${n.id}: ${w.lastAudioMs} ms Audio in ${w.lastComputeMs} ms (${model.name}, $threads Threads)")
                    } catch (e: WavFormatException) {
                        db.setStatus(n.id, NoteStatus.FAILED, e.message ?: "Falsches Audioformat")
                    } catch (e: Exception) {
                        Log.w(TAG, "Umwandlung ${n.id} fehlgeschlagen", e)
                        db.setStatus(n.id, NoteStatus.FAILED, "Umwandlung fehlgeschlagen: ${e.message}")
                    }
                    done++
                    TranscribeState.update { it.copy(current = null, done = done, revision = it.revision + 1) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Whisper nicht startbar", e)
        } finally {
            if (isStopped) db.resetWorking()
            TranscribeState.update { it.copy(running = false, current = null, revision = it.revision + 1) }
        }
        // Rekorder steckt noch: fertige Texte gleich zurückschicken
        if (done > 0) de.sprachnotizen.app.sync.SyncService.startIfAttached(applicationContext)
        return Result.success()
    }

    private suspend fun foreground(i: Int, total: Int) {
        try { setForeground(info(i, total)) } catch (e: Exception) {
            Log.w(TAG, "Vordergrund nicht erlaubt, arbeite trotzdem weiter: ${e.message}")
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(1, 1)

    private fun info(i: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Umwandlung in Text", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Wandle $i von $total um …")
            .setProgress(total, i - 1, false)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIF_ID, n)
    }

    companion object {
        private const val TAG = "Transcribe"
        private const val CHANNEL = "transcribe"
        private const val NOTIF_ID = 2
    }
}

object Transcription {
    private const val WORK = "transcribe"

    /** Startet die Umwandlung (hängt sich hinter eine laufende an, damit nichts liegen bleibt). */
    fun enqueue(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<TranscribeWorker>().build()
        )
    }

    /** Beim App-Start: offene Arbeit fortsetzen, Kategorien nach verbesserter Erkennung nachziehen. */
    fun resumeIfNeeded(ctx: Context) {
        val db = NotesDb.get(ctx)
        val prefs = Prefs(ctx)
        if (prefs.categorizerVersion < Categorizer.VERSION) {
            db.recategorize { note -> Categorizer.categorize(note.text, note.profile).let { it.category to it.text } }
            prefs.categorizerVersion = Categorizer.VERSION
        }
        if (db.count(NoteStatus.WAITING, NoteStatus.WORKING) > 0) enqueue(ctx)
    }

    fun modelFile(ctx: Context, prefs: Prefs): File? {
        val installed = ModelStore.installed(ctx)
        return installed.firstOrNull { it.name == prefs.model }
            ?: installed.firstOrNull { it.name == ModelStore.SMALL }
            ?: installed.firstOrNull { it.name == ModelStore.BASE }
            ?: installed.firstOrNull()
    }
}
