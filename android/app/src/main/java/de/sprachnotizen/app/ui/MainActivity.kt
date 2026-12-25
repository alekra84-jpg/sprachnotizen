package de.sprachnotizen.app.ui

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.bluetooth.BluetoothManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import de.sprachnotizen.app.ble.BleSetup
import de.sprachnotizen.app.ble.BleTransport
import de.sprachnotizen.app.display.DisplayService
import de.sprachnotizen.app.display.MediaLink
import de.sprachnotizen.app.display.Weather
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.saveable.rememberSaveable
import de.sprachnotizen.app.organizer.Organizer
import de.sprachnotizen.app.organizer.Reminders
import de.sprachnotizen.app.transcribe.NoteActionParser
import de.sprachnotizen.app.widget.OrganizerWidgets
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import de.sprachnotizen.app.data.DayGroup
import de.sprachnotizen.app.data.Note
import de.sprachnotizen.app.data.NotesDb
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.proto.Crypto
import de.sprachnotizen.app.sync.SyncService
import de.sprachnotizen.app.sync.SyncState
import de.sprachnotizen.app.data.NoteStatus
import de.sprachnotizen.app.transcribe.TranscribeState
import de.sprachnotizen.app.transcribe.Transcription
import de.sprachnotizen.app.transcribe.Categorizer
import de.sprachnotizen.app.data.NoteFilter
import de.sprachnotizen.app.whisper.ModelStore
import de.sprachnotizen.app.whisper.SpeedTest
import de.sprachnotizen.app.usb.UsbTransport

val WORK = Color.White   // Arbeit schlicht schwarz-weiß (wie am Rekorder, 12.12.)
/** Schrift auf einer Akzentfläche: schwarz auf hellen, weiß auf dunklen Farben */
fun onAccent(c: Color) = if (c.luminance() > 0.5f) Color.Black else Color.White
val PRIVATE = Color(0xFF1FB57A)
internal val CARD = Color(0xFF151515)
internal val DIM = Color(0xFFA8A8A8)
internal val RED = Color(0xFFFF6B6B)

