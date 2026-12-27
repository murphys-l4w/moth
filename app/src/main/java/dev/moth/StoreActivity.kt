package dev.moth

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.moth.store.StoreManager

/**
 * Widget store: community widget packs from GitHub catalogs
 * (store/catalog.json schema — see the repo). Default source is this
 * repo's catalog; point it at any repo/URL via the source row.
 * Applying a pack merges its config into ~/.moth/widget.json.
 */
class StoreActivity : Activity() {

    private lateinit var theme: MothSettings.Theme
    private lateinit var statusView: TextView
    private lateinit var sourceView: TextView
    private lateinit var listView: ListView
    private lateinit var adapter: StoreAdapter
    private var widgets: List<StoreManager.StoreWidget> = emptyList()
    private var filtered: List<StoreManager.StoreWidget> = emptyList()
    private var showingBuiltin = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MothSettings.init(this)
        MothSession.init(this)
        theme = MothSettings.theme(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
            setPadding(SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 20),
                SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 12))
        }
        setContentView(root)

        root.addView(SettingsUi.text(this, "‹  store", 26f, theme.dim).apply {
            setOnClickListener { finish() }
        })

        // Source row
        val (sourceRow, sourceSub) = SettingsUi.rowCard(this, theme, "source", sourceShort())
        sourceView = sourceSub
        sourceRow.setOnClickListener { showSourceDialog() }
        root.addView(sourceRow)

        // Search
        val search = EditText(this).apply {
            hint = "search widgets, themes, authors…"
            setHintTextColor(theme.dim)
            setTextColor(theme.fg)
            textSize = 15f
            typeface = android.graphics.Typeface.MONOSPACE
            background = SettingsUi.rounded(context, theme.surface, 16)
            setPadding(SettingsUi.dp(context, 14), SettingsUi.dp(context, 10),
                SettingsUi.dp(context, 14), SettingsUi.dp(context, 10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SettingsUi.dp(context, 10); bottomMargin = SettingsUi.dp(context, 8) }
        }
        root.addView(search)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { applyFilter(s?.toString().orEmpty()) }
            override fun afterTextChanged(e: Editable?) {}
        })

        statusView = SettingsUi.text(this, "loading store…", 13f, theme.dim).apply {
            setPadding(0, SettingsUi.dp(this@StoreActivity, 2), 0, SettingsUi.dp(this@StoreActivity, 8))
            setOnClickListener { if (showingBuiltin) fetch() }
        }
        root.addView(statusView)

        listView = ListView(this).apply { divider = null }
        root.addView(listView)
        adapter = StoreAdapter()
        listView.adapter = adapter

        fetch()
    }

    private fun sourceShort(): String {
        val url = StoreManager.sourceUrl(this)
        return url.removePrefix("https://").removePrefix("http://")
            .take(52) + if (url.length > 52) "…" else ""
    }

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
                applyFilter("")
                adapter.notifyDataSetChanged()
            }
        }
    }

    private fun applyFilter(query: String) {
        val q = query.lowercase().trim()
        filtered = if (q.isBlank()) widgets else widgets.filter { w ->
            w.name.lowercase().contains(q) || w.author.lowercase().contains(q) ||
                w.description.lowercase().contains(q) || w.tags.any { it.lowercase().contains(q) } ||
                w.face.contains(q)
        }
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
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
                sourceView.text = resolved.removePrefix("https://").take(52) +
                    if (resolved.length > 52) "…" else ""
                fetch()
            }
            .setNeutralButton("default") { _, _ ->
                StoreManager.setSourceUrl(this, StoreManager.DEFAULT_SOURCE)
                sourceView.text = sourceShort()
                fetch()
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private inner class StoreAdapter : BaseAdapter() {
        override fun getCount(): Int = filtered.size
        override fun getItem(position: Int): StoreManager.StoreWidget = filtered[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val widget = filtered[position]
            val card = convertView as? LinearLayout ?: LinearLayout(this@StoreActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = SettingsUi.rounded(this@StoreActivity, theme.surface, 18)
                setPadding(SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 14),
                    SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 14))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = SettingsUi.dp(this@StoreActivity, 10)
                    topMargin = SettingsUi.dp(this@StoreActivity, 2)
                }

                // Stacked (not side-by-side): a long @author handle otherwise
                // squeezes the widget name into a narrow wrapping column.
                addView(SettingsUi.text(this@StoreActivity, "", 18f, theme.fg).apply {
                    tag = "name"
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                addView(SettingsUi.text(this@StoreActivity, "", 12f, theme.dim).apply {
                    tag = "author"
                    setPadding(0, SettingsUi.dp(this@StoreActivity, 3), 0, 0)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })

                addView(SettingsUi.text(this@StoreActivity, "", 13f, theme.dim).apply {
                    tag = "desc"
                    setPadding(0, SettingsUi.dp(this@StoreActivity, 4), 0, 0)
                })

                val tagsRow = LinearLayout(this@StoreActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    tag = "tags"
                    setPadding(0, SettingsUi.dp(this@StoreActivity, 8), 0, 0)
                }
                addView(tagsRow)

                val buttonsRow = LinearLayout(this@StoreActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, SettingsUi.dp(this@StoreActivity, 12), 0, 0)
                }
                val applyBtn = SettingsUi.text(this@StoreActivity, "Apply", 14f, theme.bg, bold = true).apply {
                    tag = "apply"
                    gravity = Gravity.CENTER
                    setPadding(SettingsUi.dp(this@StoreActivity, 18), SettingsUi.dp(this@StoreActivity, 9),
                        SettingsUi.dp(this@StoreActivity, 18), SettingsUi.dp(this@StoreActivity, 9))
                    background = SettingsUi.rounded(this@StoreActivity, theme.fg, 16)
                    isClickable = true
                }
                val sourceBtn = SettingsUi.text(this@StoreActivity, "GitHub ↗", 14f, theme.fg).apply {
                    tag = "source"
                    gravity = Gravity.CENTER
                    setPadding(SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 9),
                        SettingsUi.dp(this@StoreActivity, 16), SettingsUi.dp(this@StoreActivity, 9))
                    background = SettingsUi.rounded(this@StoreActivity, theme.surface, 16,
                        strokeColor = 0xFF444444.toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = SettingsUi.dp(this@StoreActivity, 10) }
                    isClickable = true
                }
                buttonsRow.addView(applyBtn)
                buttonsRow.addView(sourceBtn)
                addView(buttonsRow)
            }

            (card.findViewWithTag<TextView>("name")).text = widget.name
            (card.findViewWithTag<TextView>("author")).text = "@${widget.author} · ${widget.face}"
            (card.findViewWithTag<TextView>("desc")).text = widget.description
            val tagsRow = card.findViewWithTag<LinearLayout>("tags")
            tagsRow.removeAllViews()
            for (tag in widget.tags.take(4)) {
                tagsRow.addView(SettingsUi.text(this@StoreActivity, tag, 11f, theme.dim).apply {
                    setPadding(SettingsUi.dp(this@StoreActivity, 9), SettingsUi.dp(this@StoreActivity, 4),
                        SettingsUi.dp(this@StoreActivity, 9), SettingsUi.dp(this@StoreActivity, 4))
                    background = SettingsUi.rounded(this@StoreActivity, theme.bg, 10,
                        strokeColor = 0xFF3D3D3D.toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = SettingsUi.dp(this@StoreActivity, 6) }
                })
            }
            card.findViewWithTag<TextView>("apply").setOnClickListener {
                try {
                    StoreManager.applyWidget(this@StoreActivity, widget)
                    Toast.makeText(
                        this@StoreActivity,
                        "Applied ${widget.name} — widget updated",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(this@StoreActivity, "Apply failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            card.findViewWithTag<TextView>("source").apply {
                visibility = if (widget.sourceUrl.isNotBlank()) View.VISIBLE else View.GONE
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(widget.sourceUrl)))
                    } catch (_: Exception) { }
                }
            }
            return card
        }
    }
}
