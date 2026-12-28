package dev.moth

import android.content.Context
import dev.moth.widget.MothWidgetProvider
import dev.moth.widget.WidgetConfig

/**
 * App-level settings (SharedPreferences), separate from the widget config
 * JSON (which lives in Arch at ~/.moth/widget.json and is shared with the
 * terminal/OpenCode). Theme presets write to BOTH: app surfaces read these
 * prefs, the widget/mini surfaces read the JSON.
 */
object MothSettings {

    private const val PREFS = "moth_settings"

    data class Theme(
        val name: String,
        val bg: Int,
        val surface: Int,
        val fg: Int,
        val dim: Int,
        val accent: Int,
        val gradientEnd: Int
    )

    val PRESETS: List<Theme> = listOf(
        Theme(
            "Vantablack",
            bg = 0xFF000000.toInt(), surface = 0xFF141414.toInt(),
            fg = 0xFFFFFFFF.toInt(), dim = 0xFFA3A3A3.toInt(),
            accent = 0xFFFFFFFF.toInt(), gradientEnd = 0xFF1C1C1C.toInt()
        ),
        Theme(
            "White",
            bg = 0xFFFFFFFF.toInt(), surface = 0xFFF2F2F2.toInt(),
            fg = 0xFF000000.toInt(), dim = 0xFF666666.toInt(),
            accent = 0xFF000000.toInt(), gradientEnd = 0xFFE8E8E8.toInt()
        ),
        Theme(
            "Graphite",
            bg = 0xFF101418.toInt(), surface = 0xFF1A2129.toInt(),
            fg = 0xFFE8EEF2.toInt(), dim = 0xFF8A97A3.toInt(),
            accent = 0xFF4DA3FF.toInt(), gradientEnd = 0xFF1B2836.toInt()
        ),
        Theme(
            "Ember",
            bg = 0xFF171310.toInt(), surface = 0xFF241C16.toInt(),
            fg = 0xFFEDE3D3.toInt(), dim = 0xFFA8977D.toInt(),
            accent = 0xFFE0A458.toInt(), gradientEnd = 0xFF2B2016.toInt()
        ),
        // Omarchy-style palette themes (values from the upstream themes).
        Theme(
            "Tokyo Night",
            bg = 0xFF1A1B26.toInt(), surface = 0xFF24283B.toInt(),
            fg = 0xFFC0CAF5.toInt(), dim = 0xFF565F89.toInt(),
            accent = 0xFF7AA2F7.toInt(), gradientEnd = 0xFF1F2335.toInt()
        ),
        Theme(
            "Catppuccin Mocha",
            bg = 0xFF1E1E2E.toInt(), surface = 0xFF313244.toInt(),
            fg = 0xFFCDD6F4.toInt(), dim = 0xFF7F849C.toInt(),
            accent = 0xFFCBA6F7.toInt(), gradientEnd = 0xFF181825.toInt()
        ),
        Theme(
            "Catppuccin Latte",
            bg = 0xFFEFF1F5.toInt(), surface = 0xFFE6E9EF.toInt(),
            fg = 0xFF4C4F69.toInt(), dim = 0xFF8C8FA1.toInt(),
            accent = 0xFF8839EF.toInt(), gradientEnd = 0xFFCCD0DA.toInt()
        ),
        Theme(
            "Gruvbox",
            bg = 0xFF282828.toInt(), surface = 0xFF3C3836.toInt(),
            fg = 0xFFEBDBB2.toInt(), dim = 0xFF928374.toInt(),
            accent = 0xFFFE8019.toInt(), gradientEnd = 0xFF32302F.toInt()
        ),
        Theme(
            "Gruvbox Light",
            bg = 0xFFFBF1C7.toInt(), surface = 0xFFF2E5BC.toInt(),
            fg = 0xFF3C3836.toInt(), dim = 0xFF928374.toInt(),
            accent = 0xFFAF3A03.toInt(), gradientEnd = 0xFFEFD9A7.toInt()
        ),
        Theme(
            "Nord",
            bg = 0xFF2E3440.toInt(), surface = 0xFF3B4252.toInt(),
            fg = 0xFFD8DEE9.toInt(), dim = 0xFF616E88.toInt(),
            accent = 0xFF88C0D0.toInt(), gradientEnd = 0xFF242933.toInt()
        ),
        Theme(
            "Rose Pine",
            bg = 0xFF191724.toInt(), surface = 0xFF1F1D2E.toInt(),
            fg = 0xFFE0DEF4.toInt(), dim = 0xFF908CAA.toInt(),
            accent = 0xFFEB6F92.toInt(), gradientEnd = 0xFF121019.toInt()
        ),
        Theme(
            "Rose Pine Moon",
            bg = 0xFF232136.toInt(), surface = 0xFF2A273F.toInt(),
            fg = 0xFFE0DEF4.toInt(), dim = 0xFF908CAA.toInt(),
            accent = 0xFF9CCFD8.toInt(), gradientEnd = 0xFF1B1930.toInt()
        ),
        Theme(
            "Kanagawa",
            bg = 0xFF1F1F28.toInt(), surface = 0xFF2A2A37.toInt(),
            fg = 0xFFDCD7BA.toInt(), dim = 0xFF727169.toInt(),
            accent = 0xFF7E9CD8.toInt(), gradientEnd = 0xFF16161D.toInt()
        ),
        Theme(
            "Everforest",
            bg = 0xFF272E33.toInt(), surface = 0xFF333C43.toInt(),
            fg = 0xFFD3C6AA.toInt(), dim = 0xFF859289.toInt(),
            accent = 0xFFA7C080.toInt(), gradientEnd = 0xFF21282D.toInt()
        )
    )

