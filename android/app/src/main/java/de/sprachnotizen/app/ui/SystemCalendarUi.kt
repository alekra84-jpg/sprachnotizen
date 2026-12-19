package de.sprachnotizen.app.ui

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.organizer.SystemCalendar
import de.sprachnotizen.app.organizer.SystemCalendarInfo
import de.sprachnotizen.app.organizer.SystemEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME = DateTimeFormatter.ofPattern("HH:mm")

/** Zählt hoch, wenn neu gelesen werden muss. Hört nur zu, solange der Kalender sichtbar ist. */
@Composable
internal fun systemCalendarVersion(active: Boolean): Int {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(owner, active) {
        if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            version++
            // Ein Google-Abgleich meldet viele Änderungen auf einmal: höchstens einmal pro Sekunde neu lesen
            SystemCalendar.changes(ctx.applicationContext).conflate().collect { delay(1000); version++ }
        }
    }
    return version
}

/** Termine des Zeitraums; null, solange noch gelesen wird */
@Composable
internal fun systemEvents(active: Boolean, version: Int, from: LocalDate, to: LocalDate, hidden: Set<Long>): List<SystemEvent>? {
    val ctx = LocalContext.current.applicationContext
    var events by remember(from, to) { mutableStateOf<List<SystemEvent>?>(if (active) null else emptyList()) }
    LaunchedEffect(active, version, from, to, hidden) {
        events = if (active) withContext(Dispatchers.IO) { SystemCalendar.events(ctx, from, to, hidden) } else emptyList()
    }
    return events
}

/** Zeile für einen Termin aus Google; schlanker als eigene Einträge, weil nur lesbar */
@Composable
internal fun SystemEventCard(e: SystemEvent, dayLabel: String) {
    val ctx = LocalContext.current
    fun time(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(TIME)
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(CARD, shape).clickable {
        runCatching { ctx.startActivity(SystemCalendar.openIntent(e)) }
            .onFailure { Toast.makeText(ctx, "Keine Kalender-App gefunden", Toast.LENGTH_LONG).show() }
    }) {
        Box(Modifier.width(8.dp).fillMaxHeight().background(Color(e.color), RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp)) {
            val time = if (e.allDay) "ganztägig" else "${time(e.begin)}–${time(e.end)}"
            Text("Google · $dayLabel · $time", color = DIM, fontSize = 15.sp)
            Text(e.title, color = Color.White, fontSize = 19.sp)
        }
        Text("›", color = DIM, fontSize = 22.sp, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 14.dp))
    }
}

/** Einstellungen: Schalter und Auswahl der Kalender. Die Berechtigung wird erst beim Einschalten erfragt. */
@Composable
internal fun SystemCalendarSettings(prefs: Prefs, accent: Color) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(prefs.systemCalendar && SystemCalendar.canRead(ctx)) }
    var hidden by remember { mutableStateOf(prefs.hiddenCalendars) }
    var calendars by remember { mutableStateOf<List<SystemCalendarInfo>?>(null) }
    fun enable(v: Boolean) { prefs.systemCalendar = v; on = v }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        enable(ok)
        if (!ok) Toast.makeText(ctx, "Ohne die Berechtigung „Kalender“ geht es nicht (Android-Einstellungen › Apps › Sprachnotizen)", Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(on) {
        if (on) {
            val list = withContext(Dispatchers.IO) { SystemCalendar.calendars(ctx.applicationContext) }
            // Beim ersten Mal gilt, was in der Kalender-App ausgeblendet ist
            if (!prefs.hiddenCalendarsSet) {
                hidden = list.filter { !it.visible }.map { it.id }.toSet()
                prefs.hiddenCalendars = hidden
            }
            calendars = list
        }
    }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Google-Termine im Kalender einblenden (nur lesen)", color = DIM, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = {
            if (it && !SystemCalendar.canRead(ctx)) ask.launch(Manifest.permission.READ_CALENDAR) else enable(it)
        })
    }
    if (!on) return
    if (calendars?.isEmpty() == true) Text("Auf dem Handy wurde kein Kalender gefunden.", color = DIM, fontSize = 15.sp)
    for (c in calendars.orEmpty()) Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
            hidden = if (c.id in hidden) hidden - c.id else hidden + c.id
            prefs.hiddenCalendars = hidden
        }, verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = c.id !in hidden, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp),
            colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccent(accent)))
        Box(Modifier.size(12.dp).background(Color(c.color), RoundedCornerShape(6.dp)))
        Column(Modifier.padding(start = 10.dp)) {
            Text(c.name, color = Color.White, fontSize = 16.sp)
            if (c.account != c.name) Text(c.account, color = DIM, fontSize = 13.sp)
        }
    }
}
