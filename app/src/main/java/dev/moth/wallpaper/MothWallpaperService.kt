package dev.moth.wallpaper

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import dev.moth.MothSettings
import kotlin.math.cos
import kotlin.math.sin

/**
 * Moth live wallpaper: your selected theme as a slow animated gradient with
 * drifting accent glows + faint dot grid. Set via system wallpaper picker
 * (long-press home screen → Wallpaper → Live wallpapers → Moth).
 * Follows theme changes live (preference listener rebuilds the base layer).
 */
class MothWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = MothEngine()

    inner class MothEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())
        private var visible = false
        private var baseBitmap: Bitmap? = null
        private var width = 0
        private var height = 0
        private var theme: MothSettings.Theme = MothSettings.theme(this@MothWallpaperService)

        private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith("theme")) {
                theme = MothSettings.theme(this@MothWallpaperService)
                baseBitmap = null
                drawFrame(System.currentTimeMillis())
            }
        }

        private val drawRunnable = object : Runnable {
            override fun run() {
                if (visible) {
                    drawFrame(System.currentTimeMillis())
                    handler.postDelayed(this, 33)
                }
            }
        }

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            MothSettings.init(this@MothWallpaperService)
            theme = MothSettings.theme(this@MothWallpaperService)
            getSharedPreferences("moth_settings", MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(prefsListener)
        }

        override fun onDestroy() {
            handler.removeCallbacks(drawRunnable)
            getSharedPreferences("moth_settings", MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(prefsListener)
            baseBitmap?.recycle()
            super.onDestroy()
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            handler.removeCallbacks(drawRunnable)
            if (isVisible) {
                drawFrame(System.currentTimeMillis())
                handler.postDelayed(drawRunnable, 33)
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            width = w
            height = h
            baseBitmap?.recycle()
            baseBitmap = null
            drawFrame(System.currentTimeMillis())
        }

        private fun baseLayer(): Bitmap {
            baseBitmap?.let { return it }
            val bmp = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                theme.bg, theme.gradientEnd, Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
            // Faint dot grid.
            paint.color = (theme.fg and 0x00FFFFFF) or (24 shl 24)
            var y = 60f
            while (y < height) {
                var x = 60f
                while (x < width) {
                    canvas.drawCircle(x, y, 2.2f, paint)
                    x += 90f
                }
                y += 90f
            }
            baseBitmap = bmp
            return bmp
        }

        private fun drawFrame(nowMs: Long) {
            if (width == 0 || height == 0) return
            val holder = surfaceHolder
            val canvas: Canvas = holder.lockCanvas() ?: return
            try {
                canvas.drawBitmap(baseLayer(), 0f, 0f, null)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                val t = nowMs / 1000.0
                val blobs = listOf(
                    Triple(0.30 + 0.16 * sin(t * 0.11), 0.28 + 0.10 * sin(t * 0.07 + 2.0), 0.45),
                    Triple(0.75 + 0.12 * sin(t * 0.09 + 4.0), 0.62 + 0.14 * cos(t * 0.06), 0.38),
                    Triple(0.50 + 0.20 * cos(t * 0.05 + 1.0), 0.88 + 0.05 * sin(t * 0.08), 0.30)
                )
                for ((fx, fy, fr) in blobs) {
                    val cx = (width * fx).toFloat()
                    val cy = (height * fy).toFloat()
                    val r = (width * fr).toFloat()
                    paint.shader = RadialGradient(
                        cx, cy, r,
                        (46 shl 24) or (theme.accent and 0xFFFFFF),
                        (theme.accent and 0x00FFFFFF),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawCircle(cx, cy, r, paint)
                }
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
        }
    }
}
