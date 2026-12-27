package dev.moth

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.moth.arch.ArchBootstrap
import dev.moth.update.UpdateManager
import dev.moth.widget.WidgetState
import java.io.File

/**
 * Settings home, in the Omalauncher style: lowercase monospace title,
 * dark rounded cards with grey subtitles, chevrons. Every row does
 * something real in Moth (adapted — Moth is a widget+terminal, not a
 * launcher, so pages/connected-devices rows become surfaces/linux here).
 */
class SettingsActivity : Activity() {

    private lateinit var theme: MothSettings.Theme
    private var updatesSubtitle: TextView? = null
    private var linuxSubtitle: TextView? = null
    private var agentsSubtitle: TextView? = null
    private var permissionsSubtitle: TextView? = null
    private var gesturesSubtitle: TextView? = null
    private var pendingUpdate: UpdateManager.Update? = null
    private var updateInFlight = false
    private var rootLayout: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MothSettings.init(this)
        MothSession.init(this)
        theme = MothSettings.theme(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            rootLayout = this
            setBackgroundColor(theme.bg)
            setPadding(SettingsUi.dp(this@SettingsActivity, 16), SettingsUi.dp(this@SettingsActivity, 20),
                SettingsUi.dp(this@SettingsActivity, 16), SettingsUi.dp(this@SettingsActivity, 20))
        }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        // Header: "settings" + ✕
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, SettingsUi.dp(this@SettingsActivity, 10))
        }
        header.addView(SettingsUi.text(this, "settings", 28f, theme.dim).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(SettingsUi.text(this, "✕", 22f, theme.fg).apply {
            setPadding(SettingsUi.dp(this@SettingsActivity, 12), 0, SettingsUi.dp(this@SettingsActivity, 4), 0)
            setOnClickListener { finish() }
        })
        root.addView(header)

        // System updates
        val (updatesRow, updatesSub) = SettingsUi.rowCard(this, theme, "system updates", "checking…")
        updatesSubtitle = updatesSub
        updatesRow.setOnClickListener { onUpdatesTap() }
        root.addView(updatesRow)

        // Style
        val (styleRow, styleSub) = SettingsUi.rowCard(this, theme, "style", theme.name)
        styleRow.setOnClickListener {
            startActivity(Intent(this, StyleActivity::class.java))
        }
        root.addView(styleRow)
        styleSub.tag = "styleSub"

        // Store (community widgets from GitHub catalogs)
        val (storeRow, _) = SettingsUi.rowCard(this, theme, "store", "widget packs from GitHub · by linux users")
        storeRow.setOnClickListener {
            startActivity(Intent(this, StoreActivity::class.java))
        }
        root.addView(storeRow)

        // Linux
        val (linuxRow, linuxSub) = SettingsUi.rowCard(this, theme, "linux", linuxSubtitleText())
        linuxSubtitle = linuxSub
        linuxRow.setOnClickListener { showLinuxDialog() }
        root.addView(linuxRow)

        // Coding agents
        val (agentsRow, agentsSub) = SettingsUi.rowCard(this, theme, "coding agents", agentsSubtitleText())
        agentsSubtitle = agentsSub
        agentsRow.setOnClickListener { showAgentsDialog() }
        root.addView(agentsRow)

        // Packages
        val (packagesRow, _) = SettingsUi.rowCard(this, theme, "packages", "install Linux apps and tools with pacman")
        packagesRow.setOnClickListener { showPackagesDialog() }
        root.addView(packagesRow)

        // Apps (Android app drawer with search)
        val (appsRow, _) = SettingsUi.rowCard(this, theme, "apps", "search & open all Android apps")
        appsRow.setOnClickListener {
            startActivity(Intent(this, AppsActivity::class.java))
        }
        root.addView(appsRow)

        // Files (Linux home + picked phone folders)
        val (filesRow, _) = SettingsUi.rowCard(this, theme, "files", "Linux home + folders you pick")
        filesRow.setOnClickListener {
            startActivity(Intent(this, FilesActivity::class.java))
        }
        root.addView(filesRow)

        // Gestures (mini terminal swipes)
        val (gesturesRow, gesturesSub) = SettingsUi.rowCard(this, theme, "gestures", gesturesText())
        gesturesSubtitle = gesturesSub
        gesturesRow.setOnClickListener { showGesturesDialog() }
        root.addView(gesturesRow)

        // Permissions
        val (permissionsRow, permissionsSub) = SettingsUi.rowCard(this, theme, "permissions", permissionsText())
        permissionsSubtitle = permissionsSub
        permissionsRow.setOnClickListener { showPermissionsDialog() }
        root.addView(permissionsRow)

        // Android settings
        val (androidRow, _) = SettingsUi.rowCard(this, theme, "android settings", "the phone's system settings")
        androidRow.setOnClickListener {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
        root.addView(androidRow)

        // Licenses
        val (licensesRow, _) = SettingsUi.rowCard(this, theme, "licenses", "open source software in Moth")
        licensesRow.setOnClickListener { showLicensesDialog() }
        root.addView(licensesRow)

        // Footer chips: GitHub + version
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, SettingsUi.dp(this@SettingsActivity, 14), 0, 0)
        }
        footer.addView(chip("GitHub") {
            openUrl("https://github.com/murphys-l4w/moth")
        })
        footer.addView(chip("★ Star") {
            openUrl("https://github.com/murphys-l4w/moth")
        })
        footer.addView(chip("v${UpdateManager.currentVersion(this)}") { })
        root.addView(footer)

        checkUpdatesOnOpen()
    }

    override fun onResume() {
        super.onResume()
        val fresh = MothSettings.theme(this)
        if (fresh.name != theme.name) {
            recreate() // preset changed in Style: rebuild cards with new colors
            return
        }
        theme = fresh
        linuxSubtitle?.text = linuxSubtitleText()
        agentsSubtitle?.text = agentsSubtitleText()
        permissionsSubtitle?.text = permissionsText()
        gesturesSubtitle?.text = gesturesText()
        // style subtitle reflects the active preset
        findStyleSubtitle()?.text = theme.name
        rootLayout?.setBackgroundColor(theme.bg)
    }

    private fun findStyleSubtitle(): TextView? {
        // style row is the 2nd card; find via tag walk over our own root
        var found: TextView? = null
        fun walk(v: android.view.View) {
            if (v.tag == "styleSub") found = v as? TextView
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        rootLayout?.let { walk(it) }
        return found
    }

    private fun chip(label: String, onClick: () -> Unit): TextView {
        val t = SettingsUi.text(this, label, 14f, theme.fg).apply {
            gravity = Gravity.CENTER
            setPadding(SettingsUi.dp(this@SettingsActivity, 16), SettingsUi.dp(this@SettingsActivity, 9),
                SettingsUi.dp(this@SettingsActivity, 16), SettingsUi.dp(this@SettingsActivity, 9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = SettingsUi.dp(this@SettingsActivity, 22).toFloat()
                setStroke(SettingsUi.dp(this@SettingsActivity, 1), 0xFF555555.toInt())
                setColor(android.graphics.Color.TRANSPARENT)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = SettingsUi.dp(this@SettingsActivity, 10) }
            setOnClickListener { onClick() }
        }
        return t
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) { }
    }

    // ------------------------------------------------------------ row texts

    private fun linuxSubtitleText(): String =
        if (ArchBootstrap.isReady(this)) "installed · remove" else "not installed · tap to install"

    private fun agentsSubtitleText(): String {
        val root = ArchBootstrap.rootfsDir(this)
        val installed = File(root, "root/.opencode/bin/opencode").exists() ||
            File(root, "usr/bin/opencode").exists()
        return if (installed) "default: OpenCode (installed)" else "default: OpenCode · not installed"
    }

    private fun permissionsText(): String {
        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            packageManager.canRequestPackageInstalls()
        return if (canInstall) "install apps · internet" else "install apps blocked · internet"
    }

    private fun gesturesText(): String =
        "mini ↑ ${miniGestureLabel(MothSettings.miniSwipeUp)} · ↓ ${miniGestureLabel(MothSettings.miniSwipeDown)}"

    private fun miniGestureLabel(value: String): String = when (value) {
        "full" -> "full terminal"
        "dismiss" -> "dismiss"
        else -> "nothing"
    }

    // ------------------------------------------------------------- updates

    private fun checkUpdatesOnOpen() {
        updatesSubtitle?.text = "checking…"
        UpdateManager.checkLatest(this, force = false) { update ->
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                pendingUpdate = update
                updatesSubtitle?.text = if (update != null) {
                    "v${update.version} available · tap to update"
                } else {
                    "Moth v${UpdateManager.currentVersion(this)} · up to date"
                }
            }
        }
    }

    private fun onUpdatesTap() {
        val update = pendingUpdate
        if (update != null && !updateInFlight) {
            updateInFlight = true
            updatesSubtitle?.text = "downloading v${update.version}…"
            UpdateManager.downloadAndInstall(
                this, update,
                onProgress = { pct ->
                    if (!isDestroyed) updatesSubtitle?.text = "downloading… $pct%"
                },
                onError = { message ->
                    updateInFlight = false
                    if (!isDestroyed) updatesSubtitle?.text = "download failed: $message"
                }
            )
            // downloadAndInstall opens the installer on success; reset flag shortly after
            window.decorView.postDelayed({ updateInFlight = false }, 30_000)
        } else if (!updateInFlight) {
            updatesSubtitle?.text = "checking…"
            UpdateManager.checkLatest(this, force = true) { result ->
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    pendingUpdate = result
                    updatesSubtitle?.text = if (result != null) {
                        "v${result.version} available · tap to update"
                    } else {
                        "Moth v${UpdateManager.currentVersion(this)} · up to date"
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------- dialogs

    private fun showLinuxDialog() {
        val ready = ArchBootstrap.isReady(this)
        val items = if (ready) {
            arrayOf("Open terminal", "Reinstall Arch (delete + download again)", "Remove Arch")
        } else {
            arrayOf("Open terminal", "Install Arch (opens installer)")
        }
        AlertDialog.Builder(this)
            .setTitle("linux")
            .setItems(items) { _, which ->
                when {
                    which == 0 -> openTerminal()
                    ready && which == 1 -> confirmDeleteArch(reinstall = true)
                    ready && which == 2 -> confirmDeleteArch(reinstall = false)
                    !ready && which == 1 -> openTerminal()
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun confirmDeleteArch(reinstall: Boolean) {
        AlertDialog.Builder(this)
            .setTitle(if (reinstall) "Reinstall Arch?" else "Remove Arch?")
            .setMessage(
                if (reinstall) "Deletes the current Arch rootfs (~3 GB) and re-downloads it."
                else "Deletes the Arch rootfs (~3 GB) from Moth. The app and widget stay; Arch can be reinstalled anytime."
            )
            .setPositiveButton("delete") { _, _ ->
                Thread {
                    ArchBootstrap.rootfsDir(applicationContext).deleteRecursively()
                    // marker lives inside the rootfs; make sure no stale state remains
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        WidgetState.save(this, 0, "Moth — terminal flavour of Arch Linux\n\nArch removed. Tap to open terminal.", status = "no Arch installed")
                        dev.moth.widget.MothWidgetProvider.updateAll(this)
                        MothSession.restart()
                        linuxSubtitle?.text = linuxSubtitleText()
                        agentsSubtitle?.text = agentsSubtitleText()
                        if (reinstall) openTerminal()
                    }
                }.start()
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun showAgentsDialog() {
        val items = arrayOf(
            "Install OpenCode (recommended)",
            "Install dev tools (git, python, fastfetch, htop, ripgrep)",
            "Open terminal"
        )
        AlertDialog.Builder(this)
            .setTitle("coding agents")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> sendCommandAndOpenTerminal("moth-setup-opencode\r")
                    1 -> sendCommandAndOpenTerminal(
                        "pacman -Sy --noconfirm --needed git python fastfetch htop ripgrep jq\r"
                    )
                    else -> openTerminal()
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun showPackagesDialog() {
        val packages = listOf(
            "fastfetch" to "fastfetch",
            "htop" to "htop",
            "git" to "git",
            "neovim" to "neovim",
            "python" to "python",
            "nodejs + npm" to "nodejs npm",
            "ripgrep + fd" to "ripgrep fd",
            "tmux" to "tmux",
            "Nethack (terminal roguelike)" to "nethack"
        )
        val labels = listOf("Custom package…", "AUR helper yay (experimental)") +
            packages.map { it.first }
        AlertDialog.Builder(this)
            .setTitle("packages · pacman -Sy")
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0 -> showCustomPackageDialog()
                    1 -> sendCommandAndOpenTerminal(
                        "id builder >/dev/null 2>&1 || useradd -m builder; " +
                            "su builder -c 'cd /tmp && rm -rf yay-bin && " +
                            "git clone https://aur.archlinux.org/yay-bin.git && cd yay-bin && " +
                            "makepkg -si --noconfirm --skippgpcheck'\r"
                    )
                    else -> sendCommandAndOpenTerminal(
                        "pacman -Sy --noconfirm --needed ${packages[which - 2].second}\r"
                    )
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun showCustomPackageDialog() {
        val edit = android.widget.EditText(this).apply {
            hint = "package name (e.g. wget)"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("install package")
            .setView(edit)
            .setPositiveButton("install") { _, _ ->
                val name = edit.text.toString().trim()
                if (name.matches(Regex("[A-Za-z0-9@._+\\-]+"))) {
                    sendCommandAndOpenTerminal("pacman -Sy --noconfirm --needed $name\r")
                } else {
                    android.widget.Toast.makeText(this, "Invalid package name", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun showGesturesDialog() {
        val upOptions = arrayOf("nothing", "full terminal")
        val downOptions = arrayOf("nothing", "dismiss")
        val upIndex = if (MothSettings.miniSwipeUp == "full") 1 else 0
        AlertDialog.Builder(this)
            .setTitle("mini terminal · swipe up")
            .setSingleChoiceItems(upOptions, upIndex) { dialog, which ->
                MothSettings.miniSwipeUp = upOptions[which].replace("full terminal", "full")
                gesturesSubtitle?.text = gesturesText()
                dialog.dismiss()
                val downIndex = if (MothSettings.miniSwipeDown == "dismiss") 1 else 0
                AlertDialog.Builder(this)
                    .setTitle("mini terminal · swipe down")
                    .setSingleChoiceItems(downOptions, downIndex) { d2, w2 ->
                        MothSettings.miniSwipeDown = downOptions[w2]
                        gesturesSubtitle?.text = gesturesText()
                        d2.dismiss()
                    }
                    .show()
            }
            .show()
    }

    private fun showLicensesDialog() {
        val text = """
            Moth — MIT (app code)

            PRoot — GPL-3.0 (proot-me/proot; binaries via Termux packages)
            Termux terminal-view / terminal-emulator — MPL-2.0
            Apache Commons Compress — Apache-2.0
            AndroidX Core — Apache-2.0
            Arch Linux ARM rootfs — GPL-2.0
            OpenCode — MIT (installed separately inside Arch; not bundled)
        """.trimIndent()
        val view = TextView(this).apply {
            this.text = text
            textSize = 14f
            setPadding(SettingsUi.dp(this@SettingsActivity, 20), 0, SettingsUi.dp(this@SettingsActivity, 20), 0)
        }
        AlertDialog.Builder(this)
            .setTitle("licenses")
            .setView(view)
            .setPositiveButton("close", null)
            .show()
    }

    private fun showPermissionsDialog() {
        AlertDialog.Builder(this)
            .setTitle("permissions & battery")
            .setMessage(
                "On Samsung One UI, the live widget can freeze because the system puts Moth to sleep. " +
                    "Fix: Android Settings → Battery → Background usage limits → remove Moth from " +
                    "\"Sleeping apps\" / \"Deep sleeping apps\" (or set Moth battery to Unrestricted). " +
                    "Moth also runs a small foreground service while a terminal session is active so the shell stays alive."
            )
            .setPositiveButton("app settings") { _, _ -> openAppDetails() }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun openAppDetails() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun openTerminal() {
        startActivity(Intent(this, TerminalActivity::class.java))
    }

    private fun sendCommandAndOpenTerminal(command: String) {
        openTerminal()
        // Let the terminal surface attach before typing into the session.
        window.decorView.postDelayed({
            MothSession.send(command)
        }, 800)
    }
}