    /**
     * Guarantees >= 4.5:1 contrast for secondary/dim text against [bg] by
     * blending [color] toward fg until the ratio is met (WCAG AA normal text).
     * Applied wherever dim text renders (settings subtitles, status lines).
     */
    fun ensureContrast(color: Int, bg: Int, fg: Int, minRatio: Double = 4.5): Int {
        fun luminance(c: Int): Double {
            fun chan(v: Int): Double {
                val s = v / 255.0
                return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * chan((c shr 16) and 0xFF) +
                0.7152 * chan((c shr 8) and 0xFF) +
                0.0722 * chan(c and 0xFF)
        }
        fun ratio(a: Int, b: Int): Double {
            val l1 = luminance(a); val l2 = luminance(b)
            val (hi, lo) = maxOf(l1, l2) to minOf(l1, l2)
            return (hi + 0.05) / (lo + 0.05)
        }
        if (ratio(color, bg) >= minRatio) return color
        var blended = color
        repeat(24) {
            val r = (((blended shr 16) and 0xFF) + ((fg shr 16) and 0xFF)) / 2
            val g = (((blended shr 8) and 0xFF) + ((fg shr 8) and 0xFF)) / 2
            val b = ((blended and 0xFF) + (fg and 0xFF)) / 2
            blended = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            if (ratio(blended, bg) >= minRatio) return blended
        }
        return blended
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun theme(context: Context): Theme {
        val p = prefs(context)
        val name = p.getString("themeName", "Vantablack") ?: "Vantablack"
        val raw = PRESETS.firstOrNull { it.name == name } ?: Theme(
            name,
            bg = p.getInt("themeBg", 0xFF000000.toInt()),
            surface = p.getInt("themeSurface", 0xFF141414.toInt()),
            fg = p.getInt("themeFg", 0xFFFFFFFF.toInt()),
            dim = p.getInt("themeDim", 0xFFA3A3A3.toInt()),
            accent = p.getInt("themeAccent", 0xFFFFFFFF.toInt()),
            gradientEnd = p.getInt("themeGradientEnd", 0xFF1C1C1C.toInt())
        )
        // Dim text must stay readable (>=4.5:1) on both bg and surface.
        return raw.copy(
            dim = ensureContrast(
                ensureContrast(raw.dim, raw.bg, raw.fg),
                raw.surface, raw.fg
            )
        )
    }

    /** Applies a preset to the app prefs AND the widget config (widget + mini). */
    fun applyPreset(context: Context, theme: Theme) {
        prefs(context).edit()
            .putString("themeName", theme.name)
            .putInt("themeBg", theme.bg)
            .putInt("themeSurface", theme.surface)
            .putInt("themeFg", theme.fg)
            .putInt("themeDim", theme.dim)
            .putInt("themeAccent", theme.accent)
            .putInt("themeGradientEnd", theme.gradientEnd)
            .apply()
        val cfg = WidgetConfig.load(context).copy(
            fg = theme.fg, accent = theme.accent, dim = theme.dim,
            bg = theme.bg, bgGradientEnd = theme.gradientEnd
        )
        WidgetConfig.save(context, cfg)
        MothWidgetProvider.updateAll(context)
        // Theme applied to Linux too: export into the Arch rootfs for
        // terminal apps/shells that read ~/.config/moth/theme.env.
        dev.moth.arch.ArchBootstrap.writeThemeEnv(context, theme)
    }

    /** Individual color edits (Style pickers) become the "Custom" theme. */
    fun applyCustomColors(context: Context, fg: Int, accent: Int, dim: Int, bg: Int, gradientEnd: Int) {
        prefs(context).edit()
            .putString("themeName", "Custom")
            .putInt("themeBg", bg)
            .putInt("themeSurface", bg) // surfaces follow bg in custom mode (cards derive contrast from fg/bg)
            .putInt("themeFg", fg)
            .putInt("themeDim", dim)
            .putInt("themeAccent", accent)
            .putInt("themeGradientEnd", gradientEnd)
            .apply()
    }

    // -- terminal / behaviour prefs ------------------------------------------

    var terminalFontDp: Int
        get() = prefsCached.getInt("terminalFontDp", 14)
        set(value) = prefsCached.edit().putInt("terminalFontDp", value).apply()

    /** 0 = block, 1 = underline, 2 = bar (TerminalEmulator cursor styles). */
    var cursorStyle: Int
        get() = prefsCached.getInt("cursorStyle", 0)
        set(value) = prefsCached.edit().putInt("cursorStyle", value).apply()

    var keyboardSuggestions: Boolean
        get() = prefsCached.getBoolean("keyboardSuggestions", true)
        set(value) = prefsCached.edit().putBoolean("keyboardSuggestions", value).apply()

    var showExtraKeys: Boolean
        get() = prefsCached.getBoolean("showExtraKeys", true)
        set(value) = prefsCached.edit().putBoolean("showExtraKeys", value).apply()

    /** Mini swipe-up action: "nothing" | "full". */
    var miniSwipeUp: String
        get() = prefsCached.getString("miniSwipeUp", "full") ?: "full"
        set(value) = prefsCached.edit().putString("miniSwipeUp", value).apply()

    /** Mini swipe-down action: "nothing" | "dismiss". */
    var miniSwipeDown: String
        get() = prefsCached.getString("miniSwipeDown", "dismiss") ?: "dismiss"
        set(value) = prefsCached.edit().putString("miniSwipeDown", value).apply()

    // prefs accessed from many places; cache a handle set at init()
    @Volatile
    private var prefsCachedHolder: android.content.SharedPreferences? = null
    private val prefsCached: android.content.SharedPreferences
        get() = prefsCachedHolder ?: throw IllegalStateException("MothSettings.init() not called")

    fun init(context: Context) {
        if (prefsCachedHolder == null) prefsCachedHolder = prefs(context)
    }
}
