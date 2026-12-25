package de.sprachnotizen.app.ble

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.display.DisplayService
import de.sprachnotizen.app.sync.SyncService

/**
 * Android meldet sich hier, sobald der eingerichtete Rekorder per Bluetooth wirbt (Taste 1 (BOOT) doppelt
 * am Rekorder) – auch wenn die App geschlossen ist. Dann startet der Abgleich im Hintergrund.
 * Für das Companion-Display (SYNC dort) startet stattdessen der DisplayService.
 */
@RequiresApi(31)
class RecorderPresenceService : CompanionDeviceService() {

    @Deprecated("bis Android 12L")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) start(address, "Adresse")
    }

    @RequiresApi(33)
    override fun onDeviceAppeared(info: AssociationInfo) = start(info.deviceMacAddress?.toString(), "Zuordnung ${info.id}")

    private fun start(address: String?, why: String) {
        if (address != null && address.equals(Prefs(this).displayAddress, true)) {
            Log.i(TAG, "Display in Reichweite ($why)")
            return DisplayService.start(this)
        }
        // Während der Einrichtung des Displays ist seine Adresse noch nicht gemerkt
        if (address != null && !address.equals(Prefs(this).bleAddress, true)) return
        Log.i(TAG, "Rekorder in Reichweite ($why) – starte Abgleich")
        SyncService.startBle(this)
    }

    companion object { private const val TAG = "RecorderPresence" }
}
