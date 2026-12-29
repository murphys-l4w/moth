package dev.moth

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.moth.store.StoreManager
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.round

/**
 * Widget store, Omalauncher-style: searchable GitHub catalog of full
 * widget packs (preview, category, size, rating) with detail pages.
 * A pack applies its config (face, theme preset, content command,
 * quick buttons…) to the one Moth widget; content commands re-run
 * headlessly in Arch so widgets like fetch/now-playing are live.
 *
 * Catalogs are community-hosted (store/catalog.json in any GitHub repo);
 * the default source is this repo. Built-in packs cover offline use.
 */
class StoreActivity : Activity() {

    private lateinit var theme: MothSettings.Theme
    private lateinit var titleView: TextView
    private lateinit var searchBox: EditText
    private lateinit var chipsRow: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var listPage: LinearLayout
    private lateinit var detailPage: ScrollView
    private lateinit var detailContent: LinearLayout
    private lateinit var listView: ListView
    private lateinit var adapter: StoreAdapter

    private var widgets: List<StoreManager.StoreWidget> = emptyList()
    private var filtered: List<StoreManager.StoreWidget> = emptyList()
    private var showingBuiltin = false
    private var query = ""
    private var selectedCategory = "all"
    private var detailWidget: StoreManager.StoreWidget? = null

