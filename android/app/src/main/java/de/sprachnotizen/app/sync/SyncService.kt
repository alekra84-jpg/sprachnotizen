package de.sprachnotizen.app.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import de.sprachnotizen.app.data.Note
import de.sprachnotizen.app.data.NoteStatus
import de.sprachnotizen.app.transcribe.Transcription
import de.sprachnotizen.app.whisper.AudioPrep
import de.sprachnotizen.app.whisper.ModelStore
import de.sprachnotizen.app.whisper.WavFormatException
import de.sprachnotizen.app.data.NotesDb
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.usb.UsbTransport
import de.sprachnotizen.app.ble.BleSetup
import de.sprachnotizen.app.ble.BleTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Zustand des Abgleichs für die Oberfläche */
data class SyncUi(
    val running: Boolean = false,
    val message: String = "",
    val pairCode: Int? = null,
    val done: Int = 0,
    val total: Int = 0,
    val error: Boolean = false,
    val revision: Int = 0,            // erhöht sich bei neuen Notizen
)

object SyncState {
    val ui = MutableStateFlow(SyncUi())
    val state: StateFlow<SyncUi> get() = ui
}

/** Führt einen Abgleich als Vordergrunddienst aus (Android erlaubt so längere USB-Übertragungen). */
class SyncService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (SyncState.ui.value.running) return START_NOT_STICKY
        startForegroundCompat()
        SyncState.ui.value = SyncState.ui.value.copy(running = true, message = "Verbinde …", error = false, done = 0, total = 0)
        scope.launch {
            runSync()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun runSync() {
        val prefs = Prefs(this)
        val db = NotesDb.get(this)
        val profile = prefs.profile ?: return finish("Bitte zuerst Profil wählen", true)
        val um = getSystemService(Context.USB_SERVICE) as UsbManager
        // USB hat Vorrang (schneller, lädt); sonst Bluetooth, wenn eingerichtet
        val usbDev = UsbTransport.find(um)?.takeIf { um.hasPermission(it) }
        val bleAddr = prefs.bleAddress
        if (usbDev == null && (bleAddr == null || !BleSetup.canUse(this))) {
            return finish(if (UsbTransport.find(um) != null) "USB-Berechtigung fehlt" else "Rekorder nicht per USB verbunden", true)
        }
        val viaBle = usbDev == null
        if (ModelStore.installed(this).isEmpty()) return finish(
            "Kein Whisper-Modell – Aufnahmen bleiben auf dem Rekorder. Modell in den Einstellungen (⚙) einrichten " +
                "oder per USB vom PC nach Android/data/de.sprachnotizen.app/files/models kopieren.", true
        )

        var t: Transport? = null
        var formatErrors = 0
        try {
            t = if (!viaBle) UsbTransport.open(um, usbDev!!)
            else BleTransport.open(this, bleAddr!!, BleTransport.RECORDER) { s -> update { it.copy(message = s) } }
            val id = SyncIdentity(prefs.deviceId, prefs.secret, profile, "${Build.MANUFACTURER} ${Build.MODEL}")
            val audioDir = File(filesDir, "inbox/$profile")
            val listener = object : SyncListener {
                override fun status(text: String) = update { it.copy(message = text) }
                override fun pairCode(code: Int?) = update { it.copy(pairCode = code) }
                override fun progress(done: Int, total: Int) = update { it.copy(done = done, total = total) }
                override fun alreadyHave(id: String) = db.exists(id)
                override fun textsToSend() = db.unsent(profile).map { OutgoingText(it.id, it.text, it.category) }
                override fun textSent(id: String) = db.markSent(id)
                override fun updatesToSend() = db.unsentUpdates(profile).map { OutgoingText(it.id, it.text, it.category) }
                override fun updateSent(id: String) = db.updateSent(id)
                override fun deletionsToSend() = db.pendingDeletions(profile)
                override fun deletionSent(id: String) = db.deletionSent(id)
                override fun deletedOnRecorder(id: String) {
                    if (db.deleteFromRecorder(id)) update { it.copy(revision = it.revision + 1) }
                }
                override fun audioReceived(note: RemoteNote, file: File): Boolean {
                    // Format gleich prüfen: falsches Format nicht bestätigen, Aufnahme bleibt auf dem Rekorder
                    try { AudioPrep.readWav(file) } catch (e: WavFormatException) {
                        Log.w(TAG, "${note.id}: ${e.message}")
                        formatErrors++
                        file.delete()
                        return false
                    }
                    db.upsert(Note(note.id, note.created, note.durationMs, profile, NoteStatus.WAITING, audioPath = file.absolutePath))
                    update { it.copy(revision = it.revision + 1) }
                    return true
                }
            }
            val client = SyncClient(t, id, audioDir)
            var r = client.run(listener, bye = !viaBle)
            Transcription.enqueue(this)
            if (viaBle) {
                // Bluetooth ist nur kurz an: angemeldet bleiben, bis die Texte fertig sind, und sie gleich zurückschicken
                if (db.count(NoteStatus.WAITING, NoteStatus.WORKING) > 0) {
                    update { it.copy(message = "Wandle in Text um – Texte gehen gleich zurück …") }
                    val until = System.currentTimeMillis() + 5 * 60_000
                    var nextPing = System.currentTimeMillis() + 60_000
                    while (db.count(NoteStatus.WAITING, NoteStatus.WORKING) > 0 && System.currentTimeMillis() < until) {
                        Thread.sleep(2000)
                        if (System.currentTimeMillis() > nextPing) { client.keepAlive(); nextPing += 60_000 }
                    }
                    val r2 = runCatching { SyncClient(t, id, audioDir).run(listener) }.getOrNull()
                    if (r2 != null) r = r.copy(textsSent = r.textsSent + r2.textsSent, updatesSent = r.updatesSent + r2.updatesSent)
                } else client.bye()
            }
            prefs.pairedRecorder = r.recorderSerial
            prefs.lastSync = System.currentTimeMillis()
            if (r.rejected > 0) Log.w(TAG, "Abgleich: ${r.rejected} Aufnahme(n) eines fremden Profils abgelehnt")
            val waiting = db.count(NoteStatus.WAITING, NoteStatus.WORKING)
            val msg = buildString {
                if (viaBle) append("Bluetooth: ")
                append(if (r.transferred == 0) "Abgleich fertig, nichts Neues" else "✓ ${r.transferred} Notiz${if (r.transferred == 1) "" else "en"} übertragen")
                if (waiting > 0) append(", $waiting in Umwandlung")
                if (r.textsSent > 0) append(", ${r.textsSent} Text${if (r.textsSent == 1) "" else "e"} zurückgeschickt")
                if (r.updatesSent > 0) append(", ${r.updatesSent} Änderung${if (r.updatesSent == 1) "" else "en"} übertragen")
                val del = r.deletionsSent + r.deletedHere
                if (del > 0) append(", $del Löschung${if (del == 1) "" else "en"} abgeglichen")
                if (formatErrors > 0) append("\n$formatErrors Aufnahme(n) mit falschem Audioformat – bleiben auf dem Rekorder")
            }
            finish(msg, formatErrors > 0)
        } catch (e: ProtoException) {
            Log.w(TAG, "Abgleich: ${e.code}", e)
            finish(e.message ?: e.code, true)
        } catch (e: Exception) {
            Log.w(TAG, "Abgleich abgebrochen", e)
            finish("Abgebrochen: ${e.message}", true)
        } finally {
            t?.close()
        }
    }

    private fun update(f: (SyncUi) -> SyncUi) { SyncState.ui.value = f(SyncState.ui.value) }

    private fun finish(msg: String, error: Boolean) =
        update { it.copy(running = false, message = msg, error = error, pairCode = null, revision = it.revision + 1) }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Abgleich", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Abgleich mit Rekorder")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)
    }

    companion object {
        /** Startet einen Abgleich, wenn der Rekorder steckt und die USB-Berechtigung besteht (z. B. nach der Umwandlung). */
        fun startIfAttached(ctx: Context) {
            val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            val dev = UsbTransport.find(um) ?: return
            if (!um.hasPermission(dev) || SyncState.ui.value.running) return
            try { ctx.startForegroundService(Intent(ctx, SyncService::class.java)) }
            catch (e: Exception) { Log.w(TAG, "Abgleich nach Umwandlung nicht startbar: ${e.message}") }
        }

        /** Abgleich per Bluetooth (Rekorder wirbt gerade), z. B. aus RecorderPresenceService. */
        fun startBle(ctx: Context) {
            if (Prefs(ctx).bleAddress == null || SyncState.ui.value.running) return
            try { ctx.startForegroundService(Intent(ctx, SyncService::class.java)) }
            catch (e: Exception) { Log.w(TAG, "Bluetooth-Abgleich nicht startbar: ${e.message}") }
        }

        private const val TAG = "SyncService"
        private const val CHANNEL = "sync"
    }
}
