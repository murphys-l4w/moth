package dev.moth

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.termux.view.TerminalView
import dev.moth.widget.MothWidgetProvider
import dev.moth.widget.WidgetConfig

/**
 * The widget-tap surface: a translucent bottom-card terminal with the soft
 * keyboard already up — typing into your running Arch session without
 * switching to the full-screen app. Back / ✕ / tapping the backdrop
 * dismisses it; the shared session in [MothSession] keeps running.
 * ⛶ Full opens the full-screen terminal (same session).
 */
class MiniTerminalActivity : Activity() {

    private lateinit var terminalView: TerminalView
    private lateinit var miniStatus: TextView
    private lateinit var ctrlButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MothSession.init(this)
        if (dev.moth.arch.ArchBootstrap.isWaydroid()) title = "Moth — mini terminal"
        setContentView(R.layout.activity_mini)

        miniStatus = findViewById(R.id.miniStatus)
        ctrlButton = findViewById<Button>(R.id.miniKeyCtrl)

        // Frosted glass: real backdrop blur behind this translucent window
        // (Android 12+; silently a no-op on devices that don't support it),
        // plus the card tinted from the shared widget config. No IME padding
        // here: adjustResize shrinks the window and the card (match_parent
        // height in a FrameLayout) automatically fills whatever space the
        // keyboard leaves — still a distinct box, just a bigger one.
        val cfg = WidgetConfig.load(this)
        if (cfg.frostEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.setBackgroundBlurRadius(56)
            val lp = window.attributes
            lp.blurBehindRadius = 56
            lp.flags = lp.flags or android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            window.attributes = lp
        }
        val card = findViewById<LinearLayout>(R.id.miniCard)
        ((card.background as? GradientDrawable)?.mutate() as? GradientDrawable)?.apply {
            val alpha = if (cfg.frostEnabled) (cfg.frostOpacity * 255).toInt() else 255
            setColor((alpha shl 24) or (cfg.bg and 0xFFFFFF))
            cornerRadius = cfg.cornerRadiusDp * resources.displayMetrics.density
        }

        terminalView = TerminalView(this, null).apply {
            setTextSize((MothSettings.terminalFontDp * resources.displayMetrics.density).toInt())
            isFocusable = true
            isFocusableInTouchMode = true
            setBackgroundColor(cfg.bg)
            setTerminalViewClient(MothSession.viewClient)
        }
        findViewById<FrameLayout>(R.id.miniTerminalContainer).addView(terminalView)

        MothSession.stateListener = { refreshUi() }
        // This mini surface belongs to the widget instance that opened it:
        // show that widget's own tab/session (extra from the provider).
        val slot = intent.getIntExtra(MothWidgetProvider.EXTRA_SLOT, MothSession.activeSlot)
        MothSession.stateListener = { refreshUi() }
        MothSession.attachView(terminalView, slot)
        refreshUi()
        dev.moth.arch.ProotShell.runWidgetContentIfStale(this, slot, 60_000)

