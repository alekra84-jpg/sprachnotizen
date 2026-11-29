package de.sprachnotizen.app.data

import android.content.Context
import android.util.Base64
import java.security.SecureRandom
import java.util.UUID

/** Profil dieses Handys (Arbeit/Privat) und Kopplungsdaten. Liegt in der privaten App-Ablage. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("sprachnotizen", Context.MODE_PRIVATE)

    /** "work" oder "private"; null = Einrichtung noch nicht erfolgt */
    var profile: String?
        get() = sp.getString("profile", null)
        set(v) = sp.edit().putString("profile", v).apply()

    val isPrivate: Boolean get() = profile == "private"

    /** Geräte-ID dieses Handys (bleibt dauerhaft gleich) */
    val deviceId: String
        get() = sp.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString("device_id", it).apply()
        }

    /** 32-Byte-Geheimnis für die Anmeldung am Rekorder */
    val secret: ByteArray
        get() {
            sp.getString("secret", null)?.let { return Base64.decode(it, Base64.NO_WRAP) }
            val s = ByteArray(32).also { SecureRandom().nextBytes(it) }
            sp.edit().putString("secret", Base64.encodeToString(s, Base64.NO_WRAP)).apply()
            return s
        }

    /** Seriennummer des gekoppelten Rekorders (leer = nicht gekoppelt) */
    var pairedRecorder: String
        get() = sp.getString("paired_recorder", "") ?: ""
        set(v) = sp.edit().putString("paired_recorder", v).apply()

    var lastSync: Long
        get() = sp.getLong("last_sync", 0)
        set(v) = sp.edit().putLong("last_sync", v).apply()
}
