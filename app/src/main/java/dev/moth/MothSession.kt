package dev.moth

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.moth.arch.ArchBootstrap
import dev.moth.arch.ProotShell
import dev.moth.widget.MothWidgetProvider
import dev.moth.widget.WidgetState
import java.lang.ref.WeakReference

/**
 * Owns the single interactive shell session shared by every terminal surface:
 * the full-screen [TerminalActivity] and the widget's mini terminal
 * ([MiniTerminalActivity]). Activities attach their TerminalView here; the
 * session (and its shell process) outlives individual activities, so going
 * back to the home screen never kills your shell, and the widget-tap mini
 * terminal shows exactly the same session.
 *
 * Session-death handling: if PRoot dies within seconds of launch, we run a
 * diagnostic and fall back to a working Android sh that prints the reason,
 * instead of stranding the user at the terminal library's
 * "[Process completed - press Enter]" dead-end. Enter (extra key, soft or
 * hardware keyboard) on a finished session restarts it.
 */
object MothSession {

    private var appCtx: Context? = null

    @Volatile
    var session: TerminalSession? = null
        private set

    @Volatile
    var finished = true
        private set

    private var isProot = false
    private var startedAt = 0L

    var ctrlSticky = false

    /** Human-readable state shown in the host activity's status line. */
    var lastStatus = "Arch Linux"
        private set

    /** Invoked (main thread) whenever status/ctrl state changes. */
    var stateListener: (() -> Unit)? = null

    private var viewRef = WeakReference<TerminalView>(null)
    private var lastSaveMs = 0L
    private var lastText = ""

    private val main = Handler(Looper.getMainLooper())

    fun init(context: Context) {
        if (appCtx == null) appCtx = context.applicationContext
        MothSettings.init(context)
    }

    fun view(): TerminalView? = viewRef.get()

    /** Attaches a TerminalView (from whichever activity is visible) to the session. */
    fun attachView(view: TerminalView) {
        init(view.context)
        viewRef = WeakReference(view)
        val s = ensureSession()
        view.attachSession(s)
        notifyState()
    }

    fun detachView(view: TerminalView) {
        if (viewRef.get() === view) {
            viewRef.clear()
            stateListener = null
        }
    }

    /**
     * Returns the live session, creating one if needed (or if [force], or when
     * [fallbackDiagnostic] is set — used after a fast PRoot death).
     */
    fun ensureSession(force: Boolean = false, fallbackDiagnostic: String? = null): TerminalSession {
        val ctx = appCtx ?: throw IllegalStateException("MothSession.init() not called")
        val existing = session
        if (!force && fallbackDiagnostic == null && existing != null && !finished) return existing
        if (existing != null && !finished) {
            // Kill the process group too: SIGKILL to PRoot alone orphans the
            // traced bash (it keeps running, untraced, on a dead PTY).
            try {
                val pid = existing.pid
                if (pid > 0) Os.kill(-pid, OsConstants.SIGKILL)
            } catch (_: Exception) { /* not a group leader — finishIfRunning below still applies */
            }
            existing.finishIfRunning()
        }

        finished = false
        startedAt = System.currentTimeMillis()

        val spec = if (fallbackDiagnostic == null) ProotShell.interactiveSession(ctx) else null
        isProot = spec != null

        val newSession = if (spec != null) {
            setStatus("Arch Linux • PRoot")
            TerminalSession(spec.program, spec.cwd, spec.args, spec.env, 2000, sessionClient)
        } else {
            setStatus(
                if (fallbackDiagnostic != null) "Android sh — PRoot diagnostic below"
                else "Android sh (Arch not installed yet)"
            )
            val env = LinkedHashMap(System.getenv()).apply {
                put("TERM", "xterm-256color"); put("HOME", ctx.filesDir.absolutePath)
            }
            TerminalSession(
                "/system/bin/sh", ctx.filesDir.absolutePath,
                arrayOf("sh", "-c", fallbackCommand(fallbackDiagnostic)),
                env.entries.map { "${it.key}=${it.value}" }.toTypedArray(),
                2000, sessionClient
            )
        }

        session = newSession
        view()?.attachSession(newSession)
        notifyState()
        return newSession
    }

    fun restart() {
        ensureSession(force = true)
        view()?.requestFocus()
    }

    /** Re-reads cursor style pref into the live emulator (Settings change). */
    fun refreshCursorStyle() {
        try { session?.emulator?.setCursorStyle() } catch (_: Exception) {}
    }