        findViewById<View>(R.id.miniExtraKeysRow).visibility =
            if (MothSettings.showExtraKeys) View.VISIBLE else View.GONE
        findViewById<Button>(R.id.miniTabsButton).setOnClickListener { showTabsDialog() }
        findViewById<Button>(R.id.miniSettingsButton).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Swipe gestures (Settings → gestures): passive listener — records
        // the swipe, never consumes the touch (terminal keeps handling it).
        // ACTION_DOWN also (re)requests focus+IME: after an OpenCode lag
        // stall the connection may have dropped; a touch must always revive it.
        var downY = 0f
        terminalView.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downY = event.y
                    terminalView.requestFocus()
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            when (event.action) {
                android.view.MotionEvent.ACTION_UP -> {
                    val dy = event.y - downY
                    val threshold = 110 * resources.displayMetrics.density
                    if (dy < -threshold && MothSettings.miniSwipeUp == "full") {
                        startActivity(
                            Intent(this, TerminalActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            }
                        )
                        finish()
                    } else if (dy > threshold && MothSettings.miniSwipeDown == "dismiss") {
                        finish()
                    }
                }
            }
            false
        }

        // Buttons must not steal focus from the terminal (see TerminalActivity).
        fun unfocusButtons(v: View) {
            if (v is Button) v.isFocusable = false
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) unfocusButtons(v.getChildAt(i))
        }
        unfocusButtons(findViewById<View>(R.id.miniRoot))

        findViewById<View>(R.id.miniSpacer).setOnClickListener { finish() }
        findViewById<Button>(R.id.miniCloseButton).setOnClickListener { finish() }
        findViewById<Button>(R.id.miniFullButton).setOnClickListener {
            startActivity(
                Intent(this, TerminalActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
            )
            finish()
        }
        findViewById<Button>(R.id.miniKeyEnter).setOnClickListener { MothSession.sendEnter() }
        ctrlButton.setOnClickListener {
            MothSession.ctrlSticky = !MothSession.ctrlSticky
            refreshUi()
        }
        val extraKeys = mapOf(
            R.id.miniKeyEsc to "\u001B", R.id.miniKeyTab to "\t",
            R.id.miniKeyPipe to "|", R.id.miniKeySlash to "/",
            R.id.miniKeyUp to "\u001B[A", R.id.miniKeyDown to "\u001B[B",
            R.id.miniKeyLeft to "\u001B[D", R.id.miniKeyRight to "\u001B[C"
        )
        extraKeys.forEach { (id, seq) ->
            findViewById<Button>(id).setOnClickListener { MothSession.send(seq) }
        }

        requestKeyboard()
    }

    /**
     * Brings the keyboard up reliably: the mini window resizes when the IME
     * opens, which invalidates early focus/show calls (OpenCode's lag makes
     * this worse). So: size explicitly after attach, then retry focus+IME
     * a couple of times across the resize. Tap fallback remains the card's
     * own touch listener (focus on touch down).
     */
    private fun requestKeyboard() {
        terminalView.post {
            terminalView.requestFocus()
        }
        terminalView.postDelayed({
            resizeTerminalToContainer()
            terminalView.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(terminalView, InputMethodManager.SHOW_FORCED)
        }, 120)
        terminalView.postDelayed({
            resizeTerminalToContainer()
            if (!terminalView.hasFocus()) terminalView.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(terminalView, InputMethodManager.SHOW_FORCED)
        }, 450)
    }

    /** Pushes the container's measured size into the session (TUI apps need correct cols/rows). */
    private fun resizeTerminalToContainer() {
        try {
            val container = findViewById<FrameLayout>(R.id.miniTerminalContainer)
            if (container.width > 0 && container.height > 0) {
                terminalView.updateSize()
                MothSession.session?.updateSize(
                    terminalView.mEmulator?.mColumns ?: 80,
                    terminalView.mEmulator?.mRows ?: 24
                )
            }
        } catch (_: Exception) { }
    }

    override fun onResume() {
        super.onResume()
        MothSession.stateListener = { refreshUi() }
        if (MothSession.view() !== terminalView) {
            MothSession.attachView(terminalView)
        }
        refreshUi()
        requestKeyboard()
    }

    override fun onDestroy() {
        super.onDestroy()
        MothSession.detachView(terminalView)
        // Note: session intentionally NOT finished — it keeps running.
    }

    /** Switch this mini surface to another widget's tab/session. */
    private fun showTabsDialog() {
        val known = MothSession.knownSlots()
        val labels = known.map { slot ->
            val marker = if (slot == MothSession.activeSlot) "● " else ""
            val cfg = dev.moth.widget.WidgetConfig.loadForSlot(this, slot)
            "$marker tab ${slot + 1} · ${cfg.title.take(18)}"
        }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("terminal tabs")
            .setItems(labels) { _, which ->
                MothSession.switchTo(known[which])
                refreshUi()
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun refreshUi() {
        miniStatus.text = MothSession.lastStatus
        ctrlButton.text = if (MothSession.ctrlSticky) "CTRL●" else "CTRL"
    }
}
