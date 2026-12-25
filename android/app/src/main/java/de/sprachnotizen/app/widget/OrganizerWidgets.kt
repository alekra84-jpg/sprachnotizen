package de.sprachnotizen.app.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.util.Log
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.organizer.EventColors
import de.sprachnotizen.app.organizer.EventStatus
import de.sprachnotizen.app.organizer.Organizer
import de.sprachnotizen.app.organizer.ShoppingItem
import de.sprachnotizen.app.organizer.ShoppingRules
import de.sprachnotizen.app.organizer.SystemCalendar
import de.sprachnotizen.app.organizer.SystemEventRules
import de.sprachnotizen.app.organizer.WidgetEvent
import de.sprachnotizen.app.organizer.WidgetRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Inhalt und Aktualisierung des Widgets, ohne regelmäßigen Timer: bei Änderungen in der App, bei Änderungen im
 * Kalender-Speicher (Google) und zu dem einen Zeitpunkt, an dem der Inhalt von selbst veraltet.
 */
object OrganizerWidgets {
    private const val TAG = "OrganizerWidgets"
    private const val CALENDAR_WORK = "widget-calendar"
    private const val DAYS_AHEAD = 90L

    data class Data(val enabled: Boolean, val events: List<WidgetEvent> = emptyList(), val items: List<ShoppingItem> = emptyList())

    /** Zählt hoch, wenn eine offene Widget-Sitzung neu laden muss */
    val revision = MutableStateFlow(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun refreshAsync(ctx: Context, done: () -> Unit = {}) {
        val app = ctx.applicationContext
        scope.launch { try { refresh(app) } finally { done() } }
    }

    suspend fun refresh(ctx: Context) {
        try {
            if (!placed(ctx)) { cancel(ctx); return }
            revision.update { it + 1 }
            OrganizerWidget().updateAll(ctx)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Widget aktualisieren", e)
        }
    }

    private fun placed(ctx: Context) =
        AppWidgetManager.getInstance(ctx)?.getAppWidgetIds(ComponentName(ctx, OrganizerWidgetReceiver::class.java))?.isNotEmpty() == true

    /** Die nächsten [max] Termine, eigene und eingeblendete ohne Doppelte (auch für das Display) */
    fun events(ctx: Context, max: Int, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): List<WidgetEvent> {
        val prefs = Prefs(ctx)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val own = Organizer.get(ctx).calendar.activeEvents()
        val system = if (!prefs.systemCalendar || !SystemCalendar.canRead(ctx)) emptyList() else SystemEventRules.withoutDuplicates(
            SystemCalendar.events(ctx, today, today.plusDays(DAYS_AHEAD), prefs.hiddenCalendars), own.filter { it.status != EventStatus.PENDING })
        return WidgetRules.upcoming(own, system, { EventColors.of(prefs, it) }, now, zone, max)
    }

    /** Lädt den Inhalt und plant die nächste Aktualisierung */
    suspend fun load(context: Context): Data {
        val ctx = context.applicationContext
        val prefs = Prefs(ctx)
        if (!Organizer.enabled(prefs)) { cancel(ctx); return Data(false) }
        val org = Organizer.get(ctx)
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val google = prefs.systemCalendar && SystemCalendar.canRead(ctx)
        val events = events(ctx, 2, now, zone)
        val items = org.shopping.observeActiveItems().first().filter { !ShoppingRules.isExpired(it, now) }

        // Ohne Aufwecken: Solange das Handy schläft, sieht das Widget niemand
        ctx.getSystemService(AlarmManager::class.java)
            .setWindow(AlarmManager.RTC, WidgetRules.nextRefresh(events, items, now, zone), 10 * 60_000L, alarm(ctx))
        if (google) watchCalendar(ctx, ExistingWorkPolicy.KEEP) else WorkManager.getInstance(ctx).cancelUniqueWork(CALENDAR_WORK)
        return Data(true, events, items)
    }

    /** Android startet die Arbeit erst, wenn sich im Kalender-Speicher etwas ändert */
    internal fun watchCalendar(ctx: Context, policy: ExistingWorkPolicy) {
        val c = Constraints.Builder().addContentUriTrigger(CalendarContract.CONTENT_URI, true)
            .setTriggerContentUpdateDelay(5, TimeUnit.SECONDS).setTriggerContentMaxDelay(60, TimeUnit.SECONDS).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(CALENDAR_WORK, policy,
            OneTimeWorkRequestBuilder<CalendarChangedWorker>().setConstraints(c).build())
    }

    private fun cancel(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(alarm(ctx))
        WorkManager.getInstance(ctx).cancelUniqueWork(CALENDAR_WORK)
    }

    private fun alarm(ctx: Context) = PendingIntent.getBroadcast(ctx, 2, Intent(ctx, WidgetAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/** Termin vorbei, Mitternacht oder Abgehaktes abgelaufen */
class WidgetAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        val app = ctx.applicationContext
        Thread {
            try { if (Organizer.enabled(Prefs(app))) Organizer.get(app).shopping.clearChecked() }
            catch (e: RuntimeException) { Log.w("OrganizerWidgets", "Aufräumen", e) }
            finally { OrganizerWidgets.refreshAsync(app) { pending.finish() } }
        }.start()
    }
}

class CalendarChangedWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        // Zuerst wieder anmelden, damit keine Änderung durchrutscht
        OrganizerWidgets.watchCalendar(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        OrganizerWidgets.refresh(applicationContext)
        return Result.success()
    }
}
