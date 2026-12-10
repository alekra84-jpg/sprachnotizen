package de.sprachnotizen.app.sync

import de.sprachnotizen.app.proto.Crypto
import de.sprachnotizen.app.proto.Frame
import de.sprachnotizen.app.proto.FrameParser
import de.sprachnotizen.app.proto.Proto
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.Base64

/** Byte-Übertragung zum Rekorder (USB jetzt, Bluetooth in Phase 6). */
interface Transport {
    fun send(data: ByteArray)
    /** Liest verfügbare Bytes, null bei Zeitüberschreitung */
    fun receive(timeoutMs: Int): ByteArray?
    fun close()
}

class ProtoException(val code: String, message: String) : Exception(message)

/** Wartende Aufnahme auf dem Rekorder */
data class RemoteNote(val id: String, val created: Long, val durationMs: Long, val size: Long, val profile: String? = null)

interface SyncListener {
    fun status(text: String) {}
    fun pairCode(code: Int?) {}
    fun progress(done: Int, total: Int) {}
    /** Aufnahme vollständig auf dem Handy. Rückgabe true = gespeichert, dann wird sie bestätigt (ACK) */
    fun audioReceived(note: RemoteNote, file: File): Boolean
    fun alreadyHave(id: String): Boolean = false
    /** Fertige Texte, die an den Rekorder zurückgehen (Warteschlange) */
    fun textsToSend(): List<OutgoingText> = emptyList()
    /** Rekorder hat den Text bestätigt: Audio darf weg */
    fun textSent(id: String) {}
    /** Am Handy geänderte, schon gesendete Texte (PUT_UPDATE) */
    fun updatesToSend(): List<OutgoingText> = emptyList()
    fun updateSent(id: String) {}
    /** Am Handy gelöschte Notizen, die der Rekorder noch hat (DELETE) */
    fun deletionsToSend(): List<String> = emptyList()
    fun deletionSent(id: String) {}
    /** Am Rekorder gelöscht: hier ebenfalls löschen (danach bestätigt die App mit ACK_DELETED) */
    fun deletedOnRecorder(id: String) {}
}

data class OutgoingText(val id: String, val text: String, val category: String)

data class SyncIdentity(val deviceId: String, val secret: ByteArray, val profile: String, val name: String)

/**
 * Ein kompletter Abgleich in einer Verbindung:
 * HELLO → (Kopplung) → AUTH → SET_TIME → LIST_PENDING → GET_AUDIO… → ACK_AUDIO → BYE
 * Abbrüche sind unkritisch: Teil-Downloads werden fortgesetzt, alle Befehle sind wiederholbar.
 */
