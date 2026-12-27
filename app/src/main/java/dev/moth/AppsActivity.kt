package dev.moth

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/**
 * App drawer: every launchable Android app, searchable. Tap to open.
 * (Moth is a widget app, not a launcher — this lives inside Moth instead
 * of replacing your home screen.)
 */
class AppsActivity : Activity() {

    private data class Entry(val label: String, val pkg: String, val icon: Drawable?)

    private var all: List<Entry> = emptyList()
    private var filtered: List<Entry> = emptyList()
    private lateinit var adapter: AppsAdapter
    private lateinit var theme: MothSettings.Theme

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MothSettings.init(this)
        theme = MothSettings.theme(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
            setPadding(SettingsUi.dp(this@AppsActivity, 16), SettingsUi.dp(this@AppsActivity, 20),
                SettingsUi.dp(this@AppsActivity, 16), SettingsUi.dp(this@AppsActivity, 8))
        }
        setContentView(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(SettingsUi.text(this, "‹  apps", 26f, theme.dim).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { finish() }
        })
        root.addView(header)

        val search = EditText(this).apply {
            hint = "search apps…"
            setHintTextColor(theme.dim)
            setTextColor(theme.fg)
            textSize = 16f
            typeface = android.graphics.Typeface.MONOSPACE
            background = SettingsUi.rounded(context, theme.surface, 16)
            setPadding(SettingsUi.dp(context, 14), SettingsUi.dp(context, 10),
                SettingsUi.dp(context, 14), SettingsUi.dp(context, 10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SettingsUi.dp(context, 12); bottomMargin = SettingsUi.dp(context, 8) }
        }
        root.addView(search)

        val list = ListView(this).apply {
            divider = null
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        root.addView(list)
        adapter = AppsAdapter()
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val entry = filtered[position]
            try {
                val intent = packageManager.getLaunchIntentForPackage(entry.pkg)
                if (intent != null) startActivity(intent)
                else Toast.makeText(this, "No launch entry for ${entry.pkg}", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Couldn't open ${entry.label}: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                val q = s?.toString()?.lowercase().orEmpty()
                filtered = if (q.isBlank()) all else all.filter {
                    it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q)
                }
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(e: Editable?) {}
        })

        Thread {
            val loaded = loadApps()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                all = loaded
                filtered = loaded
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    private fun loadApps(): List<Entry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = packageManager.queryIntentActivities(intent, 0)
        val byPkg = LinkedHashMap<String, Entry>()
        for (info in resolved) {
            val pkg = info.activityInfo.packageName
            if (byPkg.containsKey(pkg)) continue
            val label = info.loadLabel(packageManager).toString()
            val icon = try { info.loadIcon(packageManager) } catch (_: Exception) { null }
            byPkg[pkg] = Entry(label, pkg, icon)
        }
        return byPkg.values.sortedBy { it.label.lowercase() }
    }

    private inner class AppsAdapter : BaseAdapter() {
        override fun getCount(): Int = filtered.size
        override fun getItem(position: Int): Entry = filtered[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val entry = filtered[position]
            val row = convertView as? LinearLayout ?: LinearLayout(this@AppsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(SettingsUi.dp(this@AppsActivity, 8), SettingsUi.dp(this@AppsActivity, 10),
                    SettingsUi.dp(this@AppsActivity, 8), SettingsUi.dp(this@AppsActivity, 10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                val icon = ImageView(this@AppsActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        SettingsUi.dp(this@AppsActivity, 44), SettingsUi.dp(this@AppsActivity, 44)
                    ).apply { marginEnd = SettingsUi.dp(this@AppsActivity, 14) }
                    tag = "icon"
                }
                addView(icon)
                val texts = LinearLayout(this@AppsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    tag = "texts"
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                texts.addView(SettingsUi.text(this@AppsActivity, "", 17f, theme.fg).apply { tag = "label" })
                texts.addView(SettingsUi.text(this@AppsActivity, "", 12f, theme.dim).apply { tag = "pkg" })
                addView(texts)
            }
            val icon = row.findViewWithTag<ImageView>("icon")
            icon.setImageDrawable(entry.icon)
            val texts = row.findViewWithTag<LinearLayout>("texts")
            (texts.getChildAt(0) as TextView).text = entry.label
            (texts.getChildAt(1) as TextView).text = entry.pkg
            return row
        }
    }
}
