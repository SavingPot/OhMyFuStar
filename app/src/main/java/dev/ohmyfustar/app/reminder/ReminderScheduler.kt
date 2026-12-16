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
import dev.ohmyfustar.app.data.Course
import dev.ohmyfustar.app.data.PERIOD_TIMES
import dev.ohmyfustar.app.data.Timetable
import dev.ohmyfustar.app.data.parseTimetable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

object ReminderScheduler {
    const val ACTION_REMIND = "dev.ohmyfustar.app.action.REMIND"
    const val CHANNEL_ID = "class_reminders"
    const val PREFS = "ohmyfustar"
    const val KEY_ENABLED = "reminder_enabled"
    const val KEY_FIRST = "reminder_first"
    const val KEY_SECOND = "reminder_second"
    const val KEY_FIRED = "reminder_fired"
    private const val KEY_SCHEDULED = "reminder_scheduled"
    private const val HORIZON_DAYS = 7L

    data class Occurrence(val course: Course, val start: LocalDateTime) {
        val key: String get() = "${start.toLocalDate()}|${course.name}|${course.startPeriod}"
    }

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun firstOffset(context: Context): Int = prefs(context).getInt(KEY_FIRST, 45)

    fun secondOffset(context: Context): Int = prefs(context).getInt(KEY_SECOND, 23)

    fun reschedule(context: Context, catchUp: Boolean = true) {
        val prefs = prefs(context)
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        cancelScheduled(context, alarmManager, prefs)

        if (!prefs.getBoolean(KEY_ENABLED, true)) return

        val slots = listOf(
            prefs.getInt(KEY_FIRST, 45),
            prefs.getInt(KEY_SECOND, 23),
        ).filter { it in 1..180 }.distinct().sortedDescending()
        if (slots.isEmpty()) return

        val raw = prefs.getString("cache_json", null) ?: return
        val week1 = prefs.getString("cache_week1", null)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return
        val timetable = runCatching { parseTimetable(raw) }.getOrNull() ?: return

        val now = LocalDateTime.now()
        val today = now.toLocalDate()
        val fired = (prefs.getStringSet(KEY_FIRED, emptySet()) ?: emptySet()).toMutableSet()
        fired.retainAll { it.take(10) >= today.toString() }

        val future = buildOccurrences(timetable, week1, today)
            .filter { it.start.isAfter(now) }

        if (catchUp) {
            future.forEach { occurrence ->
                val remaining = ChronoUnit.MINUTES.between(now, occurrence.start).toInt()
                if (remaining <= 0) return@forEach
                val catchKey = "${occurrence.key}|catchup"
                val missed = slots.filter { remaining <= it }
                if (missed.isEmpty() || fired.contains(catchKey)) return@forEach
                val shown = notify(
                    context = context,
                    name = occurrence.course.name,
                    room = occurrence.course.room,
                    minutes = remaining,
                    catchUp = true,
                    key = catchKey,
                )
                if (!shown) return@forEach
                fired.add(catchKey)
                missed.forEach { fired.add("${occurrence.key}|$it") }
            }
        }

        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarmManager.canScheduleExactAlarms()
        val scheduled = mutableSetOf<Int>()

        future.forEach { occurrence ->
            slots.forEach { offset ->
                val trigger = occurrence.start.minusMinutes(offset.toLong())
                if (!trigger.isAfter(now)) return@forEach
                val key = "${occurrence.key}|$offset"
                if (fired.contains(key)) return@forEach

                val requestCode = requestCode(key)
                val intent = Intent(context, ReminderReceiver::class.java).apply {
                    action = ACTION_REMIND
                    putExtra("course", occurrence.course.name)
                    putExtra("room", occurrence.course.room)
                    putExtra("offset", offset)
                    putExtra("key", key)
                }
                val pending = PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val at = trigger.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                try {
                    if (canExact) {
                        alarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP,
                            at,
                            pending,
                        )
                    } else {
                        alarmManager.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP,
                            at,
                            pending,
                        )
                    }
                } catch (_: SecurityException) {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
                }
                scheduled.add(requestCode)
            }
        }

        prefs.edit()
            .putStringSet(KEY_SCHEDULED, scheduled.map { it.toString() }.toSet())
            .putStringSet(KEY_FIRED, fired)
            .apply()
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "课前提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "上课前的课程提醒"
        }
        manager.createNotificationChannel(channel)
    }

    fun notify(
        context: Context,
        name: String,
        room: String,
        minutes: Int,
        catchUp: Boolean,
        key: String,
    ): Boolean {
        ensureChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }

        val title = if (catchUp) "还有 $minutes 分钟上课" else "$minutes 分钟后上课"
        val detail = listOf(name, room).filter { it.isNotBlank() }.joinToString(" · ")
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_tab", "today")
        }
        val pending = PendingIntent.getActivity(
            context,
            requestCode(key),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(requestCode(key), notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun buildOccurrences(
        timetable: Timetable,
        week1: LocalDate,
        today: LocalDate,
    ): List<Occurrence> {
        val result = mutableListOf<Occurrence>()
        for (dayOffset in 0 until HORIZON_DAYS) {
            val date = today.plusDays(dayOffset)
            val week = ChronoUnit.WEEKS.between(week1, date).toInt() + 1
            if (week !in 1..30) continue
            timetable.courses.forEach { course ->
                if (course.weekday != date.dayOfWeek.value) return@forEach
                if (week !in course.weeks) return@forEach
                val startText = PERIOD_TIMES.getOrNull(course.startPeriod - 1)?.first
                    ?: return@forEach
                val startTime = runCatching { LocalTime.parse(startText) }.getOrNull()
                    ?: return@forEach
                result.add(Occurrence(course, LocalDateTime.of(date, startTime)))
            }
        }
        return result
    }

    private fun cancelScheduled(
        context: Context,
        alarmManager: AlarmManager,
        prefs: android.content.SharedPreferences,
    ) {
        val codes = prefs.getStringSet(KEY_SCHEDULED, emptySet()) ?: emptySet()
        val base = Intent(context, ReminderReceiver::class.java).apply { action = ACTION_REMIND }
        codes.forEach { value ->
            val code = value.toIntOrNull() ?: return@forEach
            val pending = PendingIntent.getBroadcast(
                context,
                code,
                base,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
            if (pending != null) alarmManager.cancel(pending)
        }
        prefs.edit().remove(KEY_SCHEDULED).apply()
    }

    private fun requestCode(key: String): Int =
        1000 + (key.hashCode() and 0x7fffffff) % 1_000_000

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}