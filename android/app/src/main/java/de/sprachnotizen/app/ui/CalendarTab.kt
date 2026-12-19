package de.sprachnotizen.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.organizer.CalendarEvent
import de.sprachnotizen.app.organizer.CalendarRepository
import de.sprachnotizen.app.organizer.CalendarView
import de.sprachnotizen.app.organizer.EventCategory
import de.sprachnotizen.app.organizer.EventColors
import de.sprachnotizen.app.organizer.EventRules
import de.sprachnotizen.app.organizer.EventStatus
import de.sprachnotizen.app.organizer.SystemCalendar
import de.sprachnotizen.app.organizer.SystemEvent
import de.sprachnotizen.app.organizer.SystemEventRules
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("EE dd.MM.yyyy", Locale.GERMAN)
private val SHORT = DateTimeFormatter.ofPattern("dd.MM.")
private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.GERMAN)
private val TIME = DateTimeFormatter.ofPattern("HH:mm")

private fun timeOf(ms: Long): LocalTime = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime()

/** Tag, Woche, Monat oder Jahr; seitlich wischen blättert um einen Zeitraum. Entwürfe aus Notizen stehen oben. */
@Composable
fun CalendarTab(repo: CalendarRepository, prefs: Prefs, onOpenNote: (String) -> Unit, onReminderSet: () -> Unit) {
    val events by remember(repo) { repo.observeActiveEvents() }.collectAsState(emptyList())
    var colors by remember { mutableStateOf(EventCategory.entries.associateWith { EventColors.of(prefs, it) }) }
    fun color(c: EventCategory) = Color(colors.getValue(c))

    val today = LocalDate.now()
    val origin = remember { today }
    var view by remember { mutableStateOf(CalendarView.entries.firstOrNull { it.name == prefs.calendarView } ?: CalendarView.WOCHE) }
    var selected by remember { mutableStateOf(today) }
    var editing by remember { mutableStateOf<CalendarEvent?>(null) }
    var pickColors by remember { mutableStateOf(false) }
    val drafts = events.filter { it.status == EventStatus.PENDING }
    val fixed = events.filter { it.status != EventStatus.PENDING }
    // Google-Termine: nur lesen, nur solange der Tab sichtbar ist
    val ctx = LocalContext.current
    val google = prefs.systemCalendar && SystemCalendar.canRead(ctx)
    val hidden = remember { prefs.hiddenCalendars }
    val version = systemCalendarVersion(google)
    fun show(v: CalendarView, day: LocalDate = selected) { selected = day; view = v; prefs.calendarView = v.name }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Kalender", fontSize = 26.sp, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { pickColors = true }) { Text("Farben") }
        }
        // Schnellauswahl: legt gleich einen Eintrag dieser Art am gewählten Tag an
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for (c in EventCategory.entries) AssistChip(
                onClick = { editing = CalendarEvent("", c, selected) },
                label = { Text("＋ ${c.label}", color = color(c)) }, modifier = Modifier.padding(end = 6.dp)
            )
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            for (v in CalendarView.entries) SegmentedButton(
                selected = view == v, onClick = { show(v) }, shape = SegmentedButtonDefaults.itemShape(v.ordinal, CalendarView.entries.size),
                icon = {}, colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primary, activeContentColor = MaterialTheme.colorScheme.onPrimary),
            ) { Text(v.label) }
        }
        key(view) {
            val v = view
            val pager = rememberPagerState(initialPage = v.page(selected, origin)) { CalendarView.PAGES }
            // Nur echtes Wischen ändert den Tag. Sonst würde eine abgebrochene Animation (schnelles Tippen auf ‹ ›) ihn zurücksetzen.
            var swiped by remember { mutableStateOf(false) }
            LaunchedEffect(pager) {
                pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) swiped = true }
            }
            LaunchedEffect(pager) {
                snapshotFlow { if (pager.isScrollInProgress) null else pager.currentPage }.collect { p ->
                    if (p != null && swiped) selected = v.move(selected, (p - v.page(selected, origin)).toLong())
                }
            }
            // Tag anders gewählt (Pfeile, Heute, neuer Eintrag): Seite nachziehen
            LaunchedEffect(selected) {
                val p = v.page(selected, origin)
                if (p != pager.currentPage || pager.currentPageOffsetFraction != 0f) {
                    swiped = false
                    pager.animateScrollToPage(p)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selected = v.move(selected, -1) }) { Text("‹", fontSize = 26.sp) }
                Text(periodTitle(v, v.dayOf(pager.currentPage, origin)), color = Color.White, fontSize = 18.sp)
                TextButton(onClick = { selected = v.move(selected, 1) }) { Text("›", fontSize = 26.sp) }
                Spacer(Modifier.weight(1f))
                if (selected != today) TextButton(onClick = { selected = today }) { Text("Heute") }
            }
            HorizontalPager(pager, Modifier.fillMaxSize(), pageSpacing = 16.dp, verticalAlignment = Alignment.Top) { p ->
                val first = v.dayOf(p, origin)
                val last = v.last(first)
                // Die Tagesansicht zeigt auch die 30 Tage danach
                val read = systemEvents(google, version, first, if (v == CalendarView.TAG) first.plusDays(30) else last, hidden)
                val system = remember(read, events) { SystemEventRules.withoutDuplicates(read.orEmpty(), fixed) }
                val marks = remember(events, system, colors, p) { marks(fixed, system, first, last, ::color) }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (drafts.isNotEmpty()) {
                        item { Text("Entwürfe aus Notizen", color = DIM, fontSize = 17.sp) }
                        items(drafts, key = { "draft-" + it.syncId }) { e ->
                            EventCard(e, color(e.category), e.startDate, onOpenNote, onClick = { editing = e }) {
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    TextButton(onClick = { repo.upsertEvent(e.copy(status = EventStatus.CONFIRMED)) }) { Text("Bestätigen") }
                                    TextButton(onClick = { editing = e }) { Text("Zeit/Datum ändern") }
                                    TextButton(onClick = { repo.softDeleteEvent(e.syncId) }) { Text("Verwerfen", color = RED) }
                                }
                            }
                        }
                    }
                    fun day(d: LocalDate, always: Boolean) {
                        // Ganztägiges zuerst, dann nach Uhrzeit, eigene und Google gemischt
                        val rows = (fixed.filter { EventRules.occursOn(it, d) }.map { DayRow(it.startTimeMillis ?: 0, own = it) } +
                            system.filter { it.occursOn(d) }.map { DayRow(if (it.allDay) 0 else it.begin, system = it) }).sortedBy { it.order }
                        if (rows.isEmpty() && !always) return
                        item(key = "head-$d") { Text(if (d == today) "Heute" else d.format(DAY), color = DIM, fontSize = 17.sp) }
                        if (rows.isEmpty()) item(key = "none-$d") { Text(if (read == null) "…" else "Keine Einträge", color = DIM, fontSize = 16.sp) }
                        items(rows, key = { "$d-" + it.key }) { r ->
                            r.system?.let { SystemEventCard(it, dayLabel(it, d)) }
                            r.own?.let { e ->
                                EventCard(e, color(e.category), d, onOpenNote, onClick = { editing = e }) {
                                    if (e.category == EventCategory.TERMIN) TextButton(onClick = {
                                        repo.upsertEvent(e.copy(status = if (e.status == EventStatus.DONE) EventStatus.CONFIRMED else EventStatus.DONE))
                                    }) { Text(if (e.status == EventStatus.DONE) "Wieder öffnen" else "Erledigt") }
                                }
                            }
                        }
                    }
                    when (v) {
                        CalendarView.TAG -> {
                            day(first, always = true)
                            val soon = (upcoming(fixed, first).map { (d, e) -> d to DayRow(e.startTimeMillis ?: 0, own = e) } +
                                SystemEventRules.upcoming(system, first).map { it.firstDay to DayRow(if (it.allDay) 0 else it.begin, system = it) })
                                .sortedWith(compareBy({ it.first }, { it.second.order }))
                            if (soon.isNotEmpty()) {
                                item { Text("Die 30 Tage danach", color = DIM, fontSize = 17.sp, modifier = Modifier.padding(top = 8.dp)) }
                                items(soon, key = { "soon-" + it.second.key }) { (d, r) ->
                                    r.system?.let { SystemEventCard(it, dayLabel(it, d)) }
                                    r.own?.let { e -> EventCard(e, color(e.category), d, onOpenNote, onClick = { editing = e }) }
                                }
                            }
                        }
                        CalendarView.WOCHE -> {
                            item { WeekStrip(first, selected, today, marks) { show(CalendarView.TAG, it) } }
                            if (marks.isEmpty() && read != null) item { Text("Keine Einträge in dieser Woche", color = DIM, fontSize = 16.sp) }
                            for (i in 0L..6L) day(first.plusDays(i), always = false)
                        }
                        CalendarView.MONAT -> {
                            item { MonthGrid(first, selected, today, marks) { selected = it } }
                            if (selected in first..last) day(selected, always = true)
                        }
                        CalendarView.JAHR -> item { YearGrid(first, today, marks) { show(CalendarView.MONAT, it) } }
                    }
                }
            }
        }
    }

    editing?.let { e ->
        EventEditor(e, ::color, isNew = events.none { it.syncId == e.syncId }, onDismiss = { editing = null },
            onSave = {
                repo.upsertEvent(it)
                // Geburtstag von 1980: zum nächsten Vorkommen springen, nicht ins Geburtsjahr
                selected = if (it.category.yearly) EventRules.nextOccurrence(it, today) else it.startDate
                editing = null
                if (it.reminderMinutesBefore != null) onReminderSet()
            },
            onDelete = { repo.softDeleteEvent(e.syncId); editing = null })
    }
    if (pickColors) ColorDialog(colors, onPick = { c, v -> prefs.setEventColor(c.name, v); colors = colors + (c to v) }) { pickColors = false }
}

