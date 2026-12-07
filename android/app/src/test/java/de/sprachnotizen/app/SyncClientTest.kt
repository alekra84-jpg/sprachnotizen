package de.sprachnotizen.app

import de.sprachnotizen.app.proto.Crypto
import de.sprachnotizen.app.proto.FrameParser
import de.sprachnotizen.app.proto.Proto
import de.sprachnotizen.app.sync.OutgoingText
import de.sprachnotizen.app.sync.ProtoException
import de.sprachnotizen.app.sync.RemoteNote
import de.sprachnotizen.app.sync.SyncClient
import de.sprachnotizen.app.sync.SyncIdentity
import de.sprachnotizen.app.sync.SyncListener
import de.sprachnotizen.app.sync.Transport
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Nachgebildeter Rekorder nach docs/protocol.md – prüft den Ablauf der App:
 * Kopplung, Anmeldung, Profiltrennung, Blockweise Übertragung mit Fortsetzung nach Abbruch.
 */
class FakeRecorder(
    val pairs: MutableMap<String, Pair<ByteArray, String>> = mutableMapOf(),   // device_id -> (secret, profile)
    val notes: MutableList<Triple<String, String, ByteArray>> = mutableListOf(), // (id, profile, audio)
    var acceptPairing: Boolean = true,
    var failAfterBytes: Int = -1,                // Verbindungsabbruch simulieren
    var leakOtherProfile: Boolean = false,       // fehlerhafter Rekorder: bietet auch fremde Notizen an
    var putTextSupported: Boolean = false,       // vor Phase 5: not_implemented
    val tombs: MutableList<Pair<String, String>> = mutableListOf(),   // am Rekorder gelöscht: (id, profile)
) : Transport {
    private val parser = FrameParser()
    private val out = ArrayDeque<ByteArray>()
    private var nonce = ByteArray(16) { (it * 3).toByte() }
    private var authed: String? = null
    var candidate: Pair<String, Pair<ByteArray, String>>? = null
    val acked = mutableListOf<String>()
    val texts = mutableMapOf<String, String>()
    val categories = mutableMapOf<String, String>()
    val deleted = mutableListOf<String>()
    var sentAudio = 0
    var timeSet = 0L

    override fun send(data: ByteArray) {
        for (f in parser.feed(data)) handle(f.type, f.seq, JSONObject(f.text))
    }

    override fun receive(timeoutMs: Int): ByteArray? = out.removeFirstOrNull()
    override fun close() {}

    private fun reply(type: Int, seq: Int, o: JSONObject) { out.addLast(Proto.encode(type, seq, o.toString().toByteArray())) }
    private fun err(seq: Int, code: String) = reply(Proto.ERROR, seq, JSONObject().put("error", code).put("message", code))

    private fun handle(type: Int, seq: Int, r: JSONObject) {
        val b64 = Base64.getDecoder()
        when (type) {
            Proto.HELLO -> {
                val p = pairs[r.optString("device_id")]
                val o = JSONObject().put("proto", 1).put("device", "Sprachnotizen Rekorder").put("serial", "AABB").put("fw", "0.3.0")
                    .put("paired", p != null)
                if (p != null) o.put("profile", p.second)
                reply(type or Proto.RESP, seq, o)
            }
            Proto.PAIR_REQUEST -> {
                candidate = r.getString("device_id") to (b64.decode(r.getString("secret")) to r.getString("profile"))
                reply(type or Proto.RESP, seq, JSONObject().put("status", "pending"))
            }
            Proto.PAIR_STATUS -> {
                val c = candidate
                val st = when {
                    c == null -> "none"
                    acceptPairing -> { pairs[c.first] = c.second; "accepted" }
                    else -> "rejected"
                }
                reply(type or Proto.RESP, seq, JSONObject().put("status", st))
            }
            Proto.AUTH_BEGIN -> if (pairs.containsKey(r.getString("device_id")))
                reply(type or Proto.RESP, seq, JSONObject().put("nonce", Base64.getEncoder().encodeToString(nonce)))
            else err(seq, "not_paired")
            Proto.AUTH -> {
                val dev = r.getString("device_id")
                val (secret, profile) = pairs[dev]!!
                val na = b64.decode(r.getString("nonce"))
                if (!Crypto.authMac(secret, true, nonce, na, dev).contentEquals(b64.decode(r.getString("mac")))) return err(seq, "auth_failed")
                authed = profile
                reply(type or Proto.RESP, seq, JSONObject().put("ok", true).put("profile", profile)
                    .put("mac", Base64.getEncoder().encodeToString(Crypto.authMac(secret, false, nonce, na, dev))))
            }
            Proto.SET_TIME -> { timeSet = r.getLong("unix"); reply(type or Proto.RESP, seq, JSONObject().put("ok", true)) }
            Proto.LIST_PENDING -> {
                val a = JSONArray()
                notes.filter { (leakOtherProfile || it.second == authed) && it.first !in acked }.forEach {
                    a.put(JSONObject().put("id", it.first).put("profile", it.second).put("created", 1795950000)
                        .put("duration", 3000).put("size", it.third.size))
                }
                reply(type or Proto.RESP, seq, JSONObject().put("notes", a))
            }
            Proto.GET_AUDIO -> {
                val n = notes.firstOrNull { it.first == r.getString("id") && (leakOtherProfile || it.second == authed) } ?: return err(seq, "not_found")
                val off = r.getLong("offset").toInt()
                val len = minOf(r.optInt("max", 16384), n.third.size - off)
                if (failAfterBytes in 0..sentAudio) { failAfterBytes = -1; return }   // Antwort geht verloren
                sentAudio += len
                val b = ByteBuffer.allocate(8 + len).order(ByteOrder.LITTLE_ENDIAN).putInt(off).putInt(n.third.size).put(n.third, off, len)
                out.addLast(Proto.encode(Proto.AUDIO_DATA, seq, b.array()))
            }
            Proto.ACK_AUDIO -> { acked += r.getString("id"); reply(type or Proto.RESP, seq, JSONObject().put("ok", true)) }
            Proto.PUT_TEXT, Proto.PUT_UPDATE -> if (!putTextSupported) err(seq, "not_implemented") else {
                val id = r.getString("id")
                if (notes.none { it.first == id && it.second == authed }) return err(seq, "not_found")
                texts[id] = r.getString("text"); categories[id] = r.getString("category")
                reply(type or Proto.RESP, seq, JSONObject().put("ok", true))
            }
            Proto.DELETE -> if (!putTextSupported) err(seq, "not_implemented") else {
                val id = r.getString("id")
                if (!notes.removeIf { it.first == id && it.second == authed }) return err(seq, "not_found")
                deleted += id; reply(type or Proto.RESP, seq, JSONObject().put("ok", true))
            }
            Proto.LIST_DELETED -> if (!putTextSupported) err(seq, "unknown_command") else
                reply(type or Proto.RESP, seq, JSONObject().put("ids", JSONArray(tombs.filter { it.second == authed }.map { it.first })))
            Proto.ACK_DELETED -> { tombs.removeIf { it.first == r.getString("id") }; reply(type or Proto.RESP, seq, JSONObject().put("ok", true)) }
            Proto.BYE -> reply(type or Proto.RESP, seq, JSONObject().put("ok", true))
            else -> err(seq, "unknown_command")
        }
    }
}

