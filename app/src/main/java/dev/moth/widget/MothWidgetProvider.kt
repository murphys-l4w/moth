package dev.moth.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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

        /**
         * The provider must NEVER throw: a crash here makes the launcher
         * report "Couldn't add widget" and freezes any placed widget.
         * Full rendering first; on any failure, a minimal safe update.
         */
        fun updateOne(context: Context, manager: AppWidgetManager, widgetId: Int) {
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
            views.setTextViewText(R.id.widgetTerminal, WidgetState.lines(context))
            views.setTextViewText(R.id.widgetStatus, WidgetState.status(context))
            val openIntent = Intent(context, MiniTerminalActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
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
            // Re-read every update: edits to ~/.moth/widget.json (from the Arch
            // terminal / OpenCode) apply live, no app restart needed.
            val cfg = WidgetConfig.load(context)

            // NOTE: no reflection padding setters — some launchers (Samsung)
            // fail the whole widget bind on reflective RemoteViews actions
            // they don't like, which surfaces as "Couldn't add widget".
            runCatching { views.setImageViewBitmap(R.id.widgetBg, backgroundBitmap(cfg)) }
            views.setTextViewText(R.id.widgetTitle, cfg.title)
            views.setTextViewText(R.id.widgetTerminal, WidgetState.lines(context))
            views.setTextViewText(
                R.id.widgetStatus,
                cfg.statusPrefix + WidgetState.status(context)
            )
            views.setTextViewText(
                R.id.widgetClock,
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            )
            views.setViewVisibility(
                R.id.widgetClock,
                if (cfg.showClock) View.VISIBLE else View.GONE
            )
            views.setViewVisibility(
                R.id.widgetQuickRow,
                if (cfg.showQuickButtons) View.VISIBLE else View.GONE
            )
            // Optional cosmetics: guard each (API-level/reflective differences
            // across launchers must never kill the widget update).
            runCatching {
                views.setTextViewTextSize(
                    R.id.widgetTerminal, TypedValue.COMPLEX_UNIT_SP, cfg.terminalTextSizeSp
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
            textColor(R.id.widgetRefresh, cfg.dim)

            views.setTextViewText(R.id.widgetOpen, cfg.openLabel)
            val quickViews = listOf(R.id.widgetFastfetch, R.id.widgetPacman)
            quickViews.forEachIndexed { index, id ->
                val button = cfg.quickButtons.getOrNull(index)
                views.setViewVisibility(id, if (button != null) View.VISIBLE else View.GONE)
                if (button != null) {
                    views.setTextViewText(id, button.first)
                    views.setOnClickPendingIntent(
                        id,
                        broadcast(context, widgetId * 10 + 2 + index, button.second)
                    )
                }
            }

            // Widget tap: mini terminal card + keyboard over the home screen,
            // no full-screen activity switch (stateVisible IME in manifest).
            val openIntent = Intent(context, MiniTerminalActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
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
        fun backgroundBitmap(cfg: WidgetConfig): Bitmap =
            try {
                backgroundBitmapFull(cfg)
            } catch (t: Throwable) {
                // Never let cosmetics kill the widget/settings: solid fallback.
                Bitmap.createBitmap(720, 520, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(cfg.bg)
                }
            }

        private fun backgroundBitmapFull(cfg: WidgetConfig): Bitmap {
            val w = 720
            val h = 520
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val radius = cfg.cornerRadiusDp * 2f // 720px wide canvas ≈ 360dp

            fun withAlpha(color: Int, alpha: Int): Int =
                (alpha.coerceIn(0, 255) shl 24) or (color and 0xFFFFFF)

            val alpha = if (cfg.frostEnabled) (cfg.frostOpacity * 255).toInt() else 255
            val end = cfg.bgGradientEnd

            // Clip everything to the rounded rect first.
            val clip = android.graphics.Path().apply {
                addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(clip)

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
