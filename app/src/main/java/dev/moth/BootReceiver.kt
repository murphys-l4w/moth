package dev.moth

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.moth.widget.MothWidgetProvider

/**
 * After reboot / app update: re-arm the system-scheduled widget refresh
 * loop (exact alarms don't survive reboot) and push fresh widget state.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        MothWidgetProvider.scheduleAlarmRefresh(context)
        MothWidgetProvider.updateAll(context)
    }
}
