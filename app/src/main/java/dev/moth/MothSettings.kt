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
        )
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun theme(context: Context): Theme {
        val p = prefs(context)
        val name = p.getString("themeName", "Vantablack") ?: "Vantablack"
        return PRESETS.firstOrNull { it.name == name } ?: Theme(
            name,
            bg = p.getInt("themeBg", 0xFF000000.toInt()),
            surface = p.getInt("themeSurface", 0xFF141414.toInt()),
            fg = p.getInt("themeFg", 0xFFFFFFFF.toInt()),
            dim = p.getInt("themeDim", 0xFFA3A3A3.toInt()),
            accent = p.getInt("themeAccent", 0xFFFFFFFF.toInt()),
            gradientEnd = p.getInt("themeGradientEnd", 0xFF1C1C1C.toInt())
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