/** Eine Zeile der Tagesliste: eigener Eintrag oder Termin aus Google */
private class DayRow(val order: Long, val own: CalendarEvent? = null, val system: SystemEvent? = null) {
    val key get() = own?.syncId ?: "g${system?.eventId}-${system?.begin}"
}

private fun dayLabel(e: SystemEvent, day: LocalDate) =
    if (e.firstDay == e.lastDay) day.format(DAY) else "${e.firstDay.format(SHORT)}–${e.lastDay.format(SHORT)}"

/** Farben je Tag: eigene zuerst, höchstens vier, damit die Punkte in die Kästchen passen */
private fun marks(own: List<CalendarEvent>, system: List<SystemEvent>, from: LocalDate, to: LocalDate, color: (EventCategory) -> Color): Marks {
    val m = HashMap<LocalDate, LinkedHashSet<Color>>()
    for ((d, cats) in EventRules.marks(own, from, to)) m.getOrPut(d) { LinkedHashSet() }.addAll(cats.map(color))
    for (e in system) {
        var d = maxOf(from, e.firstDay)
        while (d <= minOf(to, e.lastDay)) { m.getOrPut(d) { LinkedHashSet() }.add(Color(e.color)); d = d.plusDays(1) }
    }
    return m.mapValues { it.value.take(4) }
}

