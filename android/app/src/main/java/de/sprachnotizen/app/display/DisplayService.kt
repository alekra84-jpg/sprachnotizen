package de.sprachnotizen.app.display

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import de.sprachnotizen.app.ble.BleSetup
import de.sprachnotizen.app.ble.BleTransport
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.organizer.Organizer
import de.sprachnotizen.app.organizer.ShoppingRules
import de.sprachnotizen.app.widget.OrganizerWidgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Bedient das Companion-Display, solange es verbunden ist: beantwortet seine Befehle und schickt Änderungen nach.
 * Gestartet wird der Dienst, wenn das Display wirbt (RecorderPresenceService); das Display trennt von sich aus.
 */
class DisplayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        if (!running.compareAndSet(false, true)) return START_NOT_STICKY
        scope.launch {
            try { serve() }
            catch (e: Exception) { Log.w(TAG, "Display: ${e.message}", e) }
            finally {
                running.set(false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun connect(address: String): BleTransport {
        val until = SystemClock.elapsedRealtime() + CONNECT_MS
        while (true) {
            try { return BleTransport.open(this, address, BleTransport.DISPLAY) }
            catch (e: IOException) {
                if (SystemClock.elapsedRealtime() > until) throw e
                Log.i(TAG, "Neuer Versuch: ${e.message}")
                Thread.sleep(500)
            }
        }
    }

    private fun serve() {
        val address = Prefs(this).displayAddress ?: return
        val link = connect(address)
        try {
            if (link.mtu < HudProtocol.MIN_MTU) throw IOException("MTU ${link.mtu} zu klein")
            Log.i(TAG, "Verbunden, MTU ${link.mtu}")
            Session(link).run()
        } finally {
            link.close()
            Log.i(TAG, "Getrennt")
        }
    }

    private inner class Session(private val link: BleTransport) {
        private val prefs = Prefs(this@DisplayService)
        private val org = Organizer.get(this@DisplayService)
        private var msgId = 0
        /** Zuletzt gesendeter Stand; null = noch nichts gesendet */
        private var sentEvents: String? = null
        private var sentShopping: String? = null
        @Volatile private var changedAt = 0L
        private val media = MediaLink(this@DisplayService) { mediaAt = SystemClock.elapsedRealtime() }
        @Volatile private var mediaAt = 0L
        private var sentSong: HudProtocol.Song? = null
        private var sentSongAt = 0L
        /** Vom Laden fertig gemeldet, der Verbindungs-Thread schickt es */
        private val weatherResult = AtomicReference<() -> Unit>()
        private val weatherLoading = AtomicBoolean(false)

        fun run() {
            val watch = scope.launch {
                merge(org.calendar.observeActiveEvents(), org.shopping.observeActiveItems()).collect { changedAt = SystemClock.elapsedRealtime() }
            }
            try {
                media.start()
                var commandAt = 0L
                var volumeAt = 0L
                while (true) {
                    val data = try { link.receive(300) } catch (e: IOException) { return }      // Display hat getrennt
                    val now = SystemClock.elapsedRealtime()
                    if (data != null) {
                        val cmd = data.decodeToString()
                        handle(cmd)
                        commandAt = SystemClock.elapsedRealtime()
                        if (cmd.startsWith("SP:VOL")) { volumeAt = commandAt; mediaAt = commandAt }
                        continue
                    }
                    // Erst wenn gerade nichts getippt wird, sonst überholt der alte Stand die Anzeige des Displays
                    if (changedAt != 0L && now - maxOf(changedAt, commandAt) > SETTLE_MS) { changedAt = 0L; sendChanges() }
                    weatherResult.getAndSet(null)?.invoke()
                    // Titelwechsel rasch zeigen, die Lautstärke erst, wenn der Finger weg ist
                    if (mediaAt != 0L && now - mediaAt > MEDIA_MS && now - volumeAt > SETTLE_MS) { mediaAt = 0L; sendSong() }
                }
            } finally { watch.cancel(); media.stop() }
        }

        private fun send(type: Int, json: String) {
            for (f in HudProtocol.frames(type, msgId, json.toByteArray(), link.mtu)) link.send(f)
            msgId = (msgId + 1) and 0xFF
        }

        private fun handle(cmd: String) {
            Log.i(TAG, "<- ${HudProtocol.text(cmd, 32)}")
            when (val c = HudProtocol.parse(cmd)) {
                HudProtocol.Command.Sync -> sync()
                is HudProtocol.Command.Check -> check(c, cmd)
                is HudProtocol.Command.Media -> if (media.command(c.action)) send(HudProtocol.ACK, HudProtocol.ack(cmd))
                    else send(HudProtocol.ERR, HudProtocol.err("spotify_unavailable", cmd))
                HudProtocol.Command.Unknown -> send(HudProtocol.ERR, HudProtocol.err("unknown_command", cmd))
            }
        }

        private fun check(c: HudProtocol.Command.Check, cmd: String) {
            if (!Organizer.enabled(prefs)) return send(HudProtocol.ERR, HudProtocol.err("shopping_unavailable", cmd))
            val item = runBlocking { org.shopping.observeActiveItems().first() }.firstOrNull { it.id == c.id }
                ?: return send(HudProtocol.ERR, HudProtocol.err("unknown_item", cmd))
            // Wiederholung ändert nichts, sonst begänne die Frist bis zum Verschwinden neu
            if (item.checked != c.on) org.shopping.setChecked(item.syncId, c.on)
            send(HudProtocol.ACK, HudProtocol.ack(cmd))
        }

        private fun sync() {
            val now = System.currentTimeMillis()
            val on = Organizer.enabled(prefs)
            val events = if (on) events() else null
            val shopping = if (on) shopping() else null
            val song = media.now()
            val weather = if (prefs.weatherPlace != null) Weather.cached(prefs, now) else null
            val battery = getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            send(HudProtocol.SYNC, HudProtocol.sync(now, TimeZone.getDefault().getOffset(now) / 60_000, battery,
                song?.let(HudProtocol::spotify), weather, events, shopping))
            sentSong = song
            sentSongAt = SystemClock.elapsedRealtime()
            sentEvents = events?.toString()
            sentShopping = shopping?.toString()
            if (!on) {
                send(HudProtocol.ERR, HudProtocol.err("calendar_unavailable"))
                send(HudProtocol.ERR, HudProtocol.err("shopping_unavailable"))
            }
            if (song == null) send(HudProtocol.ERR, HudProtocol.err("spotify_unavailable"))
            if (prefs.weatherPlace == null) send(HudProtocol.ERR, HudProtocol.err("weather_unavailable"))
            else if (!Weather.isFresh(weather, now)) loadWeather(weather != null)
            prefs.displaySync = now
        }

        /** Der Abgleich wartet nicht auf das Internet, die Vorhersage kommt nach */
        private fun loadWeather(shown: Boolean) {
            if (!weatherLoading.compareAndSet(false, true)) return
            scope.launch {
                try {
                    val w = Weather.refresh(this@DisplayService)
                    weatherResult.set {
                        if (w != null) send(HudProtocol.WEATHER, w.toString())
                        else if (!shown) send(HudProtocol.ERR, HudProtocol.err("weather_unavailable"))
                    }
                } finally { weatherLoading.set(false) }
            }
        }

        private fun sendSong() {
            if (sentSongAt == 0L) return                                  // vor dem ersten SYNC nichts schicken
            val now = SystemClock.elapsedRealtime()
            val song = media.now()
            if (song == null) { if (sentSong != null) send(HudProtocol.ERR, HudProtocol.err("spotify_unavailable")) }
            else if (song.matches(sentSong, now - sentSongAt)) return
            else send(HudProtocol.SPOTIFY, HudProtocol.spotify(song).toString())
            sentSong = song
            sentSongAt = now
        }

        private fun sendChanges() {
            if (!Organizer.enabled(prefs)) return
            if (sentEvents != null) events().toString().let { if (it != sentEvents) { send(HudProtocol.EVENTS, it); sentEvents = it } }
            if (sentShopping != null) shopping().toString().let { if (it != sentShopping) { send(HudProtocol.SHOPPING, it); sentShopping = it } }
        }

        private fun events() = HudProtocol.events(OrganizerWidgets.events(this@DisplayService, HudProtocol.MAX_EVENTS))

        private fun shopping() = HudProtocol.shopping(runBlocking { org.shopping.observeActiveItems().first() }
            .filter { !ShoppingRules.isExpired(it, System.currentTimeMillis()) })
    }

    private fun startForegroundCompat() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Display", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Mit dem Display verbunden")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTE_ID, n)
    }

    companion object {
        private const val TAG = "DisplayService"
        private const val CHANNEL = "display"
        private const val NOTE_ID = 4
        /** So lange sucht das Display nach einem Tipp höchstens */
        private const val CONNECT_MS = 25_000L
        private const val SETTLE_MS = 1_500L
        private const val MEDIA_MS = 300L
        private val running = AtomicBoolean(false)

        fun start(ctx: Context) {
            if (Prefs(ctx).displayAddress == null || !BleSetup.hasPermission(ctx) || !BleSetup.bluetoothOn(ctx)) return
            try { ctx.startForegroundService(Intent(ctx, DisplayService::class.java)) }
            catch (e: Exception) { Log.w(TAG, "Nicht startbar: ${e.message}") }
        }
    }
}
