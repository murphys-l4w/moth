package dev.moth

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import dev.moth.arch.ArchBootstrap
import java.io.File
import java.util.Locale

/**
 * File manager for Moth: the Linux home folder (/root in the Arch rootfs,
 * browsed directly) plus phone folders you pick via the system folder
 * picker (SAF, persisted). Files can be opened in the terminal, shared,
 * renamed and deleted. (Linux-home files are shared through FileProvider
 * scoped to arch-rootfs/.)
 */
class FilesActivity : Activity() {

    private data class Entry(
        val name: String,
        val isDir: Boolean,
        val subtitle: String,
        val archFile: File? = null,
        val safFile: DocumentFile? = null,
        val rootKind: String? = null // "linux" | "saf:<uri>"
    )

    private sealed interface Mode {
        data object Roots : Mode
        data class Arch(val dir: File) : Mode
        data class Saf(val dir: DocumentFile) : Mode
    }

    private lateinit var theme: MothSettings.Theme
    private lateinit var titleView: TextView
    private lateinit var listView: ListView
    private lateinit var adapter: FilesAdapter
    private var entries: List<Entry> = emptyList()
    private var mode: Mode = Mode.Roots
    private val backStack = mutableListOf<Mode>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MothSettings.init(this)
        MothSession.init(this)
        theme = MothSettings.theme(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
            setPadding(SettingsUi.dp(this@FilesActivity, 16), SettingsUi.dp(this@FilesActivity, 20),
                SettingsUi.dp(this@FilesActivity, 16), SettingsUi.dp(this@FilesActivity, 12))
        }
        setContentView(root)

        titleView = SettingsUi.text(this, "‹  files", 26f, theme.dim).apply {
            setOnClickListener { handleBack() }
        }
        root.addView(titleView)

        listView = ListView(this).apply { divider = null }
        root.addView(listView)
        adapter = FilesAdapter()
        listView.adapter = adapter
        listView.emptyView = SettingsUi.emptyState(
            this, theme, "📂", "this folder is empty",
            "Files you add here (or in the terminal) show up in this list."
        )
        listView.setOnItemClickListener { _, _, position, _ -> onEntryTap(entries[position]) }

        // "Add phone folder" footer button (roots list also shows picked folders).
        val addButton = Button(this).apply {
            text = "+  add phone folder"
            textSize = 15f
            setTextColor(theme.fg)
            background = SettingsUi.rounded(context, theme.surface, 16)
            setOnClickListener { pickFolder() }
        }
        root.addView(addButton)