class SyncClientTest {
    @get:Rule val tmp = TemporaryFolder()

    private val secret = ByteArray(32) { (100 + it).toByte() }
    private val work = SyncIdentity("dev-work-0001", secret, "work", "Testhandy")

    private class Collect : SyncListener {
        val received = mutableMapOf<String, ByteArray>()
        var code: Int? = -1
        override fun pairCode(code: Int?) { if (code != null) this.code = code }
        override fun audioReceived(note: RemoteNote, file: File): Boolean { received[note.id] = file.readBytes(); return true }
    }

    private fun client(r: FakeRecorder, id: SyncIdentity = work) =
        SyncClient(r, id, tmp.root, now = { 1795952109 }, pollMs = 1, pairTimeoutMs = 2000)

    private val audioW = ByteArray(40000) { (it * 7 + 3).toByte() }
    private val audioP = ByteArray(1234) { it.toByte() }

    @Test fun pairsThenTransfersOnlyOwnProfile() {
        val r = FakeRecorder(notes = mutableListOf(Triple("w1", "work", audioW), Triple("p1", "private", audioP)))
        val l = Collect()
        val res = client(r).run(l)
        assertEquals(Crypto.pairCode(secret, "dev-work-0001"), l.code)
        assertEquals(1, res.transferred)
        assertArrayEquals(audioW, l.received["w1"])
        assertFalse(l.received.containsKey("p1"))
        assertEquals(listOf("w1"), r.acked)
        assertEquals(1795952109L, r.timeSet)
        assertEquals("work", r.pairs["dev-work-0001"]!!.second)
    }

