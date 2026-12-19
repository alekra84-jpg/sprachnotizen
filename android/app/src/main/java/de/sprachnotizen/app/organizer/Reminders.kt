package de.sprachnotizen.app.organizer

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import de.sprachnotizen.app.data.Prefs
import de.sprachnotizen.app.ui.MainActivity
import de.sprachnotizen.app.widget.OrganizerWidgets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * Erinnerungen ohne Netz: Es ist immer nur der nächste Alarm gestellt. Wenn er auslöst (oder nach Neustart,
 * Update, Zeitänderung und jeder Bearbeitung) wird Fälliges gemeldet und der nächste gestellt. So gehen auch
 * Erinnerungen nicht verloren, die bei ausgeschaltetem Handy fällig waren.
 */
object Reminders {
    private const val TAG = "Reminders"
    private const val CHANNEL = "calendar"
    const val ACTION = "de.sprachnotizen.app.REMINDER"

    private val worker = Executors.newSingleThreadExecutor()

    /** Immer im eigenen Thread: Aufrufer können noch in einer offenen Datenbank-Transaktion stecken. */
    fun replanAsync(ctx: Context, done: () -> Unit = {}) {
        val app = ctx.applicationContext
        worker.execute {
            try { replan(app) } catch (e: Exception) { Log.w(TAG, "Erinnerungen prüfen", e) } finally { done() }
        }
    }

    private fun replan(ctx: Context) {
        val prefs = Prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, ReminderReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val now = System.currentTimeMillis()
        if (!Organizer.enabled(prefs)) { am.cancel(pi); prefs.reminderCheck = now; return }

        val zone = ZoneId.systemDefault()
        val since = minOf(prefs.reminderCheck, now)
        val events = Organizer.get(ctx).calendar.activeEvents()
        for (e in events) {
            // Ab der letzten Bearbeitung: Wer erst nach dem Erinnerungszeitpunkt einträgt, wird nicht sofort erinnert
            val a = EventRules.nextAlarm(e, maxOf(since, minOf(e.updatedAt, now)), zone) ?: continue
            if (a.at <= now && !a.day.isBefore(LocalDate.now(zone))) notify(ctx, e, a.day, zone)
        }
        prefs.reminderCheck = now

        val next = events.mapNotNull { EventRules.nextAlarm(it, now, zone)?.at }.minOrNull()
        if (next == null) { am.cancel(pi); return }
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        }
        Log.i(TAG, "Nächste Erinnerung: ${Instant.ofEpochMilli(next)} (exakt: $exact)")
    }

    fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun notify(ctx: Context, e: CalendarEvent, day: LocalDate, zone: ZoneId) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Kalender-Erinnerungen", NotificationManager.IMPORTANCE_HIGH))
        val date = day.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
        val time = e.startTimeMillis
            ?.let { Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern(" 'um' HH:mm 'Uhr'")) } ?: ""
        val open = PendingIntent.getActivity(ctx, 1,
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_CALENDAR, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(e.syncId, 100, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(e.title)
            .setContentText("${e.category.label} am $date$time")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true).setContentIntent(open).build())
    }
}

/** Alarm fällig, Neustart, App-Update oder geänderte Uhr/Zeitzone. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        val timeChanged = intent.action != Reminders.ACTION
        Reminders.replanAsync(ctx) {
            if (timeChanged) OrganizerWidgets.refreshAsync(ctx) { pending.finish() } else pending.finish()
        }
    }
}
