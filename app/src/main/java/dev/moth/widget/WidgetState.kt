package dev.moth.widget

import android.content.Context

/**
 * Tiny persistent store shared between TerminalActivity (writes live snapshots)
 * and MothWidgetProvider (renders them in RemoteViews).
 *
 * This is the bridge that makes the widget "live" on stock launchers: the
 * interactive session keeps saving its last screenful here, and the widget
 * re-renders it. The widget itself can never host a real TerminalView.
 */
object WidgetState {

    private const val PREFS = "moth_widget"
    private const val KEY_LINES = "lines"
    private const val KEY_STATUS = "status"
    private const val KEY_UPDATED = "updated_at"

    fun lines(context: Context): String =
        prefs(context).getString(KEY_LINES, null) ?: defaultLines(context)

    fun status(context: Context): String =
        prefs(context).getString(KEY_STATUS, null) ?: "Arch Linux"

    // -- widget content-command output (store widgets) ----------------------

    private const val KEY_CONTENT_LINES = "content_lines"
    private const val KEY_CONTENT_UPDATED = "content_updated_at"

    fun contentLines(context: Context): String? =
        prefs(context).getString(KEY_CONTENT_LINES, null)

    fun contentUpdatedAt(context: Context): Long =
        prefs(context).getLong(KEY_CONTENT_UPDATED, 0L)

    fun saveContent(context: Context, lines: String) {
        prefs(context).edit()
            .putString(KEY_CONTENT_LINES, lines)
            .putLong(KEY_CONTENT_UPDATED, System.currentTimeMillis())
            .apply()
    }

    fun save(context: Context, lines: String, status: String? = null) {
        val edit = prefs(context).edit()
            .putString(KEY_LINES, lines)
            .putLong(KEY_UPDATED, System.currentTimeMillis())
        if (status != null) edit.putString(KEY_STATUS, status)
        edit.apply()
    }

    private fun defaultLines(context: Context): String =
        "Moth — terminal flavour of Arch Linux\n" +
            "\n" +
            "Tap to open the terminal.\n" +
            "First run downloads the Arch rootfs (~800 MB)."

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
