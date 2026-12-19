package de.sprachnotizen.app.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.sprachnotizen.app.organizer.CalendarView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val WEEKDAY = DateTimeFormatter.ofPattern("EE", Locale.GERMAN)
private val MONTH_NAME = DateTimeFormatter.ofPattern("MMMM", Locale.GERMAN)

internal typealias Marks = Map<LocalDate, List<Color>>

/** Ein Tag im Wochen- oder Monatsraster mit farbigen Punkten */
@Composable
private fun RowScope.DayCell(day: LocalDate, marks: Marks, selected: Boolean, today: Boolean,
                             weekday: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.weight(1f).padding(2.dp).background(if (selected) Color(0xFF303030) else CARD, shape)
            .then(if (today) Modifier.border(1.dp, Color.White, shape) else Modifier)
            .clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (weekday) Text(day.format(WEEKDAY), color = DIM, fontSize = 13.sp)
        Text("${day.dayOfMonth}", color = Color.White, fontSize = if (weekday) 20.sp else 18.sp)
        Row(Modifier.height(10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            for (c in marks[day].orEmpty()) Box(Modifier.size(7.dp).background(c, CircleShape))
        }
    }
}

@Composable
internal fun WeekStrip(monday: LocalDate, selected: LocalDate, today: LocalDate, marks: Marks,
                       onDay: (LocalDate) -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        for (i in 0L..6L) monday.plusDays(i).let { d -> DayCell(d, marks, d == selected, d == today, true) { onDay(d) } }
    }
}

@Composable
internal fun MonthGrid(first: LocalDate, selected: LocalDate, today: LocalDate, marks: Marks,
                       onDay: (LocalDate) -> Unit) {
    val start = CalendarView.WOCHE.first(first)
    Column {
        Row(Modifier.fillMaxWidth()) {
            for (i in 0L..6L) Text(start.plusDays(i).format(WEEKDAY), color = DIM, fontSize = 13.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
        }
        var week = start
        while (week <= CalendarView.MONAT.last(first)) {
            Row(Modifier.fillMaxWidth()) {
                for (i in 0L..6L) {
                    val d = week.plusDays(i)
                    if (d.month != first.month) Spacer(Modifier.weight(1f))
                    else DayCell(d, marks, d == selected, d == today, false) { onDay(d) }
                }
            }
            week = week.plusWeeks(1)
        }
    }
}

/** Zwölf kleine Monate; Tage mit Einträgen sind farbig hinterlegt */
@Composable
internal fun YearGrid(first: LocalDate, today: LocalDate, marks: Marks, onMonth: (LocalDate) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in 0L..3L) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (col in 0L..2L) {
                val month = first.plusMonths(row * 3 + col)
                Column(Modifier.weight(1f).background(CARD, RoundedCornerShape(12.dp)).clickable { onMonth(month) }.padding(6.dp)) {
                    Text(month.format(MONTH_NAME), color = if (CalendarView.MONAT.first(today) == month) Color.White else DIM, fontSize = 15.sp)
                    MiniMonth(month, today, marks)
                }
            }
        }
    }
}

/** Gezeichnet statt 365 einzelner Textfelder, damit das Wischen flüssig bleibt */
@Composable
private fun MiniMonth(month: LocalDate, today: LocalDate, marks: Marks) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    Canvas(Modifier.fillMaxWidth().aspectRatio(7f / 6f)) {
        val cell = size.width / 7
        paint.textSize = cell * 0.62f
        val offset = month.dayOfWeek.value - 1
        for (n in 0 until month.lengthOfMonth()) {
            val d = month.plusDays(n.toLong())
            val center = Offset((offset + n) % 7 * cell + cell / 2, (offset + n) / 7 * cell + cell / 2)
            val mark = marks[d]?.firstOrNull()
            if (mark != null) drawCircle(mark, cell * 0.48f, center)
            if (d == today) drawCircle(Color.White, cell * 0.48f, center, style = Stroke(1.5.dp.toPx()))
            paint.color = (if (mark != null) onAccent(mark) else DIM).toArgb()
            drawIntoCanvas { it.nativeCanvas.drawText("${d.dayOfMonth}", center.x, center.y + paint.textSize * 0.36f, paint) }
        }
    }
}