private fun periodTitle(v: CalendarView, first: LocalDate) = when (v) {
    CalendarView.TAG -> first.format(DAY)
    CalendarView.WOCHE -> "KW ${first.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR)} · ${first.format(SHORT)}–${first.plusDays(6).format(SHORT)}"
    CalendarView.MONAT -> first.format(MONTH)
    CalendarView.JAHR -> "${first.year}"
}

/** Je Eintrag der nächste Tag nach [today] innerhalb von 30 Tagen */
private fun upcoming(events: List<CalendarEvent>, today: LocalDate): List<Pair<LocalDate, CalendarEvent>> =
    events.filter { it.status == EventStatus.CONFIRMED && !EventRules.occursOn(it, today) }
        .mapNotNull { e -> (1L..30L).map(today::plusDays).firstOrNull { EventRules.occursOn(e, it) }?.let { it to e } }
        .sortedWith(compareBy({ it.first }, { it.second.startTimeMillis ?: 0 }))

@Composable
private fun EventCard(e: CalendarEvent, color: Color, day: LocalDate, onOpenNote: (String) -> Unit, onClick: () -> Unit,
                      actions: @Composable () -> Unit = {}) {
    val done = e.status == EventStatus.DONE
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(CARD, RoundedCornerShape(14.dp)).clickable(onClick = onClick)) {
        Box(Modifier.width(8.dp).fillMaxHeight().background(color, RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp)) {
            val span = when {
                e.startTimeMillis != null && e.endTimeMillis != null -> "${day.format(DAY)} · ${timeOf(e.startTimeMillis).format(TIME)}–${timeOf(e.endTimeMillis).format(TIME)}"
                e.endDate != e.startDate -> "${e.startDate.format(DAY)} – ${e.endDate.format(DAY)}"
                else -> day.format(DAY)
            }
            Text("${e.category.label} · $span", color = color, fontSize = 15.sp)
            Text(e.title, color = if (done) DIM else Color.White, fontSize = 19.sp,
                textDecoration = if (done) TextDecoration.LineThrough else null)
            if (e.reminderMinutesBefore != null && !done) Text(
                "Erinnerung: ${EventRules.REMINDERS.firstOrNull { it.first == e.reminderMinutesBefore }?.second} vorher", color = DIM, fontSize = 14.sp)
            actions()
        }
        e.sourceNoteId?.let { id -> TextButton(onClick = { onOpenNote(id) }) { Text("Notiz ›", color = DIM) } }
    }
}

