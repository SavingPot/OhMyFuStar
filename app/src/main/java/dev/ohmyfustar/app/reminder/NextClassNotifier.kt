package dev.ohmyfustar.app.reminder

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.ohmyfustar.app.MainActivity
import dev.ohmyfustar.app.R
import dev.ohmyfustar.app.data.AppPrefs
import dev.ohmyfustar.app.data.PERIOD_TIMES
import dev.ohmyfustar.app.data.WEEKDAY_CN
import dev.ohmyfustar.app.data.parseTimetable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * A single ongoing "next class" notification. It is refreshed when the app
 * loads data and by a cheap alarm that fires at the next class start / midnight,
 * so it never needs a foreground service.
 */
object NextClassNotifier {
    const val ACTION_UPDATE = "dev.ohmyfustar.app.action.NEXT_CLASS_UPDATE"
    const val ACTION_HIDE = "dev.ohmyfustar.app.action.NEXT_CLASS_HIDE"
    const val CHANNEL_ID = "next_class"

    private const val NOTIFICATION_ID = 4201
    private const val ALARM_REQUEST = 4202
    private const val KEY_HIDDEN = "next_class_hidden"

    /** Called when the user opens the app, so a hidden notification comes back. */
    fun clearHidden(context: Context) {
        prefs(context).edit().remove(KEY_HIDDEN).apply()
    }

    fun hide(context: Context) {
        prefs(context).edit().putBoolean(KEY_HIDDEN, true).apply()
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        cancelAlarm(context)
    }

    fun update(context: Context) {
        val next = nextOccurrence(context)
        if (next == null || prefs(context).getBoolean(KEY_HIDDEN, false) || !allowed(context)) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
            schedule(context, null)
            return
        }

        // Only surface the persistent countdown once we are inside the first
        // reminder window (default 45 minutes); otherwise it shows up hours
        // early and looks like a reminder.
        val now = LocalDateTime.now()
        val minutes = ChronoUnit.MINUTES.between(now, next.start)
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), next.start.toLocalDate())
        val threshold = ReminderScheduler.firstOffset(context).toLong().coerceIn(1, 180)
        if (days > 0 || minutes > threshold) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
            schedule(context, next.start)
            return
        }

        ensureChannel(context)
        post(context, next)
        schedule(context, next.start)
    }

    private fun post(context: Context, next: ReminderScheduler.Occurrence) {
        val course = next.course
        val startTime = PERIOD_TIMES.getOrNull(course.startPeriod - 1)?.first.orEmpty()
        val endTime = PERIOD_TIMES.getOrNull(course.endPeriod - 1)?.second.orEmpty()
        val timeText = when {
            startTime.isNotBlank() && endTime.isNotBlank() -> "$startTime–$endTime"
            startTime.isNotBlank() -> startTime
            else -> ""
        }
        val detail = listOf(timeText, course.room)
            .filter { it.isNotBlank() }
            .joinToString(" · ")

        val now = LocalDateTime.now()
        val minutes = ChronoUnit.MINUTES
            .between(now, next.start)
            .toInt()
            .coerceAtLeast(0)
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), next.start.toLocalDate())
        val whenText = when {
            days <= 0L -> "还有 $minutes 分钟"
            days == 1L -> "明天"
            else -> "${days} 天后"
        }
        val week = weekOf(context, next.start.toLocalDate())
        val whenMillis = next.start
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        val open = PendingIntent.getActivity(
            context,
            4210,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("open_tab", "today")
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hide = PendingIntent.getBroadcast(
            context,
            4211,
            Intent(context, NextClassUpdateReceiver::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("下一节：${course.name}")
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setSubText(
                "第 $week 周 · ${WEEKDAY_CN[course.weekday]} · $whenText"
            )
            .setWhen(whenMillis)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .addAction(0, "隐藏", hide)

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build())
        }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "下一节课",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "常驻显示下一节课；不会响铃或震动"
                setShowBadge(false)
            }
        )
    }

    private fun nextOccurrence(context: Context): ReminderScheduler.Occurrence? {
        val prefs = prefs(context)
        val raw = prefs.getString("cache_json", null) ?: return null
        val week1 = prefs.getString("cache_week1", null)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        val timetable = runCatching { parseTimetable(raw) }.getOrNull() ?: return null
        val now = LocalDateTime.now()
        return ReminderScheduler.buildOccurrences(timetable, week1, now.toLocalDate())
            .filter { it.start.isAfter(now) }
            .minByOrNull { it.start }
    }

    private fun weekOf(context: Context, date: LocalDate): Int {
        val week1 = prefs(context).getString("cache_week1", null)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return 1
        return (ChronoUnit.WEEKS.between(week1, date).toInt() + 1).coerceIn(1, 30)
    }

    private fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

    /** Refresh at the next class start (to move on) and at midnight (to roll over). */
    private fun schedule(context: Context, nextStart: LocalDateTime?) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST,
            Intent(context, NextClassUpdateReceiver::class.java).setAction(ACTION_UPDATE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.cancel(pending)
        if (prefs(context).getBoolean(KEY_HIDDEN, false)) return

        val now = LocalDateTime.now()
        val midnight = now.toLocalDate().plusDays(1).atStartOfDay().plusMinutes(5)
        val thresholdAt = nextStart?.minusMinutes(
            ReminderScheduler.firstOffset(context).toLong().coerceIn(1, 180)
        )
        val trigger = when {
            nextStart == null -> midnight
            thresholdAt != null && thresholdAt.isAfter(now) && thresholdAt.isBefore(midnight) ->
                thresholdAt.plusSeconds(30)
            nextStart.isBefore(midnight) -> nextStart.plusSeconds(30)
            else -> midnight
        }
        if (!trigger.isAfter(now)) return

        val at = trigger.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            manager.canScheduleExactAlarms()
        try {
            if (canExact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }
        } catch (_: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    private fun cancelAlarm(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST,
            Intent(context, NextClassUpdateReceiver::class.java).setAction(ACTION_UPDATE),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (pending != null) manager.cancel(pending)
    }

    private fun prefs(context: Context) = AppPrefs.get(context)
}