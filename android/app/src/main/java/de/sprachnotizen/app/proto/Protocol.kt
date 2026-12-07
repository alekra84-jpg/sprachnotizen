package de.sprachnotizen.app.proto

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Abgleich-Protokoll (docs/protocol.md), identisch zur Firmware (firmware/main/core/sync_proto.c).
 *
 * Rahmen: 'S' 'N' | ver | type | seq(u16 LE) | flags(u16 LE) | len(u32 LE) | payload | crc32(u32 LE)
 */
object Proto {
    const val VERSION = 1
    const val HDR_LEN = 12
    const val CRC_LEN = 4
    const val MAX_PAYLOAD = 64 * 1024
    const val RESP = 0x80

    const val HELLO = 0x01
    const val PAIR_REQUEST = 0x02
    const val PAIR_STATUS = 0x03
    const val AUTH_BEGIN = 0x04
    const val AUTH = 0x05
    const val SET_TIME = 0x06
    const val LIST_PENDING = 0x10
    const val GET_AUDIO = 0x11
    const val ACK_AUDIO = 0x12
    const val PUT_TEXT = 0x20
    const val PUT_UPDATE = 0x21
    const val DELETE = 0x22
    const val LIST_DELETED = 0x23
    const val ACK_DELETED = 0x24
    const val BYE = 0x30
    const val AUDIO_DATA = 0x91
    const val ERROR = 0xFF

    fun crc32(data: ByteArray, off: Int = 0, len: Int = data.size): Long =
        CRC32().apply { update(data, off, len) }.value

    fun encode(type: Int, seq: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= MAX_PAYLOAD)
        val b = ByteBuffer.allocate(HDR_LEN + payload.size + CRC_LEN).order(ByteOrder.LITTLE_ENDIAN)
        b.put('S'.code.toByte()).put('N'.code.toByte()).put(VERSION.toByte()).put(type.toByte())
        b.putShort(seq.toShort()).putShort(0).putInt(payload.size).put(payload)
        val arr = b.array()
        b.putInt(crc32(arr, 0, HDR_LEN + payload.size).toInt())
        return arr
    }
}

class Frame(val version: Int, val type: Int, val seq: Int, val payload: ByteArray) {
    val text: String get() = String(payload, Charsets.UTF_8)
}

/**
 * Zustandsbehafteter Parser: Bytes in beliebigen Stücken, liefert vollständige Rahmen.
 * Bei Fehlern (falsche CRC, unmögliche Länge) wird ein Byte verworfen und der Rest neu geprüft.
 */
class FrameParser {
    private val buf = ByteArray(Proto.HDR_LEN + Proto.MAX_PAYLOAD + Proto.CRC_LEN)
    private var have = 0
    private val queue = ArrayDeque<Byte>()
    var badFrames = 0
        private set

    fun feed(data: ByteArray, off: Int = 0, len: Int = data.size): List<Frame> {
        val out = ArrayList<Frame>()
        for (i in off until off + len) queue.addLast(data[i])
        while (queue.isNotEmpty()) push(queue.removeFirst(), out)
        return out
    }

    private fun push(b: Byte, out: MutableList<Frame>) {
        buf[have++] = b
        if (have == 1 && b != 'S'.code.toByte()) { have = 0; return }
        if (have == 2 && b != 'N'.code.toByte()) { resync(); return }
        if (have < Proto.HDR_LEN) return
        val plen = le32(buf, 8)
        if (plen < 0 || plen > Proto.MAX_PAYLOAD) { badFrames++; resync(); return }
        val total = Proto.HDR_LEN + plen + Proto.CRC_LEN
        if (have < total) return
        val crc = le32(buf, Proto.HDR_LEN + plen).toLong() and 0xFFFFFFFFL
        if (crc != Proto.crc32(buf, 0, Proto.HDR_LEN + plen)) { badFrames++; resync(); return }
        out += Frame(
            buf[2].toInt() and 0xFF, buf[3].toInt() and 0xFF,
            (buf[4].toInt() and 0xFF) or ((buf[5].toInt() and 0xFF) shl 8),
            buf.copyOfRange(Proto.HDR_LEN, Proto.HDR_LEN + plen)
        )
        have = 0
    }

    /** Erstes Byte verwerfen, den Rest vorne wieder in die Warteschlange stellen */
    private fun resync() {
        for (i in have - 1 downTo 1) queue.addFirst(buf[i])
        have = 0
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
}

object Crypto {
    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { mac.update(it) }
        return mac.doFinal()
    }

    /** 6-stelliger Kopplungscode, gleich wie auf dem Rekorder */
    fun pairCode(secret: ByteArray, deviceId: String): Int {
        val m = hmac(secret, "SN-PAIR".toByteArray(), deviceId.toByteArray())
        val v = ((m[0].toLong() and 0xFF) shl 24) or ((m[1].toLong() and 0xFF) shl 16) or
            ((m[2].toLong() and 0xFF) shl 8) or (m[3].toLong() and 0xFF)
        return (v % 1_000_000L).toInt()
    }

    fun authMac(secret: ByteArray, fromApp: Boolean, nonceDev: ByteArray, nonceApp: ByteArray, deviceId: String): ByteArray =
        if (fromApp) hmac(secret, "SN-AUTH-APP".toByteArray(), nonceDev, nonceApp, deviceId.toByteArray())
        else hmac(secret, "SN-AUTH-DEV".toByteArray(), nonceApp, nonceDev, deviceId.toByteArray())

    fun formatCode(code: Int): String = "%03d %03d".format(code / 1000, code % 1000)
}
