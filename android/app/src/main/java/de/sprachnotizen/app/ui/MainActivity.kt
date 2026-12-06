package de.sprachnotizen.app.ui

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import de.sprachnotizen.app.usb.UsbTransport

val WORK = Color(0xFF2F7DF6)
val PRIVATE = Color(0xFF1FB57A)
private val CARD = Color(0xFF151515)
private val DIM = Color(0xFFA8A8A8)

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        db = NotesDb(this)
        ContextCompat.registerReceiver(this, permReceiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent { App() }
        handleUsbIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbIntent(intent)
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
            if (!auto) Toast.makeText(this, "Rekorder per USB-C anstecken (Bluetooth folgt in Phase 6)", Toast.LENGTH_LONG).show()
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

    private fun play(n: Note) {
        val path = n.audioPath ?: return
        player?.release()
        player = MediaPlayer().apply { setDataSource(path); prepare(); start() }
    }

    // ---------------- Oberfläche ----------------

    @Composable
    private fun App() {
        var profile by remember { mutableStateOf(prefs.profile) }
        val accent = if (profile == "private") PRIVATE else WORK
        MaterialTheme(colorScheme = darkColorScheme(primary = accent, background = Color.Black, surface = Color.Black)) {
            // Ab Android 15 zeichnen Apps immer randlos: Statusleiste und Navigationsleiste freihalten
            Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Color.Black) {
                if (profile == null) Setup { p ->
                    prefs.profile = p
                    profile = p
                    if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                } else Notes(profile!!, accent)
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
                "Das Handy sieht nur die Notizen dieses Profils. Ändern lässt sich das später nur durch Neuinstallation.",
                fontSize = 15.sp, color = DIM, textAlign = TextAlign.Center
            )
        }
    }

    @Composable
    private fun BigButton(text: String, color: Color, onClick: () -> Unit) {
        Button(
            onClick = onClick, modifier = Modifier.fillMaxWidth().height(96.dp),
            colors = ButtonDefaults.buttonColors(containerColor = color), shape = RoundedCornerShape(28.dp)
        ) { Text(text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = Color.White) }
    }

    @Composable
    private fun Notes(profile: String, accent: Color) {
        val sync by SyncState.state.collectAsState()
        var notes by remember { mutableStateOf(db.all(profile)) }
        LaunchedEffect(sync.revision) { notes = db.all(profile) }
        val now = System.currentTimeMillis() / 1000

        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.background(accent, RoundedCornerShape(24.dp)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(if (profile == "private") "Privat" else "Arbeit", color = Color.White, fontSize = 18.sp)
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { syncNow() }, enabled = !sync.running) { Text("⟳ Jetzt abgleichen", color = accent) }
            }

            if (sync.message.isNotEmpty() || sync.running) SyncCard(sync.message, sync.running, sync.done, sync.total, sync.error, accent)

            if (notes.isEmpty()) {
                Text(
                    "Noch keine Notizen.\n\nRekorder per USB-C anstecken – die App holt die Aufnahmen automatisch.",
                    color = DIM, fontSize = 18.sp, modifier = Modifier.padding(top = 40.dp)
                )
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                var lastDay: Any? = null
                val rows = ArrayList<Pair<String?, Note>>()
                for (n in notes) {
                    val d = DayGroup.day(n.created)
                    rows += (if (d != lastDay) DayGroup.label(n.created, now) else null) to n
                    lastDay = d
                }
                items(rows, key = { it.second.id }) { (header, n) ->
                    Column {
                        if (header != null) Text(header, color = accent, fontSize = 17.sp, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                        NoteCard(n)
                    }
                }
            }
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

    @Composable
    private fun NoteCard(n: Note) {
        Column(
            Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(18.dp))
                .clickable { if (n.status == "audio") play(n) }.padding(14.dp)
        ) {
            Text(DayGroup.time(n.created), color = DIM, fontSize = 16.sp)
            if (n.status == "done" && n.text.isNotEmpty()) {
                Text(n.text, color = Color.White, fontSize = 19.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            } else {
                Text("▶ Aufnahme (${DayGroup.duration(n.durationMs)}) – Text folgt mit Phase 4", color = DIM, fontSize = 17.sp)
            }
        }
    }

    companion object {
        const val ACTION_USB_PERMISSION = "de.sprachnotizen.app.USB_PERMISSION"
    }
}
