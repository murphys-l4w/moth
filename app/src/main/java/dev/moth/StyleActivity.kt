package dev.moth

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import dev.moth.widget.MothWidgetProvider
import dev.moth.widget.WidgetConfig

/**
 * Style page (Omalauncher-style): theme presets, a live widget preview,
 * and every widget/mini/terminal knob Moth exposes — all writing through
 * to WidgetConfig (~/.moth/widget.json) or MothSettings, applied live.
 */
class StyleActivity : Activity() {

    companion object {
        private const val REQ_PICK_WALLPAPER = 43
    }

    private lateinit var theme: MothSettings.Theme
    private var cfg: WidgetConfig = WidgetConfig()
    private lateinit var previewImage: ImageView
    private lateinit var previewTitle: TextView
    private lateinit var previewStatus: TextView
    private lateinit var previewBody: TextView
    private lateinit var previewButtons: TextView
    private lateinit var previewOverlay: LinearLayout
    private lateinit var previewClock: TextView
    private lateinit var previewQuickRow: android.widget.HorizontalScrollView
    private lateinit var previewQuickViews: List<TextView>
    private lateinit var previewRefresh: TextView
    private lateinit var presetRow: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MothSettings.init(this)
        MothSession.init(this)
        theme = MothSettings.theme(this)
        cfg = WidgetConfig.load(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
            setPadding(SettingsUi.dp(this@StyleActivity, 12), SettingsUi.dp(this@StyleActivity, 16),
                SettingsUi.dp(this@StyleActivity, 12), SettingsUi.dp(this@StyleActivity, 24))
        }
        setContentView(ScrollView(this).apply { addView(root) })

