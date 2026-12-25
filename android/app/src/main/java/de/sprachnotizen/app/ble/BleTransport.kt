package de.sprachnotizen.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import de.sprachnotizen.app.sync.Transport
import java.io.IOException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Abgleich über Bluetooth LE: derselbe Byte-Strom wie über USB (docs/protocol.md).
 * RX (Handy -> Rekorder): Schreiben mit Antwort (verschlüsselt), TX: Benachrichtigungen.
 * Dasselbe Verfahren bedient auch das Companion-Display ([DISPLAY]), dort mit eigenem Protokoll (Paket display).
 * Beim ersten Mal koppelt Android auf Bluetooth-Ebene (einmalige Rückfrage).
 */
@SuppressLint("MissingPermission")   // BLUETOOTH_CONNECT prüft der Aufrufer
class BleTransport private constructor(private val gatt: BluetoothGatt, private val cb: Callback, private val peer: Peer) : Transport {

    /** Gegenstelle: UUIDs, Wunsch-MTU, Obergrenze je Schreibvorgang und Hinweis, wenn sie nicht antwortet */
    class Peer(val service: UUID, val rx: UUID, val tx: UUID, val mtu: Int, val maxWrite: Int, val name: String, val wake: String)

    val mtu get() = cb.mtu

    private lateinit var rx: BluetoothGattCharacteristic

    override fun send(data: ByteArray) {
        val chunk = (cb.mtu - 3).coerceIn(20, peer.maxWrite)
        var off = 0
        while (off < data.size) {
            val part = data.copyOfRange(off, minOf(data.size, off + chunk))
            cb.writes.clear()
            // Android lehnt ab, solange ein anderer Vorgang (z. B. Kopplung/Verschlüsselung) läuft:
            // kurz warten und erneut versuchen statt abzubrechen
            var code = -1
            val until = System.currentTimeMillis() + 10_000
            while (true) {
                if (!cb.connected) throw IOException("Bluetooth getrennt")
                code = writeOnce(part)
                if (code == 0 || System.currentTimeMillis() > until) break
                Thread.sleep(100)
            }
            if (code != 0) throw IOException("Bluetooth: Schreiben nicht möglich (Code $code)")
            val status = cb.writes.poll(15, TimeUnit.SECONDS) ?: throw IOException("Bluetooth: keine Antwort")
            if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("Bluetooth: Schreiben fehlgeschlagen ($status)")
            off += part.size
        }
    }

    /** 0 = angenommen, sonst Android-Fehlercode */
    private fun writeOnce(part: ByteArray): Int =
        if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeCharacteristic(rx, part, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        } else {
            @Suppress("DEPRECATION")
            rx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            rx.value = part
            @Suppress("DEPRECATION")
            if (gatt.writeCharacteristic(rx)) 0 else 1
        }

    override fun receive(timeoutMs: Int): ByteArray? {
        if (!cb.connected) throw IOException("Bluetooth getrennt")
        return cb.incoming.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
    }

    override fun close() {
        runCatching { gatt.disconnect() }
        runCatching { gatt.close() }
    }

    class Callback(private val peer: Peer) : BluetoothGattCallback() {
        @Volatile var connected = false
        @Volatile var mtu = 23
        val incoming = LinkedBlockingQueue<ByteArray>()
        val writes = LinkedBlockingQueue<Int>()
        val events = LinkedBlockingQueue<String>()

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            connected = newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS
            events.add(if (connected) "connected" else "disconnected:$status")
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.add("services:$status") }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this.mtu = mtu
            events.add("mtu")
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { events.add("cccd:$status") }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { writes.add(status) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.add(value.copyOf())
        }
        @Deprecated("vor Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) incoming.add(c.value.copyOf())
        }

