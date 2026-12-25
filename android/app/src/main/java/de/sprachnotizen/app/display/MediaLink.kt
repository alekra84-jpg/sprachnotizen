package de.sprachnotizen.app.display

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log

/**
 * Leer: Android gibt die Mediensteuerung nur an Apps mit Benachrichtigungszugriff. Benachrichtigungen selbst bekommt
 * der Dienst nicht, im Manifest sind alle Arten abgewählt.
 */
class MediaAccessService : NotificationListenerService()

/** Spotify über Androids Mediensteuerung: lesen, steuern und Änderungen melden. Braucht kein Netz und kein Spotify-Konto. */
class MediaLink(private val ctx: Context, private val changed: () -> Unit) {
    private val msm = ctx.getSystemService(MediaSessionManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var controller: MediaController? = null

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = changed()
        override fun onMetadataChanged(metadata: MediaMetadata?) = changed()
        override fun onQueueTitleChanged(title: CharSequence?) = changed()
        override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) = changed()
        override fun onSessionDestroyed() { attach(null); changed() }
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { attach(it?.let(::pick)); changed() }

    @Volatile private var started = false

    /** Auch mitten in einer Verbindung möglich: der Zugriff wird oft erst dann freigegeben. */
    @Synchronized fun start() {
        if (started || !granted(ctx)) return
        try {
            msm.addOnActiveSessionsChangedListener(sessions, component(ctx), main)
            started = true
            attach(pick(msm.getActiveSessions(component(ctx))))
            Log.i(TAG, "Zugriff da, Spotify ${if (controller == null) "läuft nicht" else "läuft"}")
        } catch (e: SecurityException) { Log.w(TAG, "Kein Zugriff: ${e.message}") }
    }

    @Synchronized fun stop() {
        started = false
        msm.removeOnActiveSessionsChangedListener(sessions)
        attach(null)
    }

    private fun pick(list: List<MediaController>) = list.firstOrNull { it.packageName == SPOTIFY }

    @Synchronized private fun attach(c: MediaController?) {
        if (c?.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(callback)
        controller = c
        c?.registerCallback(callback, main)
    }

    /** null = Spotify läuft nicht oder kein Zugriff */
    fun now(): HudProtocol.Song? {
        start()
        val c = controller ?: return null
        val m = c.metadata ?: return null
        val title = m.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: return null
        val s = c.playbackState
        val playing = s?.state == PlaybackState.STATE_PLAYING
        val dur = m.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0)
        var pos = s?.position ?: 0
        if (playing) pos += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        val v = c.playbackInfo
        return HudProtocol.Song(playing, c.queueTitle?.toString()?.takeIf { it != "Play Queue" }, title, m.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            if (dur > 0) pos.coerceIn(0, dur) else pos.coerceAtLeast(0), dur, HudProtocol.percent(v.currentVolume, v.maxVolume))
    }

    /** false = Spotify läuft nicht */
    fun command(action: String): Boolean {
        start()
        val c = controller ?: return false
        val t = c.transportControls
        when (action) {
            "PLAY" -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
            "NEXT" -> t.skipToNext()
            "PREV" -> t.skipToPrevious()
            "VOL+", "VOL-" -> c.playbackInfo.let { c.setVolumeTo(HudProtocol.volume(it.currentVolume, it.maxVolume, action == "VOL+"), 0) }
        }
        return true
    }

    companion object {
        private const val TAG = "MediaLink"
        private const val SPOTIFY = "com.spotify.music"
        fun component(ctx: Context) = ComponentName(ctx, MediaAccessService::class.java)
        fun granted(ctx: Context) = Build.VERSION.SDK_INT >= 27 &&
            ctx.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(ctx))
    }
}
