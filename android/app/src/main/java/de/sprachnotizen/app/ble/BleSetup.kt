package de.sprachnotizen.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import de.sprachnotizen.app.data.Prefs

/**
 * Einrichtung des Bluetooth-Abgleichs über den Companion Device Manager:
 * Android zeigt den Rekorder (wirbt nach Doppeldruck Taste 1) zur Auswahl, merkt ihn sich und
 * weckt die App, sobald er wieder wirbt – ohne Standort-Berechtigung und ohne Dauer-Scan.
 * Das Anmelde-Geheimnis kommt weiterhin nur per USB-Kopplung aufs Handy.
 */
object BleSetup {
    private const val TAG = "BleSetup"

    fun supported(ctx: Context) =
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&   // Android 8–11: RecorderWatchService
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    fun hasPermission(ctx: Context) = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun bluetoothOn(ctx: Context) = ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    /** Abgleich per Bluetooth möglich (eingerichtet, erlaubt, eingeschaltet) */
    fun canUse(ctx: Context) = Prefs(ctx).bleAddress != null && supported(ctx) && hasPermission(ctx) && bluetoothOn(ctx)

    /** Startet die Auswahl; [launch] zeigt den System-Dialog (IntentSender), [fail] meldet Fehler. */
    fun associate(ctx: Context, peer: BleTransport.Peer = BleTransport.RECORDER, launch: (IntentSender) -> Unit, fail: (String) -> Unit) {
        val cdm = ctx.getSystemService(CompanionDeviceManager::class.java) ?: return fail("Auf diesem Handy nicht verfügbar")
        val filter = BluetoothLeDeviceFilter.Builder()
            .setScanFilter(ScanFilter.Builder().setServiceUuid(ParcelUuid(peer.service)).build())
            .build()
        val req = AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(true).build()
        cdm.associate(req, object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(sender: IntentSender) = launch(sender)
            @Deprecated("vor Android 13")
            override fun onDeviceFound(sender: IntentSender) = launch(sender)
            override fun onFailure(error: CharSequence?) =
                fail("${peer.name} nicht gefunden – ${peer.wake} und erneut versuchen")
        }, null)
    }

    /** Ergebnis des System-Dialogs auswerten; liefert die Bluetooth-Adresse oder null. */
    fun addressFromResult(data: Intent?): String? {
        data ?: return null
        if (Build.VERSION.SDK_INT >= 33) {
            data.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
                ?.deviceMacAddress?.toString()?.uppercase()?.let { return it }
        }
        @Suppress("DEPRECATION")
        val any: Any? = data.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE)
        @SuppressLint("MissingPermission")
        return when (any) {
            is ScanResult -> any.device.address
            is android.bluetooth.BluetoothDevice -> any.address
            else -> null
        }
    }

    /** Nach erfolgreicher Auswahl: merken und Anwesenheit beobachten lassen. */
    fun remember(ctx: Context, address: String) {
        Prefs(ctx).bleAddress = address
        observe(ctx, address, true)
        RecorderWatchService.update(ctx)
    }

    /** Wieder eintragen (z. B. nach App-Update) – ohne Wirkung, wenn schon aktiv. */
    fun ensureObserving(ctx: Context) {
        if (supported(ctx)) Prefs(ctx).displayAddress?.let { observe(ctx, it, true) }
        val a = Prefs(ctx).bleAddress ?: return
        if (supported(ctx)) observe(ctx, a, true)
        RecorderWatchService.update(ctx)
    }

    fun forget(ctx: Context) {
        val a = Prefs(ctx).bleAddress ?: return
        release(ctx, a)
        Prefs(ctx).bleAddress = null
        RecorderWatchService.update(ctx)
    }

    /** Das Companion-Display braucht den Anwesenheits-Dienst */
    fun displaySupported(ctx: Context) = Build.VERSION.SDK_INT >= 31 && supported(ctx)

    fun rememberDisplay(ctx: Context, address: String) {
        Prefs(ctx).displayAddress = address
        observe(ctx, address, true)
    }

    fun forgetDisplay(ctx: Context) {
        val a = Prefs(ctx).displayAddress ?: return
        unbond(ctx, a)
        release(ctx, a)
        Prefs(ctx).displayAddress = null
    }

    /** Alte Bluetooth-Kopplung lösen (ab Android 16), damit das Display einen neuen Code zeigen kann. true = nichts mehr gekoppelt */
    @SuppressLint("MissingPermission")
    fun unbond(ctx: Context, address: String): Boolean {
        val dev = ctx.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address) ?: return false
        if (dev.bondState == BluetoothDevice.BOND_NONE) return true
        if (Build.VERSION.SDK_INT < 36) return false
        val cdm = ctx.getSystemService(CompanionDeviceManager::class.java) ?: return false
        return runCatching {
            cdm.myAssociations.firstOrNull { it.deviceMacAddress?.toString().equals(address, true) }?.let { cdm.removeBond(it.id) } == true
        }.onFailure { Log.w(TAG, "Kopplung lösen: ${it.message}") }.getOrDefault(false)
    }

    private fun release(ctx: Context, a: String) {
        observe(ctx, a, false)
        val cdm = ctx.getSystemService(CompanionDeviceManager::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) cdm?.myAssociations?.filter { it.deviceMacAddress?.toString().equals(a, true) }
                ?.forEach { cdm.disassociate(it.id) }
            else @Suppress("DEPRECATION") cdm?.disassociate(a)
        }.onFailure { Log.w(TAG, "Zuordnung lösen: ${it.message}") }
    }

    @SuppressLint("MissingPermission")
    private fun observe(ctx: Context, address: String, on: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        val cdm = ctx.getSystemService(CompanionDeviceManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 36) {
                val id = cdm.myAssociations.firstOrNull { it.deviceMacAddress?.toString().equals(address, true) }?.id
                    ?: return@runCatching Log.w(TAG, "Keine Zuordnung für $address")
                val r = ObservingDevicePresenceRequest.Builder().setAssociationId(id).build()
                if (on) cdm.startObservingDevicePresence(r) else cdm.stopObservingDevicePresence(r)
            } else {
                @Suppress("DEPRECATION")
                if (on) cdm.startObservingDevicePresence(address) else cdm.stopObservingDevicePresence(address)
            }
        }.onFailure { Log.w(TAG, "Anwesenheit beobachten ($on): ${it.message}") }
    }
}
