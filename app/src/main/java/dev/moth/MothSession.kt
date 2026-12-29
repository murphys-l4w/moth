package dev.moth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.core.content.ContextCompat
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
 * Owns the interactive shell sessions, shared by every terminal surface:
 * the full-screen [TerminalActivity] (with its tab strip) and each
 * home-screen widget's mini terminal ([MiniTerminalActivity]).
 *
 * Multi-tab model: every slot (0 = main, 1..7 = extra widgets/tabs) has its
 * OWN shell session, snapshot state and finish/diagnostic handling. The
 * active slot is whichever surface the user is looking at; widget instances
 * map to slots in MothWidgetProvider, so two widgets can show two different
 * live shells (or two different store packs) at once.
 *
 * A tiny foreground service keeps the process (and shells) alive against
 * aggressive OEM battery management (notably Samsung One UI sleeping-apps),
 * which otherwise freezes the live widget.
 */
object MothSession {

    /** Per-tab session state. Public because [state] exposes it. */
    class SlotState {
        var session: TerminalSession? = null
        var finished = true
        var isProot = false
        var startedAt = 0L
        var status = "Arch Linux"
        var lastSaveMs = 0L
        var lastText = ""
    }

    private var appCtx: Context? = null
    private val slots = mutableMapOf<Int, SlotState>()

    @Volatile
    var activeSlot = 0
        private set

    var ctrlSticky = false

    /** Display status of the ACTIVE slot (activities render this). */
    val lastStatus: String
        get() = slots[activeSlot]?.status ?: "Arch Linux"

    val session: TerminalSession?
        get() = slots[activeSlot]?.session

    val finished: Boolean
        get() = slots[activeSlot]?.finished ?: true

    /** Invoked (main thread) whenever status/ctrl/active-slot state changes. */
    var stateListener: (() -> Unit)? = null

    private var viewRef = WeakReference<TerminalView>(null)
    private val main = Handler(Looper.getMainLooper())

    fun init(context: Context) {
        if (appCtx == null) appCtx = context.applicationContext
        MothSettings.init(context)
    }

    fun view(): TerminalView? = viewRef.get()

    fun state(slot: Int): SlotState = slots.getOrPut(slot) { SlotState() }

    /** Slots that have (or have had) a session/state — for tab strips/dialogs. */
    fun knownSlots(): List<Int> = (listOf(0) + slots.keys).distinct().sorted()

    fun hasLiveSession(slot: Int): Boolean {
        val st = slots[slot] ?: return false
        return st.session != null && !st.finished
    }