        fun await(prefix: String, timeoutMs: Long): String {
            val until = System.currentTimeMillis() + timeoutMs
            while (true) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) throw IOException("Bluetooth: Zeitüberschreitung ($prefix)")
                val e = events.poll(left, TimeUnit.MILLISECONDS) ?: continue
                if (e.startsWith("disconnected") && prefix != "disconnected") throw IOException("${peer.name} nicht erreichbar – ${peer.wake}")
                if (e.startsWith(prefix)) return e
            }
        }
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("5e7d0001-8c3a-4b8e-9f2d-6a1c2b3d4e5f")
        val RX: UUID = UUID.fromString("5e7d0002-8c3a-4b8e-9f2d-6a1c2b3d4e5f")
        val TX: UUID = UUID.fromString("5e7d0003-8c3a-4b8e-9f2d-6a1c2b3d4e5f")
        val RECORDER = Peer(SERVICE, RX, TX, 247, 244, "Rekorder", "am Rekorder Taste 1 doppelt drücken")
        val DISPLAY = Peer(UUID.fromString("52c30001-3c4b-478c-b807-f75376de3d09"), UUID.fromString("52c30002-3c4b-478c-b807-f75376de3d09"),
            UUID.fromString("52c30003-3c4b-478c-b807-f75376de3d09"), 512, 509, "Display", "am Display SYNC antippen")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Verbindet, koppelt bei Bedarf, richtet MTU und Benachrichtigungen ein. */
        fun open(ctx: Context, address: String, peer: Peer = RECORDER, status: (String) -> Unit = {}): BleTransport {
            val bm = ctx.getSystemService(BluetoothManager::class.java)
            val adapter = bm?.adapter ?: throw IOException("Kein Bluetooth auf diesem Handy")
            if (!adapter.isEnabled) throw IOException("Bluetooth ist ausgeschaltet")
            val dev = adapter.getRemoteDevice(address)
            if (dev.bondState != BluetoothDevice.BOND_BONDED) {
                status("Bluetooth-Kopplung bestätigen …")
                bond(ctx, dev, peer)
            }
            status("Verbinde per Bluetooth …")
            val cb = Callback(peer)
            val gatt = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
                ?: throw IOException("Bluetooth-Verbindung nicht möglich")
            try {
                cb.await("connected", 20_000)
                gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                gatt.requestMtu(peer.mtu)
                runCatching { cb.await("mtu", 5_000) }
                if (!gatt.discoverServices()) throw IOException("Bluetooth: Dienste nicht lesbar")
                val s = cb.await("services", 10_000)
                if (s != "services:0") throw IOException("Bluetooth: Dienste nicht lesbar ($s)")
                val svc = gatt.getService(peer.service) ?: throw IOException("Gerät ist kein Sprachnotizen-${peer.name}")
                val rx = svc.getCharacteristic(peer.rx)
                val tx = svc.getCharacteristic(peer.tx)
                if (rx == null || tx == null) throw IOException("${peer.name}-Firmware passt nicht zur App")
                gatt.setCharacteristicNotification(tx, true)
                val d = tx.getDescriptor(CCCD) ?: throw IOException("${peer.name}-Firmware passt nicht zur App")
                if (Build.VERSION.SDK_INT >= 33) {
                    gatt.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(d)
                }
                cb.await("cccd", 10_000)
                // Kopplung/Verschlüsselung, die der Rekorder beim Verbinden anstößt, erst abschließen lassen
                val t0 = System.currentTimeMillis()
                while (dev.bondState == BluetoothDevice.BOND_BONDING && System.currentTimeMillis() - t0 < 30_000) Thread.sleep(200)
                return BleTransport(gatt, cb, peer).also { it.rx = rx }
            } catch (e: Exception) {
                runCatching { gatt.disconnect() }
                runCatching { gatt.close() }
                throw e
            }
        }

        /** Einmalige Kopplung auf Bluetooth-Ebene (verschlüsselte Verbindung). Android fragt einmal nach. */
        fun bond(ctx: Context, dev: BluetoothDevice, peer: Peer = RECORDER, timeoutMs: Long = 60_000) {
            if (dev.bondState == BluetoothDevice.BOND_BONDED) return
            val result = LinkedBlockingQueue<Int>()
            val rcv = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
                        i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (d?.address != dev.address) return
                    val st = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    if (st != BluetoothDevice.BOND_BONDING) result.add(st)
                }
            }
            ContextCompat.registerReceiver(ctx, rcv, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
            try {
                if (dev.bondState != BluetoothDevice.BOND_BONDING && !dev.createBond()) throw IOException("Bluetooth-Kopplung nicht möglich")
                val st = result.poll(timeoutMs, TimeUnit.MILLISECONDS)
                if (st != BluetoothDevice.BOND_BONDED) throw IOException("Bluetooth-Kopplung abgebrochen – ${peer.wake} und erneut versuchen")
            } finally {
                runCatching { ctx.unregisterReceiver(rcv) }
            }
        }
    }
}
