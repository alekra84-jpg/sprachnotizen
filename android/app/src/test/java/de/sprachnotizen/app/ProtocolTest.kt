package de.sprachnotizen.app

import de.sprachnotizen.app.proto.Crypto
import de.sprachnotizen.app.proto.FrameParser
import de.sprachnotizen.app.proto.Proto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Gemeinsame Testvektoren mit der Firmware (firmware/test_host/test_sync.c, docs/protocol.md) */
class ProtocolTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private val secret = ByteArray(32) { it.toByte() }
    private val nd = ByteArray(16) { (0x10 + it).toByte() }
    private val na = ByteArray(16) { (0x20 + it).toByte() }
    private val dev = "test-device-0001"

    @Test fun crc32() = assertEquals(0xCBF43926L, Proto.crc32("123456789".toByteArray()))

    @Test fun helloFrameMatchesFirmware() =
        assertEquals("534e010107000000020000007b7dfb8efada", hex(Proto.encode(Proto.HELLO, 7, "{}".toByteArray())))

    @Test fun pairCodeMatchesFirmware() {
        assertEquals(516942, Crypto.pairCode(secret, dev))
        assertEquals("516 942", Crypto.formatCode(516942))
        assertEquals("007 051", Crypto.formatCode(7051))
    }

    @Test fun authMacsMatchFirmware() {
        assertEquals("3433ca4c6387716e1176b65505f6690bcc7b35023b875a3b1db05633faf5f614",
            hex(Crypto.authMac(secret, true, nd, na, dev)))
        assertEquals("86dd4c6a605ef1566fe4ed0f57001ff213d2e56c05183ffdcb7bf611e9357ab1",
            hex(Crypto.authMac(secret, false, nd, na, dev)))
    }

    @Test fun hmacRfc4231() =
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            hex(Crypto.hmac("Jefe".toByteArray(), "what do ya want for nothing?".toByteArray())))

    @Test fun parserByteByByteWithGarbage() {
        val a = Proto.encode(Proto.HELLO, 1, "{\"x\":1}".toByteArray())
        val b = Proto.encode(Proto.LIST_PENDING, 2)
        val stream = "xxSZ\u0000".toByteArray() + a + b
        val p = FrameParser()
        val frames = stream.flatMap { p.feed(byteArrayOf(it)) }
        assertEquals(listOf(1, 2), frames.map { it.seq })
        assertEquals("{\"x\":1}", frames[0].text)
    }

    @Test fun parserResyncsAfterBadCrc() {
        val a = Proto.encode(Proto.HELLO, 1, "{\"x\":1}".toByteArray())
        a[Proto.HDR_LEN + 2] = (a[Proto.HDR_LEN + 2].toInt() xor 0x55).toByte()
        val b = Proto.encode(Proto.BYE, 2, "{}".toByteArray())
        val p = FrameParser()
        val frames = p.feed(a + b)      // in einem Stück: der gute Rahmen muss sofort kommen
        assertEquals(listOf(2), frames.map { it.seq })
        assertEquals(1, p.badFrames)
    }

    @Test fun parserKeepsPayloadBytes() {
        val payload = ByteArray(40000) { (it * 7).toByte() }
        val f = FrameParser().feed(Proto.encode(Proto.AUDIO_DATA, 9, payload)).single()
        assertArrayEquals(payload, f.payload)
    }
}