    private val previewMemCache = mutableMapOf<String, Bitmap>()
    private val previewInFlight = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (dev.moth.arch.ArchBootstrap.isWaydroid()) title = "Moth — store"
        MothSettings.init(this)
        MothSession.init(this)
        theme = MothSettings.theme(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
            setPadding(SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 20),
                SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 8))
        }
        setContentView(root)

        // Header: "store" + apps/panels chips + refresh + close
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleView = SettingsUi.text(this, "store", 26f, theme.dim).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f)
            setOnClickListener {
                if (detailWidget != null) closeDetail()
                else {
                    // tapping the title tears down to the source dialog flow below
                    showSourceDialog()
                }
            }
        }
        header.addView(titleView)
        header.addView(headerChip("apps") {
            startActivity(Intent(this, AppsActivity::class.java))
        })
        header.addView(headerChip("panels") {
            // Our "panels" are installed packs (Moth widgets live on the home screen).
            selectedCategory = "installed"
            rebuildChips()
            applyFilter()
            adapter.notifyDataSetChanged()
        })
        header.addView(headerChip("+ make") { showWizardDialog() })
        header.addView(SettingsUi.text(this, "↻", 22f, theme.dim).apply {
            setPadding(SettingsUi.dp(this@StoreActivity, 10), 0, SettingsUi.dp(this@StoreActivity, 6), 0)
            setOnClickListener { fetch() }
        })
        header.addView(SettingsUi.text(this, "✕", 20f, theme.fg).apply {
            setPadding(SettingsUi.dp(this@StoreActivity, 6), 0, 0, 0)
            setOnClickListener {
                if (detailWidget != null) closeDetail() else finish()
            }
        })
        root.addView(header)

        // ---- List page ------------------------------------------------------
        listPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(listPage)

        // Source row (tap to change catalog source)
        val (sourceRow, sourceSub) = SettingsUi.rowCard(this, theme, "source", sourceShort())
        sourceSub.tag = "storeSourceSub"
        sourceRow.setOnClickListener { showSourceDialog() }
        listPage.addView(sourceRow)

        searchBox = EditText(this).apply {
            hint = "search widgets…"
            setHintTextColor(theme.dim)
            setTextColor(theme.fg)
            textSize = 16f
            typeface = android.graphics.Typeface.MONOSPACE
            background = SettingsUi.rounded(context, theme.surface, 24)
            setPadding(SettingsUi.dp(context, 18), SettingsUi.dp(context, 12),
                SettingsUi.dp(context, 18), SettingsUi.dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SettingsUi.dp(context, 6); bottomMargin = SettingsUi.dp(context, 10) }
        }
        listPage.addView(searchBox)
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                query = s?.toString().orEmpty()
                applyFilter()
            }
            override fun afterTextChanged(e: Editable?) {}
        })

        chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listPage.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
        })

        statusView = SettingsUi.text(this, "loading store…", 13f, theme.dim).apply {
            setPadding(0, SettingsUi.dp(this@StoreActivity, 8), 0, SettingsUi.dp(this@StoreActivity, 6))
            setOnClickListener { if (showingBuiltin) fetch() }
        }
        listPage.addView(statusView)

        listView = ListView(this).apply { divider = null }
        listPage.addView(listView)
        adapter = StoreAdapter()
        listView.adapter = adapter
        listView.emptyView = SettingsUi.emptyState(
            this, theme, "🦋", "nothing here yet",
            if (selectedCategory == "installed") "Widgets you apply from the store show up here."
            else "Try another search, or tap ↻ to reload the catalog."
        ).apply { tag = "storeEmpty" }
        listView.setOnItemClickListener { _, _, position, _ ->
            openDetail(filtered[position])
        }

        // ---- Detail page -------------------------------------------------------
        detailContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        detailPage = ScrollView(this).apply {
            addView(detailContent)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(detailPage)

        fetch()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (detailWidget != null) closeDetail()
        else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ------------------------------------------------------------ data flow

    private fun fetch() {
        statusView.text = "loading store…"
        StoreManager.fetchCatalog(this) { result, error ->
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (result != null) {
                    widgets = result
                    showingBuiltin = false
                    statusView.text = if (result.isEmpty()) "catalog is empty — try another source"
                        else "${result.size} widgets from GitHub"
                } else {
                    widgets = StoreManager.builtinWidgets()
                    showingBuiltin = true
                    statusView.text = "couldn't reach GitHub (${error ?: "network"}) — showing built-ins · tap to retry"
                }
                rebuildChips()
                applyFilter()
                adapter.notifyDataSetChanged()
                searchBox.hint = "search ${widgets.size} widgets"
            }
        }
    }

    private fun categories(): List<Pair<String, Int>> {
        val counts = widgets.groupingBy { it.category }.eachCount()
        val installed = widgets.count { StoreManager.isInstalled(this, it.id) }
        val out = mutableListOf("all" to widgets.size)
        counts.entries.sortedByDescending { it.value }.forEach { out.add(it.key to it.value) }
        out.add("installed" to installed)
        return out
    }

    private fun rebuildChips() {
        chipsRow.removeAllViews()
        for ((name, count) in categories()) {
            val selected = name == selectedCategory
            val chip = SettingsUi.text(this, "$name  $count", 14f,
                if (selected) theme.bg else theme.dim).apply {
                gravity = Gravity.CENTER
                setPadding(SettingsUi.dp(this@StoreActivity, 14), SettingsUi.dp(this@StoreActivity, 7),
                    SettingsUi.dp(this@StoreActivity, 14), SettingsUi.dp(this@StoreActivity, 7))
                background = SettingsUi.rounded(
                    this@StoreActivity,
                    color = if (selected) theme.fg else android.graphics.Color.TRANSPARENT,
                    radiusDp = 18,
                    strokeColor = if (selected) null else 0xFF3D3D3D.toInt()
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = SettingsUi.dp(this@StoreActivity, 8) }
                setOnClickListener {
                    selectedCategory = name
                    rebuildChips()
                    applyFilter()
                    // Refresh the empty-state copy for the new category.
                    (listView.emptyView as? LinearLayout)?.let { empty ->
                        (empty.getChildAt(1) as? TextView)?.text = "nothing here yet"
                        (empty.getChildAt(2) as? TextView)?.text =
                            if (name == "installed") "Widgets you apply from the store show up here."
                            else "Try another search, or tap ↻ to reload the catalog."
                    }
                }
            }
            chipsRow.addView(chip)
        }
    }

    private fun applyFilter() {
        val q = query.lowercase().trim()
        val installed = StoreManager.installedIds(this)
        filtered = widgets.filter { w ->
            val categoryOk = selectedCategory == "all" ||
                w.category == selectedCategory ||
                (selectedCategory == "installed" && w.id in installed)
            val queryOk = q.isBlank() ||
                w.name.lowercase().contains(q) || w.author.lowercase().contains(q) ||
                w.description.lowercase().contains(q) || w.category.contains(q) ||
                w.tags.any { it.lowercase().contains(q) }
            categoryOk && queryOk
        }
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    private fun sourceShort(): String {
        val url = StoreManager.sourceUrl(this)
        return url.removePrefix("https://").removePrefix("http://")
            .take(52) + if (url.length > 52) "…" else ""
    }

    /**
     * Make-a-widget wizard: name/face/content command (+ optional quick
     * button, theme preset, description) -> a real pack, applied now and
     * copyable as a catalog.json entry for publishing on GitHub.
     */
    private fun showWizardDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(SettingsUi.dp(this@StoreActivity, 20), SettingsUi.dp(this@StoreActivity, 6),
                SettingsUi.dp(this@StoreActivity, 20), 0)
        }
        fun field(hint: String, minLines: Int = 1, prefill: String = ""): EditText =
            EditText(this).apply {
                this.hint = hint
                setText(prefill)
                setSingleLine(minLines == 1)
                setMinLines(minLines)
                textSize = 15f
                typeface = android.graphics.Typeface.MONOSPACE
                setPadding(0, SettingsUi.dp(this@StoreActivity, 8), 0, SettingsUi.dp(this@StoreActivity, 8))
            }
        val savedAuthor = getSharedPreferences("moth_store", MODE_PRIVATE)
            .getString("author", "me") ?: "me"
        val nameEdit = field("widget name * (e.g. my fetch)")
        val authorEdit = field("your GitHub name", prefill = savedAuthor)
        val descEdit = field("description (optional)", minLines = 2)
        val cmdEdit = field("content command — runs in Arch (optional, e.g. uname -a)")
        val quickLabelEdit = field("quick button label (optional)")
        val quickCmdEdit = field("quick button command (optional)")

        fun labeled(label: String, view: android.view.View): android.view.View {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(SettingsUi.text(this, label, 13f, theme.dim))
            col.addView(view)
            return col
        }

        val faceSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@StoreActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("terminal", "clock", "sysinfo")
            )
        }
        val presetNames = listOf("none") + dev.moth.MothSettings.PRESETS.map { it.name }
        val presetSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@StoreActivity,
                android.R.layout.simple_spinner_dropdown_item,
                presetNames
            )
        }
        // Live preview image (re-rendered as you type, debounced).
        val wizardPreview = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, SettingsUi.dp(this@StoreActivity, 150)
            ).apply { bottomMargin = SettingsUi.dp(this@StoreActivity, 10) }
            background = SettingsUi.rounded(context, theme.surface, 14)
            clipToOutline = true
        }
        container.addView(wizardPreview)

        fun refreshWizardPreview() {
            val name = nameEdit.text.toString().trim().ifBlank { "my widget" }
            val presetName = presetSpinner.selectedItem?.toString()
            val preset = dev.moth.MothSettings.PRESETS.firstOrNull { it.name == presetName }
            val cfg = dev.moth.widget.WidgetConfig.load(this).copy(
                fg = preset?.fg ?: dev.moth.widget.WidgetConfig.load(this).fg,
                accent = preset?.accent ?: dev.moth.widget.WidgetConfig.load(this).accent,
                bg = preset?.bg ?: dev.moth.widget.WidgetConfig.load(this).bg,
                bgGradientEnd = preset?.gradientEnd
                    ?: dev.moth.widget.WidgetConfig.load(this).bgGradientEnd
            )
            val previewWidget = StoreManager.buildCustomWidget(
                name = name,
                author = authorEdit.text.toString().trim().ifBlank { "me" },
                description = "",
                face = faceSpinner.selectedItem?.toString() ?: "terminal",
                contentCommand = cmdEdit.text.toString().trim(),
                quickLabel = "",
                quickCommand = "",
                themePreset = presetName?.takeIf { it != "none" }
            ).copy(config = org.json.JSONObject().apply {
                put("bg", String.format("#%06X", cfg.bg and 0xFFFFFF))
                put("bgGradientEnd", String.format("#%06X", (cfg.bgGradientEnd ?: cfg.bg) and 0xFFFFFF))
                put("fg", String.format("#%06X", cfg.fg and 0xFFFFFF))
                put("accent", String.format("#%06X", cfg.accent and 0xFFFFFF))
                put("contentCommand", cmdEdit.text.toString().trim())
            })
            val bmp = StoreManager.renderPreviewBitmap(this, previewWidget)
            if (bmp != null) wizardPreview.setImageBitmap(bmp)
        }
        val debounce = android.os.Handler(android.os.Looper.getMainLooper())
        var pendingRefresh: Runnable? = null
        fun scheduleRefresh() {
            pendingRefresh?.let { debounce.removeCallbacks(it) }
            val r = Runnable { refreshWizardPreview() }
            pendingRefresh = r
            debounce.postDelayed(r, 350)
        }

        container.addView(labeled("name", nameEdit))
        container.addView(labeled("author", authorEdit))
        container.addView(labeled("description", descEdit))
        container.addView(labeled("face", faceSpinner))
        container.addView(labeled("content command · runs in Arch, output becomes the widget body", cmdEdit))
        container.addView(labeled("quick button", quickLabelEdit))
        container.addView(labeled("quick button command", quickCmdEdit))
        container.addView(labeled("theme preset", presetSpinner))

        // Live preview hooks: typing + spinner changes re-render (debounced).
        listOf(nameEdit, authorEdit, cmdEdit).forEach { field ->
            field.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { scheduleRefresh() }
                override fun afterTextChanged(e: Editable?) {}
            })
        }
        faceSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) { scheduleRefresh() }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        presetSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) { scheduleRefresh() }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        refreshWizardPreview()

        fun buildFromForm(): StoreManager.StoreWidget? {
            val name = nameEdit.text.toString().trim()
            if (name.isBlank()) {
                Toast.makeText(this, "Give your widget a name first", Toast.LENGTH_LONG).show()
                return null
            }
            val author = authorEdit.text.toString().trim().ifBlank { "me" }
            getSharedPreferences("moth_store", MODE_PRIVATE).edit().putString("author", author).apply()
            val preset = presetSpinner.selectedItem?.toString()
            return StoreManager.buildCustomWidget(
                name = name,
                author = author,
                description = descEdit.text.toString().trim(),
                face = faceSpinner.selectedItem?.toString() ?: "terminal",
                contentCommand = cmdEdit.text.toString().trim(),
                quickLabel = quickLabelEdit.text.toString().trim(),
                quickCommand = quickCmdEdit.text.toString().trim(),
                themePreset = preset?.takeIf { it != "none" }
            )
        }

        val scroll = ScrollView(this).apply { addView(container) }
        AlertDialog.Builder(this)
            .setTitle("make a widget")
            .setView(scroll)
            .setPositiveButton("create & apply") { _, _ ->
                val widget = buildFromForm() ?: return@setPositiveButton
                Thread {
                    StoreManager.generateAndCachePreview(this@StoreActivity, widget)
                    StoreManager.applyWidget(this@StoreActivity, widget)
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        widgets = listOf(widget) + widgets
                        applyFilter()
                        adapter.notifyDataSetChanged()
                        rebuildChips()
                        Toast.makeText(
                            this@StoreActivity,
                            "Created & applied ${widget.name} — see it on your home screen",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.start()
            }
            .setNeutralButton("copy catalog JSON") { _, _ ->
                val widget = buildFromForm() ?: return@setNeutralButton
                StoreManager.generateAndCachePreview(this@StoreActivity, widget)
                val json = StoreManager.catalogEntryJson(widget).toString(2)
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("moth-widget", json))
                Toast.makeText(
                    this,
                    "Catalog entry copied — paste it into your fork's store/catalog.json to publish",
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun showSourceDialog() {
        val edit = EditText(this).apply {
            setText(StoreManager.sourceUrl(this@StoreActivity))
            setSingleLine(true)
            textSize = 13f
        }
        AlertDialog.Builder(this)
            .setTitle("store source")
            .setMessage("Paste a GitHub repo (owner/repo), a repo URL, or a raw catalog.json URL. Makers: host store/catalog.json in your repo.")
            .setView(edit)
            .setPositiveButton("use source") { _, _ ->
                val resolved = StoreManager.resolveSourceUrl(edit.text.toString())
                StoreManager.setSourceUrl(this, resolved)
                findSourceSubtitle()?.text = resolved.removePrefix("https://").take(52) +
                    if (resolved.length > 52) "…" else ""
                fetch()
            }
            .setNeutralButton("default") { _, _ ->
                StoreManager.setSourceUrl(this, StoreManager.DEFAULT_SOURCE)
                findSourceSubtitle()?.text = sourceShort()
                fetch()
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun findSourceSubtitle(): TextView? {
        var found: TextView? = null
        fun walk(v: View) {
            if (v.tag == "storeSourceSub") found = v as? TextView
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(findViewById(android.R.id.content))
        return found
    }

    private fun headerChip(label: String, onClick: () -> Unit): TextView =
        SettingsUi.text(this, label, 14f, theme.fg).apply {
            gravity = Gravity.CENTER
            setPadding(SettingsUi.dp(this@StoreActivity, 14), SettingsUi.dp(this@StoreActivity, 6),
                SettingsUi.dp(this@StoreActivity, 14), SettingsUi.dp(this@StoreActivity, 6))
            background = SettingsUi.rounded(
                this@StoreActivity, android.graphics.Color.TRANSPARENT, 18,
                strokeColor = 0xFF444444.toInt()
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = SettingsUi.dp(this@StoreActivity, 8) }
            setOnClickListener { onClick() }
        }

    // ------------------------------------------------------------- previews

    private fun previewCacheDir(): File =
        File(cacheDir, "store-previews").apply { mkdirs() }

    private fun previewFile(widget: StoreManager.StoreWidget): File =
        File(previewCacheDir(), widget.id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".img")

    private fun previewBitmap(widget: StoreManager.StoreWidget): Bitmap? {
        previewMemCache[widget.id]?.let { return it }
        val file = previewFile(widget)
        if (file.exists() && file.length() > 0) {
            val bmp = decodeDownscaled(file.absolutePath)
            if (bmp != null) {
                previewMemCache[widget.id] = bmp
                return bmp
            }
        }
        if (widget.previewUrl.isNotBlank() && previewInFlight.add(widget.id)) {
            Thread {
                try {
                    val conn = URL(widget.previewUrl).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = true
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 30_000
                    conn.setRequestProperty("User-Agent", "Moth/store")
                    if (conn.responseCode in 200..299) {
                        conn.inputStream.use { input ->
                            file.outputStream().use { input.copyTo(it) }
                        }
                        val bmp = decodeDownscaled(file.absolutePath)
                        if (bmp != null) previewMemCache[widget.id] = bmp
                    }
                } catch (_: Exception) { }
                previewInFlight.remove(widget.id)
                runOnUiThread { if (!isDestroyed) adapter.notifyDataSetChanged() }
            }.apply { isDaemon = true }.start()
        }
        return null
    }

    private fun decodeDownscaled(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 640) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(path, opts)
    }

    // --------------------------------------------------------------- detail

    private fun openDetail(widget: StoreManager.StoreWidget) {
        detailWidget = widget
        titleView.text = "‹ store"
        listPage.visibility = View.GONE
        detailPage.visibility = View.VISIBLE
        detailContent.removeAllViews()
        val c = detailContent
        val pad = SettingsUi.dp(this, 2)

        // Preview
        val preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, SettingsUi.dp(this@StoreActivity, 230)
            )
            background = SettingsUi.rounded(this@StoreActivity, theme.surface, 16)
            clipToOutline = true
        }
        val bmp = previewBitmap(widget)
        if (bmp != null) preview.setImageBitmap(bmp)
        else preview.setImageDrawable(null)
        c.addView(preview)
        if (bmp == null && widget.previewUrl.isNotBlank()) {
            // kick a refresh once the download lands
            Thread {
                var tries = 0
                while (tries++ < 20 && previewFile(widget).exists().not()) Thread.sleep(300)
                runOnUiThread {
                    if (detailWidget?.id == widget.id) {
                        decodeDownscaled(previewFile(widget).absolutePath)?.let { preview.setImageBitmap(it) }
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        c.addView(SettingsUi.text(this, widget.name, 28f, theme.fg).apply {
            setPadding(0, SettingsUi.dp(this@StoreActivity, 16), 0, 0)
        })
        c.addView(SettingsUi.text(
            this,
            "${widget.category} · @${widget.author} · v${widget.version} · ${widget.license} · ${widget.size}",
            14f, theme.dim
        ).apply { setPadding(0, SettingsUi.dp(this@StoreActivity, 4), 0, 0) })

        if (widget.rating > 0) {
            val filled = kotlin.math.round(widget.rating).toInt().coerceIn(0, 5)
            val stars = "★".repeat(filled) + "☆".repeat(5 - filled)
            c.addView(SettingsUi.text(this, "$stars  ${"%.1f".format(widget.rating)}", 16f, theme.fg).apply {
                setPadding(0, SettingsUi.dp(this@StoreActivity, 8), 0, 0)
            })
        }

        if (widget.description.isNotBlank()) {
            c.addView(SettingsUi.text(this, widget.description, 16f, theme.fg).apply {
                setPadding(0, SettingsUi.dp(this@StoreActivity, 12), 0, 0)
                setLineSpacing(0f, 1.35f)
            })
        }

        // Install / apply + GitHub
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, SettingsUi.dp(this@StoreActivity, 18), 0, SettingsUi.dp(this@StoreActivity, 6))
        }
        val installed = StoreManager.isInstalled(this, widget.id)
        val installBtn = SettingsUi.text(
            this,
            if (installed) "[ ✓ installed — apply again ]" else "[ add to home screen ]",
            16f, theme.bg, bold = true
        ).apply {
            gravity = Gravity.CENTER
            setPadding(SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 14),
                SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 14))
            background = SettingsUi.rounded(this@StoreActivity, theme.fg, 18)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            isClickable = true
            setOnClickListener {
                try {
                    StoreManager.applyWidget(this@StoreActivity, widget)
                    text = "[ ✓ installed ]"
                    Toast.makeText(
                        this@StoreActivity,
                        "Applied ${widget.name} — watch your widget",
                        Toast.LENGTH_LONG
                    ).show()
                    rebuildChips()
                    applyFilter()
                } catch (e: Exception) {
                    Toast.makeText(this@StoreActivity, "Install failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        buttons.addView(installBtn)
        if (widget.sourceUrl.isNotBlank()) {
            buttons.addView(SettingsUi.text(this, "GitHub ↗", 15f, theme.fg).apply {
                gravity = Gravity.CENTER
                setPadding(SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 14),
                    SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 14))
                background = SettingsUi.rounded(this@StoreActivity, theme.surface, 18,
                    strokeColor = 0xFF444444.toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = SettingsUi.dp(this@StoreActivity, 10) }
                isClickable = true
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(widget.sourceUrl)))
                    } catch (_: Exception) { }
                }
            })
        }
        c.addView(buttons)

        c.addView(SettingsUi.text(
            this,
            "installs packages: ${if (widget.packages.isEmpty()) "none" else widget.packages.joinToString(", ")}",
            14f, theme.fg
        ).apply { setPadding(0, SettingsUi.dp(this@StoreActivity, 14), 0, 0) })

        if (widget.commands.isNotEmpty()) {
            c.addView(SettingsUi.text(this, "runs these commands in Arch:", 15f, theme.fg).apply {
                setPadding(0, SettingsUi.dp(this@StoreActivity, 14), 0, SettingsUi.dp(this@StoreActivity, 6))
            })
            for (cmd in widget.commands) {
                c.addView(SettingsUi.text(this, cmd, 13f, theme.fg).apply {
                    setPadding(SettingsUi.dp(this@StoreActivity, 12), SettingsUi.dp(this@StoreActivity, 9),
                        SettingsUi.dp(this@StoreActivity, 12), SettingsUi.dp(this@StoreActivity, 9))
                    background = SettingsUi.rounded(this@StoreActivity, theme.surface, 10)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = SettingsUi.dp(this@StoreActivity, 8) }
                })
            }
        }

        if (widget.permissions.isNotEmpty()) {
            c.addView(SettingsUi.text(this, "permissions:", 15f, theme.fg).apply {
                setPadding(0, SettingsUi.dp(this@StoreActivity, 10), 0, SettingsUi.dp(this@StoreActivity, 6))
            })
            for (perm in widget.permissions) {
                c.addView(SettingsUi.text(this, "· $perm", 13f, theme.dim).apply {
                    setPadding(SettingsUi.dp(this@StoreActivity, 12), SettingsUi.dp(this@StoreActivity, 3), 0, 0)
                })
            }
        }
        // bottom breathing room
        c.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, SettingsUi.dp(this@StoreActivity, 28))
        })
        detailPage.scrollTo(0, 0)
        @Suppress("UNUSED_EXPRESSION")
        pad
    }

    private fun closeDetail() {
        detailWidget = null
        titleView.text = "store"
        listPage.visibility = View.VISIBLE
        detailPage.visibility = View.GONE
        applyFilter()
    }

    // ---------------------------------------------------------------- list

    private inner class StoreAdapter : BaseAdapter() {
        override fun getCount(): Int = filtered.size
        override fun getItem(position: Int): StoreManager.StoreWidget = filtered[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val widget = filtered[position]
            val card = convertView as? LinearLayout ?: LinearLayout(this@StoreActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = SettingsUi.rounded(
                    this@StoreActivity, theme.surface, 18,
                    strokeColor = 0xFF262626.toInt()
                )
                setPadding(SettingsUi.dp(this@StoreActivity, 12), SettingsUi.dp(this@StoreActivity, 12),
                    SettingsUi.dp(this@StoreActivity, 12), SettingsUi.dp(this@StoreActivity, 14))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = SettingsUi.dp(this@StoreActivity, 14)
                    topMargin = SettingsUi.dp(this@StoreActivity, 2)
                }

                val previewFrame = FrameLayout(this@StoreActivity).apply {
                    tag = "previewFrame"
                    background = SettingsUi.rounded(this@StoreActivity, 0xFF000000.toInt(), 12)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, SettingsUi.dp(this@StoreActivity, 170)
                    )
                    clipToOutline = true
                }
                val preview = ImageView(this@StoreActivity).apply {
                    tag = "preview"
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                val placeholder = SettingsUi.text(this@StoreActivity, "?", 44f, theme.dim).apply {
                    tag = "placeholder"
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                previewFrame.addView(preview)
                previewFrame.addView(placeholder)
                addView(previewFrame)

                addView(SettingsUi.text(this@StoreActivity, "", 22f, theme.fg).apply {
                    tag = "name"
                    setPadding(0, SettingsUi.dp(this@StoreActivity, 12), 0, 0)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                addView(SettingsUi.text(this@StoreActivity, "", 14f, theme.dim).apply {
                    tag = "sub"
                    setPadding(0, SettingsUi.dp(this@StoreActivity, 3), 0, 0)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }

            val preview = card.findViewWithTag<ImageView>("preview")
            val placeholder = card.findViewWithTag<TextView>("placeholder")
            val bmp = previewBitmap(widget)
            if (bmp != null) {
                preview.setImageBitmap(bmp)
                preview.visibility = View.VISIBLE
                placeholder.visibility = View.GONE
            } else {
                preview.setImageDrawable(null)
                preview.visibility = View.GONE
                placeholder.visibility = View.VISIBLE
                placeholder.text = widget.name.firstOrNull()?.uppercase() ?: "?"
            }
            (card.findViewWithTag<TextView>("name")).text = widget.name
            val installed = StoreManager.isInstalled(this@StoreActivity, widget.id)
            val ratingText = if (widget.rating > 0) " ${"%.1f".format(widget.rating)} ★" else ""
            (card.findViewWithTag<TextView>("sub")).text = if (installed) {
                "✓ installed · ${widget.category}$ratingText"
            } else {
                "${widget.category} · ${widget.size}$ratingText"
            }
            return card
        }
    }
}