class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private lateinit var db: NotesDb
    private var player: MediaPlayer? = null

    private val permReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action != ACTION_USB_PERMISSION) return
            if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) startSync()
            else Toast.makeText(c, "USB-Zugriff abgelehnt", Toast.LENGTH_LONG).show()
        }
    }

    // ---------------- Bluetooth-Abgleich einrichten (Phase 6) ----------------
    private var bleAddress by mutableStateOf<String?>(null)
    private var bleBusy by mutableStateOf<String?>(null)

    private val blePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) setupBle() else Toast.makeText(this, "Ohne Bluetooth-Berechtigung geht nur USB", Toast.LENGTH_LONG).show()
    }

    private val bleChooser = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val addr = if (res.resultCode == RESULT_OK) BleSetup.addressFromResult(res.data) else null
        if (addr == null) { bleBusy = null; return@registerForActivityResult }
        BleSetup.remember(this, addr)
        bleAddress = addr
        // Einmalig auf Bluetooth-Ebene koppeln (verschlüsselt), solange der Rekorder noch wirbt
        bleBusy = "Kopple per Bluetooth …"
        Thread {
            val err = runCatching {
                val dev = getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(addr)
                BleTransport.bond(this, dev)
            }.exceptionOrNull()
            runOnUiThread {
                bleBusy = null
                Toast.makeText(this, err?.message ?: "Bluetooth eingerichtet – ab jetzt reicht am Rekorder Taste 1 doppelt", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun setupBle() {
        if (!BleSetup.supported(this)) { Toast.makeText(this, "Bluetooth-Abgleich ist auf diesem Handy nicht möglich", Toast.LENGTH_LONG).show(); return }
        if (!BleSetup.hasPermission(this)) { blePermission.launch(Manifest.permission.BLUETOOTH_CONNECT); return }
        if (!BleSetup.bluetoothOn(this)) { Toast.makeText(this, "Bitte Bluetooth einschalten", Toast.LENGTH_LONG).show(); return }
        bleBusy = "Suche Rekorder …"
        BleSetup.associate(this,
            launch = { s -> bleChooser.launch(IntentSenderRequest.Builder(s).build()) },
            fail = { msg -> runOnUiThread { bleBusy = null; Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } })
    }

    // ---------------- Companion-Display einrichten ----------------
    private var displayAddress by mutableStateOf<String?>(null)
    private var displayBusy by mutableStateOf<String?>(null)

    private val displayPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) setupDisplay() else Toast.makeText(this, "Das Display braucht die Bluetooth-Berechtigung", Toast.LENGTH_LONG).show()
    }

    private val displayChooser = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val addr = if (res.resultCode == RESULT_OK) BleSetup.addressFromResult(res.data) else null
        if (addr == null) { displayBusy = null; return@registerForActivityResult }
        displayBusy = "Code vom Display eingeben …"
        val app = applicationContext
        Thread {
            val err = runCatching {
                val dev = getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(addr)
                // Eine alte Kopplung kennt das Display nicht mehr: erst lösen, sonst fragt Android keinen Code ab
                if (!BleSetup.unbond(app, addr)) throw java.io.IOException("Bitte „Sprachnotizen Display“ zuerst in den Bluetooth-Einstellungen des Handys entfernen")
                val until = System.currentTimeMillis() + 5_000
                while (dev.bondState != android.bluetooth.BluetoothDevice.BOND_NONE && System.currentTimeMillis() < until) Thread.sleep(100)
                BleTransport.bond(app, dev, BleTransport.DISPLAY, 110_000)
                BleSetup.rememberDisplay(app, addr)
                DisplayService.start(app)
            }.exceptionOrNull()
            runOnUiThread {
                displayBusy = null
                displayAddress = prefs.displayAddress
                Toast.makeText(this, err?.message ?: "Display gekoppelt", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private var mediaAccess by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        mediaAccess = MediaLink.granted(this)   // kann sich in den Android-Einstellungen geändert haben
    }

    private fun openMediaAccess() {
        val i = Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, MediaLink.component(this).flattenToString())
        runCatching { startActivity(i) }.onFailure { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
    }

    private fun setupDisplay() {
        if (!BleSetup.hasPermission(this)) { displayPermission.launch(Manifest.permission.BLUETOOTH_CONNECT); return }
        if (!BleSetup.bluetoothOn(this)) { Toast.makeText(this, "Bitte Bluetooth einschalten", Toast.LENGTH_LONG).show(); return }
        displayBusy = "Suche Display …"
        BleSetup.associate(this, BleTransport.DISPLAY,
            launch = { s -> displayChooser.launch(IntentSenderRequest.Builder(s).build()) },
            fail = { msg -> runOnUiThread { displayBusy = null; Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        db = NotesDb.get(this)
        de.sprachnotizen.app.whisper.ModelStore.dir(this)   // Modellordner anlegen (Weg B: per USB hineinkopieren)
        Transcription.resumeIfNeeded(this)                  // nach Neustart/Absturz weiter umwandeln
        ContextCompat.registerReceiver(this, permReceiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
        bleAddress = prefs.bleAddress
        displayAddress = prefs.displayAddress
        BleSetup.ensureObserving(this)
        Reminders.replanAsync(this)
        if (savedInstanceState == null) handleCalendarIntent(intent)
        setContent { App() }
        handleUsbIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbIntent(intent)
        handleCalendarIntent(intent)
    }

    // ---------------- Kalender und Kiste (0.8.0, nur Privat) ----------------
    private var requestedTab by mutableStateOf<Int?>(null)
    /** Notiz, die nach dem Sprung aus Kalender oder Kiste geöffnet werden soll */
    private var noteToOpen by mutableStateOf<Note?>(null)

    /** Tippen auf eine Erinnerung oder das Widget öffnet Kalender bzw. Kiste */
    private fun handleCalendarIntent(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_CALENDAR, false) == true) requestedTab = TAB_CALENDAR
        if (i?.getBooleanExtra(EXTRA_BOX, false) == true) requestedTab = TAB_BOX
    }

    private fun openNote(id: String) {
        val n = db.get(id)
        if (n == null) { Toast.makeText(this, "Die Notiz wurde gelöscht", Toast.LENGTH_SHORT).show(); return }
        noteToOpen = n
        requestedTab = TAB_NOTES
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !Reminders.canNotify(this))
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onDestroy() {
        unregisterReceiver(permReceiver)
        player?.release()
        super.onDestroy()
    }

    /** Beim Anstecken des Rekorders startet die App und gleicht automatisch ab */
    private fun handleUsbIntent(i: Intent?) {
        if (i?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && prefs.profile != null) syncNow(auto = true)
    }

    private fun syncNow(auto: Boolean = false) {
        val um = getSystemService(Context.USB_SERVICE) as UsbManager
        val dev: UsbDevice? = UsbTransport.find(um)
        if (dev == null) {
            if (auto) return
            if (BleSetup.canUse(this)) { startSync(); return }   // Rekorder muss gerade werben (Taste 1 doppelt)
            val hint = if (prefs.bleAddress != null) "Bluetooth einschalten oder Rekorder per USB-C anstecken"
                else "Rekorder per USB-C anstecken oder in den Einstellungen Bluetooth einrichten"
            Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
            return
        }
        if (um.hasPermission(dev)) { startSync(); return }
        val pi = PendingIntent.getBroadcast(
            this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        um.requestPermission(dev, pi)
    }

    private fun startSync() {
        ContextCompat.startForegroundService(this, Intent(this, SyncService::class.java))
    }

    // ---------------- Wiedergabe ----------------
    // Eine Aufnahme zur Zeit. Tippen auf ▶/⏸ (oder die Karte) startet bzw. pausiert,
    // der Balken zeigt die Stelle und lässt sich ziehen.

    private var playingId by mutableStateOf<String?>(null)
    private var isPlaying by mutableStateOf(false)
    private var positionMs by mutableStateOf(0)
    private var lengthMs by mutableStateOf(0)

    private fun togglePlay(n: Note) {
        val path = n.audioPath ?: return
        val p = player
        if (playingId == n.id && p != null) {
            if (p.isPlaying) p.pause() else p.start()
            isPlaying = p.isPlaying
            return
        }
        stopPlayback()
        try {
            player = MediaPlayer().apply {
                setDataSource(path)
                prepare()
                setOnCompletionListener {
                    this@MainActivity.isPlaying = false   // nicht MediaPlayer.isPlaying
                    positionMs = 0
                    it.seekTo(0)
                }
                start()
            }
            playingId = n.id
            lengthMs = player!!.duration
            positionMs = 0
            isPlaying = true
        } catch (e: Exception) {
            stopPlayback()
            Toast.makeText(this, "Wiedergabe nicht möglich", Toast.LENGTH_SHORT).show()
        }
    }

    private fun seekTo(ms: Int) {
        player?.seekTo(ms)
        positionMs = ms
    }

    private fun stopPlayback() {
        player?.release()
        player = null
        playingId = null
        isPlaying = false
        positionMs = 0
    }

    override fun onStop() {
        OrganizerWidgets.refreshAsync(this)   // Profil, Farben oder Kalenderauswahl können sich geändert haben
        // App im Hintergrund: Wiedergabe anhalten (es gibt keine Benachrichtigungs-Steuerung)
        player?.takeIf { it.isPlaying }?.pause()
        isPlaying = false
        super.onStop()
    }

    // ---------------- Oberfläche ----------------

    @Composable
    private fun App() {
        var profile by remember { mutableStateOf(prefs.profile) }
        var settings by remember { mutableStateOf(false) }
        var organizerOn by remember { mutableStateOf(Organizer.enabled(prefs)) }
        var tab by rememberSaveable { mutableIntStateOf(TAB_NOTES) }
        LaunchedEffect(requestedTab) {
            requestedTab?.let { if (organizerOn) tab = it; settings = false; requestedTab = null }
        }
        fun organizerChanged() {
            organizerOn = Organizer.enabled(prefs)
            if (!organizerOn) tab = TAB_NOTES
            Reminders.replanAsync(this)
        }
        val accent = if (profile == "private") PRIVATE else WORK
        MaterialTheme(colorScheme = darkColorScheme(primary = accent, onPrimary = onAccent(accent), background = Color.Black, surface = Color.Black)) {
            // Ab Android 15 zeichnen Apps immer randlos: Statusleiste und Navigationsleiste freihalten
            Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Color.Black) {
                if (profile == null) Setup { p ->
                    prefs.profile = p
                    profile = p
                    organizerChanged()
                    if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                } else if (settings) Settings(profile!!, accent, onClose = { settings = false }, onSwitch = { p ->
                    stopPlayback()
                    prefs.profile = p
                    profile = p
                    settings = false
                    organizerChanged()
                }, onOrganizer = { prefs.organizer = it; organizerChanged() })
                else if (!organizerOn) Notes(profile!!, accent, onSettings = { settings = true })
                else Column {
                    Box(Modifier.weight(1f)) {
                        val org = remember { Organizer.get(this@MainActivity) }
                        when (tab) {
                            TAB_CALENDAR -> CalendarTab(org.calendar, prefs, ::openNote, ::askNotifications)
                            TAB_BOX -> ShoppingTab(org.shopping, accent, ::openNote)
                            else -> Notes(profile!!, accent, onSettings = { settings = true })
                        }
                    }
                    NavigationBar(containerColor = CARD, windowInsets = WindowInsets(0)) {
                        for ((i, t) in listOf("🎙" to "Notizen", "📅" to "Kalender", "🛒" to "Kiste").withIndex()) NavigationBarItem(
                            selected = tab == i, onClick = { tab = i }, icon = { Text(t.first, fontSize = 22.sp) }, label = { Text(t.second) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = Color(0xFF303030), selectedTextColor = accent, unselectedTextColor = DIM))
                    }
                }
            }
        }
    }

    @Composable
    private fun Setup(onChoose: (String) -> Unit) {
        Column(
            Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Sprachnotizen", fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Spacer(Modifier.height(12.dp))
            Text("Dieses Handy ist:", fontSize = 22.sp, color = DIM)
            Spacer(Modifier.height(28.dp))
            BigButton("Arbeit", WORK) { onChoose("work") }
            Spacer(Modifier.height(20.dp))
            BigButton("Privat", PRIVATE) { onChoose("private") }
            Spacer(Modifier.height(28.dp))
            Text(
                "Das Handy sieht nur die Notizen dieses Profils. Ändern lässt sich das später in den Einstellungen.",
                fontSize = 15.sp, color = DIM, textAlign = TextAlign.Center
            )
        }
    }

    @Composable
    private fun BigButton(text: String, color: Color, onClick: () -> Unit) {
        Button(
            onClick = onClick, modifier = Modifier.fillMaxWidth().height(96.dp),
            colors = ButtonDefaults.buttonColors(containerColor = color), shape = RoundedCornerShape(28.dp)
        ) { Text(text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = onAccent(color)) }
    }

    @Composable
    private fun Notes(profile: String, accent: Color, onSettings: () -> Unit) {
        val sync by SyncState.state.collectAsState()
        var notes by remember { mutableStateOf(db.all(profile)) }
        val tr by TranscribeState.ui.collectAsState()
        LaunchedEffect(sync.revision, tr.revision) { notes = db.all(profile) }
        var toDelete by remember { mutableStateOf<Note?>(null) }
        var toEdit by remember { mutableStateOf<Note?>(null) }
        LaunchedEffect(noteToOpen) { noteToOpen?.let { toEdit = it; noteToOpen = null } }
        var category by remember { mutableStateOf<String?>(null) }
        var query by remember { mutableStateOf("") }
        val shown = remember(notes, category, query) { NoteFilter.apply(notes, category, query) }
        val now = System.currentTimeMillis() / 1000

        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.background(accent, RoundedCornerShape(24.dp)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(if (profile == "private") "Privat" else "Arbeit", color = onAccent(accent), fontSize = 18.sp)
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { syncNow() }, enabled = !sync.running) { Text("⟳ Jetzt abgleichen", color = accent) }
                TextButton(onClick = onSettings) { Text("⚙", fontSize = 24.sp, color = accent) }
            }

            if (sync.message.isNotEmpty() || sync.running) SyncCard(sync.message, sync.running, sync.done, sync.total, sync.error, accent)

            if (notes.isNotEmpty()) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Suchen …") },
                    trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("✕", color = DIM) } },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                    for (c in listOf<String?>(null) + Categorizer.categoriesFor(prefs.profile)) {
                        FilterChip(
                            selected = category == c, onClick = { category = c },
                            label = { Text(c ?: "Alle") },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent, selectedLabelColor = onAccent(accent)),
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                }
                if (shown.isEmpty()) Text("Keine passenden Notizen.", color = DIM, fontSize = 17.sp, modifier = Modifier.padding(top = 16.dp))
            }
            if (notes.isEmpty()) {
                Text(
                    "Noch keine Notizen.\n\nRekorder per USB-C anstecken – die App holt die Aufnahmen automatisch.",
                    color = DIM, fontSize = 18.sp, modifier = Modifier.padding(top = 40.dp)
                )
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                var lastDay: Any? = null
                val rows = ArrayList<Pair<String?, Note>>()
                for (n in shown) {
                    val d = DayGroup.day(n.created)
                    rows += (if (d != lastDay) DayGroup.label(n.created, now) else null) to n
                    lastDay = d
                }
                items(rows, key = { it.second.id }) { (header, n) ->
                    Column {
                        if (header != null) Text(header, color = accent, fontSize = 17.sp, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                        NoteCard(n, accent, onOpen = { toEdit = n }, onLongPress = { toDelete = n })
                    }
                }
            }
        }

        toEdit?.let { n ->
            EditDialog(n, accent, onDismiss = { toEdit = null }, onSave = { text, cat ->
                db.edit(n.id, text, cat)
                notes = db.all(profile)
                toEdit = null
            }, onDelete = { toEdit = null; toDelete = n },
            onRetranscribe = if (n.audioPath?.let { java.io.File(it).exists() } == true) ({
                // Mit aktuellen Begriffen neu erkennen; der neue Text geht beim nächsten Abgleich zum Rekorder
                db.setStatus(n.id, NoteStatus.WAITING)
                Transcription.enqueue(this)
                notes = db.all(profile)
                toEdit = null
            }) else null)
        }

        toDelete?.let { n ->
            AlertDialog(
                onDismissRequest = { toDelete = null },
                title = { Text("Aufnahme löschen?") },
                text = {
                    Text(
                        "${DayGroup.time(n.created)} · ${DayGroup.duration(n.durationMs)} min\n\n" +
                            "Wird auf dem Handy und beim nächsten Abgleich auch auf dem Rekorder gelöscht.",
                        color = DIM
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (playingId == n.id) stopPlayback()
                        db.delete(n.id)
                        notes = db.all(profile)
                        toDelete = null
                    }) { Text("Löschen", color = Color(0xFFFF6B6B)) }
                },
                dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Abbrechen") } }
            )
        }

        sync.pairCode?.let { code ->
            AlertDialog(
                onDismissRequest = {},
                confirmButton = {},
                title = { Text("Am Rekorder bestätigen") },
                text = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Text("Der Rekorder zeigt denselben Code. Stimmt er überein, dort „Koppeln“ tippen.", color = DIM)
                        Spacer(Modifier.height(16.dp))
                        Text(Crypto.formatCode(code), fontSize = 44.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                }
            )
        }
    }

    @Composable
    private fun Settings(profile: String, accent: Color, onClose: () -> Unit, onSwitch: (String) -> Unit,
                         onOrganizer: (Boolean) -> Unit) {
        BackHandler(onBack = onClose)
        val other = if (profile == "private") "work" else "private"
        val otherName = if (other == "private") "Privat" else "Arbeit"
        var confirm by remember { mutableStateOf(false) }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("←", fontSize = 24.sp, color = accent) }
                Text("Einstellungen", fontSize = 24.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(16.dp))
            Section("Profil dieses Handys") {
                Box(Modifier.background(accent, RoundedCornerShape(24.dp)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(if (profile == "private") "Privat" else "Arbeit", color = onAccent(accent), fontSize = 18.sp)
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { confirm = true }) { Text("Auf „$otherName“ umstellen …", color = accent) }
            }
            Spacer(Modifier.height(16.dp))
            if (profile == "private") {
                var on by remember { mutableStateOf(prefs.organizer) }
                Section("Kalender und Kiste") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Tabs anzeigen und neue Notizen übernehmen", color = DIM, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Switch(checked = on, onCheckedChange = { on = it; onOrganizer(it) })
                    }
                    if (on) SystemCalendarSettings(prefs, accent)
                }
                Spacer(Modifier.height(16.dp))
            }
            BleSection(accent)
            if (BleSetup.displaySupported(this@MainActivity)) {
                Spacer(Modifier.height(16.dp))
                DisplaySection(accent)
            }
            Spacer(Modifier.height(16.dp))
            VocabularySection(accent)
            Spacer(Modifier.height(16.dp))
            ModelSection(accent)
        }

        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Profil auf „$otherName“ umstellen?") },
            text = {
                Text(
                    "Die Notizen des bisherigen Profils bleiben auf dem Handy, werden aber ausgeblendet.\n\n" +
                        "Danach am Rekorder dieses Handy entkoppeln und neu koppeln – sonst lehnt er den Abgleich ab.",
                    color = DIM
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; onSwitch(other) }) { Text("Umstellen") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } }
        )
    }

    /** Whisper: Modell wählen, laden/löschen, Geschwindigkeit messen, Threads, Kopieren per USB. */
    @Composable
    private fun ModelSection(accent: Color) {
        val dl by ModelStore.download.collectAsState()
        val speed by SpeedTest.ui.collectAsState()
        val tr by TranscribeState.ui.collectAsState()
        // Neu lesen, sobald Download, Messung oder Löschen etwas ändern
        var tick by remember { mutableStateOf(0) }
        val installed = remember(tick, dl.message, speed.status) { ModelStore.installed(this).map { it.name }.toSet() }
        val active = remember(tick, dl.message) { Transcription.modelFile(this, prefs)?.name }
        var threads by remember { mutableStateOf(prefs.threads) }
        var toDelete by remember { mutableStateOf<ModelStore.ModelInfo?>(null) }
        val busy = dl.file != null || speed.running || tr.running

        Spacer(Modifier.height(16.dp))
        Section("Whisper-Modell") {
            for (m in ModelStore.KNOWN) {
                val have = m.file in installed
                val rtf = prefs.speed(m.file)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    RadioButton(
                        selected = active == m.file, enabled = have && !busy,
                        onClick = { prefs.model = m.file; tick++ },
                        colors = RadioButtonDefaults.colors(selectedColor = accent)
                    )
                    Column(Modifier.weight(1f)) {
                        Text(m.label, color = if (have) Color.White else DIM, fontSize = 17.sp)
                        Text(
                            when {
                                !have -> "nicht installiert · ${m.bytes / 1_000_000} MB"
                                rtf != null -> "%.2f× Echtzeit (%d Threads)".format(rtf.first, rtf.second).replace('.', ',')
                                else -> "installiert · noch nicht gemessen"
                            },
                            color = DIM, fontSize = 14.sp
                        )
                    }
                    if (!have) TextButton(enabled = !busy, onClick = { ModelStore.startDownload(this@MainActivity, m) }) {
                        Text("Laden", color = accent)
                    } else TextButton(enabled = !busy, onClick = { toDelete = m }) { Text("Löschen", color = DIM) }
                }
            }
            if (dl.file != null) {
                LinearProgressIndicator(
                    progress = { if (dl.total > 0) dl.done.toFloat() / dl.total else 0f },
                    color = accent, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${dl.message} ${dl.done / 1_000_000} / ${dl.total / 1_000_000} MB", color = DIM, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { ModelStore.cancelDownload() }) { Text("Abbrechen", color = DIM) }
                }
            } else if (dl.message.isNotEmpty()) {
                Text(dl.message, color = if (dl.error) Color(0xFFFF6B6B) else DIM, fontSize = 14.sp)
            }
            Text(
                "Einziger Internetzugriff der App: dieser Download (Hugging Face, mit Prüfsumme). " +
                    "Ohne Internet: Datei vom PC per USB in den Ordner Android/data/de.sprachnotizen.app/files/models " +
                    "kopieren, dann diese Seite neu öffnen.",
                color = DIM, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)
            )
        }

        Spacer(Modifier.height(16.dp))
        Section("Geschwindigkeit") {
            Text(
                "Misst jedes installierte Modell mit einer 10-Sekunden-Testaufnahme (dauert etwa 1–2 Minuten). " +
                    "Unter 1,0× schafft das Handy die Umwandlung schneller als die Aufnahme dauert.",
                color = DIM, fontSize = 14.sp
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = installed.isNotEmpty() && !busy, onClick = { SpeedTest.start(this@MainActivity) }) {
                    Text("Geschwindigkeit messen", color = accent)
                }
                if (speed.running) { Spacer(Modifier.width(12.dp)); CircularProgressIndicator(color = accent, modifier = Modifier.size(24.dp)) }
            }
            if (speed.status.isNotEmpty()) Text(speed.status, color = DIM, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            if (tr.running) Text("Während der Umwandlung nicht möglich.", color = DIM, fontSize = 14.sp)
        }

        Spacer(Modifier.height(16.dp))
        Section("Threads") {
            Text("Automatisch = schnellste Zahl aus der Messung (sonst Anzahl großer CPU-Kerne).", color = DIM, fontSize = 14.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp)) {
                for (t in listOf(0, 2, 3, 4, 5, 6)) {
                    FilterChip(
                        selected = threads == t, onClick = { threads = t; prefs.threads = t },
                        label = { Text(if (t == 0) "Automatisch" else "$t") },
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
            }
        }

        if (speed.suggestBase) AlertDialog(
            onDismissRequest = { SpeedTest.dismissSuggestion() },
            title = { Text("base verwenden?") },
            text = { Text("small ist auf diesem Handy langsamer als 1,5× Echtzeit. base ist deutlich schneller, erkennt aber etwas schlechter.", color = DIM) },
            confirmButton = { TextButton(onClick = { prefs.model = ModelStore.BASE; tick++; SpeedTest.dismissSuggestion() }) { Text("base verwenden") } },
            dismissButton = { TextButton(onClick = { prefs.model = ModelStore.SMALL; SpeedTest.dismissSuggestion() }) { Text("small behalten") } }
        )

        toDelete?.let { m ->
            AlertDialog(
                onDismissRequest = { toDelete = null },
                title = { Text("${m.label} löschen?") },
                text = { Text("Gibt ${m.bytes / 1_000_000} MB frei. Zum erneuten Laden wird Internet gebraucht.", color = DIM) },
                confirmButton = {
                    TextButton(onClick = {
                        java.io.File(ModelStore.dir(this@MainActivity), m.file).delete()
                        if (prefs.model == m.file) prefs.model = null
                        toDelete = null; tick++
                    }) { Text("Löschen", color = Color(0xFFFF6B6B)) }
                },
                dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Abbrechen") } }
            )
        }
    }

    /** Eigene Wörter für Whisper (Namen, Fachbegriffe); gängige englische Begriffe sind schon eingebaut. */
    @Composable
    private fun VocabularySection(accent: Color) {
        var words by remember { mutableStateOf(prefs.vocabulary) }
        Section("Eigene Wörter für die Erkennung") {
            Text(
                "Komma-getrennt, z. B. Namen oder Fachbegriffe. Schon enthalten: " +
                    de.sprachnotizen.app.whisper.WhisperTranscriber.TERMS + ".", color = DIM, fontSize = 14.sp
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = words, onValueChange = { words = it }, minLines = 2, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                prefs.vocabulary = words.trim()
                Toast.makeText(this@MainActivity, "Gespeichert – gilt für neue Aufnahmen (alte: Notiz antippen → „Neu umwandeln“)", Toast.LENGTH_LONG).show()
            }, enabled = words.trim() != prefs.vocabulary) { Text("Speichern", color = accent) }
        }
    }

    /** Bluetooth-Abgleich: einrichten / entfernen. Koppeln (Geheimnis) bleibt USB. */
    @Composable
    private fun BleSection(accent: Color) {
        var confirm by remember { mutableStateOf(false) }
        Section("Abgleich per Bluetooth") {
            val addr = bleAddress
            if (addr == null) {
                Text(
                    "Einmal einrichten: Handy vorher per USB gekoppelt, dann am Rekorder Taste 1 doppelt drücken " +
                        "(oder „⟳ Abgleichen“) und hier tippen. Danach gleicht das Handy im Hintergrund ab, " +
                        "sobald am Rekorder Taste 1 doppelt gedrückt wird.", color = DIM, fontSize = 15.sp
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { setupBle() }, enabled = bleBusy == null) {
                    Text(bleBusy ?: "Rekorder per Bluetooth einrichten …", color = accent)
                }
            } else {
                Text("Eingerichtet ($addr)", color = Color.White, fontSize = 16.sp)
                Text("Am Rekorder Taste 1 (BOOT) doppelt drücken – das Handy gleicht dann selbst ab (Bluetooth an, in der Nähe).",
                    color = DIM, fontSize = 15.sp)
                bleBusy?.let { Text(it, color = DIM, fontSize = 15.sp) }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { confirm = true }) { Text("Bluetooth-Abgleich entfernen …", color = accent) }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Bluetooth-Abgleich entfernen?") },
            text = { Text("Abgleich geht dann nur noch per USB. Die Kopplung am Rekorder bleibt.", color = DIM) },
            confirmButton = { TextButton(onClick = { confirm = false; BleSetup.forget(this); bleAddress = null }) { Text("Entfernen") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } }
        )
    }

    /** Wetter am Display: aus, bis ein Ort gewählt ist */
    @Composable
    private fun WeatherSettings(accent: Color) {
        var place by remember { mutableStateOf(Weather.Place.parse(prefs.weatherPlace)) }
        var name by remember { mutableStateOf("") }
        var found by remember { mutableStateOf<List<Weather.Place>>(emptyList()) }
        var busy by remember { mutableStateOf(false) }
        val p = place
        Text("Wetter", color = Color.White, fontSize = 16.sp)
        if (p != null) {
            Text("${p.name}. Geladen wird beim Abgleich mit dem Display, von Open-Meteo (Vorhersage des DWD).", color = DIM, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { prefs.weatherPlace = null; place = null }) { Text("Wetter ausschalten", color = accent) }
            return
        }
        Text("Aus. Wenn du einen Ort wählst, lädt die App beim Abgleich mit dem Display die Vorhersage aus dem Internet " +
            "(Open-Meteo, Daten des DWD). Übertragen wird nur dieser Ort, nicht dein Standort.", color = DIM, fontSize = 15.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = name, onValueChange = { name = it; found = emptyList() }, singleLine = true,
            label = { Text("Ort oder Postleitzahl") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        if (found.isEmpty()) OutlinedButton(enabled = !busy && name.trim().length >= 2, onClick = {
            busy = true
            val query = name.trim()
            Thread {
                val r = runCatching { Weather.search(query) }
                runOnUiThread {
                    busy = false
                    found = r.getOrDefault(emptyList())
                    if (found.isEmpty()) Toast.makeText(this, if (r.isFailure) "Keine Verbindung zum Wetterdienst" else "Ort nicht gefunden", Toast.LENGTH_LONG).show()
                }
            }.start()
        }) { Text(if (busy) "Suche …" else "Ort suchen", color = accent) }
        else for (f in found) TextButton(onClick = {
            prefs.weatherPlace = f.format()
            place = Weather.Place.parse(prefs.weatherPlace)
            found = emptyList()
            name = ""
        }) { Text(f.name, color = accent) }
    }

    /** Companion-Display (ESP32): zeigt Termine und Einkaufskiste */
    @Composable
    private fun DisplaySection(accent: Color) {
        var confirm by remember { mutableStateOf(false) }
        Section("Display") {
            if (displayAddress == null) {
                Text("Zeigt Termine und Einkaufskiste auf dem kleinen Bluetooth-Display. Dort SYNC antippen, bis „Handy koppeln“ " +
                    "erscheint, dann hier tippen und den Code vom Display eingeben.", color = DIM, fontSize = 15.sp)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { setupDisplay() }, enabled = displayBusy == null) {
                    Text(displayBusy ?: "Display koppeln …", color = accent)
                }
            } else {
                Text("Gekoppelt", color = Color.White, fontSize = 16.sp)
                val last = prefs.displaySync
                Text(if (last == 0L) "Noch keine Daten übertragen. Am Display SYNC antippen."
                    else "Zuletzt übertragen: " + java.text.SimpleDateFormat("dd.MM. HH:mm", java.util.Locale.GERMAN).format(java.util.Date(last)),
                    color = DIM, fontSize = 15.sp)
                if (!de.sprachnotizen.app.organizer.Organizer.enabled(prefs)) Text(
                    "Kalender und Kiste sind auf diesem Handy ausgeschaltet, das Display bekommt nur die Uhrzeit.", color = DIM, fontSize = 15.sp)
                Spacer(Modifier.height(12.dp))
                if (mediaAccess) Text("Spotify: Anzeige und Tasten sind freigegeben.", color = DIM, fontSize = 15.sp)
                else {
                    Text("Für Spotify verlangt Android den Benachrichtigungszugriff. Die App nutzt ihn nur für Titel, Tasten und " +
                        "Lautstärke, Benachrichtigungen bekommt sie nicht.", color = DIM, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { openMediaAccess() }) { Text("Spotify freigeben …", color = accent) }
                }
                Spacer(Modifier.height(16.dp))
                WeatherSettings(accent)
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = { confirm = true }) { Text("Display entfernen …", color = accent) }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Display entfernen?") },
            text = { Text("Das Display bekommt dann keine Daten mehr. Zum erneuten Koppeln dort die BOOT-Taste 3 Sekunden halten.", color = DIM) },
            confirmButton = { TextButton(onClick = { confirm = false; BleSetup.forgetDisplay(this); displayAddress = null }) { Text("Entfernen") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } }
        )
    }

    @Composable
    private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(18.dp)).padding(16.dp)) {
            Text(title, color = Color.White, fontSize = 18.sp)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }

    @Composable
    private fun SyncCard(msg: String, running: Boolean, done: Int, total: Int, error: Boolean, accent: Color) {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).background(CARD, RoundedCornerShape(18.dp)).padding(14.dp)) {
            Text(msg, color = if (error) Color(0xFFFF6B6B) else Color.White, fontSize = 17.sp)
            if (running && total > 0) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { done / total.toFloat() }, color = accent, modifier = Modifier.fillMaxWidth())
            } else if (running) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(color = accent, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    /** Text und Kategorie bearbeiten. Änderungen gehen beim nächsten Abgleich zum Rekorder (Phase 5). */
    @Composable
    private fun EditDialog(n: Note, accent: Color, onDismiss: () -> Unit, onSave: (String, String) -> Unit, onDelete: () -> Unit,
                           onRetranscribe: (() -> Unit)? = null) {
        var text by remember(n.id) { mutableStateOf(n.text) }
        var cat by remember(n.id) { mutableStateOf(n.category.ifEmpty { Categorizer.fallbackFor(n.profile) }) }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("${DayGroup.time(n.created)} · ${DayGroup.duration(n.durationMs)}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = text, onValueChange = { text = it }, minLines = 3, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp)) {
                        for (c in Categorizer.categoriesFor(n.profile)) FilterChip(
                            selected = cat == c, onClick = { cat = c }, label = { Text(c) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent, selectedLabelColor = onAccent(accent)),
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                    if (n.audioPath?.let { java.io.File(it).exists() } == true) TextButton(onClick = { togglePlay(n) }) {
                        Text(if (playingId == n.id && isPlaying) "⏸ Anhalten" else "▶ Anhören", color = accent)
                    }
                    if (Organizer.enabled(prefs)) OrganizerActions(n, text, cat, accent, onDismiss)
                    else NoteActions(n, text, cat, accent)
                    if (onRetranscribe != null) TextButton(onClick = onRetranscribe) { Text("Neu umwandeln", color = accent) }
                    TextButton(onClick = onDelete) { Text("Aufnahme löschen …", color = Color(0xFFFF6B6B)) }
                }
            },
            confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onSave(text.trim(), cat) }) { Text("Speichern", color = accent) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
        )
    }

    /** Privat: Notiz in Kiste oder Kalender übernehmen (neue kommen automatisch dorthin) bzw. dorthin springen. */
    @Composable
    private fun OrganizerActions(n: Note, text: String, cat: String, accent: Color, onDone: () -> Unit) {
        val target = when (cat) {
            Categorizer.SHOPPING -> TAB_BOX
            Categorizer.APPOINTMENT, Categorizer.REMINDER -> TAB_CALENDAR
            else -> return
        }
        val importer = remember { Organizer.get(this).importer }
        val imported = remember(n.id) { importer.isImported(n.id) }
        val name = if (target == TAB_BOX) "Kiste" else "Kalender"
        OutlinedButton(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), onClick = {
            if (!imported && !importer.import(n.id, cat, text, n.created)) {
                Toast.makeText(this, "Nichts zum Übernehmen erkannt", Toast.LENGTH_SHORT).show()
                return@OutlinedButton
            }
            requestedTab = target
            onDone()
        }) { Text(if (imported) "$name öffnen ›" else if (target == TAB_BOX) "In die Kiste legen" else "In den Kalender übernehmen", color = accent) }
    }

    /**
     * Einkauf: Liste zum Abhaken (Häkchen bleiben am Handy) und Teilen. Termin/Erinnerung: Eintrag in der
     * Kalender-App vorbereiten. Folgt dem gerade bearbeiteten Text und der gewählten Kategorie.
     */
    @Composable
    private fun NoteActions(n: Note, text: String, cat: String, accent: Color) {
        when (cat) {
            Categorizer.SHOPPING -> {
                val items = remember(text) { NoteActionParser.parseShoppingList(text) }
                if (items.isEmpty()) return
                var checked by remember(n.id) { mutableStateOf(db.checkedItems(n.id)) }
                Spacer(Modifier.height(8.dp))
                for (item in items) Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable {
                        val on = item.key !in checked
                        db.setChecked(n.id, item.key, on)
                        checked = if (on) checked + item.key else checked - item.key
                    }
                ) {
                    Checkbox(checked = item.key in checked, onCheckedChange = null,
                        colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccent(accent)))
                    Text(item.text, fontSize = 18.sp, color = if (item.key in checked) DIM else Color.White,
                        textDecoration = if (item.key in checked) TextDecoration.LineThrough else null)
                }
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, NoteActionParser.shoppingText(items, checked))
                    runCatching { startActivity(Intent.createChooser(send, "Einkaufsliste teilen")) }
                }) { Text("Als Liste teilen", color = accent) }
            }
            Categorizer.APPOINTMENT, Categorizer.REMINDER -> {
                val e = remember(text, n.created) { NoteActionParser.parseEvent(text, NoteActionParser.recordedAt(n.created)) }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    try { startActivity(NoteActionParser.calendarIntent(e, text)) }
                    catch (_: android.content.ActivityNotFoundException) {
                        Toast.makeText(this, "Keine Kalender-App gefunden", Toast.LENGTH_LONG).show()
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Column {
                        Text("In Kalender: ${NoteActionParser.label(e)}", color = accent, fontSize = 16.sp)
                        Text(e.title, color = DIM, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    @Composable
    private fun NoteCard(n: Note, accent: Color, onOpen: () -> Unit, onLongPress: () -> Unit) {
        val hasAudio = n.audioPath != null
        val current = playingId == n.id
        Column(
            Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(18.dp))
                .combinedClickable(
                    // Antippen: Text bearbeiten (sobald einer da ist), sonst abspielen. Wiedergabe über den runden Knopf.
                    onClick = { if (NoteStatus.hasText(n.status)) onOpen() else if (hasAudio) togglePlay(n) },
                    onLongClick = onLongPress,
                    onLongClickLabel = "Löschen",
                ).padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hasAudio) {
                    // Runder Wiedergabe-Knopf in Profilfarbe
                    Box(
                        Modifier.size(48.dp).background(accent, CircleShape).clickable { togglePlay(n) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (current && isPlaying) "⏸" else "▶", color = onAccent(accent), fontSize = 22.sp)
                    }
                    Spacer(Modifier.width(14.dp))
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${DayGroup.time(n.created)} · ${DayGroup.duration(n.durationMs)}", color = DIM, fontSize = 16.sp)
                        if (NoteStatus.hasText(n.status) && n.category.isNotEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            Text(n.category, color = accent, fontSize = 15.sp)
                        }
                    }
                    when (n.status) {
                        NoteStatus.DONE, NoteStatus.SENT ->
                            Text(n.text, color = Color.White, fontSize = 19.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        NoteStatus.FAILED ->
                            Text(n.error.ifEmpty { "Umwandlung fehlgeschlagen" }, color = Color(0xFFFF6B6B), fontSize = 17.sp)
                        else -> {
                            Text("wird umgewandelt …", color = DIM, fontSize = 17.sp)
                            if (n.status == NoteStatus.WORKING) LinearProgressIndicator(
                                color = accent, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                            )
                        }
                    }
                }
            }
            if (current) {
                // Stelle laufend nachführen, solange abgespielt wird
                LaunchedEffect(isPlaying) {
                    while (isPlaying) {
                        player?.let { positionMs = it.currentPosition }
                        kotlinx.coroutines.delay(200)
                    }
                }
                Slider(
                    value = positionMs.toFloat(),
                    onValueChange = { seekTo(it.toInt()) },
                    valueRange = 0f..lengthMs.coerceAtLeast(1).toFloat(),
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                )
                Text(
                    "${DayGroup.duration(positionMs.toLong())} / ${DayGroup.duration(lengthMs.toLong())}",
                    color = DIM, fontSize = 15.sp
                )
            }
        }
    }

    companion object {
        const val EXTRA_CALENDAR = "kalender"
        const val EXTRA_BOX = "kiste"
        private const val TAB_NOTES = 0
        private const val TAB_CALENDAR = 1
        private const val TAB_BOX = 2
        const val ACTION_USB_PERMISSION = "de.sprachnotizen.app.USB_PERMISSION"
    }
}