class SyncClient(
    private val t: Transport,
    private val id: SyncIdentity,
    private val audioDir: File,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val pairTimeoutMs: Long = 120_000,
    private val pollMs: Long = 1000,
    private val timeoutMs: Long = 10_000,
) {
    private val parser = FrameParser()
    private val pending = ArrayDeque<Frame>()
    private var seq = 0
    private val b64e = Base64.getEncoder()
    private val b64d = Base64.getDecoder()

    data class Result(
        val transferred: Int, val recorderSerial: String, val firmware: String, val rejected: Int = 0, val textsSent: Int = 0,
        val updatesSent: Int = 0, val deletionsSent: Int = 0, val deletedHere: Int = 0,
    )

    /** [bye] = false: Verbindung bleibt angemeldet offen (Bluetooth: Texte gleich im Anschluss zurück) */
    fun run(l: SyncListener, bye: Boolean = true): Result {
        l.status("Verbinde mit Rekorder …")
        val hello = json(Proto.HELLO, JSONObject().put("proto", Proto.VERSION).put("app", "android").put("device_id", id.deviceId))
        if (hello.optString("device") != "Sprachnotizen Rekorder") throw ProtoException("wrong_device", "Unbekanntes Gerät")
        if (hello.optInt("proto") != Proto.VERSION) throw ProtoException("bad_version", "Rekorder-Firmware passt nicht zur App")
        val serial = hello.optString("serial")
        val fw = hello.optString("fw")

        if (!hello.optBoolean("paired")) pair(l)
        else if (hello.optString("profile") != id.profile)
            throw ProtoException("wrong_profile", "Dieses Handy ist am Rekorder als anderes Profil gekoppelt. Am Rekorder entkoppeln und neu koppeln.")

        authenticate(l)
        json(Proto.SET_TIME, JSONObject().put("unix", now()))
        // Erst Löschungen in beide Richtungen, dann Texte – so geht nichts an eine gelöschte Notiz
        val deletedHere = fetchDeletions(l)
        val deletionsSent = sendQueue(l, Proto.DELETE, l.deletionsToSend().map { OutgoingText(it, "", "") }, "Lösche") { l.deletionSent(it) }
        val sent = sendQueue(l, Proto.PUT_TEXT, l.textsToSend(), "Sende Text") { l.textSent(it) }
        val updates = sendQueue(l, Proto.PUT_UPDATE, l.updatesToSend(), "Sende Änderung") { l.updateSent(it) }

        val list = json(Proto.LIST_PENDING, JSONObject()).getJSONArray("notes")
        val offered = (0 until list.length()).map {
            val o = list.getJSONObject(it)
            RemoteNote(
                o.getString("id"), o.getLong("created"), o.getLong("duration"), o.getLong("size"),
                o.optString("profile").ifEmpty { null }
            )
        }
        // Doppelte Absicherung: Aufnahmen eines fremden Profils weder holen noch bestätigen,
        // auch wenn der Rekorder sie fälschlich anbietet. (Ohne Angabe – Firmware vor 0.3.8 –
        // gilt das bei der Anmeldung bestätigte Profil.)
        val notes = offered.filter { it.profile == null || it.profile == id.profile }
        val rejected = offered.size - notes.size
        l.progress(0, notes.size)
        var done = 0
        for (n in notes) {
            l.status("Hole Aufnahme ${done + 1} von ${notes.size} …")
            val ok = if (l.alreadyHave(n.id)) true else {
                val f = download(n)
                l.audioReceived(n, f)
            }
            if (ok) json(Proto.ACK_AUDIO, JSONObject().put("id", n.id))
            done++
            l.progress(done, notes.size)
        }
        if (bye) bye()
        l.status(if (done == 0) "Abgleich fertig, nichts Neues" else "✓ $done Aufnahme${if (done == 1) "" else "n"} übertragen")
        return Result(done, serial, fw, rejected, sent, updates, deletionsSent, deletedHere)
    }

    /**
     * Warteschlange abarbeiten. „not_found“ heißt: Der Rekorder hat die Notiz nicht (mehr) – für das
     * Handy erledigt. Kennt die Firmware den Befehl noch nicht (vor Phase 5), bleibt alles liegen.
     */
    private fun sendQueue(l: SyncListener, type: Int, queue: List<OutgoingText>, label: String, done: (String) -> Unit): Int {
        var n = 0
        for ((i, t) in queue.withIndex()) {
            l.status("$label ${i + 1} von ${queue.size} …")
            val body = JSONObject().put("id", t.id)
            if (type != Proto.DELETE) body.put("text", t.text).put("category", t.category)
            try {
                json(type, body)
                n++
            } catch (e: ProtoException) {
                when (e.code) {
                    "timeout" -> throw e
                    "not_found" -> {}                                  // dort schon weg
                    else -> return n                                   // not_implemented, io_error …: später erneut
                }
            }
            done(t.id)
        }
        return n
    }

    /** Am Rekorder gelöschte Notizen holen, hier löschen, dann bestätigen (wiederholbar). */
    private fun fetchDeletions(l: SyncListener): Int {
        val ids = try {
            json(Proto.LIST_DELETED, JSONObject()).optJSONArray("ids") ?: return 0
        } catch (e: ProtoException) {
            if (e.code == "timeout") throw e
            return 0                                                   // Firmware vor Phase 5
        }
        for (k in 0 until ids.length()) {
            val id = ids.getString(k)
            l.deletedOnRecorder(id)
            json(Proto.ACK_DELETED, JSONObject().put("id", id))
        }
        return ids.length()
    }

    fun bye() { runCatching { json(Proto.BYE, JSONObject()) } }

    /** Hält eine wartende Sitzung wach (der Rekorder trennt nach 150 s ohne Daten). */
    fun keepAlive() { json(Proto.SET_TIME, JSONObject().put("unix", now())) }

    private fun pair(l: SyncListener) {
        l.status("Neues Handy: Kopplung am Rekorder bestätigen")
        json(
            Proto.PAIR_REQUEST, JSONObject().put("device_id", id.deviceId).put("profile", id.profile)
                .put("name", id.name.take(23)).put("secret", b64e.encodeToString(id.secret))
        )
        l.pairCode(Crypto.pairCode(id.secret, id.deviceId))
        val until = System.currentTimeMillis() + pairTimeoutMs
        try {
            while (true) {
                when (json(Proto.PAIR_STATUS, JSONObject().put("device_id", id.deviceId)).optString("status")) {
                    "accepted" -> { l.status("Gekoppelt"); return }
                    "rejected" -> throw ProtoException("pair_rejected", "Kopplung am Rekorder abgelehnt")
                    "none" -> throw ProtoException("pair_rejected", "Kopplungsanfrage ist abgelaufen")
                }
                if (System.currentTimeMillis() > until) throw ProtoException("pair_timeout", "Keine Bestätigung am Rekorder")
                Thread.sleep(pollMs)
            }
        } finally {
            l.pairCode(null)
        }
    }

    private fun authenticate(l: SyncListener) {
        l.status("Anmelden …")
        val nd = b64d.decode(json(Proto.AUTH_BEGIN, JSONObject().put("device_id", id.deviceId)).getString("nonce"))
        val na = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val mac = Crypto.authMac(id.secret, true, nd, na, id.deviceId)
        val r = json(
            Proto.AUTH, JSONObject().put("device_id", id.deviceId)
                .put("nonce", b64e.encodeToString(na)).put("mac", b64e.encodeToString(mac))
        )
        // Gegenseitig: auch der Rekorder muss das Geheimnis kennen
        val expect = Crypto.authMac(id.secret, false, nd, na, id.deviceId)
        if (!java.security.MessageDigest.isEqual(expect, b64d.decode(r.getString("mac"))))
            throw ProtoException("auth_failed", "Rekorder konnte sich nicht ausweisen")
        if (r.optString("profile") != id.profile)
            throw ProtoException("wrong_profile", "Profil passt nicht")
    }

    /** Lädt in Blöcken, setzt nach Abbruch an der Teildatei fort */
    private fun download(n: RemoteNote): File {
        audioDir.mkdirs()
        val part = File(audioDir, "${n.id}.wav.part")
        val done = File(audioDir, "${n.id}.wav")
        RandomAccessFile(part, "rw").use { raf ->
            var off = raf.length()
            if (off > n.size) { raf.setLength(0); off = 0 }
            raf.seek(off)
            while (off < n.size) {
                val f = request(Proto.GET_AUDIO, JSONObject().put("id", n.id).put("offset", off).put("max", 16384))
                if (f.type != Proto.AUDIO_DATA || f.payload.size < 8) throw ProtoException("bad_frame", "Unerwartete Antwort")
                val o = le32(f.payload, 0)
                if (o != off) throw ProtoException("bad_frame", "Falscher Block")
                val data = f.payload.size - 8
                if (data == 0) break
                raf.write(f.payload, 8, data)
                off += data
            }
        }
        if (part.length() != n.size) throw ProtoException("io_error", "Aufnahme unvollständig")
        done.delete()
        part.renameTo(done)
        return done
    }

    // ---------- Anfrage / Antwort ----------

    private fun json(type: Int, body: JSONObject): JSONObject {
        val f = request(type, body)
        if (f.type != (type or Proto.RESP)) throw ProtoException("bad_frame", "Unerwartete Antwort ${f.type}")
        return if (f.payload.isEmpty()) JSONObject() else JSONObject(f.text)
    }

    private fun request(type: Int, body: JSONObject): Frame {
        seq = (seq + 1) and 0xFFFF
        val mySeq = seq
        t.send(Proto.encode(type, mySeq, body.toString().toByteArray(Charsets.UTF_8)))
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val f = pending.removeFirstOrNull() ?: run {
                val bytes = t.receive(500) ?: return@run null
                pending.addAll(parser.feed(bytes))
                pending.removeFirstOrNull()
            } ?: continue
            if (f.seq != mySeq) continue      // alte Antwort aus abgebrochener Anfrage
            if (f.type == Proto.ERROR) {
                val e = runCatching { JSONObject(f.text) }.getOrNull()
                throw ProtoException(e?.optString("error") ?: "error", e?.optString("message") ?: "Fehler")
            }
            return f
        }
        throw ProtoException("timeout", "Rekorder antwortet nicht")
    }

    private fun le32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24))
}
