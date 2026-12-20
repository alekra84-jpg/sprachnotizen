package de.sprachnotizen.app.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.sprachnotizen.app.organizer.ShoppingCategory
import de.sprachnotizen.app.organizer.ShoppingItem
import de.sprachnotizen.app.organizer.ShoppingRepository
import de.sprachnotizen.app.organizer.ShoppingRules
import de.sprachnotizen.app.organizer.Store
import de.sprachnotizen.app.transcribe.NoteActionParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val ALL = "ALL"
private const val NONE = "NONE"

/** Einkaufskiste: Reiter je Geschäft, darin nach Abteilungen, Abgehaktes unten und nach 5 Minuten weg. */
@Composable
fun ShoppingTab(repo: ShoppingRepository, accent: Color, onOpenNote: (String) -> Unit) {
    val ctx = LocalContext.current
    val items by remember(repo) { repo.observeActiveItems() }.collectAsState(emptyList())
    var input by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<ShoppingCategory?>(null) }   // null = automatisch
    var selected by remember { mutableStateOf<String?>(null) }           // syncId
    var tab by rememberSaveable { mutableStateOf(ALL) }                 // ALL, NONE oder Store.name
    val store = Store.entries.firstOrNull { it.name == tab }
    /** Zuordnen: Einträge markieren, ein oder mehrere Geschäfte wählen, übernehmen; null = aus */
    var marked by remember { mutableStateOf<Set<String>?>(null) }
    var picked by remember { mutableStateOf<Set<Store>?>(null) }         // null = unverändert
    fun mark(ids: Set<String>?) { marked = ids; picked = null }

    // Bildschirm bleibt an, solange die Kiste offen ist
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // Abgelaufenes entfernen: beim Öffnen und alle 20 s, aber nur solange die App sichtbar ist
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, repo) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                withContext(Dispatchers.IO) { repo.clearChecked() }
                delay(20_000)
            }
        }
    }

    fun add() {
        repo.addLabels(NoteActionParser.parseShoppingList(input).map { it.text }, category = chosen, store = store)
        input = ""
        chosen = null
    }

    val shown = items.filter { tab == ALL || if (store == null) it.stores.isEmpty() else store in it.stores }
    val open = shown.filter { !it.checked }
    val done = shown.filter { it.checked }.sortedByDescending { it.checkedAtMillis }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Kiste", fontSize = 26.sp, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (marked != null) TextButton(onClick = { mark(null) }) { Text("Fertig") }
            else {
                TextButton(enabled = open.isNotEmpty(), onClick = { mark(emptySet()) }) { Text("Zuordnen") }
                TextButton(enabled = open.isNotEmpty(), onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ShoppingRules.shareText(shown, store))
                    runCatching { ctx.startActivity(Intent.createChooser(send, "Einkaufsliste teilen")) }
                }) { Text("Teilen") }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            val all = items.filter { !it.checked }
            for ((key, name, n) in listOf(Triple(ALL, "Alle", all.size), Triple(NONE, "Ohne Geschäft", all.count { it.stores.isEmpty() })) +
                Store.entries.map { Triple(it.name, it.label, all.count { i -> it in i.stores }) }
            ) FilterChip(
                selected = tab == key, onClick = { tab = key; if (marked != null) mark(emptySet()) },
                label = { Text(if (n > 0) "$name $n" else name, fontSize = 16.sp) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent, selectedLabelColor = onAccent(accent)),
                modifier = Modifier.padding(end = 6.dp)
            )
        }
        val marks = marked
        if (marks != null) {
            // Vorgewählt ist, was alle markierten Einträge gemeinsam haben; geändert wird nur der Unterschied dazu
            val stores = items.filter { it.syncId in marks }.map { it.stores }
            val common = if (stores.isEmpty()) emptySet() else stores.reduce { a, b -> a intersect b }
            val choice = picked ?: common
            Text(if (marks.isEmpty()) "Einträge antippen, dann Geschäfte wählen" else "${marks.size} markiert – wo gibt es das? Mehrere möglich",
                color = DIM, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
            StoreChips(enabled = marks.isNotEmpty(), chosen = choice, accent = accent) { picked = if (it in choice) choice - it else choice + it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = choice != common, onClick = { repo.changeStores(marks, choice - common, common - choice); mark(emptySet()) }) {
                    Text("Übernehmen", fontSize = 16.sp)
                }
                TextButton(onClick = { mark(if (marks.size == open.size) emptySet() else open.map { it.syncId }.toSet()) }) {
                    Text(if (marks.size == open.size && marks.isNotEmpty()) "Keinen markieren" else "Alle markieren")
                }
            }
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true, placeholder = { Text(if (store == null) "Hinzufügen …" else "Für ${store.label} …") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { add() }, enabled = input.isNotBlank(), modifier = Modifier.height(56.dp)) { Text("＋", fontSize = 22.sp) }
        }
        if (marks == null && input.isNotBlank()) {
            // Vorschlag ist markiert; Antippen legt die Abteilung fest und merkt sie für das nächste Mal
            val parts = remember(input) { NoteActionParser.parseShoppingList(input).map { it.text } }
            val auto = remember(input, items) { parts.map(repo::suggest).toSet() }
            Text(if (chosen == null) "Abteilung: automatisch" else "Abteilung: wird gemerkt", color = DIM, fontSize = 14.sp,
                modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                // Vorgeschlagene zuerst, damit man nicht danach wischen muss
                for (cat in ShoppingCategory.entries.sortedBy { it !in auto }) FilterChip(
                    selected = if (chosen == null) cat in auto else cat == chosen,
                    onClick = { chosen = if (chosen == cat) null else cat }, label = { Text(cat.label) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent, selectedLabelColor = onAccent(accent)),
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
            if (shown.isEmpty()) item {
                Text(when {
                    items.isEmpty() -> "Die Kiste ist leer.\n\nNotizen mit „Einkauf“ am Anfang landen automatisch hier."
                    store != null -> "Für ${store.label} ist nichts eingetragen.\n\nÜber „Zuordnen“ kommen Einträge aus „Alle“ hierher."
                    else -> "Alles ist einem Geschäft zugeordnet."
                }, color = DIM, fontSize = 18.sp, modifier = Modifier.padding(top = 24.dp))
            }
            // Auch in „Alle“ nur nach Abteilung; das Geschäft steht dort klein hinter dem Eintrag
            for ((cat, rows) in ShoppingRules.byCategory(open)) {
                item(key = cat.name) {
                    Text(cat.label, color = accent, fontSize = 17.sp, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                }
                items(rows, key = { it.syncId }) { i ->
                    if (marks == null) ItemRow(i, tab == ALL, accent, repo, onOpenNote) { selected = i.syncId }
                    else MarkRow(i, tab == ALL, i.syncId in marks, accent) {
                        mark(if (i.syncId in marks) marks - i.syncId else marks + i.syncId)
                    }
                }
            }
            if (marks == null && done.isNotEmpty()) {
                item(key = "done") {
                    Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Abgehakt", color = DIM, fontSize = 17.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { if (tab == ALL) repo.clearChecked(all = true) else done.forEach { repo.softDeleteItem(it.syncId) } }) { Text("Sofort aufräumen") }
                    }
                }
                items(done, key = { it.syncId }) { ItemRow(it, tab == ALL, accent, repo, onOpenNote) { selected = it.syncId } }
            }
        }
    }

    items.firstOrNull { it.syncId == selected }?.let { i ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(i.label) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Geschäfte (mehrere möglich)", color = DIM)
                    StoreChips(enabled = true, chosen = i.stores, accent = accent) {
                        if (it in i.stores) repo.changeStores(setOf(i.syncId), emptySet(), setOf(it))
                        else repo.changeStores(setOf(i.syncId), setOf(it), emptySet())
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Abteilung (wird für das nächste Mal gemerkt)", color = DIM)
                    for (cat in ShoppingCategory.entries) TextButton(onClick = { repo.setCategory(i.syncId, cat); selected = null }) {
                        Text(cat.label, fontSize = 18.sp, color = if (cat == i.category) accent else Color.White)
                    }
                    TextButton(onClick = { repo.softDeleteItem(i.syncId); selected = null }) { Text("Eintrag löschen", color = RED) }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Schließen") } }
        )
    }
}

