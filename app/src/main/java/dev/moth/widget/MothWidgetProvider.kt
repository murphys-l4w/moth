package dev.moth.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import dev.moth.MiniTerminalActivity
import dev.moth.R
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
        // Each widget instance has its own slot/tab: refresh content per slot.
        ids.map { slotFor(context, it) }.distinct().forEach { slot ->
            ProotShell.runWidgetContentIfStale(context, slot, 300_000)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = context.applicationContext
            .getSharedPreferences("moth_widgets", Context.MODE_PRIVATE)
        val edit = prefs.edit()
        appWidgetIds.forEach { edit.remove("w_$it") }
        edit.apply()
        super.onDeleted(context, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        // System-scheduled refresh (AlarmManager): re-render everything and
        // re-arm. Delivered by the system, so it works even when the
        // launcher throttles in-process AppWidgetManager updates
        // (Smart Launcher's background throttling being the known case).
        if (intent.action == ACTION_ALARM_TICK) {
            updateAll(context)
            return
        }
        val slot = intent.getIntExtra(EXTRA_SLOT, 0)
        when (intent.action) {
            ACTION_QUICK_COMMAND -> {
                val command = intent.getStringExtra(EXTRA_COMMAND) ?: return
                // Keep the process alive until the command finishes.
                val pending = goAsync()
                ProotShell.runQuickCommand(context, slot, command) {
                    updateAll(context)
                    pending.finish()
                }
            }
            ACTION_REFRESH -> {
                val command = WidgetConfig.loadForSlot(context, slot).contentCommand.trim()
                if (command.isNotBlank()) {
                    val pending = goAsync()
                    ProotShell.runWidgetContent(context, slot, command) {
                        updateAll(context)
                        pending.finish()
                    }
                } else {
                    updateAll(context)
                }
            }
        }
    }

    companion object {
        const val ACTION_QUICK_COMMAND = "dev.moth.action.WIDGET_QUICK_COMMAND"
        const val ACTION_REFRESH = "dev.moth.action.WIDGET_REFRESH"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_SLOT = "slot"

        /**
         * Maps a home-screen widget instance to its own terminal slot/tab.
         * First widget gets slot 0 (the main tab); additional widgets get
         * the lowest free slot (max 8, then slot 0 is shared). Persisted so
         * a widget keeps its tab across reboots/updates.
         */
        fun slotFor(context: Context, widgetId: Int): Int {
            val prefs = context.applicationContext
                .getSharedPreferences("moth_widgets", Context.MODE_PRIVATE)
            val key = "w_$widgetId"
            prefs.getInt(key, -1).let { if (it >= 0) return it }
            val used = prefs.all.keys
                .filter { it.startsWith("w_") }
                .mapNotNull { prefs.getInt(it, -1).takeIf { v -> v >= 0 } }
                .toSet()
            val slot = (0..7).firstOrNull { it !in used } ?: 0
            prefs.edit().putInt(key, slot).apply()
            return slot
        }

        const val CMD_FASTFETCH =
            "(command -v fastfetch >/dev/null && fastfetch) || " +
                "(command -v neofetch >/dev/null && neofetch) || uname -a; " +
                "head -3 /etc/os-release"
        const val CMD_PACMAN = "pacman -Q | head -18; echo ---; pacman -Q | wc -l"

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MothWidgetProvider::class.java))
            ids.forEach { updateOne(context, manager, it) }
            // Also (re)arm the alarm loop: system-delivered refreshes keep
            // working even when a launcher throttles in-process updates.
            scheduleAlarmRefresh(context)
        }

        const val ACTION_ALARM_TICK = "dev.moth.action.WIDGET_ALARM_TICK"
        private const val ALARM_INTERVAL_MS = 60_000L

        /**
         * Schedules the next exact-alarm refresh. Manifest permission is
         * required (Android 12+ exact alarms); if denied, falls back to
         * inexact repeating alarms. Each tick re-arms the next.
         */
        fun scheduleAlarmRefresh(context: Context) {
            try {
                val alarm = context.getSystemService(android.content.Context.ALARM_SERVICE)
                    as android.app.AlarmManager
                val intent = Intent(context, MothWidgetProvider::class.java).apply {
                    action = ACTION_ALARM_TICK
                }
                val pending = PendingIntent.getBroadcast(
                    context, 777, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val trigger = System.currentTimeMillis() + ALARM_INTERVAL_MS
                val canExact = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
                    alarm.canScheduleExactAlarms()
                if (canExact) {
                    alarm.setExactAndAllowWhileIdle(
                        android.app.AlarmManager.RTC_WAKEUP, trigger, pending
                    )
                } else {
                    alarm.setAndAllowWhileIdle(
                        android.app.AlarmManager.RTC_WAKEUP, trigger, pending
                    )
                }
            } catch (t: Throwable) {
                android.util.Log.w("MothWidget", "alarm refresh scheduling failed", t)
            }
        }

        /**
         * The provider must NEVER throw: a crash here makes the launcher
         * report "Couldn't add widget" and freezes any placed widget.
         * Full rendering first; on any failure, a minimal safe update.
         */
        fun updateOne(context: Context, manager: AppWidgetManager, widgetId: Int) {
            // Stamp every render attempt: Settings uses this to detect a
            // frozen widget (e.g. One UI sleeping the app process).
            runCatching { WidgetState.markRendered(context, slotFor(context, widgetId)) }
            try {
                updateOneFull(context, manager, widgetId)
            } catch (e: Throwable) {
                android.util.Log.e("MothWidget", "full widget update failed, using minimal", e)
                try {
                    minimalUpdate(context, manager, widgetId)
                } catch (e2: Throwable) {
                    android.util.Log.e("MothWidget", "minimal widget update also failed", e2)
                }
            }
        }

        private fun minimalUpdate(context: Context, manager: AppWidgetManager, widgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_moth)
            val slot = slotFor(context, widgetId)
            views.setTextViewText(R.id.widgetTerminal, WidgetState.lines(context, slot))
            views.setTextViewText(R.id.widgetStatus, WidgetState.status(context, slot))
            val openIntent = Intent(context, MiniTerminalActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SLOT, slot)
            }
            val open = PendingIntent.getActivity(
                context, widgetId * 10 + 1, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, open)
            views.setOnClickPendingIntent(R.id.widgetTerminal, open)
            manager.updateAppWidget(widgetId, views)
        }

        private fun updateOneFull(context: Context, manager: AppWidgetManager, widgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_moth)
            // This widget's own tab/session slot (persisted per widget instance).
            val slot = slotFor(context, widgetId)
            // Re-read every update: edits to ~/.moth/widget.json (from the Arch
            // terminal / OpenCode) apply live, no app restart needed.
            val cfg = WidgetConfig.loadForSlot(context, slot)

            // NOTE: no reflection padding setters — some launchers (Samsung)
            // fail the whole widget bind on reflective RemoteViews actions
            // they don't like, which surfaces as "Couldn't add widget".
            runCatching { views.setImageViewBitmap(R.id.widgetBg, backgroundBitmap(context, cfg)) }

            // Face resolution: terminal (default) / clock / sysinfo.
            var titleText = cfg.title
            var statusText = cfg.statusPrefix + WidgetState.status(context, slot)
            var terminalText = WidgetState.lines(context, slot)
            var terminalSize = cfg.terminalTextSizeSp
            var hideCommandButtons = false
            when (cfg.face) {
                "clock" -> {
                    terminalText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                    terminalSize = 42f
                    statusText = SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(Date())
                    hideCommandButtons = true
                }
                "sysinfo" -> {
                    titleText = "${Build.MANUFACTURER} ${Build.MODEL}"
                    statusText = "sysinfo"
                    terminalText = sysinfoText(context)
                }
                else -> {
                    // Terminal face with a store content command: body is the
                    // command's last output. Only claim an "updated" stamp
                    // when the slot is actually at a shell prompt — during a
                    // TUI (OpenCode) the widget intentionally keeps the last
                    // shell tail, and the status must say so honestly.
                    val stored = WidgetState.contentLines(context, slot)
                    if (cfg.contentCommand.isNotBlank() && !stored.isNullOrBlank()) {
                        terminalText = stored
                        val inTui = !dev.moth.MothSession.isAtShellPrompt(slot)
                        val updated = WidgetState.contentUpdatedAt(context, slot)
                        statusText = when {
                            inTui -> "in terminal app — tap to open"
                            updated > 0 -> "updated " + SimpleDateFormat(
                                "HH:mm", Locale.getDefault()
                            ).format(Date(updated))
                            else -> WidgetState.status(context, slot)
                        }
                    }
                }
            }

            views.setTextViewText(R.id.widgetTitle, titleText)
            views.setTextViewText(R.id.widgetTerminal, terminalText)
            views.setTextViewText(R.id.widgetStatus, statusText)
            views.setTextViewText(
                R.id.widgetClock,
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            )
            views.setViewVisibility(
                R.id.widgetClock,
                if (cfg.showClock) View.VISIBLE else View.GONE
            )
            val options = manager.getAppWidgetOptions(widgetId)
            val minWidthDp = options.getInt(
                AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0
            )
            val showButtons = cfg.showQuickButtons && (minWidthDp == 0 || minWidthDp >= 180)
            views.setViewVisibility(
                R.id.widgetQuickRow,
                if (showButtons) View.VISIBLE else View.GONE
            )
            // Optional cosmetics: guard each (API-level/reflective differences
            // across launchers must never kill the widget update).
            runCatching {
                views.setTextViewTextSize(
                    R.id.widgetTerminal, TypedValue.COMPLEX_UNIT_SP, terminalSize
                )
            }
            runCatching { views.setInt(R.id.widgetTerminal, "setMaxLines", cfg.terminalLines) }

            fun textColor(id: Int, color: Int) {
                // setColorStateList is API 31+; on older Android this throws
                // NoSuchMethodError — catch Throwable via runCatching.
                runCatching {
                    views.setColorStateList(id, "setTextColor", ColorStateList.valueOf(color))
                }
            }
            textColor(R.id.widgetTitle, cfg.fg)
            textColor(R.id.widgetTerminal, cfg.fg)
            textColor(R.id.widgetStatus, cfg.accent)
            textColor(R.id.widgetClock, cfg.dim)
            textColor(R.id.widgetOpen, cfg.accent)
            textColor(R.id.widgetFastfetch, cfg.fg)
            textColor(R.id.widgetPacman, cfg.fg)
            textColor(R.id.widgetQuick3, cfg.fg)
            textColor(R.id.widgetRefresh, cfg.dim)

            views.setTextViewText(R.id.widgetOpen, cfg.openLabel)
            val quickViews = listOf(R.id.widgetFastfetch, R.id.widgetPacman, R.id.widgetQuick3)
            val effectiveButtons = if (hideCommandButtons) emptyList() else cfg.quickButtons
            quickViews.forEachIndexed { index, id ->
                val button = effectiveButtons.getOrNull(index)
                views.setViewVisibility(id, if (button != null) View.VISIBLE else View.GONE)
                if (button != null) {
                    views.setTextViewText(id, button.first)
                    views.setOnClickPendingIntent(
                        id,
                        broadcast(context, widgetId * 10 + 2 + index, slot, button.second)
                    )
                }
            }

            // Widget tap: mini terminal card + keyboard over the home screen,
            // no full-screen activity switch (stateVisible IME in manifest).
            val openIntent = Intent(context, MiniTerminalActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SLOT, slot)
            }
            val open = PendingIntent.getActivity(
                context, widgetId * 10 + 1, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetFrame, open)
            views.setOnClickPendingIntent(R.id.widgetRoot, open)
            views.setOnClickPendingIntent(R.id.widgetTerminal, open)
            views.setOnClickPendingIntent(R.id.widgetOpen, open)

            val refreshIntent = Intent(context, MothWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
                putExtra(EXTRA_SLOT, slot)
            }
            views.setOnClickPendingIntent(
                R.id.widgetRefresh,
                PendingIntent.getBroadcast(
                    context, widgetId * 10 + 9, refreshIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            manager.updateAppWidget(widgetId, views)
        }

        /**
         * Renders the widget background to a bitmap. RemoteViews can't set a
         * generated drawable, but a bitmap in an ImageView stretches to the
         * widget size anywhere.
         *
         * Frosted glass (cfg.frostEnabled): the widget runs in the launcher's
         * process, so a *live* blur of the wallpaper behind it is impossible —
         * instead the bitmap is a translucent dark gradient (the wallpaper
         * shows through, tinted), with soft accent blobs, fine grain noise
         * and a bright glass edge. Tune via frostOpacity/grain in the config.
         */
        fun backgroundBitmap(context: Context, cfg: WidgetConfig): Bitmap =
            try {
                backgroundBitmapFull(context, cfg)
            } catch (t: Throwable) {
                // Never let cosmetics kill the widget/settings: solid fallback.
                Bitmap.createBitmap(720, 520, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(cfg.bg)
                }
            }

        // Decoded/downscaled user wallpaper, cached by file stamp (updates
        // fire on every terminal snapshot — decoding per update would jank).
        private var cachedWallpaper: Bitmap? = null
        private var cachedWallpaperKey: Long = -1L

        private fun wallpaperBitmap(context: Context): Bitmap? {
            val file = dev.moth.arch.ArchBootstrap.wallpaperFile(context)
            if (!file.exists()) return null
            val key = file.lastModified() * 31 + file.length()
            if (key == cachedWallpaperKey) return cachedWallpaper
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 180) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
            cachedWallpaper = decoded
            cachedWallpaperKey = key
            return decoded
        }

        /** One-block system info for the "sysinfo" widget face. */
        fun sysinfoText(context: Context): String {
            val batteryPct = try {
                val sticky = androidx.core.content.ContextCompat.registerReceiver(
                    context, null,
                    android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                    androidx.core.content.ContextCompat.RECEIVER_EXPORTED
                )
                val level = sticky?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = sticky?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100
                if (level >= 0 && scale > 0) "${level * 100 / scale}%" else "?%"
            } catch (_: Exception) {
                "?%"
            }
            val freeGb = try {
                val stat = android.os.StatFs(context.filesDir.path)
                String.format(Locale.US, "%.1f GB free", stat.availableBytes / 1_000_000_000.0)
            } catch (_: Exception) {
                "? GB free"
            }
            val upMin = android.os.SystemClock.elapsedRealtime() / 60_000
            val arch = if (dev.moth.arch.ArchBootstrap.isReady(context)) "installed" else "not installed"
            return listOf(
                "${Build.MANUFACTURER} ${Build.MODEL}",
                "Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}",
                "battery $batteryPct · up ${upMin / 60}h ${upMin % 60}m",
                "storage $freeGb",
                "Arch (PRoot): $arch"
            ).joinToString("\n")
        }

        private fun backgroundBitmapFull(context: Context, cfg: WidgetConfig): Bitmap {
            val w = 720
            val h = 520
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val radius = cfg.cornerRadiusDp * 2f // 720px wide canvas ≈ 360dp

            fun withAlpha(color: Int, alpha: Int): Int =
                (alpha.coerceIn(0, 255) shl 24) or (color and 0xFFFFFF)

            // User wallpaper (downscaled = blurred when scaled up) under the tint.
            val wallpaper = if (cfg.wallpaperEnabled) wallpaperBitmap(context) else null
            val alpha = when {
                wallpaper != null && !cfg.frostEnabled -> 128 // fixed tint over the photo
                cfg.frostEnabled -> (cfg.frostOpacity * 255).toInt()
                else -> 255
            }
            val end = cfg.bgGradientEnd

            // Clip everything to the rounded rect first.
            val clip = android.graphics.Path().apply {
                addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(clip)

            if (wallpaper != null) {
                val scale = maxOf(w.toFloat() / wallpaper.width, h.toFloat() / wallpaper.height)
                val matrix = android.graphics.Matrix().apply {
                    postScale(scale, scale)
                    postTranslate(
                        (w - wallpaper.width * scale) / 2f,
                        (h - wallpaper.height * scale) / 2f
                    )
                }
                canvas.drawBitmap(wallpaper, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            }

            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = if (end != null) {
                LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    withAlpha(cfg.bg, alpha), withAlpha(end, alpha), Shader.TileMode.CLAMP
                )
            } else null
            if (end == null) paint.color = withAlpha(cfg.bg, alpha)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null

            if (cfg.frostEnabled) {
                // Soft accent glows diffused through the frost.
                val blobs = listOf(
                    Triple(0.18f, 0.22f, 300f), Triple(0.82f, 0.30f, 240f),
                    Triple(0.55f, 0.85f, 340f), Triple(0.10f, 0.80f, 200f)
                )
                for ((fx, fy, r) in blobs) {
                    paint.shader = android.graphics.RadialGradient(
                        w * fx, h * fy, r,
                        withAlpha(cfg.accent, 34), withAlpha(cfg.accent, 0),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                }
                paint.shader = null

                // Grain: deterministic speckle so the translucency reads as
                // frosted glass rather than flat tint over sharp wallpaper.
                if (cfg.grain > 0) {
                    val random = java.util.Random(42)
                    val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
                    repeat(cfg.grain * 45) {
                        val light = random.nextBoolean()
                        grainPaint.color = if (light) {
                            android.graphics.Color.argb(random.nextInt(28) + 8, 255, 255, 255)
                        } else {
                            android.graphics.Color.argb(random.nextInt(28) + 8, 0, 0, 0)
                        }
                        val s = 1f + random.nextFloat() * 1.6f
                        val x = random.nextFloat() * w
                        val y = random.nextFloat() * h
                        canvas.drawRect(x, y, x + s, y + s, grainPaint)
                    }
                }
            }

            // Glass edge highlight (width from config; 0 = no border).
            if (cfg.frostEnabled && cfg.borderWidthDp > 0f) {
                val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = cfg.borderWidthDp * 2f // 720px canvas ≈ 360dp
                    color = withAlpha(cfg.fg, 70)
                }
                val inset = edge.strokeWidth / 2f
                canvas.drawRoundRect(
                    RectF(inset, inset, w - inset, h - inset), radius, radius, edge
                )
            }
            return bitmap
        }

        private fun broadcast(context: Context, requestCode: Int, slot: Int, command: String): PendingIntent {
            val intent = Intent(context, MothWidgetProvider::class.java).apply {
                action = ACTION_QUICK_COMMAND
                putExtra(EXTRA_COMMAND, command)
                putExtra(EXTRA_SLOT, slot)
            }
            return PendingIntent.getBroadcast(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
