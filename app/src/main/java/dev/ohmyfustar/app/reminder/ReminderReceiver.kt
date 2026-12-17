package dev.ohmyfustar.app.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.ohmyfustar.app.data.AppPrefs

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderScheduler.ACTION_REMIND) return

        val name = intent.getStringExtra("course") ?: return
        val room = intent.getStringExtra("room").orEmpty()
        val offset = intent.getIntExtra("offset", 0)
        val key = intent.getStringExtra("key") ?: return

        val prefs = AppPrefs.get(context)
        val fired = (prefs.getStringSet(ReminderScheduler.KEY_FIRED, emptySet())
            ?: emptySet()).toMutableSet()
        if (fired.contains(key)) return

        val shown = ReminderScheduler.notify(
            context = context,
            name = name,
            room = room,
            minutes = offset,
            catchUp = false,
            key = key,
        )
        if (!shown) return
        fired.add(key)
        prefs.edit().putStringSet(ReminderScheduler.KEY_FIRED, fired).apply()
        // Make sure the persistent "next class" countdown is refreshed when a
        // reminder fires, even if the app was not opened at the threshold.
        NextClassNotifier.update(context)
    }
}