    /** Attaches a TerminalView (from whichever activity is visible) to [slot]'s session. */
    fun attachView(view: TerminalView, slot: Int = activeSlot) {
        init(view.context)
        activeSlot = slot
        viewRef = WeakReference(view)
        val s = ensureSession(slot)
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
     * Returns slot's live session, creating one if needed (or if [force], or
     * when [fallbackDiagnostic] is set — used after a fast PRoot death).
     */
    fun ensureSession(
        slot: Int = activeSlot,
        force: Boolean = false,
        fallbackDiagnostic: String? = null
    ): TerminalSession {
        val ctx = appCtx ?: throw IllegalStateException("MothSession.init() not called")
        val st = state(slot)
        val existing = st.session
        if (!force && fallbackDiagnostic == null && existing != null && !st.finished) {
            if (slot == activeSlot) view()?.attachSession(existing)
            return existing
        }
        if (existing != null && !st.finished) {
            killSessionProcess(existing)
        }

        st.finished = false
        st.startedAt = System.currentTimeMillis()
        activeSlot = slot

        val spec = if (fallbackDiagnostic == null) ProotShell.interactiveSession(ctx, slot) else null
        st.isProot = spec != null

        val newSession = if (spec != null) {
            st.status = "Arch Linux • PRoot"
            TerminalSession(spec.program, spec.cwd, spec.args, spec.env, 2000, sessionClient)
        } else {
            st.status = if (fallbackDiagnostic != null) "Android sh — PRoot diagnostic below"
                else "Android sh (Arch not installed yet)"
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

        st.session = newSession
        if (slot == activeSlot) view()?.attachSession(newSession)
        ensureService(ctx)
        notifyState()
        return newSession
    }

    /** Switches the active tab to [slot] (creating its session on the visible view). */
    fun switchTo(slot: Int) {
        activeSlot = slot
        val s = ensureSession(slot)
        view()?.let {
            it.attachSession(s)
            // Post the focus request: a direct call races the framework's
            // initial-focus assignment (which lands on the first header
            // button — gear — so a later Enter would "click" it).
            it.post { it.requestFocus() }
        }
        notifyState()
    }

    /** Closes a tab: kills its session, clears its widget state + config overlay. */
    fun closeSlot(slot: Int) {
        val ctx = appCtx ?: return
        val st = state(slot)
        val victim = st.session
        st.session = null // null first: the late finish callback must be ignored
        st.finished = true
        // End the persistent tmux session too (its own short proot client
        // talks to the server over the socket, independent of the victim).
        if (ArchBootstrap.tmuxAvailable(ctx)) {
            Thread {
                ProotShell.runInArch(ctx, "tmux kill-session -t moth-$slot 2>/dev/null; true", 30)
            }.apply { isDaemon = true }.start()
        }
        if (victim != null) killSessionProcess(victim)
        WidgetState.clearSlot(ctx, slot)
        dev.moth.widget.WidgetConfig.clearOverlay(ctx, slot)
        if (slot == activeSlot) {
            activeSlot = 0
            val s = ensureSession(0)
            view()?.attachSession(s)
        }
        notifyState()
    }

    private fun killSessionProcess(session: TerminalSession) {
        // Kill the process group too: SIGKILL to PRoot alone orphans the
        // traced bash (it keeps running, untraced, on a dead PTY).
        try {
            val pid = session.pid
            if (pid > 0) Os.kill(-pid, OsConstants.SIGKILL)
        } catch (_: Exception) { /* not a group leader — finishIfRunning below still applies */
        }
        session.finishIfRunning()
    }

    fun restart() {
        ensureSession(activeSlot, force = true)
        view()?.let { v -> v.post { v.requestFocus() } }
    }

    fun send(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        session?.write(bytes, 0, bytes.size)
    }

    /** Enter: CR to a live session, restart a finished one. */
    fun sendEnter() {
        if (finished) restart() else send("\r")
    }

    private fun setStatus(slot: Int, status: String) {
        state(slot).status = status
        if (slot == activeSlot) notifyState()
    }

    private fun notifyState() {
        stateListener?.invoke()
    }

    /** Keeps the process (and shells) alive against OEM battery killers (One UI sleeping apps). */
    private fun ensureService(ctx: Context) {
        try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, MothSessionService::class.java))
        } catch (t: Throwable) {
            Log.w("Moth", "could not start session service", t)
        }
    }

    /**
     * Self-healing pass (called on service start + every 3 min by the
     * watchdog): revives any slot whose session died while tmux kept the
     * shell, reruns widget content commands, and force-pushes fresh
     * widget state. This is what makes the live widget recover on One UI
     * even when the process was killed and battery is unrestricted.
     */
    fun healWidgets() {
        val ctx = appCtx ?: return
        try {
            if (!ArchBootstrap.isReady(ctx)) return
            // 1) Revive sessions for slots that have widget state or a
            //    persistent tmux session (cheap: ensureSession reattaches).
            val candidateSlots = knownSlots().toMutableSet()
            // Widgets placed on the home screen imply live slots too.
            try {
                val manager = android.appwidget.AppWidgetManager.getInstance(ctx)
                val ids = manager.getAppWidgetIds(
                    android.content.ComponentName(ctx, MothWidgetProvider::class.java)
                )
                ids.forEach { candidateSlots.add(MothWidgetProvider.slotFor(ctx, it)) }
            } catch (_: Exception) { }
            for (slot in candidateSlots) {
                val st = state(slot)
                if (st.session == null || st.finished) {
                    // ensureSession switches activeSlot to [slot]; restore
                    // the visible tab afterwards so the UI doesn't jump.
                    val previousActive = activeSlot
                    ensureSession(slot) // tmux new-session -A reattaches or recreates
                    if (slot != previousActive) {
                        activeSlot = previousActive
                        // Re-attach the visible view to the restored active tab.
                        slots[previousActive]?.session?.let { view()?.attachSession(it) }
                    }
                }
            }
            // 2) Refresh content-command widgets (per slot) — but never
            //    while that slot is inside a TUI (OpenCode…): clobbering
            //    its widget body with shell output is exactly the bug
            //    where the widget "goes stale" the moment OpenCode opens.
            for (slot in candidateSlots) {
                if (isAtShellPrompt(slot)) {
                    ProotShell.runWidgetContentIfStale(ctx, slot, 60_000)
                }
            }
            // 3) Always push fresh state to every placed widget.
            MothWidgetProvider.updateAll(ctx)
        } catch (t: Throwable) {
            Log.w("Moth", "healWidgets failed", t)
        }
    }

    fun slotOf(session: TerminalSession): Int? =
        slots.entries.firstOrNull { it.value.session === session }?.key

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

    /** Mirrors a slot's screen tail into widget state (throttled, per slot). */
    private fun saveWidgetSnapshot(slot: Int, changed: TerminalSession) {
        val ctx = appCtx ?: return
        val st = state(slot)
        val now = System.currentTimeMillis()
        if (now - st.lastSaveMs < 800) return
        val emulator = changed.emulator ?: return
        // Full-screen TUI apps (OpenCode, vim…) render on the alternate
        // screen: a plain-text snapshot is meaningless there (and freezes
        // whatever stale shell text we had). Snapshot only main-screen
        // content; the widget keeps the last shell tail while a TUI runs.
        if (emulator.isAlternateBufferActive) return
        val text = emulator.getSelectedText(0, 0, emulator.mColumns, emulator.mRows)
        if (text == st.lastText) return
        st.lastSaveMs = now
        st.lastText = text

        val tail = text.lines().filter { it.isNotBlank() }.takeLast(14).joinToString("\n")
        if (tail.isNotBlank()) {
            WidgetState.save(ctx, slot, tail)
            MothWidgetProvider.updateAll(ctx)
        }
    }

    /** True when [slot]'s terminal is at a shell prompt (not inside a TUI). */
    fun isAtShellPrompt(slot: Int): Boolean {
        val emulator = slots[slot]?.session?.emulator ?: return true // no session yet: safe to heal
        if (emulator.isAlternateBufferActive) return false
        val surface = emulator.getSelectedText(
            0, maxOf(0, emulator.mRows - 4), emulator.mColumns, emulator.mRows
        )
        return surface.contains("$ ") || surface.contains("# ") || surface.contains("> ")
    }

    /** Re-reads cursor style pref into every live emulator (Settings change). */
    fun refreshCursorStyle() {
        slots.values.forEach {
            try { it.session?.emulator?.setCursorStyle() } catch (_: Exception) { }
        }
    }

    /**
     * Applies the current theme preset's fg/bg/cursor to every live emulator
     * palette (and the visible view background).
     */
    fun applyThemeToEmulator() {
        val ctx = appCtx ?: return
        try {
            val theme = MothSettings.theme(ctx)
            for (st in slots.values) {
                val emulator = st.session?.emulator ?: continue
                emulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND] = theme.fg
                emulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = theme.bg
                emulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] = theme.fg
                emulator.setCursorStyle()
            }
            view()?.setBackgroundColor(theme.bg)
        } catch (_: Exception) { /* theme is cosmetic; never break the session for it */
        }
    }

    // ------------------------------------------------------------- Termux API

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            // Required by the Termux client contract: without this the view
            // never repaints and output stays invisible.
            if (slotOf(changedSession) == activeSlot) view()?.onScreenUpdated()
            val slot = slotOf(changedSession) ?: return
            saveWidgetSnapshot(slot, changedSession)
        }

        override fun onTitleChanged(changedSession: TerminalSession) = Unit

        override fun onSessionFinished(finishedSession: TerminalSession) {
            // Ignore finishes of replaced sessions: intentional restarts and
            // tab closes kill the old session, whose late callback must not
            // clobber the new session's state (the stale
            // "session ended (code -9)" widget bug).
            val slot = slotOf(finishedSession) ?: return
            val st = state(slot)
            if (finishedSession !== st.session) return
            st.finished = true
            val ctx = appCtx ?: return
            val exitCode = try { finishedSession.exitStatus } catch (_: Exception) { -1 }
            val msg = "ended (code $exitCode) — ↻ restart"
            setStatus(slot, msg)
            WidgetState.save(ctx, slot, WidgetState.lines(ctx, slot), status = msg)
            MothWidgetProvider.updateAll(ctx)

            // PRoot dying within seconds means it never really started
            // (exec/seccomp/bind failure). Diagnose and drop to a working
            // sh that prints the reason instead of a dead terminal — but
            // only auto-fallback the tab the user is looking at.
            val livedMs = System.currentTimeMillis() - st.startedAt
            if (st.isProot && livedMs < 8_000 && slot == activeSlot) {
                WidgetState.saveRecovery(
                    ctx,
                    "Tab ${slot + 1} session ended unexpectedly (code $exitCode). " +
                        "Tap ↻ to restart it — your Arch files are untouched."
                )
                Thread {
                    val diagnostic = ProotShell.diagnoseProot(ctx)
                    Log.e("Moth", "PRoot session died fast (code=$exitCode, ${livedMs}ms): $diagnostic")
                    main.post {
                        val nowState = state(slot)
                        if (nowState.finished && nowState.session === finishedSession) {
                            ensureSession(slot, fallbackDiagnostic = diagnostic)
                        }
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

/**
 * Keeps the app process (and its shell sessions) important to the system so
 * OEM battery management (Samsung One UI sleeping/deep-sleeping apps) is far
 * less likely to freeze the live widget. Started on first session creation;
 * lives until the process dies.
 */
class MothSessionService : Service() {

    private val watchdog = Handler(Looper.getMainLooper())

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            try {
                MothSession.healWidgets()
            } catch (t: Throwable) {
                Log.w("Moth", "widget healing tick failed", t)
            }
            watchdog.postDelayed(this, 180_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        MothSettings.init(this)
        MothSession.init(this)
        watchdog.postDelayed(watchdogRunnable, 180_000)
        val channelId = "moth_session"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(
                NotificationChannel(channelId, "Terminal session", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
            .setContentTitle("Moth terminal running")
            .setContentText("Your Arch session stays alive in the background")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()
        try {
            startForeground(42, notification)
        } catch (t: Throwable) {
            // A failed FGS must never take the app down with it (it runs on
            // the main thread — an uncaught throw here crash-loops the app).
            Log.w("Moth", "startForeground failed; session service disabled", t)
            stopSelf()
            return
        }
        // Process (re)started (fresh boot, or restarted after OEM kill):
        // resurrect sessions and push fresh widget state immediately.
        Thread {
            try {
                MothSession.healWidgets()
            } catch (t: Throwable) {
                Log.w("Moth", "initial heal failed", t)
            }
        }.apply { name = "moth-heal-start" }.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        watchdog.removeCallbacks(watchdogRunnable)
        super.onDestroy()
    }
}
