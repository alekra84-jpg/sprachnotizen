package de.sprachnotizen.app.ble

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.sync.SyncService
import de.sprachnotizen.app.sync.SyncState

/**
 * Bluetooth-Abgleich auf Android 8–11 (z. B. Arbeitshandy Galaxy XCover 4s, Android 11).
 * Dort gibt es den Anwesenheits-Dienst des Companion Device Managers noch nicht. Stattdessen hält dieser
 * Dienst eine Hintergrundverbindung (autoConnect) zum eingerichteten Rekorder bereit: Der Bluetooth-Chip
 * verbindet von selbst, sobald der Rekorder wirbt (Taste 1 doppelt). Dann wird getrennt – der Rekorder
 * wirbt nach einer Trennung ohne BYE weiter – und der normale Abgleich (SyncService) gestartet.
 * Braucht keinen Standort, aber einen dauerhaften, stillen Hinweis (Vordergrunddienst).
 */
class RecorderWatchService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null

    private val btState = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> main.post { arm() }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> main.post { disarm() }
            }
        }
    }

    private val cb = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState != BluetoothProfile.STATE_CONNECTED) return
            Log.i(TAG, "Rekorder in Reichweite – starte Abgleich")
            main.post {
                disarm()
                SyncService.startBle(this@RecorderWatchService)
                main.postDelayed(::rearmWhenIdle, REARM_MS)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Bluetooth-Bereitschaft", NotificationManager.IMPORTANCE_MIN)
            .apply { setShowBadge(false) })
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Wartet auf den Rekorder")
            .setContentText("Abgleich startet, sobald am Rekorder Taste 1 doppelt gedrückt wird")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTE_ID, n)
        registerReceiver(btState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!needed(this)) { stopSelf(); return START_NOT_STICKY }
        main.post { arm() }
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(btState) }
        disarm()
        super.onDestroy()
    }

    /** Hintergrundverbindung anlegen (nur eine, nicht während eines Abgleichs). */
    @SuppressLint("MissingPermission")
    private fun arm() {
        if (gatt != null || SyncState.ui.value.running) return
        val addr = Prefs(this).bleAddress ?: return
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        if (!adapter.isEnabled) return
        gatt = runCatching { adapter.getRemoteDevice(addr).connectGatt(this, true, cb, BluetoothDevice.TRANSPORT_LE) }
            .onFailure { Log.w(TAG, "Bereitschaft nicht möglich: ${it.message}") }.getOrNull()
        Log.i(TAG, "Bereit für $addr: ${gatt != null}")
    }

    @SuppressLint("MissingPermission")
    private fun disarm() {
        gatt?.let { runCatching { it.disconnect(); it.close() } }
        gatt = null
    }

    /** Nach einem Abgleich wieder bereit sein – erst wenn er fertig ist (der Rekorder schaltet dann ab). */
    private fun rearmWhenIdle() {
        if (SyncState.ui.value.running) main.postDelayed(::rearmWhenIdle, REARM_MS) else arm()
    }

    companion object {
        private const val TAG = "RecorderWatch"
        private const val CHANNEL = "ble_watch"
        private const val NOTE_ID = 3
        private const val REARM_MS = 30_000L

        /** Nur Android 8–11 mit eingerichtetem Rekorder; ab Android 12 weckt der Anwesenheits-Dienst die App. */
        fun needed(ctx: Context) = Build.VERSION.SDK_INT < 31 && Prefs(ctx).bleAddress != null

        /** Dienst passend zum Zustand starten oder beenden. */
        fun update(ctx: Context) {
            val i = Intent(ctx, RecorderWatchService::class.java)
            if (needed(ctx)) runCatching { ctx.startForegroundService(i) }.onFailure { Log.w(TAG, "Start: ${it.message}") }
            else ctx.stopService(i)
        }
    }
}

/** Nach Neustart oder App-Update die Bluetooth-Bereitschaft wiederherstellen (nur Android 8–11). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            RecorderWatchService.update(ctx)
    }
}
