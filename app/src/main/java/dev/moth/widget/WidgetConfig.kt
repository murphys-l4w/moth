package dev.moth.widget

import android.content.Context
import android.graphics.Color
import dev.moth.arch.ArchBootstrap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * User-customisable widget appearance, stored as JSON at
 * filesDir/moth-widget.json — which inside the Arch terminal is
 * ~/.moth/widget.json (symlinked to the /host bind). Edit it from the
 * terminal (by hand, or by asking OpenCode running in Moth to do it) and
 * the widget re-renders with the new look on the next update/refresh.
 *
 * RemoteViews can't take arbitrary drawables, so colours that can't be set
 * directly are baked into a generated background bitmap (see provider).
 *
 * Schema (all keys optional, defaults shown in [DEFAULT_JSON]):
 *  title, openLabel, statusPrefix        strings
 *  terminalTextSizeSp, terminalLines     numbers
 *  fg, accent, dim, bg, bgGradientEnd    "#RRGGBB" colours (bgGradientEnd may be null)
 *  cornerRadiusDp                        number
 *  showClock, showQuickButtons           booleans
 *  quickButtons: [{"label": "...", "command": "..."}]  (max 2, fills the two slots)
 */
data class WidgetConfig(
    val title: String = "🦋 MOTH",
    val openLabel: String = "⌨ Open",
    val statusPrefix: String = "",
    val terminalTextSizeSp: Float = 11f,
    val terminalLines: Int = 14,
    val fg: Int = 0xFFFFFFFF.toInt(),
    val accent: Int = 0xFFFFFFFF.toInt(),
    val dim: Int = 0xFFA3A3A3.toInt(),
    val bg: Int = 0xFF000000.toInt(),
    val bgGradientEnd: Int? = 0xFF1C1C1C.toInt(),
    /** Frosted-glass widget/mini background: translucent tint + grain over the wallpaper. */
    val frostEnabled: Boolean = true,
    /** Background opacity when frost is on (0.35 = very sheer .. 0.98 = near-solid). */
    val frostOpacity: Float = 0.78f,
    /** Frost grain amount 0..60 (0 = smooth glass). */
    val grain: Int = 18,
    val cornerRadiusDp: Float = 20f,
    val showClock: Boolean = true,
    val showQuickButtons: Boolean = true,
    val quickButtons: List<Pair<String, String>> = listOf(
        "⚡ fastfetch" to MothWidgetProvider.CMD_FASTFETCH,
        "pacman -Q" to MothWidgetProvider.CMD_PACMAN
    )
) {
    companion object {
        val DEFAULT_JSON = """
        {
          "title": "🦋 MOTH",
          "openLabel": "⌨ Open",
          "statusPrefix": "",
          "terminalTextSizeSp": 11,
          "terminalLines": 14,
          "fg": "#FFFFFF",
          "accent": "#FFFFFF",
          "dim": "#A3A3A3",
          "bg": "#000000",
          "bgGradientEnd": "#1C1C1C",
          "frostEnabled": true,
          "frostOpacity": 0.78,
          "grain": 18,
          "cornerRadiusDp": 20,
          "showClock": true,
          "showQuickButtons": true,
          "quickButtons": [
            { "label": "⚡ fastfetch", "command": "(command -v fastfetch >/dev/null && fastfetch) || (command -v neofetch >/dev/null && neofetch) || uname -a; head -3 /etc/os-release" },
            { "label": "pacman -Q", "command": "pacman -Q | head -18; echo ---; pacman -Q | wc -l" }
          ]
        }
        """.trimIndent()

        /** Creates the default config file if missing; returns the file. */
        fun ensureDefault(context: Context): File {
            val file = ArchBootstrap.widgetConfigFile(context)
            if (!file.exists()) {
                file.parentFile?.mkdirs()
                file.writeText(DEFAULT_JSON + "\n")
            }
            return file
        }

        fun load(context: Context): WidgetConfig {
            val file = ensureDefault(context)
            return try {
                val json = JSONObject(file.readText())
                val defaults = WidgetConfig()
                var cfg = defaults
                cfg = cfg.copy(
                    title = json.optString("title", defaults.title),
                    openLabel = json.optString("openLabel", defaults.openLabel),
                    statusPrefix = json.optString("statusPrefix", defaults.statusPrefix),
                    terminalTextSizeSp = json.optDouble("terminalTextSizeSp", defaults.terminalTextSizeSp.toDouble()).toFloat()
                        .coerceIn(8f, 20f),
                    terminalLines = json.optInt("terminalLines", defaults.terminalLines).coerceIn(3, 30),
                    fg = color(json, "fg", defaults.fg),
                    accent = color(json, "accent", defaults.accent),
                    dim = color(json, "dim", defaults.dim),
                    bg = color(json, "bg", defaults.bg),
                    bgGradientEnd = if (json.isNull("bgGradientEnd")) null
                    else color(json, "bgGradientEnd", defaults.bgGradientEnd ?: defaults.bg),
                    frostEnabled = json.optBoolean("frostEnabled", defaults.frostEnabled),
                    frostOpacity = json.optDouble("frostOpacity", defaults.frostOpacity.toDouble()).toFloat()
                        .coerceIn(0.35f, 0.98f),
                    grain = json.optInt("grain", defaults.grain).coerceIn(0, 60),
                    cornerRadiusDp = json.optDouble("cornerRadiusDp", defaults.cornerRadiusDp.toDouble()).toFloat()
                        .coerceIn(0f, 48f),
                    showClock = json.optBoolean("showClock", defaults.showClock),
                    showQuickButtons = json.optBoolean("showQuickButtons", defaults.showQuickButtons)
                )
                val buttons = json.optJSONArray("quickButtons")
                if (buttons != null && buttons.length() > 0) {
                    val list = mutableListOf<Pair<String, String>>()
                    for (i in 0 until minOf(buttons.length(), 2)) {
                        val item: JSONObject = buttons.optJSONObject(i) ?: continue
                        val label = item.optString("label")
                        val command = item.optString("command")
                        if (label.isNotBlank() && command.isNotBlank()) {
                            list.add(label to command)
                        }
                    }
                    if (list.isNotEmpty()) cfg = cfg.copy(quickButtons = list)
                }
                cfg
            } catch (_: Exception) {
                WidgetConfig() // malformed JSON: fall back to defaults, never crash the widget
            }
        }

        private fun color(json: JSONObject, key: String, fallback: Int): Int =
            try {
                Color.parseColor(json.optString(key))
            } catch (_: Exception) {
                fallback
            }

        @Suppress("unused")
        private fun JSONArray.size(): Int = length()
    }
}