@Composable
private fun EventEditor(e: CalendarEvent, color: (EventCategory) -> Color, isNew: Boolean, onDismiss: () -> Unit,
                        onSave: (CalendarEvent) -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val zone = ZoneId.systemDefault()
    var title by remember(e.syncId) { mutableStateOf(e.title) }
    var cat by remember(e.syncId) { mutableStateOf(e.category) }
    var start by remember(e.syncId) { mutableStateOf(e.startDate) }
    var end by remember(e.syncId) { mutableStateOf(e.endDate) }
    var from by remember(e.syncId) { mutableStateOf(e.startTimeMillis?.let(::timeOf) ?: EventRules.ALL_DAY_TIME) }
    var to by remember(e.syncId) { mutableStateOf(e.endTimeMillis?.let(::timeOf) ?: EventRules.ALL_DAY_TIME.plusHours(1)) }
    var reminder by remember(e.syncId) { mutableStateOf(e.reminderMinutesBefore) }

    fun result(): CalendarEvent {
        val termin = cat == EventCategory.TERMIN
        // Ende vor dem Start heißt: am nächsten Tag
        val endDay = if (to > from) start else start.plusDays(1)
        return EventRules.normalize(e.copy(
            title = title, category = cat, startDate = start, endDate = end, reminderMinutesBefore = reminder,
            startTimeMillis = if (termin) EventRules.millis(start.atTime(from), zone) else null,
            endTimeMillis = if (termin) EventRules.millis(endDay.atTime(to), zone) else null,
            status = if (e.status == EventStatus.DONE) EventStatus.DONE else EventStatus.CONFIRMED,
        ), zone)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Neuer Eintrag" else "Eintrag bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for (c in EventCategory.entries) FilterChip(
                        selected = cat == c, onClick = { cat = c }, label = { Text(c.label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = color(c), selectedLabelColor = onAccent(color(c))),
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Titel") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Field(if (cat == EventCategory.URLAUB) "Von" else "Datum", start.format(DAY)) {
                    pickDate(ctx, start) { start = it; if (end < it) end = it }
                }
                if (cat == EventCategory.URLAUB) Field("Bis", maxOf(start, end).format(DAY)) { pickDate(ctx, maxOf(start, end)) { end = maxOf(start, it) } }
                if (cat == EventCategory.TERMIN) {
                    Field("Start", from.format(TIME)) { pickTime(ctx, from) { from = it; to = it.plusHours(1) } }
                    Field("Ende", to.format(TIME) + if (to > from) "" else " (nächster Tag)") { pickTime(ctx, to) { to = it } }
                }
                if (cat.yearly) Text("Wiederholt sich jedes Jahr.", color = DIM, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Text(if (cat.allDay) "Erinnerung vorher (bezogen auf 09:00 Uhr)" else "Erinnerung vorher", color = DIM, fontSize = 15.sp)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for ((min, label) in EventRules.REMINDERS) FilterChip(
                        selected = reminder == min, onClick = { reminder = min }, label = { Text(label) }, modifier = Modifier.padding(end = 6.dp))
                }
                val r = result().copy(status = EventStatus.CONFIRMED)
                if (reminder != null && EventRules.nextAlarm(r, System.currentTimeMillis(), zone) == null)
                    Text("Dieser Erinnerungszeitpunkt ist schon vorbei.", color = RED, fontSize = 14.sp)
                TextButton(onClick = { exportToSystem(ctx, result()) }) { Text("In System-Kalender exportieren") }
                if (!isNew) TextButton(onClick = onDelete) { Text("Eintrag löschen", color = RED) }
            }
        },
        confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = { onSave(result()) }) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@Composable
