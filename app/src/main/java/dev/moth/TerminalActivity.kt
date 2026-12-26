package dev.moth

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.moth.arch.ArchBootstrap
import dev.moth.arch.ProotShell
import dev.moth.widget.MothWidgetProvider
import dev.moth.widget.WidgetConfig
import dev.moth.widget.WidgetState
import java.util.Locale

/**
 * Full-screen interactive Arch Linux terminal.
 *
 * Engine: the Termux terminal-emulator/view libraries (real VT parser, IME
 * key handling, scrollback) driving either:
 *   1. PRoot + the downloaded Arch Linux ARM rootfs (real pacman/bash), or
 *   2. Android's /system/bin/sh as a fallback before setup is finished.
 *
 * Every screen change is mirrored (throttled) into WidgetState so the
 * home-screen widget shows what's happening here, live.
 */
class TerminalActivity : Activity() {

    private lateinit var terminalView: TerminalView
    private lateinit var statusText: TextView
    private lateinit var installCard: View
    private lateinit var installText: TextView
    private lateinit var installButton: Button
    private lateinit var installProgress: ProgressBar

    private var session: TerminalSession? = null
    private var ctrlSticky = false
    private var sessionFinished = false
    private var sessionIsProot = false
    private var sessionStartedAt = 0L
    private var lastWidgetSaveMs = 0L
    private var lastWidgetText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // TargetSdk 35 forces edge-to-edge on Android 15; opt back into the
        // classic decor-fits model so content isn't drawn under the status bar.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, true)
        setContentView(R.layout.activity_terminal)
        // At targetSdk 28 the window decor-fits by default (no enforced
        // edge-to-edge), so system-bar padding would double-apply. Only pad
        // the bottom by the IME inset so the extra-keys row lifts above the
        // soft keyboard instead of hiding under it.
        val root = findViewById<View>(android.R.id.content)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            view.setPadding(0, 0, 0, ime.bottom)
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(root)

        statusText = findViewById(R.id.statusText)
        installCard = findViewById(R.id.installCard)
        installText = findViewById(R.id.installText)
        installButton = findViewById(R.id.installButton)
        installProgress = findViewById(R.id.installProgress)

        terminalView = TerminalView(this, null).apply {
            // Must happen before attachSession/layout: setTextSize creates the
            // TerminalRenderer that updateSize() dereferences during layout.
            // Takes raw pixels, so scale our 14dp-ish size by density.
            setTextSize((14 * resources.displayMetrics.density).toInt())
            // Programmatically-created Views aren't focusable by default;
            // without this the keyboard/IME events never reach the terminal.
            isFocusable = true
            isFocusableInTouchMode = true
            setBackgroundColor(Color.parseColor("#0B0F0C"))
            setTerminalViewClient(viewClient)
        }
        findViewById<FrameLayout>(R.id.terminalContainer).addView(terminalView)

        // Ensure the widget config exists so it can be edited from the terminal,
        // and backfill in-Arch helpers for rootfses installed by older versions.
        WidgetConfig.ensureDefault(this)
        if (ArchBootstrap.isReady(this)) ArchBootstrap.ensureHelpers(this)

        findViewById<Button>(R.id.kbButton).setOnClickListener { toggleKeyboard() }
        findViewById<Button>(R.id.restartButton).setOnClickListener { startSession() }
        findViewById<Button>(R.id.keyEnter).setOnClickListener { sendEnter() }
        findViewById<Button>(R.id.clearButton).setOnClickListener {
            send("\u001B[H\u001B[2J\u001B[3J")
        }
        installButton.setOnClickListener { installArch() }

        // Extra-keys row (keys a phone keyboard can't easily produce)
        val extraKeys = mapOf(
            R.id.keyEsc to "\u001B", R.id.keyTab to "\t", R.id.keyPipe to "|",
            R.id.keySlash to "/", R.id.keyHome to "\u001B[H", R.id.keyEnd to "\u001B[F",
            R.id.keyUp to "\u001B[A", R.id.keyDown to "\u001B[B",
            R.id.keyLeft to "\u001B[D", R.id.keyRight to "\u001B[C"
        )
        extraKeys.forEach { (id, seq) ->
            findViewById<Button>(id).setOnClickListener { send(seq) }
        }
        findViewById<Button>(R.id.keyCtrl).setOnClickListener { view ->
            ctrlSticky = !ctrlSticky
            (view as Button).text = if (ctrlSticky) "CTRL●" else "CTRL"
        }

