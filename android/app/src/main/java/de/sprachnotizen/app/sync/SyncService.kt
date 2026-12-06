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
import de.sprachnotizen.app.data.NotesDb
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.usb.UsbTransport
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
        val db = NotesDb(this)
        val profile = prefs.profile ?: return finish("Bitte zuerst Profil wählen", true)
        val um = getSystemService(Context.USB_SERVICE) as UsbManager
        val dev = UsbTransport.find(um) ?: return finish("Rekorder nicht per USB verbunden", true)
        if (!um.hasPermission(dev)) return finish("USB-Berechtigung fehlt", true)

        var t: UsbTransport? = null
        try {
            t = UsbTransport.open(um, dev)
            val id = SyncIdentity(prefs.deviceId, prefs.secret, profile, "${Build.MANUFACTURER} ${Build.MODEL}")
            val audioDir = File(filesDir, "audio")
            val r = SyncClient(t, id, audioDir).run(object : SyncListener {
                override fun status(text: String) = update { it.copy(message = text) }
                override fun pairCode(code: Int?) = update { it.copy(pairCode = code) }
                override fun progress(done: Int, total: Int) = update { it.copy(done = done, total = total) }
                override fun alreadyHave(id: String) = db.exists(id)
                override fun audioReceived(note: RemoteNote, file: File): Boolean {
                    db.upsert(Note(note.id, note.created, note.durationMs, profile, "audio", audioPath = file.absolutePath))
                    update { it.copy(revision = it.revision + 1) }
                    return true
                }
            })
            prefs.pairedRecorder = r.recorderSerial
            prefs.lastSync = System.currentTimeMillis()
            if (r.rejected > 0) Log.w(TAG, "Abgleich: ${r.rejected} Aufnahme(n) eines fremden Profils abgelehnt")
            finish(SyncState.ui.value.message, false)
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
        private const val TAG = "SyncService"
        private const val CHANNEL = "sync"
    }
}
