package de.sprachnotizen.app.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import de.sprachnotizen.app.sync.Transport
import java.io.IOException

/** Vendor-Bulk-Schnittstelle des Rekorders (Interface-Klasse 0xFF, je ein Bulk-Endpunkt rein/raus). */
class UsbTransport private constructor(
    private val conn: UsbDeviceConnection,
    private val itf: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
) : Transport {

    private val rx = ByteArray(16384)

    override fun send(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            val n = conn.bulkTransfer(epOut, data, off, minOf(16384, data.size - off), 3000)
            if (n <= 0) throw IOException("USB-Senden fehlgeschlagen")
            off += n
        }
    }

    override fun receive(timeoutMs: Int): ByteArray? {
        val n = conn.bulkTransfer(epIn, rx, rx.size, timeoutMs)
        return if (n > 0) rx.copyOf(n) else null
    }

    override fun close() {
        runCatching { conn.releaseInterface(itf) }
        runCatching { conn.close() }
    }

    companion object {
        const val VID = 0x303A
        const val PID = 0x4021

        fun isRecorder(d: UsbDevice) = d.vendorId == VID && d.productId == PID

        fun find(m: UsbManager): UsbDevice? = m.deviceList.values.firstOrNull { isRecorder(it) }

        fun open(m: UsbManager, d: UsbDevice): UsbTransport {
            for (i in 0 until d.interfaceCount) {
                val itf = d.getInterface(i)
                if (itf.interfaceClass != UsbConstants.USB_CLASS_VENDOR_SPEC) continue
                var epIn: UsbEndpoint? = null
                var epOut: UsbEndpoint? = null
                for (e in 0 until itf.endpointCount) {
                    val ep = itf.getEndpoint(e)
                    if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                    if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
                }
                if (epIn == null || epOut == null) continue
                val conn = m.openDevice(d) ?: throw IOException("Keine USB-Berechtigung")
                if (!conn.claimInterface(itf, true)) { conn.close(); throw IOException("USB-Schnittstelle belegt") }
                return UsbTransport(conn, itf, epIn, epOut)
            }
            throw IOException("Rekorder ohne Abgleich-Schnittstelle (Firmware zu alt?)")
        }
    }
}