        refreshInstallCard()
        startSession()
    }

    override fun onResume() {
        super.onResume()
        terminalView.requestFocus()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) session?.finishIfRunning()
    }

    // ------------------------------------------------------------------ setup

    private fun refreshInstallCard() {
        if (ArchBootstrap.isReady(this)) {
            installCard.visibility = View.GONE
            statusText.text = "Arch Linux • PRoot • ${ArchBootstrap.abi()}"
        } else {
            installCard.visibility = View.VISIBLE
            statusText.text = "Android sh — install Arch to get pacman"
            when {
                ArchBootstrap.rootfsUrl() == null ->
                    installText.text =
                        "No Arch Linux ARM build exists for ${ArchBootstrap.abi()} yet " +
                            "(x86_64 emulator). A real-phone (arm64) build installs fine."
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
        // Keep the screen (and process) alive through the long download+extract;
        // locking the phone or switching away mid-install caused truncated rootfses.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (isDestroyed) return@runOnUiThread
                    refreshInstallCard()
                    WidgetState.save(this, "Arch Linux installed.\nStarting bash…", status = "Arch Linux")
                    MothWidgetProvider.updateAll(this)
                    startSession() // restart: replaces the /system/bin/sh fallback
                }
            } catch (e: Exception) {
                runOnUiThread {
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (isDestroyed) return@runOnUiThread
                    installButton.isEnabled = true
                    Log.e("Moth", "Arch install failed", e)
                    installText.text = "Install failed: $e\nCheck your connection and storage (~3 GB free needed), then retry."
                    statusText.text = "install failed"
                }
            }
        }.apply { name = "moth-arch-install" }.start()
    }

    // ---------------------------------------------------------------- session

    /**
     * Starts a fresh shell session. With [fallbackDiagnostic] set, forces the
     * Android-sh fallback and prints the diagnostic (used when PRoot died
     * instantly, so the user sees why instead of a dead "press Enter").
     */
    private fun startSession(fallbackDiagnostic: String? = null) {
        session?.finishIfRunning()
        sessionFinished = false
        sessionStartedAt = System.currentTimeMillis()

        val spec = if (fallbackDiagnostic == null) ProotShell.interactiveSession(this) else null
        sessionIsProot = spec != null
        val newSession = if (spec != null) {
            statusText.text = "Arch Linux • PRoot • ${ArchBootstrap.abi()}"
            WidgetState.save(this, WidgetState.lines(this), status = "Arch Linux")
            TerminalSession(spec.program, spec.cwd, spec.args, spec.env, 2000, sessionClient)
        } else {
            statusText.text = "Android sh (Arch not installed yet)"
            val env = LinkedHashMap(System.getenv()).apply {
                put("TERM", "xterm-256color"); put("HOME", filesDir.absolutePath)
            }
            // Banner is printed by the shell itself (process output), not fed
            // back as stdin commands.
            fun echoLine(text: String): String =
                "echo '" + text.replace("'", "'\\''") + "'; "
            val fallbackCmd = buildString {
                if (fallbackDiagnostic != null) {
                    append(echoLine("  Moth - Arch (PRoot) exited immediately. Diagnostic:"))
                    fallbackDiagnostic.lines().take(4).forEach { append(echoLine("  $it")) }
                    append(echoLine("  Tap ↻ Restart (top bar) to try Arch again."))
                } else {
                    append(echoLine("  Moth - Arch not installed yet."))
                    append(echoLine("  Tap Download & install for real pacman/bash."))
                }
                append("exec /system/bin/sh -i")
            }
            TerminalSession(
                "/system/bin/sh", filesDir.absolutePath,
                arrayOf("sh", "-c", fallbackCmd), env.entries.map { "${it.key}=${it.value}" }.toTypedArray(),
                2000, sessionClient
            )
        }
        session = newSession
        terminalView.attachSession(newSession)
        terminalView.requestFocus()
    }

    private fun send(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        session?.write(bytes, 0, bytes.size)
    }

    /**
     * Enter key (extra-keys row or soft/physical keyboard): sends CR to a live
     * session, or restarts a finished one — the terminal library's own
     * "[Process completed - press Enter]" dead-end, handled properly.
     */
    private fun sendEnter() {
        if (sessionFinished) startSession() else send("\r")
    }

    private fun toggleKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        if (terminalView.isFocused) {
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
        } else {
            terminalView.requestFocus()
            imm.showSoftInput(terminalView, 0)
        }
    }

    /** Mirrors the current screen tail into the widget (throttled). */
    private fun saveWidgetSnapshot(changed: TerminalSession) {
        val now = System.currentTimeMillis()
        if (now - lastWidgetSaveMs < 800) return
        val emulator = changed.emulator ?: return
        val text = emulator.getSelectedText(0, 0, emulator.mColumns, emulator.mRows)
        if (text == lastWidgetText) return
        lastWidgetSaveMs = now
        lastWidgetText = text

        val tail = text.lines().filter { it.isNotBlank() }.takeLast(14).joinToString("\n")
        if (tail.isNotBlank()) {
            WidgetState.save(this, tail)
            MothWidgetProvider.updateAll(this)
        }
    }

    // ------------------------------------------------------------- Termux API

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            // Required by the Termux client contract: without this the view
            // never repaints and output stays invisible.
            terminalView.onScreenUpdated()
            saveWidgetSnapshot(changedSession)
        }

        override fun onTitleChanged(changedSession: TerminalSession) = Unit
        override fun onSessionFinished(finishedSession: TerminalSession) {
            sessionFinished = true
            val exitCode = try { finishedSession.exitStatus } catch (_: Exception) { -1 }
            val msg = "session ended (code $exitCode) — ⏎ Enter or ↻ to restart"
            statusText.text = msg
            WidgetState.save(this@TerminalActivity, WidgetState.lines(this@TerminalActivity), status = msg)
            MothWidgetProvider.updateAll(this@TerminalActivity)

            // PRoot dying within seconds of launch means it never really
            // started (exec/seccomp/bind failure). Diagnose it and drop to a
            // working sh that prints the reason, instead of a dead terminal.
            val livedMs = System.currentTimeMillis() - sessionStartedAt
            if (sessionIsProot && livedMs < 8_000) {
                Thread {
                    val diagnostic = ProotShell.diagnoseProot(this@TerminalActivity)
                    Log.e("Moth", "PRoot session died fast (code=$exitCode, ${livedMs}ms): $diagnostic")
                    runOnUiThread {
                        if (sessionFinished) startSession(diagnostic)
                    }
                }.apply { name = "moth-proot-diagnose" }.start()
            }
        }

        override fun onCopyTextToClipboard(sess: TerminalSession, text: String) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Moth terminal", text))
        }

        override fun onPasteTextFromClipboard(sess: TerminalSession) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this@TerminalActivity)?.toString()
            if (!text.isNullOrEmpty()) sess.emulator?.paste(text)
        }

        override fun onBell(sess: TerminalSession) = Unit
        override fun onColorsChanged(sess: TerminalSession) = Unit
        override fun onTerminalCursorStateChange(state: Boolean) = Unit
        // TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
        override fun getTerminalCursorStyle(): Int = 0

        override fun logError(tag: String, message: String) { Log.e(tag, message) }
        override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
        override fun logInfo(tag: String, message: String) { Log.i(tag, message) }
        override fun logDebug(tag: String, message: String) { Log.d(tag, message) }
        override fun logVerbose(tag: String, message: String) { Log.v(tag, message) }
        override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
            Log.e(tag, message, e)
        }
        override fun logStackTrace(tag: String, e: Exception) { Log.e(tag, "stack", e) }
    }

    private val viewClient = object : TerminalViewClient {
        override fun onScale(scale: Float): Float = 1f // pinch-zoom disabled in scaffold
        override fun onSingleTapUp(e: MotionEvent) = Unit
        override fun shouldBackButtonBeMappedToEscape(): Boolean = false
        override fun shouldEnforceCharBasedInput(): Boolean = false
        override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
        override fun isTerminalViewSelected(): Boolean = true
        override fun copyModeChanged(copyMode: Boolean) = Unit

        override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
            if (sessionFinished && keyCode == KeyEvent.KEYCODE_ENTER) {
                startSession()
                return true
            }
            if (ctrlSticky && keyCode != KeyEvent.KEYCODE_CTRL_LEFT && keyCode != KeyEvent.KEYCODE_CTRL_RIGHT) {
                ctrlSticky = false
                findViewById<Button>(R.id.keyCtrl).text = "CTRL"
            }
            return false
        }

        override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false
        override fun onLongPress(event: MotionEvent): Boolean = false

        override fun readControlKey(): Boolean = ctrlSticky
        override fun readAltKey(): Boolean = false
        override fun readShiftKey(): Boolean = false
        override fun readFnKey(): Boolean = false

        override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
            if (sessionFinished && (codePoint == '\n'.code || codePoint == '\r'.code)) {
                startSession()
                return true
            }
            if (ctrlSticky) {
                ctrlSticky = false
                findViewById<Button>(R.id.keyCtrl).text = "CTRL"
            }
            return false
        }

        override fun onEmulatorSet() {
            terminalView.setTerminalCursorBlinkerRate(600)
            terminalView.setTerminalCursorBlinkerState(true, true)
        }
        override fun logError(tag: String, message: String) { Log.e(tag, message) }
        override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
        override fun logInfo(tag: String, message: String) { Log.i(tag, message) }
        override fun logDebug(tag: String, message: String) { Log.d(tag, message) }
        override fun logVerbose(tag: String, message: String) { Log.v(tag, message) }
        override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
            Log.e(tag, message, e)
        }
        override fun logStackTrace(tag: String, e: Exception) { Log.e(tag, "stack", e) }
    }
}
