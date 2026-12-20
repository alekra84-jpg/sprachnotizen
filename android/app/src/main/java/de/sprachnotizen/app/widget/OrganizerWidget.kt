package de.sprachnotizen.app.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.CheckBox
import androidx.glance.appwidget.CheckboxDefaults
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.ToggleableStateKey
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.organizer.Organizer
import de.sprachnotizen.app.organizer.ShoppingItem
import de.sprachnotizen.app.organizer.WidgetRules
import de.sprachnotizen.app.ui.MainActivity
import de.sprachnotizen.app.ui.PRIVATE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

private val WHITE = ColorProvider(Color.White)
private val DIM = ColorProvider(Color(0xFFD0D0D0))
/** 60 % deckend, das Hintergrundbild scheint durch; dafür ist das Grau hier heller als in der App */
private val BACKGROUND = ColorProvider(Color.Black.copy(alpha = 0.6f))
private val ACCENT = ColorProvider(PRIVATE)
private val EVENT_ROW = 28.dp
private val ITEM_ROW = 36.dp
private val HEAD_ROW = 22.dp

/** Startbildschirm: die nächsten zwei Termine und die offene Einkaufsliste. Liest nur lokal. */
class OrganizerWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val first = withContext(Dispatchers.IO) { OrganizerWidgets.load(context) }
        provideContent {
            // Solange Glance die Sitzung offen hält, wird provideGlance nicht erneut aufgerufen: Änderungen hier nachladen
            val revision by OrganizerWidgets.revision.collectAsState()
            val data by produceState(first, revision) { value = withContext(Dispatchers.IO) { OrganizerWidgets.load(context) } }
            Content(data)
        }
    }

    @Composable
    private fun Content(d: OrganizerWidgets.Data) {
        val ctx = LocalContext.current
        val box = GlanceModifier.fillMaxSize().background(BACKGROUND).cornerRadius(20.dp).padding(horizontal = 12.dp, vertical = 10.dp)
        if (!d.enabled) {
            Box(box.clickable(actionStartActivity(Intent(ctx, MainActivity::class.java))), contentAlignment = Alignment.Center) {
                Text("Nur im Profil Privat verfügbar", style = TextStyle(color = DIM, fontSize = 15.sp))
            }
            return
        }
        Column(box) {
            Column(GlanceModifier.fillMaxWidth().clickable(open(ctx, MainActivity.EXTRA_CALENDAR))) {
                if (d.events.isEmpty()) Line("Keine anstehenden Termine")
                val today = LocalDate.now()
                for (e in d.events) Row(GlanceModifier.fillMaxWidth().height(EVENT_ROW), verticalAlignment = Alignment.CenterVertically) {
                    Box(GlanceModifier.size(10.dp).cornerRadius(5.dp).background(ColorProvider(Color(e.color)))) {}
                    Spacer(GlanceModifier.width(8.dp))
                    Text(WidgetRules.label(e, today), style = TextStyle(color = DIM, fontSize = 14.sp), maxLines = 1)
                    Spacer(GlanceModifier.width(8.dp))
                    Text(e.title, style = TextStyle(color = WHITE, fontSize = 16.sp), maxLines = 1, modifier = GlanceModifier.defaultWeight())
                }
            }
            Spacer(GlanceModifier.height(4.dp))
            Box(GlanceModifier.fillMaxWidth().height(1.dp).background(ColorProvider(Color.White.copy(alpha = 0.3f)))) {}
            Spacer(GlanceModifier.height(4.dp))
            // So viel, wie in die gewählte Größe passt; Glance erlaubt höchstens zehn Kinder je Spalte
            val free = LocalSize.current.height - 29.dp - EVENT_ROW * maxOf(1, d.events.size)
            val lines = WidgetRules.lines(d.items, free.value, ITEM_ROW.value, HEAD_ROW.value)
            Column(GlanceModifier.fillMaxWidth().defaultWeight().clickable(open(ctx, MainActivity.EXTRA_BOX))) {
                if (lines.isEmpty()) Line("Die Kiste ist leer")
                for (part in lines.chunked(10).take(10)) Column(GlanceModifier.fillMaxWidth()) {
                    for (l in part) when (l) {
                        is WidgetRules.Line.Header -> Heading(l.text, if (l.text == "Abgehakt") DIM else ACCENT)
                        is WidgetRules.Line.Item -> ItemRow(l.item)
                        is WidgetRules.Line.More -> Heading(if (lines.size == 1) "${l.count} Einkäufe offen" else "+ ${l.count} weitere", DIM)
                    }
                }
            }
        }
    }

    @Composable
    private fun Heading(text: String, color: ColorProvider) =
        Row(GlanceModifier.fillMaxWidth().height(HEAD_ROW), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = TextStyle(color = color, fontSize = 14.sp), maxLines = 1)
        }

    @Composable
    private fun Line(text: String) = Row(GlanceModifier.fillMaxWidth().height(EVENT_ROW), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = TextStyle(color = DIM, fontSize = 15.sp), maxLines = 1)
    }

    @Composable
    private fun ItemRow(i: ShoppingItem) = CheckBox(
        checked = i.checked,
        onCheckedChange = actionRunCallback<ToggleItem>(actionParametersOf(ToggleItem.ID to i.syncId)),
        text = i.label, maxLines = 1, modifier = GlanceModifier.fillMaxWidth().height(ITEM_ROW),
        style = TextStyle(color = if (i.checked) DIM else WHITE, fontSize = 17.sp,
            textDecoration = if (i.checked) TextDecoration.LineThrough else TextDecoration.None),
        colors = CheckboxDefaults.colors(checkedColor = DIM, uncheckedColor = WHITE),
    )

    /** Eigene Aktion je Ziel, sonst hält Android beide Sprünge für denselben */
    private fun open(ctx: Context, target: String) = actionStartActivity(
        Intent(ctx, MainActivity::class.java).setAction("de.sprachnotizen.app.OPEN_$target").putExtra(target, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Kästchen im Widget: abhaken oder zurücknehmen; gelöscht wird wie in der App nach 5 Minuten */
class ToggleItem : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[ID] ?: return
        val on = parameters[ToggleableStateKey] ?: return
        withContext(Dispatchers.IO) {
            if (Organizer.enabled(Prefs(context))) Organizer.get(context).shopping.setChecked(id, on)
        }
        // Hier abwarten: Danach darf Android die App sofort beenden
        OrganizerWidgets.refresh(context)
    }

    companion object { val ID = ActionParameters.Key<String>("syncId") }
}

class OrganizerWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = OrganizerWidget()
}