    @Test fun foreignProfileOfferedByRecorderIsRejected() {
        val r = FakeRecorder(
            pairs = mutableMapOf(work.deviceId to (secret to "work")), leakOtherProfile = true,
            notes = mutableListOf(Triple("w1", "work", audioW), Triple("p1", "private", audioP))
        )
        val c = Collect()
        val res = client(r).run(c)
        assertEquals(setOf("w1"), c.received.keys)
        assertEquals(listOf("w1"), r.acked)
        assertEquals(1, res.transferred)
        assertEquals(1, res.rejected)
    }

    private class Outbox(val queue: List<OutgoingText>) : SyncListener {
        val confirmed = mutableListOf<String>()
        override fun audioReceived(note: RemoteNote, file: File) = true
        override fun textsToSend() = queue
        override fun textSent(id: String) { confirmed += id }
    }

    @Test fun textsAreSentFirstAndConfirmed() {
        val r = FakeRecorder(
            pairs = mutableMapOf(work.deviceId to (secret to "work")), putTextSupported = true,
            notes = mutableListOf(Triple("w0", "work", ByteArray(4)), Triple("w9", "work", ByteArray(4)))
        )
        r.acked += listOf("w0", "w9")
        val l = Outbox(listOf(OutgoingText("w0", "Reifen wechseln.", "Aufgabe"), OutgoingText("w9", "Milch.", "Einkauf")))
        val res = client(r).run(l)
        assertEquals(listOf("w0", "w9"), l.confirmed)
        assertEquals("Reifen wechseln.", r.texts["w0"])
        assertEquals(2, res.textsSent)
    }

    @Test fun textsStayQueuedWhenRecorderCannotTakeThem() {
        val r = FakeRecorder(
            pairs = mutableMapOf(work.deviceId to (secret to "work")),
            notes = mutableListOf(Triple("w1", "work", audioW))
        )
        val l = Outbox(listOf(OutgoingText("w0", "Text", "Sonstiges")))
        val res = client(r).run(l)
        assertEquals(emptyList<String>(), l.confirmed)     // bleibt in der Warteschlange
        assertEquals(0, res.textsSent)
        assertEquals(1, res.transferred)                   // Abgleich läuft trotzdem weiter
    }

    private class Phase5(
        val texts: List<OutgoingText> = emptyList(), val updates: List<OutgoingText> = emptyList(), val deletions: List<String> = emptyList(),
    ) : SyncListener {
        val log = mutableListOf<String>()
        override fun audioReceived(note: RemoteNote, file: File) = true
        override fun textsToSend() = texts
        override fun textSent(id: String) { log += "text:$id" }
        override fun updatesToSend() = updates
        override fun updateSent(id: String) { log += "update:$id" }
        override fun deletionsToSend() = deletions
        override fun deletionSent(id: String) { log += "delete:$id" }
        override fun deletedOnRecorder(id: String) { log += "gone:$id" }
    }

    private val silence = ByteArray(10)

