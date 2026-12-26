package dev.moth

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.termux.view.TerminalView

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
        setContentView(R.layout.activity_mini)

        miniStatus = findViewById(R.id.miniStatus)
        ctrlButton = findViewById<Button>(R.id.miniKeyCtrl)

        // Lift the card above the soft keyboard (window resizes via
        // adjustResize; this also pads for OEMs that overlay the IME).
        val root = findViewById<View>(R.id.miniRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.setPadding(0, 0, 0, ime)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        terminalView = TerminalView(this, null).apply {
            setTextSize((13 * resources.displayMetrics.density).toInt())
            isFocusable = true
            isFocusableInTouchMode = true
            setBackgroundColor(Color.parseColor("#0B0F0C"))
            setTerminalViewClient(MothSession.viewClient)
        }
        findViewById<FrameLayout>(R.id.miniTerminalContainer).addView(terminalView)

        MothSession.stateListener = { refreshUi() }
        MothSession.attachView(terminalView)
        refreshUi()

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

        // Keyboard up immediately: this surface exists to type.
        terminalView.requestFocus()
        terminalView.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    override fun onResume() {
        super.onResume()
        MothSession.stateListener = { refreshUi() }
        if (MothSession.view() !== terminalView) {
            MothSession.attachView(terminalView)
        }
        refreshUi()
        terminalView.requestFocus()
    }

    override fun onDestroy() {
        super.onDestroy()
        MothSession.detachView(terminalView)
        // Note: session intentionally NOT finished — it keeps running.
    }

    private fun refreshUi() {
        miniStatus.text = MothSession.lastStatus
        ctrlButton.text = if (MothSession.ctrlSticky) "CTRL●" else "CTRL"
    }
}