        // Header: ‹ style
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(SettingsUi.text(this, "‹  style", 26f, theme.dim).apply {
            setOnClickListener { finish() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(header)

        // ---- Theme presets -------------------------------------------------
        root.addView(SettingsUi.sectionTitle(this, "theme", first = true))
        presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(presetRow)
        })
        rebuildPresetCards()

        // ---- Preview ---------------------------------------------------------
        root.addView(SettingsUi.sectionTitle(this, "preview"))
        root.addView(buildPreview())

        // ---- Colors ------------------------------------------------------------
        root.addView(SettingsUi.sectionTitle(this, "colors"))
        val colorsCard = SettingsUi.card(this, theme)
        root.addView(colorsCard)
        fun colorChanged(newCfg: dev.moth.widget.WidgetConfig) {
            cfg = newCfg
            WidgetConfig.save(this, cfg)
            MothSettings.applyCustomColors(this, cfg.fg, cfg.accent, cfg.dim, cfg.bg, cfg.bgGradientEnd ?: cfg.bg)
            MothWidgetProvider.updateAll(this)
            MothSession.applyThemeToEmulator()
            recreate()
        }
        colorsCard.addView(colorRow("text", cfg.fg) { c -> colorChanged(cfg.copy(fg = c)) })
        colorsCard.addView(colorRow("accent", cfg.accent) { c -> colorChanged(cfg.copy(accent = c)) })
        colorsCard.addView(colorRow("dim", cfg.dim) { c -> colorChanged(cfg.copy(dim = c)) })
        colorsCard.addView(colorRow("background", cfg.bg) { c -> colorChanged(cfg.copy(bg = c)) })
        colorsCard.addView(colorRow("gradient end", cfg.bgGradientEnd ?: cfg.bg) { c -> colorChanged(cfg.copy(bgGradientEnd = c)) })
        addDividers(colorsCard)

        // ---- Widget & mini ---------------------------------------------------
        root.addView(SettingsUi.sectionTitle(this, "widget & mini"))
        val widgetCard = SettingsUi.card(this, theme)
        root.addView(widgetCard)

        widgetCard.addView(SettingsUi.controlRow(this, theme, "frosted glass",
            SettingsUi.segmented(this, listOf("on", "off"), if (cfg.frostEnabled) 0 else 1) { index ->
                cfg = cfg.copy(frostEnabled = index == 0); saveCfg()
            }))

        // Opacity slider (frostOpacity 35..98%)
        val opacityValue = SettingsUi.text(this, "${(cfg.frostOpacity * 100).toInt()}%", 14f, theme.fg)
        val opacitySeek = SettingsUi.seekBar(this, theme, 35, 98, (cfg.frostOpacity * 100).toInt())
        opacitySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                opacityValue.text = "$progress%"
                cfg = cfg.copy(frostOpacity = progress / 100f)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) { saveCfg() }
        })
        val opacityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        opacityRow.addView(SettingsUi.text(this, "opacity", 15f, theme.dim).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        opacityRow.addView(opacityValue)
        opacityRow.addView(opacitySeek)
        widgetCard.addView(opacityRow)

        widgetCard.addView(stepperRow("grain", cfg.grain, 0, 60, 2, resetValue = 18) { v ->
            cfg = cfg.copy(grain = v); saveCfg()
        })
        widgetCard.addView(stepperRow("corner radius", cfg.cornerRadiusDp.toInt(), 0, 40, 1, resetValue = 20, suffix = "dp") { v ->
            cfg = cfg.copy(cornerRadiusDp = v.toFloat()); saveCfg()
        })
        widgetCard.addView(stepperRow("border width", cfg.borderWidthDp.toInt(), 0, 4, 1, resetValue = 1, suffix = "dp") { v ->
            cfg = cfg.copy(borderWidthDp = v.toFloat()); saveCfg()
        })
        widgetCard.addView(stepperRow("terminal text", cfg.terminalTextSizeSp.toInt(), 8, 16, 1, resetValue = 11, suffix = "sp") { v ->
            cfg = cfg.copy(terminalTextSizeSp = v.toFloat()); saveCfg()
        })
        widgetCard.addView(stepperRow("terminal lines", cfg.terminalLines, 4, 24, 1, resetValue = 14) { v ->
            cfg = cfg.copy(terminalLines = v); saveCfg()
        })
        widgetCard.addView(SettingsUi.controlRow(this, theme, "clock",
            SettingsUi.segmented(this, listOf("shown", "hidden"), if (cfg.showClock) 0 else 1) { i ->
                cfg = cfg.copy(showClock = i == 0); saveCfg()
            }))
        widgetCard.addView(SettingsUi.controlRow(this, theme, "quick buttons",
            SettingsUi.segmented(this, listOf("shown", "hidden"), if (cfg.showQuickButtons) 0 else 1) { i ->
                cfg = cfg.copy(showQuickButtons = i == 0); saveCfg()
            }))
        widgetCard.addView(SettingsUi.controlRow(this, theme, "face",
            SettingsUi.segmented(this, listOf("terminal", "clock", "sysinfo"),
                listOf("terminal", "clock", "sysinfo").indexOf(cfg.face).coerceAtLeast(0)) { i ->
                cfg = cfg.copy(face = listOf("terminal", "clock", "sysinfo")[i]); saveCfg()
            }))

        widgetCard.addView(valueRow("wallpaper", if (cfg.wallpaperEnabled) "on · your image" else "off") {
            showWallpaperDialog()
        })

        widgetCard.addView(valueRow("title", cfg.title) { newTitle ->
            cfg = cfg.copy(title = newTitle); saveCfg()
        })
        widgetCard.addView(valueRow("status prefix", cfg.statusPrefix.ifBlank { "(none)" }) { newPrefix ->
            cfg = cfg.copy(statusPrefix = if (newPrefix == "(none)") "" else newPrefix); saveCfg()
        })
        widgetCard.addView(valueRow("content command", cfg.contentCommand.ifBlank { "(none)" }) { newCmd ->
            val clean = if (newCmd == "(none)") "" else newCmd.trim()
            cfg = cfg.copy(contentCommand = clean); saveCfg()
            if (clean.isNotBlank()) {
                dev.moth.arch.ProotShell.runWidgetContent(this, MothSession.activeSlot, clean) {
                    MothWidgetProvider.updateAll(this)
                }
            }
        })
        widgetCard.addView(valueRow("open button", cfg.openLabel) { newLabel ->
            cfg = cfg.copy(openLabel = newLabel); saveCfg()
        })
        widgetCard.addView(valueRow("quick button 1", cfg.quickButtons.getOrNull(0)?.first ?: "—") {
            editQuickButton(0)
        })
        widgetCard.addView(valueRow("quick button 2", cfg.quickButtons.getOrNull(1)?.first ?: "—") {
            editQuickButton(1)
        })
        widgetCard.addView(valueRow("quick button 3", cfg.quickButtons.getOrNull(2)?.first ?: "—") {
            editQuickButton(2)
        })
        widgetCard.addView(SettingsUi.text(this, "[ edit raw widget.json ]", 14f, theme.dim).apply {
            setPadding(0, SettingsUi.dp(this@StyleActivity, 12), 0, 0)
            setOnClickListener { showRawJsonEditor() }
        })
        widgetCard.addView(SettingsUi.text(this, "[ reset widget style ]", 14f, theme.dim).apply {
            setPadding(0, SettingsUi.dp(this@StyleActivity, 12), 0, 0)
            setOnClickListener {
                val themeNow = MothSettings.theme(this@StyleActivity)
                cfg = WidgetConfig().copy(
                    fg = themeNow.fg, accent = themeNow.accent, dim = themeNow.dim,
                    bg = themeNow.bg, bgGradientEnd = themeNow.gradientEnd
                )
                saveCfg()
                recreate()
            }
        })

        addDividers(widgetCard)

        // ---- Terminal ----------------------------------------------------------
        root.addView(SettingsUi.sectionTitle(this, "terminal"))
        val terminalCard = SettingsUi.card(this, theme)
        root.addView(terminalCard)

        terminalCard.addView(stepperRow("font size", MothSettings.terminalFontDp, 10, 20, 1, resetValue = 14, suffix = "dp") { v ->
            MothSettings.terminalFontDp = v
        })
        terminalCard.addView(SettingsUi.controlRow(this, theme, "cursor",
            SettingsUi.segmented(this, listOf("block", "underline", "bar"), MothSettings.cursorStyle) { i ->
                MothSettings.cursorStyle = i
                MothSession.refreshCursorStyle()
            }))
        terminalCard.addView(SettingsUi.controlRow(this, theme, "keyboard suggestions",
            SettingsUi.segmented(this, listOf("on", "off"), if (MothSettings.keyboardSuggestions) 0 else 1) { i ->
                MothSettings.keyboardSuggestions = i == 0
            }))
        terminalCard.addView(SettingsUi.controlRow(this, theme, "extra keys bar",
            SettingsUi.segmented(this, listOf("shown", "hidden"), if (MothSettings.showExtraKeys) 0 else 1) { i ->
                MothSettings.showExtraKeys = i == 0
            }))
        terminalCard.addView(SettingsUi.text(
            this, "font/cursor apply to terminals opened from now on; " +
                "suggestions apply next time the keyboard opens.", 12f, theme.dim
        ).apply { setPadding(0, SettingsUi.dp(this@StyleActivity, 6), 0, 0) })

        addDividers(terminalCard)

        refreshPreview()
    }

    /** Hairline dividers between control rows (cleaner than dense stacking). */
    private fun addDividers(card: LinearLayout) {
        for (i in card.childCount - 1 downTo 1) {
            card.addView(SettingsUi.divider(this), i)
        }
    }

    // -------------------------------------------------------------- builders

    private fun rebuildPresetCards() {
        presetRow.removeAllViews()
        for (preset in MothSettings.PRESETS) {
            val selected = preset.name == theme.name
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SettingsUi.rounded(
                    this@StyleActivity, preset.surface, 16,
                    strokeColor = if (selected) 0xFFFFFFFF.toInt() else 0xFF333333.toInt(),
                    strokeDp = if (selected) 2 else 1
                )
                setPadding(SettingsUi.dp(this@StyleActivity, 6), SettingsUi.dp(this@StyleActivity, 6),
                    SettingsUi.dp(this@StyleActivity, 6), SettingsUi.dp(this@StyleActivity, 8))
                // Fixed height: name + dots baseline-align across all preset cards.
                layoutParams = LinearLayout.LayoutParams(
                    SettingsUi.dp(this@StyleActivity, 168), SettingsUi.dp(this@StyleActivity, 152)
                ).apply { marginEnd = SettingsUi.dp(this@StyleActivity, 10) }
                isClickable = true
                setOnClickListener {
                    MothSettings.applyPreset(this@StyleActivity, preset)
                    theme = preset
                    MothSession.applyThemeToEmulator()
                    rebuildPresetCards()
                    refreshPreview()
                }
            }
            // Colour block with fake terminal lines
            val block = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SettingsUi.rounded(this@StyleActivity, preset.bg, 10)
                setPadding(SettingsUi.dp(this@StyleActivity, 10), SettingsUi.dp(this@StyleActivity, 10),
                    SettingsUi.dp(this@StyleActivity, 10), SettingsUi.dp(this@StyleActivity, 10))
            }
            block.addView(SettingsUi.text(this, "❯ ls", 11f, preset.fg))
            block.addView(SettingsUi.text(this, "❯ opencode", 11f, preset.dim).apply {
                setPadding(0, SettingsUi.dp(this@StyleActivity, 4), 0, 0)
            })
            block.addView(View(this).apply {
                background = SettingsUi.rounded(this@StyleActivity, preset.accent, 2)
                layoutParams = LinearLayout.LayoutParams(
                    SettingsUi.dp(this@StyleActivity, 36),
                    SettingsUi.dp(this@StyleActivity, 4)
                ).apply { topMargin = SettingsUi.dp(this@StyleActivity, 8) }
            })
            block.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, SettingsUi.dp(this, 64)
            )
            card.addView(block)
            card.addView(SettingsUi.text(this, preset.name, 15f, preset.fg).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(SettingsUi.dp(this@StyleActivity, 4), SettingsUi.dp(this@StyleActivity, 6), 0, 0)
            })
            // Spacer pushes the colour dots to the card bottom (aligned row).
            card.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
            })
            // Colour dots
            val dots = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(SettingsUi.dp(this@StyleActivity, 4), SettingsUi.dp(this@StyleActivity, 4), 0, 0)
            }
            listOf(preset.bg, preset.surface, preset.fg, preset.accent).forEach { color ->
                dots.addView(View(this).apply {
                    background = SettingsUi.rounded(this@StyleActivity, color, 3)
                    layoutParams = LinearLayout.LayoutParams(
                        SettingsUi.dp(this@StyleActivity, 12), SettingsUi.dp(this@StyleActivity, 12)
                    ).apply { marginEnd = SettingsUi.dp(this@StyleActivity, 5) }
                })
            }
            card.addView(dots)
            presetRow.addView(card)
        }
    }

    /**
     * The preview IS the real widget layout (widget_moth.xml inflated in our
     * own window), so header/status/clock/body/buttons/padding all match the
     * home-screen widget by construction. Only the remote-update plumbing
     * (RemoteViews actions, pending intents) is replaced by direct setters.
     */
    private fun buildPreview(): View {
        val frame = FrameLayout(this).apply {
            layoutParams = SettingsUi.cardParams(this@StyleActivity)
            background = SettingsUi.rounded(this@StyleActivity, theme.surface, 18)
            setPadding(SettingsUi.dp(this@StyleActivity, 10), SettingsUi.dp(this@StyleActivity, 10),
                SettingsUi.dp(this@StyleActivity, 10), SettingsUi.dp(this@StyleActivity, 10))
        }
        val inflated = layoutInflater.inflate(R.layout.widget_moth, frame, false)
        inflated.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, SettingsUi.dp(this, 168)
        )
        frame.addView(inflated)

        // Grab the real widget views (same ids the provider drives).
        previewImage = inflated.findViewById(R.id.widgetBg)
        previewOverlay = inflated.findViewById(R.id.widgetRoot)
        previewTitle = inflated.findViewById(R.id.widgetTitle)
        previewStatus = inflated.findViewById(R.id.widgetStatus)
        previewBody = inflated.findViewById(R.id.widgetTerminal)
        previewClock = inflated.findViewById(R.id.widgetClock)
        previewButtons = inflated.findViewById(R.id.widgetOpen) // anchor; row handled below
        previewQuickRow = inflated.findViewById(R.id.widgetQuickRow)
        previewQuickViews = listOf(
            inflated.findViewById(R.id.widgetFastfetch),
            inflated.findViewById(R.id.widgetPacman),
            inflated.findViewById(R.id.widgetQuick3)
        )
        previewRefresh = inflated.findViewById(R.id.widgetRefresh)
        return frame
    }

    private fun refreshPreview() {
        if (!::previewImage.isInitialized) return
        previewImage.setImageBitmap(MothWidgetProvider.backgroundBitmap(this, cfg))
        val pad = SettingsUi.dp(this, cfg.widgetPaddingDp.toInt())
        previewOverlay.setPadding(pad, pad, pad, pad)

        // Title + status exactly as the provider builds them (slot 0, no
        // stored session lines — the preview uses representative content).
        when (cfg.face) {
            "clock" -> {
                previewTitle.text = cfg.title
                previewBody.text = java.text.SimpleDateFormat(
                    "HH:mm", java.util.Locale.getDefault()
                ).format(java.util.Date())
                previewBody.textSize = 42f
                previewStatus.text = java.text.SimpleDateFormat(
                    "EEE, d MMM", java.util.Locale.getDefault()
                ).format(java.util.Date())
            }
            "sysinfo" -> {
                previewTitle.text = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
                previewStatus.text = "sysinfo"
                previewBody.text = MothWidgetProvider.sysinfoText(this)
                previewBody.textSize = cfg.terminalTextSizeSp
            }
            else -> {
                previewTitle.text = cfg.title
                previewBody.text = if (cfg.contentCommand.isNotBlank()) {
                    "❯ ls\nDocuments  Projects  notes.md\n❯ opencode"
                } else {
                    "❯ ls\nDocuments  Projects  notes.md\n❯ opencode"
                }
                previewBody.textSize = cfg.terminalTextSizeSp
                previewStatus.text = cfg.statusPrefix + "Arch Linux"
            }
        }
        previewTitle.setTextColor(cfg.fg)
        previewStatus.setTextColor(cfg.accent)
        previewBody.setTextColor(cfg.fg)
        previewBody.maxLines = cfg.terminalLines
        previewClock.text = java.text.SimpleDateFormat(
            "HH:mm", java.util.Locale.getDefault()
        ).format(java.util.Date())
        previewClock.setTextColor(cfg.dim)
        previewClock.visibility = if (cfg.showClock) View.VISIBLE else View.GONE

        // Buttons: real labels/colors/visibility, like RemoteViews would set.
        previewQuickRow.visibility = if (cfg.showQuickButtons) View.VISIBLE else View.GONE
        previewButtons.text = cfg.openLabel
        previewButtons.setTextColor(cfg.accent)
        previewQuickViews.forEachIndexed { index, button ->
            val entry = cfg.quickButtons.getOrNull(index)
            button.visibility = if (entry != null) View.VISIBLE else View.GONE
            if (entry != null) {
                button.text = entry.first
                button.setTextColor(cfg.fg)
            }
        }
        previewRefresh.setTextColor(cfg.dim)
        previewRefresh.visibility = View.VISIBLE
    }

    private fun saveCfg() {
        WidgetConfig.save(this, cfg)
        MothWidgetProvider.updateAll(this)
        refreshPreview()
    }

    /** − value + stepper with a [reset] link, in Omalauncher style. */
    private fun stepperRow(
        label: String, initial: Int, min: Int, max: Int, step: Int,
        resetValue: Int, suffix: String = "", onChange: (Int) -> Unit
    ): View {
        var value = initial
        val (pill, valueView) = SettingsUi.stepper(this, theme, "$value$suffix")
        fun apply(newValue: Int) {
            value = newValue.coerceIn(min, max)
            valueView.text = "$value$suffix"
            onChange(value)
        }
        SettingsUi.stepperActions(valueView, { apply(value - step) }, { apply(value + step) })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, SettingsUi.dp(this@StyleActivity, 7), 0, SettingsUi.dp(this@StyleActivity, 7))
        }
        row.addView(SettingsUi.text(this, label, 15f, theme.dim).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(pill)
        row.addView(SettingsUi.text(this, "[reset]", 12f, theme.dim).apply {
            setPadding(SettingsUi.dp(this@StyleActivity, 10), 0, 0, 0)
            setOnClickListener { apply(resetValue) }
        })
        return row
    }

    /** Label + current value, tap to edit in a dialog. */
    private fun valueRow(label: String, value: String, onTap: (String) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, SettingsUi.dp(this@StyleActivity, 10), 0, SettingsUi.dp(this@StyleActivity, 10))
            isClickable = true
            setOnClickListener {
                val edit = EditText(this@StyleActivity).apply {
                    setText(value)
                    setSingleLine(true)
                }
                AlertDialog.Builder(this@StyleActivity)
                    .setTitle(label)
                    .setView(edit)
                    .setPositiveButton("save") { _, _ -> onTap(edit.text.toString()) }
                    .setNegativeButton("cancel", null)
                    .show()
            }
        }
        row.addView(SettingsUi.text(this, label, 15f, theme.dim).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(SettingsUi.text(this, value, 14f, theme.fg))
        return row
    }

    /** Label + hex value + tappable swatch → color picker dialog. */
    private fun colorRow(label: String, color: Int, onPick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, SettingsUi.dp(this@StyleActivity, 10), 0, SettingsUi.dp(this@StyleActivity, 10))
            isClickable = true
            setOnClickListener { showColorPicker(label, color, onPick) }
        }
        row.addView(SettingsUi.text(this, label, 15f, theme.dim).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(SettingsUi.text(this, String.format("#%06X", color and 0xFFFFFF), 13f, theme.fg))
        row.addView(View(this).apply {
            background = SettingsUi.rounded(this@StyleActivity, color, 8, strokeColor = 0xFF444444.toInt())
            layoutParams = LinearLayout.LayoutParams(
                SettingsUi.dp(this@StyleActivity, 34), SettingsUi.dp(this@StyleActivity, 34)
            ).apply { marginStart = SettingsUi.dp(this@StyleActivity, 12) }
        })
        return row
    }

    private fun showColorPicker(title: String, current: Int, onPick: (Int) -> Unit) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(SettingsUi.dp(this@StyleActivity, 20), SettingsUi.dp(this@StyleActivity, 8),
                SettingsUi.dp(this@StyleActivity, 20), 0)
        }
        val palette = listOf(
            0xFF000000, 0xFFFFFFFF, 0xFF808080, 0xFFC0C0C0, 0xFF7AA2F7, 0xFFCBA6F7,
            0xFFF7768E, 0xFF9ECE6A, 0xFFE0AF68, 0xFFFE8019, 0xFFA7C080, 0xFF88C0D0,
            0xFFEB6F92, 0xFFDCD7BA, 0xFFEBDBB2, 0xFF4C4F69, 0xFF8839EF, 0xFFAF3A03
        ).map { it.toInt() }
        var dialogRef: android.app.AlertDialog? = null
        for (chunk in palette.chunked(6)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (color in chunk) {
                row.addView(View(this).apply {
                    background = SettingsUi.rounded(this@StyleActivity, color, 8,
                        strokeColor = 0xFF444444.toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        SettingsUi.dp(this@StyleActivity, 38), SettingsUi.dp(this@StyleActivity, 38)
                    ).apply {
                        marginEnd = SettingsUi.dp(this@StyleActivity, 8)
                        bottomMargin = SettingsUi.dp(this@StyleActivity, 8)
                    }
                    isClickable = true
                    setOnClickListener {
                        onPick(color)
                        dialogRef?.dismiss()
                    }
                })
            }
            container.addView(row)
        }
        val hexEdit = EditText(this).apply {
            hint = "#RRGGBB"
            setText(String.format("#%06X", current and 0xFFFFFF))
            setSingleLine(true)
            setPadding(0, SettingsUi.dp(this@StyleActivity, 10), 0, 0)
        }
        container.addView(hexEdit)
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("apply hex") { _, _ ->
                val raw = hexEdit.text.toString().trim().removePrefix("#")
                try {
                    val parsed = android.graphics.Color.parseColor("#$raw")
                    onPick(parsed)
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this@StyleActivity, "Not a hex color: #$raw", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("cancel", null)
            .create()
        dialogRef = dialog
        dialog.show()
    }

    /** Full GUI editor for ~/.moth/widget.json (same file the terminal/OpenCode edits). */
    private fun showRawJsonEditor() {
        val file = dev.moth.arch.ArchBootstrap.widgetConfigFile(this)
        val edit = EditText(this).apply {
            setText(runCatching { file.readText() }.getOrDefault("{}"))
            hint = "{ ... }"
            minLines = 10
            gravity = android.view.Gravity.TOP
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
        }
        val scroll = ScrollView(this).apply {
            setPadding(SettingsUi.dp(this@StyleActivity, 16), 0, SettingsUi.dp(this@StyleActivity, 16), 0)
            addView(edit)
        }
        AlertDialog.Builder(this)
            .setTitle("widget.json")
            .setView(scroll)
            .setPositiveButton("save") { _, _ ->
                try {
                    org.json.JSONObject(edit.text.toString()) // validate first
                    file.parentFile?.mkdirs()
                    file.writeText(edit.text.toString() + "\n")
                    cfg = WidgetConfig.load(this)
                    saveCfg()
                    recreate()
                } catch (e: Exception) {
                    android.widget.Toast.makeText(this, "Invalid JSON: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun showWallpaperDialog() {
        AlertDialog.Builder(this)
            .setTitle("widget wallpaper")
            .setItems(arrayOf("Pick an image…", "Use Moth live wallpaper…", "Clear image")) { _, which ->
                when (which) {
                    0 -> {
                        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(android.content.Intent.CATEGORY_OPENABLE)
                            type = "image/*"
                        }
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQ_PICK_WALLPAPER)
                    }
                    1 -> {
                        try {
                            val intent = android.content.Intent(
                                android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER
                            ).putExtra(
                                android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                                android.content.ComponentName(
                                    this, dev.moth.wallpaper.MothWallpaperService::class.java
                                )
                            )
                            startActivity(intent)
                        } catch (_: Exception) {
                            android.widget.Toast.makeText(
                                this, "Live wallpaper picker unavailable on this device",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    else -> {
                        dev.moth.arch.ArchBootstrap.wallpaperFile(this).delete()
                        cfg = cfg.copy(wallpaperEnabled = false)
                        saveCfg()
                        recreate()
                    }
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_WALLPAPER || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val dest = dev.moth.arch.ArchBootstrap.wallpaperFile(this)
            contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { input.copyTo(it) }
            }
            cfg = cfg.copy(wallpaperEnabled = true)
            saveCfg()
            recreate()
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Could not load image: $e", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun editQuickButton(index: Int) {
        val current = cfg.quickButtons.getOrNull(index)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(SettingsUi.dp(this@StyleActivity, 20), SettingsUi.dp(this@StyleActivity, 8),
                SettingsUi.dp(this@StyleActivity, 20), 0)
        }
        val labelEdit = EditText(this).apply {
            hint = "label"; setText(current?.first ?: ""); setSingleLine(true)
        }
        val commandEdit = EditText(this).apply {
            hint = "command"; setText(current?.second ?: ""); setSingleLine(true)
        }
        container.addView(labelEdit)
        container.addView(commandEdit)
        AlertDialog.Builder(this)
            .setTitle("quick button ${index + 1}")
            .setView(container)
            .setPositiveButton("save") { _, _ ->
                val label = labelEdit.text.toString()
                val command = commandEdit.text.toString()
                if (label.isNotBlank() && command.isNotBlank()) {
                    val buttons = cfg.quickButtons.toMutableList()
                    while (buttons.size <= index) buttons.add("" to "")
                    buttons[index] = label to command
                    cfg = cfg.copy(quickButtons = buttons.filter { it.first.isNotBlank() })
                    saveCfg()
                    recreate()
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }
}
