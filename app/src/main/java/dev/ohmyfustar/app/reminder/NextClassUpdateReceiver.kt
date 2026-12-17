package dev.ohmyfustar.app.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class NextClassUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            NextClassNotifier.ACTION_UPDATE -> NextClassNotifier.update(context)
            NextClassNotifier.ACTION_HIDE -> NextClassNotifier.hide(context)
        }
    }
}