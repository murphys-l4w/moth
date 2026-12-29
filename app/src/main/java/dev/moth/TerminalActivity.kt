package dev.moth

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.termux.view.TerminalView
import dev.moth.arch.ArchBootstrap
import dev.moth.update.UpdateManager
import dev.moth.widget.MothWidgetProvider
import dev.moth.widget.WidgetConfig
import dev.moth.widget.WidgetState
import java.util.Locale

/**
 * Full-screen interactive Arch Linux terminal.
 *
 * The shell session itself lives in [MothSession] (shared with the widget's
 * mini terminal); this activity is just one surface onto it, plus the
 * first-run Arch installer card and the in-app update card.
 */
class TerminalActivity : Activity() {

    private lateinit var terminalView: TerminalView
    private lateinit var statusText: TextView
    private lateinit var ctrlButton: Button
    private lateinit var installCard: View
    private lateinit var installText: TextView
    private lateinit var installButton: Button
    private lateinit var installProgress: ProgressBar

    private lateinit var updateCard: View
    private lateinit var updateText: TextView
    private lateinit var updateProgress: ProgressBar
    private lateinit var updateDownloadButton: Button
    private var pendingUpdate: UpdateManager.Update? = null

    private lateinit var recoveryCard: View
    private lateinit var recoveryText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MothSession.init(this)
        // Waydroid runs each activity as its own host window: name them well.
        if (ArchBootstrap.isWaydroid()) title = "Moth — Arch terminal"
        // At targetSdk 28 the window decor-fits by default (no enforced
        // edge-to-edge), so only pad the bottom by the IME inset.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, true)
        setContentView(R.layout.activity_terminal)
        val root = findViewById<View>(android.R.id.content)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            view.setPadding(0, 0, 0, ime.bottom)
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(root)

        statusText = findViewById(R.id.statusText)
        ctrlButton = findViewById<Button>(R.id.keyCtrl)
        installCard = findViewById(R.id.installCard)
        installText = findViewById(R.id.installText)
        installButton = findViewById(R.id.installButton)
        installProgress = findViewById(R.id.installProgress)

        updateCard = findViewById(R.id.updateCard)
        updateText = findViewById(R.id.updateText)
        updateProgress = findViewById(R.id.updateProgress)
        updateDownloadButton = findViewById(R.id.updateDownloadButton)

        recoveryCard = findViewById(R.id.recoveryCard)
        recoveryText = findViewById(R.id.recoveryText)
        findViewById<Button>(R.id.recoveryRestartButton).setOnClickListener {
            WidgetState.clearRecovery(this)
            recoveryCard.visibility = View.GONE
            MothSession.restart()
        }
        findViewById<Button>(R.id.recoveryDismissButton).setOnClickListener {
            WidgetState.clearRecovery(this)
            recoveryCard.visibility = View.GONE
        }

        // Ensure the widget config exists so it can be edited from the terminal,
        // and backfill in-Arch helpers for rootfses installed by older versions.
        WidgetConfig.ensureDefault(this)
        if (ArchBootstrap.isReady(this)) ArchBootstrap.ensureHelpers(this)

        terminalView = TerminalView(this, null).apply {
            // Must happen before attachSession/layout: setTextSize creates the
            // TerminalRenderer that updateSize() dereferences during layout.
            setTextSize((MothSettings.terminalFontDp * resources.displayMetrics.density).toInt())
            // Programmatically-created Views aren't focusable by default;
            // without this keyboard/IME events never reach the terminal.
            isFocusable = true
            isFocusableInTouchMode = true
            setBackgroundColor(MothSettings.theme(this@TerminalActivity).bg)
            setTerminalViewClient(MothSession.viewClient)
        }
        findViewById<FrameLayout>(R.id.terminalContainer).addView(terminalView)

        MothSession.stateListener = { refreshUi() }
        MothSession.attachView(terminalView)
        refreshUi()
        dev.moth.arch.ProotShell.runWidgetContentIfStale(this, MothSession.activeSlot, 60_000)

