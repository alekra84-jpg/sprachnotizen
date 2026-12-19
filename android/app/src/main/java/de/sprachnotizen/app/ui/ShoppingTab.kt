package de.sprachnotizen.app.ui

import android.content.Intent
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.sprachnotizen.app.organizer.ShoppingCategory
import de.sprachnotizen.app.organizer.ShoppingItem
import de.sprachnotizen.app.organizer.ShoppingRepository
import de.sprachnotizen.app.organizer.ShoppingRules
import de.sprachnotizen.app.transcribe.NoteActionParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Einkaufskiste: nach Abteilungen sortiert, Abgehaktes unten und nach 5 Minuten weg. */
@Composable
fun ShoppingTab(repo: ShoppingRepository, accent: Color, onOpenNote: (String) -> Unit) {
    val ctx = LocalContext.current
    val items by remember(repo) { repo.observeActiveItems() }.collectAsState(emptyList())
    var input by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<ShoppingCategory?>(null) }   // null = automatisch
    var selected by remember { mutableStateOf<ShoppingItem?>(null) }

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
        repo.addLabels(NoteActionParser.parseShoppingList(input).map { it.text }, category = chosen)
        input = ""
        chosen = null
    }

    val open = items.filter { !it.checked }
    val done = items.filter { it.checked }.sortedByDescending { it.checkedAtMillis }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Kiste", fontSize = 26.sp, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(enabled = open.isNotEmpty(), onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ShoppingRules.shareText(items))
                runCatching { ctx.startActivity(Intent.createChooser(send, "Einkaufsliste teilen")) }
            }) { Text("Liste teilen") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true, placeholder = { Text("Hinzufügen …") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { add() }, enabled = input.isNotBlank(), modifier = Modifier.height(56.dp)) { Text("＋", fontSize = 22.sp) }
        }
        if (input.isNotBlank()) {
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
            if (items.isEmpty()) item {
                Text("Die Kiste ist leer.\n\nNotizen mit „Einkauf“ am Anfang landen automatisch hier.",
                    color = DIM, fontSize = 18.sp, modifier = Modifier.padding(top = 24.dp))
            }
            for (cat in ShoppingCategory.entries) {
                val rows = open.filter { it.category == cat }
                if (rows.isEmpty()) continue
                item(key = cat.name) {
                    Text(cat.label, color = accent, fontSize = 17.sp, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                }
                items(rows, key = { it.syncId }) { ItemRow(it, accent, repo, onOpenNote) { selected = it } }
            }
            if (done.isNotEmpty()) {
                item(key = "done") {
                    Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Abgehakt", color = DIM, fontSize = 17.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { repo.clearChecked(all = true) }) { Text("Sofort aufräumen") }
                    }
                }
                items(done, key = { it.syncId }) { ItemRow(it, accent, repo, onOpenNote) { selected = it } }
            }
        }
    }

    selected?.let { i ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(i.label) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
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
private fun ItemRow(i: ShoppingItem, accent: Color, repo: ShoppingRepository, onOpenNote: (String) -> Unit, onLongPress: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).combinedClickable(
            onClick = { repo.setChecked(i.syncId, !i.checked) },
            onLongClick = onLongPress, onLongClickLabel = "Abteilung ändern",
        ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = i.checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp),
            colors = CheckboxDefaults.colors(checkedColor = accent, checkmarkColor = onAccent(accent), uncheckedColor = Color.White))
        Text(i.label, fontSize = 22.sp, color = if (i.checked) DIM else Color.White, modifier = Modifier.weight(1f),
            textDecoration = if (i.checked) TextDecoration.LineThrough else null)
        i.sourceNoteId?.let { id -> TextButton(onClick = { onOpenNote(id) }) { Text("Notiz ›", color = DIM) } }
        TextButton(onClick = onLongPress, modifier = Modifier.semantics { contentDescription = "Abteilung ändern oder löschen" }) {
            Text("⋮", color = DIM, fontSize = 24.sp)
        }
    }
}
