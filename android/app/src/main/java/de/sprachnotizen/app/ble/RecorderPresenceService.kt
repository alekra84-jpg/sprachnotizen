package de.sprachnotizen.app.ble

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.sprachnotizen.app.sync.SyncService

/**
 * Android meldet sich hier, sobald der eingerichtete Rekorder per Bluetooth wirbt (Taste 1 (BOOT) doppelt
 * am Rekorder) – auch wenn die App geschlossen ist. Dann startet der Abgleich im Hintergrund.
 */
@RequiresApi(31)
class RecorderPresenceService : CompanionDeviceService() {

    @Deprecated("bis Android 12L")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) start("Adresse")
    }

    @RequiresApi(33)
    override fun onDeviceAppeared(info: AssociationInfo) = start("Zuordnung ${info.id}")

    private fun start(why: String) {
        Log.i(TAG, "Rekorder in Reichweite ($why) – starte Abgleich")
        SyncService.startBle(this)
    }

    companion object { private const val TAG = "RecorderPresence" }
}