        findViewById<Button>(R.id.settingsButton).setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.extraKeysRow).visibility =
            if (MothSettings.showExtraKeys) View.VISIBLE else View.GONE
        applyTheme()
        // Header/extra-key buttons must not take focus: Android's initial
        // focus assignment would land on the first button (gear), so a
        // hardware/IME Enter "clicks" it instead of typing in the terminal.
        // Taps still work — clickable does not require focusable.
        fun unfocusButtons(v: View) {
            if (v is Button) v.isFocusable = false
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) unfocusButtons(v.getChildAt(i))
        }
        unfocusButtons(findViewById<View>(android.R.id.content))
        // Tabs after applyTheme: its walk recolors every TextView, which
        // would wash out the active tab chip (white text on white pill).
        rebuildTabs()
        findViewById<Button>(R.id.kbButton).setOnClickListener { toggleKeyboard() }
        findViewById<Button>(R.id.restartButton).setOnClickListener { MothSession.restart() }
        findViewById<Button>(R.id.updateButton).setOnClickListener { checkForUpdates(force = true) }
        findViewById<Button>(R.id.keyEnter).setOnClickListener { MothSession.sendEnter() }
        findViewById<Button>(R.id.clearButton).setOnClickListener {
            MothSession.send("\u001B[H\u001B[2J\u001B[3J")
        }
        installButton.setOnClickListener { installArch() }
        updateDownloadButton.setOnClickListener { startUpdateDownload() }
        findViewById<Button>(R.id.updateDismissButton).setOnClickListener {
            updateCard.visibility = View.GONE
        }

        // Extra-keys row (keys a phone keyboard can't easily produce)
        val extraKeys = mapOf(
            R.id.keyEsc to "\u001B", R.id.keyTab to "\t", R.id.keyPipe to "|",
            R.id.keySlash to "/", R.id.keyHome to "\u001B[H", R.id.keyEnd to "\u001B[F",
            R.id.keyUp to "\u001B[A", R.id.keyDown to "\u001B[B",
            R.id.keyLeft to "\u001B[D", R.id.keyRight to "\u001B[C"
        )
        extraKeys.forEach { (id, seq) ->
            findViewById<Button>(id).setOnClickListener { MothSession.send(seq) }
        }
        ctrlButton.setOnClickListener {
            MothSession.ctrlSticky = !MothSession.ctrlSticky
            refreshUi()
        }

        refreshInstallCard()
        checkForUpdates(force = false)
    }

    override fun onResume() {
        super.onResume()
        // The mini terminal may currently own the view; reclaim it here.
        MothSession.stateListener = { refreshUi() }
        if (MothSession.view() !== terminalView) {
            MothSession.attachView(terminalView)
        }
        refreshUi()
        // Post: direct requestFocus races initial-focus assignment to header
        // buttons. Also explicitly show the IME (like Termux): focus alone
        // doesn't reliably establish the input connection on all OEMs.
        terminalView.post {
            terminalView.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(terminalView, InputMethodManager.SHOW_FORCED)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Detach only: the shared session keeps running for the widget/mini.
        MothSession.detachView(terminalView)
    }

    private fun refreshUi() {
        if (isDestroyed) return
        statusText.text = MothSession.lastStatus
        // Crash-recovery banner: show once per unexpected session death.
        val recovery = WidgetState.recoveryMessage(this)
        if (!recovery.isNullOrBlank()) {
            recoveryText.text = recovery
            recoveryCard.visibility = View.VISIBLE
        }
        statusText.setTextColor(MothSettings.ensureContrast(
            MothSettings.theme(this).dim, MothSettings.theme(this).bg, MothSettings.theme(this).fg
        ))
        ctrlButton.text = if (MothSession.ctrlSticky) "CTRL●" else "CTRL"
        val sig = MothSession.knownSlots().joinToString(",") + "|" + MothSession.activeSlot
        if (sig != lastTabsSig) rebuildTabs()
    }

    private var lastTabsSig = ""

    /** Session tab strip: one chip per live shell, + for a new tab, long-press to close. */
    private fun rebuildTabs() {
        val row = findViewById<android.widget.LinearLayout>(R.id.tabRow) ?: return
        val theme = MothSettings.theme(this)
        val known = MothSession.knownSlots()
        val sig = known.joinToString(",") + "|" + MothSession.activeSlot
        lastTabsSig = sig
        row.removeAllViews()
        for (slot in known) {
            val active = slot == MothSession.activeSlot
            val chip = SettingsUi.text(
                this, "${if (active) "● " else ""}tab ${slot + 1}", 13f,
                if (active) theme.bg else theme.dim, bold = active
            ).apply {
                gravity = android.view.Gravity.CENTER
                isFocusable = false
                setPadding(SettingsUi.dp(this@TerminalActivity, 12), SettingsUi.dp(this@TerminalActivity, 7),
                    SettingsUi.dp(this@TerminalActivity, 12), SettingsUi.dp(this@TerminalActivity, 7))
                background = SettingsUi.rounded(
                    this@TerminalActivity,
                    color = if (active) theme.fg else theme.surface,
                    radiusDp = 14,
                    strokeColor = if (active) null else 0xFF3D3D3D.toInt()
                )
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = SettingsUi.dp(this@TerminalActivity, 8) }
                setOnClickListener {
                    MothSession.switchTo(slot)
                    rebuildTabs()
                    refreshUi()
                }
                setOnLongClickListener {
                    if (slot == 0) {
                        android.widget.Toast.makeText(
                            this@TerminalActivity, "The main tab can't be closed", android.widget.Toast.LENGTH_SHORT
                        ).show()
                        true
                    } else {
                        android.app.AlertDialog.Builder(this@TerminalActivity)
                            .setTitle("Close tab ${slot + 1}?")
                            .setMessage("Its shell and per-widget state will be cleared. A widget bound to it falls back to the main tab.")
                            .setPositiveButton("close tab") { _, _ ->
                                MothSession.closeSlot(slot)
                                MothWidgetProvider.updateAll(this@TerminalActivity)
                                rebuildTabs()
                                refreshUi()
                            }
                            .setNegativeButton("cancel", null)
                            .show()
                        true
                    }
                }
            }
            row.addView(chip)
        }
        if (known.size < 8) {
            val plus = SettingsUi.text(this, "+ new tab", 13f, theme.dim).apply {
                gravity = android.view.Gravity.CENTER
                isFocusable = false
                setPadding(SettingsUi.dp(this@TerminalActivity, 12), SettingsUi.dp(this@TerminalActivity, 7),
                    SettingsUi.dp(this@TerminalActivity, 12), SettingsUi.dp(this@TerminalActivity, 7))
                background = SettingsUi.rounded(this@TerminalActivity, theme.surface, 14,
                    strokeColor = 0xFF3D3D3D.toInt())
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    val next = (known.maxOrNull() ?: 0) + 1
                    if (next <= 7) {
                        MothSession.switchTo(next)
                        rebuildTabs()
                        refreshUi()
                    }
                }
            }
            row.addView(plus)
        }
    }

    // ------------------------------------------------------------------ setup

    /** Applies the active theme preset to this surface (bg, texts, cards). */
    private fun applyTheme() {
        val theme = MothSettings.theme(this)
        val content = findViewById<View>(android.R.id.content)
        content.setBackgroundColor(theme.bg)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(theme.bg))

        val accentIds = setOf(
            R.id.kbButton, R.id.restartButton, R.id.updateButton,
            R.id.settingsButton, R.id.keyEnter
        )
        val dimIds = setOf(R.id.statusText, R.id.installText, R.id.updateText)
        fun walk(view: View) {
            when (view) {
                is TextView -> view.setTextColor(
                    when (view.id) {
                        in accentIds -> theme.accent
                        in dimIds -> theme.dim
                        else -> theme.fg
                    }
                )
            }
            if (view.id == R.id.installCard || view.id == R.id.updateCard || view.id == R.id.recoveryCard) {
                ((view.background as? GradientDrawable)?.mutate() as? GradientDrawable)
                    ?.setColor(theme.surface)
            }
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        walk(content)
        MothSession.applyThemeToEmulator()
    }

    private fun refreshInstallCard() {
        if (ArchBootstrap.isReady(this)) {
            installCard.visibility = View.GONE
            if (!MothSession.finished) statusText.text = "Arch Linux • PRoot"
        } else {
            installCard.visibility = View.VISIBLE
            statusText.text = "Android sh — install Arch to get pacman"
            // Guided first run: theme (Style) -> Arch (here) -> widget (long-press home screen).
            installText.text =
                "Welcome to Moth. 1) Pick a theme in ⚙ Style (optional). 2) Install Arch below (~800 MB, Wi-Fi recommended, keep Moth open). " +
                    "3) Long-press your home screen → Widgets → Moth to pin the terminal. A Downloads backup, if present, is reused automatically.\n"
            when {
                ArchBootstrap.rootfsUrl() == null ->
                    installText.text = when (ArchBootstrap.abi()) {
                        "x86_64" ->
                            if (ArchBootstrap.isWaydroid()) {
                                "Waydroid detected: installs native x86_64 Arch (archlinux-bootstrap). " +
                                    "If a backup is in Downloads it will be reused instead of downloading."
                            } else {
                                "Emulator (x86_64): installing native x86_64 Arch should work here too."
                            }
                        else ->
                            "No Arch Linux build exists for ${ArchBootstrap.abi()} yet."
                    }
                ArchBootstrap.prootFile(this) == null ->
                    installText.text =
                        "PRoot binary not bundled in this build. Run tools/get-proot.sh " +
                            "on your PC, then rebuild Moth — the terminal below works via Android sh meanwhile."
            }
        }
    }

    private fun installArch() {
        installButton.isEnabled = false
        installProgress.isIndeterminate = true
        installText.text = "Downloading Arch Linux ARM rootfs…"
        statusText.text = "installing Arch…"
        // Keep screen/process alive through the long download+extract;
        // locking the phone mid-install caused truncated rootfses.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val appContext = applicationContext

        Thread {
            try {
                ArchBootstrap.install(
                    appContext,
                    onProgress = { downloaded, total ->
                        runOnUiThread {
                            if (!isDestroyed && total > 0) {
                                installProgress.isIndeterminate = false
                                installProgress.max = 100
                                installProgress.progress = (downloaded * 100 / total).toInt()
                                installText.text = String.format(
                                    Locale.US, "Downloading… %.1f / %.1f MB",
                                    downloaded / 1_048_576.0, total / 1_048_576.0
                                )
                            }
                        }
                    },
                    onExtracting = { files, bytes ->
                        runOnUiThread {
                            if (!isDestroyed) {
                                installProgress.isIndeterminate = true
                                installText.text = String.format(
                                    Locale.US, "Extracting Arch… %d files (%.0f MB) — keep Moth open",
                                    files, bytes / 1_048_576.0
                                )
                            }
                        }
                    }
                )
                runOnUiThread {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (isDestroyed) return@runOnUiThread
                    refreshInstallCard()
                    WidgetState.save(this, MothSession.activeSlot, "Arch Linux installed.\nStarting bash…", status = "Arch Linux")
                    MothWidgetProvider.updateAll(this)
                    MothSession.restart() // replaces the /system/bin/sh fallback
                }
            } catch (e: Exception) {
                runOnUiThread {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (isDestroyed) return@runOnUiThread
                    installButton.isEnabled = true
                    Log.e("Moth", "Arch install failed", e)
                    installText.text = "Install failed: $e\nCheck your connection and storage (~3 GB free needed), then retry."
                    statusText.text = "install failed"
                }
            }
        }.apply { name = "moth-arch-install" }.start()
    }

    // ---------------------------------------------------------------- updates

    private fun checkForUpdates(force: Boolean) {
        if (force) {
            updateCard.visibility = View.VISIBLE
            updateText.text = "Checking for updates…"
            updateProgress.visibility = View.VISIBLE
            updateProgress.isIndeterminate = true
            updateDownloadButton.visibility = View.GONE
        }
        UpdateManager.checkLatest(this, force) { update ->
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                updateProgress.visibility = View.GONE
                if (update != null) {
                    pendingUpdate = update
                    updateCard.visibility = View.VISIBLE
                    updateDownloadButton.visibility = View.VISIBLE
                    updateDownloadButton.isEnabled = true
                    val mb = if (update.sizeBytes > 0) " (${update.sizeBytes / 1_000_000} MB)" else ""
                    updateText.text = "Moth v${update.version} is available$mb — update without leaving the app."
                } else if (force) {
                    pendingUpdate = null
                    updateCard.visibility = View.VISIBLE
                    updateDownloadButton.visibility = View.GONE
                    updateText.text = "Moth is up to date (v${UpdateManager.currentVersion(this)})."
                }
            }
        }
    }

    private fun startUpdateDownload() {
        val update = pendingUpdate ?: return
        updateDownloadButton.isEnabled = false
        updateProgress.visibility = View.VISIBLE
        updateProgress.isIndeterminate = true
        updateText.text = "Downloading Moth v${update.version}…"
        UpdateManager.downloadAndInstall(
            this, update,
            onProgress = { pct ->
                if (isDestroyed) return@downloadAndInstall
                updateProgress.isIndeterminate = false
                updateProgress.max = 100
                updateProgress.progress = pct
                updateText.text = "Downloading update… $pct%"
            },
            onError = { message ->
                if (isDestroyed) return@downloadAndInstall
                updateDownloadButton.isEnabled = true
                updateProgress.visibility = View.GONE
                updateText.text = "Update download failed: $message"
            }
        )
    }

    private fun toggleKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        if (terminalView.isFocused) {
            @Suppress("DEPRECATION")
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
        } else {
            terminalView.requestFocus()
            imm.showSoftInput(terminalView, 0)
        }
    }
}