    /**
     * Applies the current theme preset's fg/bg/cursor to the live emulator
     * palette (and the view background). Needed e.g. for the White theme,
     * where the library's default white-on-black palette would vanish.
     */
    fun applyThemeToEmulator() {
        val ctx = appCtx ?: return
        try {
            val theme = MothSettings.theme(ctx)
            val emulator = session?.emulator ?: return
            emulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND] = theme.fg
            emulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = theme.bg
            emulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] = theme.fg
            emulator.setCursorStyle()
            view()?.setBackgroundColor(theme.bg)
        } catch (_: Exception) { /* theme is cosmetic; never break the session for it */
        }
    }

    fun send(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        session?.write(bytes, 0, bytes.size)
    }

    /** Enter: CR to a live session, restart a finished one. */
    fun sendEnter() {
        if (finished) restart() else send("\r")
    }

    private fun setStatus(status: String) {
        lastStatus = status
        notifyState()
    }

    private fun notifyState() {
        stateListener?.invoke()
    }

    private fun fallbackCommand(diagnostic: String?): String {
        fun echoLine(text: String): String =
            "echo '" + text.replace("'", "'\\''") + "'; "
        return buildString {
            if (diagnostic != null) {
                append(echoLine("  Moth - Arch (PRoot) exited immediately. Diagnostic:"))
                diagnostic.lines().take(4).forEach { append(echoLine("  $it")) }
                append(echoLine("  Tap ↻ Restart (top bar) to try Arch again."))
            } else {
                append(echoLine("  Moth - Arch not installed yet."))
                append(echoLine("  Tap Download & install for real pacman/bash."))
            }
            append("exec /system/bin/sh -i")
        }
    }

    /** Mirrors the current screen tail into the widget (throttled). */
    private fun saveWidgetSnapshot(changed: TerminalSession) {
        val ctx = appCtx ?: return
        val now = System.currentTimeMillis()
        if (now - lastSaveMs < 800) return
        val emulator = changed.emulator ?: return
        val text = emulator.getSelectedText(0, 0, emulator.mColumns, emulator.mRows)
        if (text == lastText) return
        lastSaveMs = now
        lastText = text

        val tail = text.lines().filter { it.isNotBlank() }.takeLast(14).joinToString("\n")
        if (tail.isNotBlank()) {
            WidgetState.save(ctx, tail)
            MothWidgetProvider.updateAll(ctx)
        }
    }

    // ------------------------------------------------------------- Termux API

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            // Required by the Termux client contract: without this the view
            // never repaints and output stays invisible.
            view()?.onScreenUpdated()
            saveWidgetSnapshot(changedSession)
        }

        override fun onTitleChanged(changedSession: TerminalSession) = Unit

        override fun onSessionFinished(finishedSession: TerminalSession) {
            // Ignore finishes of replaced sessions: an intentional restart
            // SIGKILLs the old session, and its late callback must not
            // clobber the new session's status/state (stale "session ended
            // (code -9)" stuck on the widget while the new shell runs fine).
            if (finishedSession !== session) return
            finished = true
            val ctx = appCtx ?: return
            val exitCode = try { finishedSession.exitStatus } catch (_: Exception) { -1 }
            val msg = "ended (code $exitCode) — ↻ restart"
            setStatus(msg)
            WidgetState.save(ctx, WidgetState.lines(ctx), status = msg)
            MothWidgetProvider.updateAll(ctx)

            // PRoot dying within seconds means it never really started
            // (exec/seccomp/bind failure). Diagnose and drop to a working
            // sh that prints the reason instead of a dead terminal.
            val livedMs = System.currentTimeMillis() - startedAt
            if (isProot && livedMs < 8_000) {
                Thread {
                    val diagnostic = ProotShell.diagnoseProot(ctx)
                    Log.e("Moth", "PRoot session died fast (code=$exitCode, ${livedMs}ms): $diagnostic")
                    main.post {
                        if (finished) ensureSession(fallbackDiagnostic = diagnostic)
                    }
                }.apply { name = "moth-proot-diagnose" }.start()
            }
        }

        override fun onCopyTextToClipboard(sess: TerminalSession, text: String) {
            val ctx = appCtx ?: return
            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Moth terminal", text))
        }

        override fun onPasteTextFromClipboard(sess: TerminalSession) {
            val ctx = appCtx ?: return
            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(ctx)?.toString()
            if (!text.isNullOrEmpty()) sess.emulator?.paste(text)
        }

        override fun onBell(sess: TerminalSession) = Unit
        override fun onColorsChanged(sess: TerminalSession) = Unit
        override fun onTerminalCursorStateChange(state: Boolean) = Unit

        // 0=block, 1=underline, 2=bar — from Settings (default block).
        override fun getTerminalCursorStyle(): Int =
            try { MothSettings.cursorStyle } catch (_: Exception) { 0 }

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

    val viewClient = object : TerminalViewClient {
        override fun onScale(scale: Float): Float = 1f // pinch-zoom disabled
        override fun onSingleTapUp(e: MotionEvent) = Unit
        override fun shouldBackButtonBeMappedToEscape(): Boolean = false
        // Suggestions ON = normal IME behaviour; OFF = char-based input
        // (visible-password variation, no suggestions/glide/dictation).
        override fun shouldEnforceCharBasedInput(): Boolean =
            try { !MothSettings.keyboardSuggestions } catch (_: Exception) { false }
        override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
        override fun isTerminalViewSelected(): Boolean = true
        override fun copyModeChanged(copyMode: Boolean) = Unit

        override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
            if (finished && keyCode == KeyEvent.KEYCODE_ENTER) {
                restart()
                return true
            }
            if (ctrlSticky && keyCode != KeyEvent.KEYCODE_CTRL_LEFT && keyCode != KeyEvent.KEYCODE_CTRL_RIGHT) {
                ctrlSticky = false
                notifyState()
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
            if (finished && (codePoint == '\n'.code || codePoint == '\r'.code)) {
                restart()
                return true
            }
            if (ctrlSticky) {
                ctrlSticky = false
                notifyState()
            }
            return false
        }

        override fun onEmulatorSet() {
            view()?.apply {
                setTerminalCursorBlinkerRate(600)
                setTerminalCursorBlinkerState(true, true)
            }
            applyThemeToEmulator()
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