    @Test fun deletionsAndUpdatesGoBothWays() {
        val r = FakeRecorder(
            pairs = mutableMapOf(work.deviceId to (secret to "work")), putTextSupported = true,
            notes = mutableListOf(Triple("w1", "work", silence), Triple("w2", "work", silence), Triple("p1", "private", silence)),
            tombs = mutableListOf("w7" to "work", "p7" to "private"),
        )
        r.acked += listOf("w1", "w2", "p1")
        val l = Phase5(
            texts = listOf(OutgoingText("w2", "Brot.", "Einkauf")),
            updates = listOf(OutgoingText("w1", "Neuer Text", "Idee")),
            deletions = listOf("w2", "p1", "w5"),     // w2 hat einen Text in der Warteschlange, p1 ist fremd, w5 gibt es nicht
        )
        val res = client(r).run(l)
        // Reihenfolge: am Rekorder Gelöschtes, dann Löschungen, dann Texte, dann Änderungen
        assertEquals(listOf("gone:w7", "delete:w2", "delete:p1", "delete:w5", "text:w2", "update:w1"), l.log)
        assertEquals(listOf("w2"), r.deleted)                       // fremdes Profil bleibt
        assertTrue(r.notes.any { it.first == "p1" })
        assertEquals("Neuer Text", r.texts["w1"])
        assertEquals("Idee", r.categories["w1"])
        assertFalse(r.texts.containsKey("w2"))                      // schon gelöscht: not_found, gilt als erledigt
        assertEquals(listOf("p7" to "private"), r.tombs)            // nur eigene Grabsteine bestätigt
        assertEquals(1, res.deletedHere)
        assertEquals(1, res.deletionsSent)
        assertEquals(1, res.updatesSent)
        assertEquals(0, res.textsSent)
    }

    @Test fun oldFirmwareKeepsDeletionsQueued() {
        val r = FakeRecorder(pairs = mutableMapOf(work.deviceId to (secret to "work")), notes = mutableListOf(Triple("w1", "work", audioW)))
        val l = Phase5(updates = listOf(OutgoingText("w0", "x", "Idee")), deletions = listOf("w9"))
        val res = client(r).run(l)
        assertEquals(emptyList<String>(), l.log)
        assertEquals(1, res.transferred)
    }

    @Test fun rejectedPairingStops() {
        val r = FakeRecorder(acceptPairing = false, notes = mutableListOf(Triple("w1", "work", audioW)))
        val e = assertThrows(ProtoException::class.java) { client(r).run(Collect()) }
        assertEquals("pair_rejected", e.code)
        assertTrue(r.acked.isEmpty())
    }

    @Test fun pairedAsOtherProfileIsRefused() {
        val r = FakeRecorder(pairs = mutableMapOf("dev-work-0001" to (secret to "private")))
        val e = assertThrows(ProtoException::class.java) { client(r).run(Collect()) }
        assertEquals("wrong_profile", e.code)
    }

    @Test fun wrongSecretFailsAuth() {
        val r = FakeRecorder(pairs = mutableMapOf("dev-work-0001" to (ByteArray(32) to "work")))
        val e = assertThrows(ProtoException::class.java) { client(r).run(Collect()) }
        assertEquals("auth_failed", e.code)
    }

    @Test fun resumesAfterAbort() {
        val r = FakeRecorder(
            pairs = mutableMapOf("dev-work-0001" to (secret to "work")),
            notes = mutableListOf(Triple("w1", "work", audioW)), failAfterBytes = 16384
        )
        // 1. Versuch: zweiter Block geht verloren -> Zeitüberschreitung, nichts bestätigt
        val c = SyncClient(r, work, tmp.root, now = { 1795952109 }, timeoutMs = 300)
        val e = runCatching { c.run(Collect()) }.exceptionOrNull()
        assertTrue(e is ProtoException)
        assertTrue(r.acked.isEmpty())
        assertEquals(16384L, File(tmp.root, "w1.wav.part").length())
        // 2. Versuch: setzt bei 16384 fort
        val l = Collect()
        val sentBefore = r.sentAudio
        client(r).run(l)
        assertArrayEquals(audioW, l.received["w1"])
        assertEquals(40000 - 16384, r.sentAudio - sentBefore)
        assertEquals(listOf("w1"), r.acked)
    }
}
