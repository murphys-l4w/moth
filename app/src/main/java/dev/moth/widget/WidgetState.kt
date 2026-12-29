package dev.moth.widget

import android.content.Context

/**
 * Tiny persistent store shared between the terminal sessions (write live
 * snapshots) and MothWidgetProvider (renders them in RemoteViews).
 *
 * Slot-aware (multi-tab): slot 0 is the main/legacy tab (unsuffixed keys,
 * so existing installs migrate seamlessly); every additional widget tab
 * gets its own lines/status/content under suffixed keys. Each home-screen
 * widget instance maps to a slot (see MothWidgetProvider.slotFor) and shows
 * that slot's own session — widgets are independent tabs, not mirrors.
 */
object WidgetState {

    private const val PREFS = "moth_widget"

    private fun key(base: String, slot: Int): String =
        if (slot <= 0) base else "${base}_$slot"

    fun lines(context: Context, slot: Int = 0): String =
        prefs(context).getString(key("lines", slot), null) ?: defaultLines(context, slot)

    fun status(context: Context, slot: Int = 0): String =
        prefs(context).getString(key("status", slot), null) ?: "Arch Linux"

    fun save(context: Context, slot: Int = 0, lines: String, status: String? = null) {
        val edit = prefs(context).edit()
            .putString(key("lines", slot), lines)
            .putLong(key("updated_at", slot), System.currentTimeMillis())
        if (status != null) edit.putString(key("status", slot), status)
        edit.apply()
    }

    /** Clears a slot's stored state (tab closed). */
    fun clearSlot(context: Context, slot: Int) {
        if (slot <= 0) return
        prefs(context).edit()
            .remove(key("lines", slot))
            .remove(key("status", slot))
            .remove(key("updated_at", slot))
            .remove(key("content_lines", slot))
            .remove(key("content_updated_at", slot))
            .apply()
    }

    // -- widget content-command output (store widgets), per slot -------------

    fun contentLines(context: Context, slot: Int = 0): String? =
        prefs(context).getString(key("content_lines", slot), null)

    fun contentUpdatedAt(context: Context, slot: Int = 0): Long =
        prefs(context).getLong(key("content_updated_at", slot), 0L)

    fun saveContent(context: Context, slot: Int = 0, lines: String) {
        prefs(context).edit()
            .putString(key("content_lines", slot), lines)
            .putLong(key("content_updated_at", slot), System.currentTimeMillis())
            .apply()
    }

    // -- last-render stamps (stale-widget detector) ---------------------------

    fun markRendered(context: Context, slot: Int) {
        prefs(context).edit()
            .putLong(key("rendered_at", slot), System.currentTimeMillis())
            .apply()
    }

    fun lastRenderedAt(context: Context, slot: Int): Long =
        prefs(context).getLong(key("rendered_at", slot), 0L)

    // -- crash-recovery banner --------------------------------------------------
    // Set when a session died unexpectedly (fast exit / diagnostic fallback);
    // consumed (cleared) by TerminalActivity when the user acknowledges it.

    fun recoveryMessage(context: Context): String? =
        prefs(context).getString("recovery_msg", null)

    fun saveRecovery(context: Context, message: String) {
        prefs(context).edit().putString("recovery_msg", message).apply()
    }

    fun clearRecovery(context: Context) {
        prefs(context).edit().remove("recovery_msg").apply()
    }

    private fun defaultLines(context: Context, slot: Int): String =
        (if (slot > 0) "Moth tab ${slot + 1}\n\n" else "Moth — terminal flavour of Arch Linux\n\n") +
            "Tap to open the terminal.\n" +
            "First run downloads the Arch rootfs (~800 MB)."

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