@Composable
private fun StoreChips(enabled: Boolean, chosen: Set<Store>, accent: Color, onToggle: (Store) -> Unit) = FlowRow {
    for (s in Store.entries) FilterChip(
        selected = s in chosen, enabled = enabled, onClick = { onToggle(s) }, label = { Text(s.label, fontSize = 16.sp) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent, selectedLabelColor = onAccent(accent)),
        modifier = Modifier.padding(end = 6.dp)
    )
}

@Composable
private fun MarkRow(i: ShoppingItem, showStore: Boolean, marked: Boolean, accent: Color, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).background(if (marked) accent.copy(alpha = 0.3f) else Color.Transparent)
        .selectable(selected = marked, onClick = onClick).padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically
) { Text(label(i, showStore), fontSize = 22.sp, color = Color.White) }

/** Name des Eintrags, auf Wunsch mit dem Geschäft klein dahinter */
private fun label(i: ShoppingItem, showStore: Boolean) = buildAnnotatedString {
    append(i.label)
    if (showStore && i.stores.isNotEmpty()) withStyle(SpanStyle(color = DIM, fontSize = 15.sp)) {
        append("  " + i.stores.sorted().joinToString { it.label })
    }
}

@Composable
private fun ItemRow(i: ShoppingItem, showStore: Boolean, accent: Color, repo: ShoppingRepository, onOpenNote: (String) -> Unit, onLongPress: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).combinedClickable(
            onClick = { repo.setChecked(i.syncId, !i.checked) },
            onLongClick = onLongPress, onLongClickLabel = "Geschäft oder Abteilung ändern",
        ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = i.checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp),
            colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccent(accent), uncheckedColor = Color.White))
        Text(label(i, showStore), fontSize = 22.sp, color = if (i.checked) DIM else Color.White, modifier = Modifier.weight(1f),
            textDecoration = if (i.checked) TextDecoration.LineThrough else null)
        i.sourceNoteId?.let { id -> TextButton(onClick = { onOpenNote(id) }) { Text("Notiz ›", color = DIM) } }
        TextButton(onClick = onLongPress, modifier = Modifier.semantics { contentDescription = "Geschäft oder Abteilung ändern, löschen" }) {
            Text("⋮", color = DIM, fontSize = 24.sp)
        }
    }
}
