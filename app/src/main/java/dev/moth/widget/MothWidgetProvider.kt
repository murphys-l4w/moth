package dev.moth.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import dev.moth.R
import dev.moth.TerminalActivity
import dev.moth.arch.ProotShell
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The Moth home-screen widget.
 *
 * Works on ANY launcher (One UI, Pixel Launcher, Nova...) because it is a
 * plain AppWidget. Android widgets are RemoteViews — a fixed set of views
 * rendered by the launcher — so a live interactive terminal cannot be
 * embedded in-widget on stock launchers. Instead this widget is a live
 * *display*: TerminalActivity and the headless rule runner keep pushing
 * their output tail into [WidgetState], and this provider renders it here.
 * Tapping the widget (or ⌨ Open) launches the full terminal; the other
 * buttons run real commands inside Arch without opening the app.
 */
class MothWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { updateOne(context, manager, it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_QUICK_COMMAND -> {
                val command = intent.getStringExtra(EXTRA_COMMAND) ?: return
                // Keep the process alive until the command finishes.
                val pending = goAsync()
                ProotShell.runQuickCommand(context, command) {
                    updateAll(context)
                    pending.finish()
                }
            }
            ACTION_REFRESH -> updateAll(context)
        }
    }

    companion object {
        const val ACTION_QUICK_COMMAND = "dev.moth.action.WIDGET_QUICK_COMMAND"
        const val ACTION_REFRESH = "dev.moth.action.WIDGET_REFRESH"
        const val EXTRA_COMMAND = "command"

        const val CMD_FASTFETCH =
            "(command -v fastfetch >/dev/null && fastfetch) || " +
                "(command -v neofetch >/dev/null && neofetch) || uname -a; " +
                "head -3 /etc/os-release"
        const val CMD_PACMAN = "pacman -Q | head -18; echo ---; pacman -Q | wc -l"

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MothWidgetProvider::class.java))
            ids.forEach { updateOne(context, manager, it) }
        }

        fun updateOne(context: Context, manager: AppWidgetManager, widgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_moth)

            views.setTextViewText(R.id.widgetTerminal, WidgetState.lines(context))
            views.setTextViewText(R.id.widgetStatus, WidgetState.status(context))
            views.setTextViewText(
                R.id.widgetClock,
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            )

            val openIntent = Intent(context, TerminalActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val open = PendingIntent.getActivity(
                context, widgetId * 10 + 1, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, open)
            views.setOnClickPendingIntent(R.id.widgetTerminal, open)
            views.setOnClickPendingIntent(R.id.widgetOpen, open)

            views.setOnClickPendingIntent(
                R.id.widgetFastfetch,
                broadcast(context, widgetId * 10 + 2, CMD_FASTFETCH)
            )
            views.setOnClickPendingIntent(
                R.id.widgetPacman,
                broadcast(context, widgetId * 10 + 3, CMD_PACMAN)
            )

            val refreshIntent = Intent(context, MothWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            views.setOnClickPendingIntent(
                R.id.widgetRefresh,
                PendingIntent.getBroadcast(
                    context, widgetId * 10 + 4, refreshIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            manager.updateAppWidget(widgetId, views)
        }

        private fun broadcast(context: Context, requestCode: Int, command: String): PendingIntent {
            val intent = Intent(context, MothWidgetProvider::class.java).apply {
                action = ACTION_QUICK_COMMAND
                putExtra(EXTRA_COMMAND, command)
            }
            return PendingIntent.getBroadcast(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