private fun Field(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp)) {
        Text(label, color = DIM, fontSize = 17.sp, modifier = Modifier.width(72.dp))
        Text(value, color = Color.White, fontSize = 18.sp)
    }
}

@Composable
private fun ColorDialog(colors: Map<EventCategory, Int>, onPick: (EventCategory, Int) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Farben") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (c in EventCategory.entries) {
                    Text(c.label, color = Color(colors.getValue(c)), fontSize = 17.sp, modifier = Modifier.padding(top = 10.dp))
                    for (row in EventColors.PALETTE.chunked(5)) Row {
                        for (v in row) Box(
                            Modifier.padding(4.dp).size(42.dp).background(Color(v), CircleShape).clickable { onPick(c, v) },
                            contentAlignment = Alignment.Center
                        ) { if (colors[c] == v) Text("✓", color = onAccent(Color(v)), fontSize = 20.sp) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fertig") } }
    )
}

private fun pickDate(ctx: Context, d: LocalDate, onPick: (LocalDate) -> Unit) =
    DatePickerDialog(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, y, m, day -> onPick(LocalDate.of(y, m + 1, day)) },
        d.year, d.monthValue - 1, d.dayOfMonth).show()

private fun pickTime(ctx: Context, t: LocalTime, onPick: (LocalTime) -> Unit) =
    TimePickerDialog(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, h, m -> onPick(LocalTime.of(h, m)) },
        t.hour, t.minute, true).show()

/** Öffnet die Kalender-App vorausgefüllt; gespeichert wird erst dort. Ganztägiges erwartet Android in UTC-Mitternacht. */
private fun exportToSystem(ctx: Context, e: CalendarEvent) {
    fun utc(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, e.title)
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, e.isAllDay)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.startTimeMillis ?: utc(e.startDate))
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.endTimeMillis ?: utc(e.endDate.plusDays(1)))
    if (e.category.yearly) i.putExtra(CalendarContract.Events.RRULE, "FREQ=YEARLY")
    try { ctx.startActivity(i) }
    catch (_: android.content.ActivityNotFoundException) { Toast.makeText(ctx, "Keine Kalender-App gefunden", Toast.LENGTH_LONG).show() }
}