        reload()
    }

    // --------------------------------------------------------------- modes

    private fun safRoots(): List<Uri> =
        getSharedPreferences("moth_files", MODE_PRIVATE)
            .getStringSet("saf_roots", emptySet()).orEmpty()
            .mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }

    private fun saveSafRoot(uri: Uri) {
        val prefs = getSharedPreferences("moth_files", MODE_PRIVATE)
        val set = prefs.getStringSet("saf_roots", emptySet()).orEmpty().toMutableSet()
        set.add(uri.toString())
        prefs.edit().putStringSet("saf_roots", set).apply()
    }

    private fun linuxHome(): File = File(ArchBootstrap.rootfsDir(this), "root")

    private fun reload() {
        entries = when (val m = mode) {
            Mode.Roots -> rootEntries()
            is Mode.Arch -> archEntries(m.dir)
            is Mode.Saf -> safEntries(m.dir)
        }
        titleView.text = when (val m = mode) {
            Mode.Roots -> "‹  files"
            is Mode.Arch -> "‹  ~${m.dir.absolutePath.removePrefix(linuxHome().absolutePath)}"
            is Mode.Saf -> "‹  ${m.dir.name ?: "folder"}"
        }
        adapter.notifyDataSetChanged()
    }

    private fun rootEntries(): List<Entry> {
        val out = mutableListOf<Entry>()
        val home = linuxHome()
        val archReady = ArchBootstrap.isReady(this)
        out.add(
            Entry(
                name = "Linux home (~)",
                isDir = true,
                subtitle = if (archReady) "/root in Arch" else "Arch not installed yet",
                rootKind = "linux"
            )
        )
        for (uri in safRoots()) {
            val doc = DocumentFile.fromTreeUri(this, uri)
            out.add(
                Entry(
                    name = doc?.name ?: "folder",
                    isDir = true,
                    subtitle = "phone folder",
                    safFile = doc,
                    rootKind = "saf:$uri"
                )
            )
        }
        return out
    }

    private fun archEntries(dir: File): List<Entry> {
        val children = dir.listFiles()?.toList().orEmpty()
        return children.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            .map { f ->
                Entry(
                    name = f.name + if (f.isDirectory) "/" else "",
                    isDir = f.isDirectory,
                    subtitle = if (f.isDirectory) "folder" else formatSize(f.length()),
                    archFile = f
                )
            }
    }

    private fun safEntries(dir: DocumentFile): List<Entry> {
        val children = dir.listFiles().toList()
        return children.sortedWith(compareByDescending<DocumentFile> { it.isDirectory }.thenBy { it.name?.lowercase() })
            .map { f ->
                Entry(
                    name = (f.name ?: "unnamed") + if (f.isDirectory) "/" else "",
                    isDir = f.isDirectory,
                    subtitle = if (f.isDirectory) "folder" else formatSize(f.length()),
                    safFile = f
                )
            }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024 * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        else -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
    }

    // ------------------------------------------------------------ navigation

    private fun navigate(to: Mode) {
        backStack.add(mode)
        mode = to
        reload()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        if (backStack.isNotEmpty()) {
            mode = backStack.removeAt(backStack.lastIndex)
            reload()
        } else {
            finish()
        }
    }

    private fun onEntryTap(entry: Entry) {
        when (mode) {
            Mode.Roots -> when (entry.rootKind) {
                "linux" -> {
                    if (!ArchBootstrap.isReady(this)) {
                        Toast.makeText(this, "Install Arch first (Settings → linux)", Toast.LENGTH_LONG).show()
                        return
                    }
                    linuxHome().mkdirs()
                    navigate(Mode.Arch(linuxHome()))
                }
                else -> {
                    val doc = entry.safFile
                    if (doc != null) navigate(Mode.Saf(doc))
                }
            }
            is Mode.Arch -> {
                val f = entry.archFile ?: return
                if (entry.isDir) navigate(Mode.Arch(f)) else showArchFileActions(f)
            }
            is Mode.Saf -> {
                val f = entry.safFile ?: return
                if (entry.isDir) navigate(Mode.Saf(f)) else showSafFileActions(f)
            }
        }
    }

    // --------------------------------------------------------------- actions

    private fun archPathInLinux(file: File): String {
        val root = ArchBootstrap.rootfsDir(this).absolutePath
        return file.absolutePath.removePrefix(root).ifEmpty { "/root" }
    }

    private fun showArchFileActions(file: File) {
        val items = arrayOf("Open in terminal", "Share", "Rename…", "Delete")
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val linuxPath = archPathInLinux(file).replace("'", "'\\''")
                        startActivity(Intent(this, TerminalActivity::class.java))
                        window.decorView.postDelayed({
                            MothSession.send("less '$linuxPath'\r")
                        }, 800)
                    }
                    1 -> shareArchFile(file)
                    2 -> renameArchFile(file)
                    3 -> confirmDelete("Delete ${file.name}?") {
                        file.deleteRecursively(); reload()
                    }
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun showSafFileActions(file: DocumentFile) {
        val items = arrayOf("Share", "Rename…", "Delete")
        AlertDialog.Builder(this)
            .setTitle(file.name ?: "file")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> shareUri(file.uri, file.name)
                    1 -> renameSafFile(file)
                    2 -> confirmDelete("Delete ${file.name}?") {
                        file.delete(); reload()
                    }
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun mimeFor(name: String?): String =
        MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(name?.substringAfterLast('.', "")?.lowercase())
            ?: "application/octet-stream"

    private fun shareArchFile(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            shareUri(uri, file.name)
        } catch (e: Exception) {
            Toast.makeText(this, "Can't share this file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareUri(uri: Uri, name: String?) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeFor(name)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share"))
    }

    private fun renameArchFile(file: File) {
        val edit = EditText(this).apply { setText(file.name); setSelection(file.name.length) }
        AlertDialog.Builder(this)
            .setTitle("rename")
            .setView(edit)
            .setPositiveButton("rename") { _, _ ->
                val newName = edit.text.toString().trim()
                if (newName.isNotBlank() && !newName.contains('/')) {
                    val dest = File(file.parentFile, newName)
                    if (dest.exists()) {
                        Toast.makeText(this, "That name already exists here", Toast.LENGTH_LONG).show()
                    } else if (file.renameTo(dest)) {
                        reload()
                    }
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun renameSafFile(file: DocumentFile) {
        val edit = EditText(this).apply { setText(file.name ?: ""); setSelection((file.name ?: "").length) }
        AlertDialog.Builder(this)
            .setTitle("rename")
            .setView(edit)
            .setPositiveButton("rename") { _, _ ->
                val newName = edit.text.toString().trim()
                if (newName.isNotBlank() && file.renameTo(newName)) reload()
                else Toast.makeText(this, "Rename failed", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    private fun confirmDelete(message: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton("delete") { _, _ -> action() }
            .setNegativeButton("cancel", null)
            .show()
    }

    // ------------------------------------------------------------ folder pick

    private fun pickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK_FOLDER)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_FOLDER || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) { }
        saveSafRoot(uri)
        mode = Mode.Roots
        backStack.clear()
        reload()
    }

    private inner class FilesAdapter : BaseAdapter() {
        override fun getCount(): Int = entries.size
        override fun getItem(position: Int): Entry = entries[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val entry = entries[position]
            val row = convertView as? LinearLayout ?: LinearLayout(this@FilesActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(SettingsUi.dp(this@FilesActivity, 10), SettingsUi.dp(this@FilesActivity, 11),
                    SettingsUi.dp(this@FilesActivity, 10), SettingsUi.dp(this@FilesActivity, 11))
                background = SettingsUi.rounded(this@FilesActivity, theme.surface, 14)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = SettingsUi.dp(this@FilesActivity, 8)
                }
                val icon = SettingsUi.text(this@FilesActivity, "📁", 20f, theme.fg).apply { tag = "icon" }
                addView(icon)
                val texts = LinearLayout(this@FilesActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    tag = "texts"
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = SettingsUi.dp(this@FilesActivity, 12) }
                }
                texts.addView(SettingsUi.text(this@FilesActivity, "", 16f, theme.fg).apply { tag = "name" })
                texts.addView(SettingsUi.text(this@FilesActivity, "", 12f, theme.dim).apply { tag = "sub" })
                addView(texts)
            }
            (row.findViewWithTag<TextView>("icon")).text = if (entry.isDir) "📁" else "📄"
            val texts = row.findViewWithTag<LinearLayout>("texts")
            (texts.getChildAt(0) as TextView).text = entry.name
            (texts.getChildAt(1) as TextView).text = entry.subtitle
            return row
        }
    }

    companion object {
        private const val REQ_PICK_FOLDER = 44
    }
}
