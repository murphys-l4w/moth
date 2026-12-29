package dev.moth.store

import android.content.Context
import android.util.Log
import dev.moth.MothSettings
import dev.moth.arch.ArchBootstrap
import dev.moth.widget.MothWidgetProvider
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Widget store: community widget packs published as a simple catalog.json
 * on GitHub (see store/catalog.json in the repo for the schema). The store
 * fetches a catalog from a configurable source URL (default: this repo),
 * lets you preview/apply a widget — applying merges its whitelisted config
 * keys into ~/.moth/widget.json (and applies its theme preset if named) —
 * and falls back to built-in presets when offline.
 *
 * Anyone can publish: put a catalog.json at store/catalog.json in their
 * repo and point Moth's store source at it (repo URL works too).
 */
object StoreManager {

    const val DEFAULT_SOURCE =
        "https://raw.githubusercontent.com/murphys-l4w/moth/main/store/catalog.json"

    private const val PREFS = "moth_store"
    private const val KEY_SOURCE = "source_url"

    data class StoreWidget(
        val id: String,
        val name: String,
        val author: String,
        val description: String,
        val face: String,
        val tags: List<String>,
        val themePreset: String?,
        val config: JSONObject,
        val sourceUrl: String,
        // v2 store fields (Omalauncher-style listings)
        val category: String = "other",
        val size: String = "4x3",
        val rating: Double = 0.0,
        val version: String = "1.0.0",
        val license: String = "MIT",
        val previewUrl: String = "",
        val packages: List<String> = emptyList(),
        val commands: List<String> = emptyList(),
        val permissions: List<String> = emptyList()
    )

    fun sourceUrl(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SOURCE, DEFAULT_SOURCE) ?: DEFAULT_SOURCE

    fun setSourceUrl(context: Context, url: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SOURCE, url).apply()
    }

    /** Accepts a raw catalog URL, a github.com repo URL, owner/repo, or a raw file URL. */
    fun resolveSourceUrl(input: String): String {
        val trimmed = input.trim()
        return when {
            trimmed.isEmpty() -> DEFAULT_SOURCE
            trimmed.contains("raw.githubusercontent.com") -> trimmed
            trimmed.startsWith("https://github.com/") || trimmed.startsWith("http://github.com/") -> {
                val slug = trimmed.removePrefix("https://github.com/")
                    .removePrefix("http://github.com/")
                    .trim('/').removeSuffix(".git")
                "https://raw.githubusercontent.com/$slug/HEAD/store/catalog.json"
            }
            trimmed.count { it == '/' } == 1 && !trimmed.contains(' ') && !trimmed.contains(':') ->
                "https://raw.githubusercontent.com/$trimmed/HEAD/store/catalog.json"
            else -> trimmed
        }
    }

    /** Fetches + parses the catalog. Callback on a background thread. */
    fun fetchCatalog(context: Context, callback: (List<StoreWidget>?, String?) -> Unit) {
        val url = sourceUrl(context)
        Thread {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.setRequestProperty("User-Agent", "Moth/store (Android widget store)")
                conn.setRequestProperty("Accept", "application/json")
                val code = conn.responseCode
                if (code !in 200..299) throw java.io.IOException("HTTP $code")
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                callback(parseCatalog(JSONObject(text)), null)
            } catch (e: Exception) {
                Log.w("MothStore", "catalog fetch failed from $url", e)
                callback(null, e.message ?: e.toString())
            }
        }.apply { name = "moth-store-fetch"; isDaemon = true }.start()
    }

    fun parseCatalog(root: JSONObject): List<StoreWidget> {
        val widgets = root.optJSONArray("widgets") ?: return emptyList()
        val out = mutableListOf<StoreWidget>()
        for (i in 0 until widgets.length()) {
            val item = widgets.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val name = item.optString("name")
            if (id.isBlank() || name.isBlank()) continue
            val tags = mutableListOf<String>()
            val tagsJson = item.optJSONArray("tags")
            if (tagsJson != null) for (t in 0 until tagsJson.length()) {
                tagsJson.optString(t).takeIf { it.isNotBlank() }?.let { tags.add(it) }
            }
            fun stringList(key: String): List<String> {
                val arr = item.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            }
            out.add(
                StoreWidget(
                    id = id,
                    name = name,
                    author = item.optString("author", "unknown"),
                    description = item.optString("description"),
                    face = item.optString("face", "terminal"),
                    tags = tags,
                    themePreset = item.optString("themePreset").ifBlank { null },
                    config = item.optJSONObject("config") ?: JSONObject(),
                    sourceUrl = item.optString("sourceUrl"),
                    category = item.optString("category").ifBlank { tags.firstOrNull() ?: "other" },
                    size = item.optString("size", "4x3"),
                    rating = item.optDouble("rating", 0.0),
                    version = item.optString("version", "1.0.0"),
                    license = item.optString("license", "MIT"),
                    previewUrl = item.optString("previewUrl"),
                    packages = stringList("packages"),
                    commands = stringList("commands"),
                    permissions = stringList("permissions")
                )
            )
        }
        return out
    }

    /** Offline fallback: a few built-in packs mirroring the repo catalog's headliners. */
    fun builtinWidgets(): List<StoreWidget> = listOf(
        StoreWidget(
            id = "builtin-midnight", name = "Midnight Terminal (built-in)",
            author = "Moth", description = "Vantablack frosted glass, soft corners, quiet grain.",
            face = "terminal", tags = listOf("dark", "frost"), themePreset = "Vantablack",
            config = JSONObject()
                .put("cornerRadiusDp", 24).put("borderWidthDp", 0)
                .put("frostOpacity", 0.8).put("grain", 20),
            sourceUrl = "https://github.com/murphys-l4w/moth"
        ),
        StoreWidget(
            id = "builtin-tokyo", name = "Tokyo Night (built-in)",
            author = "Moth", description = "Omarchy Tokyo Night across app, widget and terminal.",
            face = "terminal", tags = listOf("theme", "blue"), themePreset = "Tokyo Night",
            config = JSONObject().put("frostOpacity", 0.82).put("grain", 14),
            sourceUrl = "https://github.com/murphys-l4w/moth"
        ),
        StoreWidget(
            id = "builtin-clock", name = "Clock Minimal (built-in)",
            author = "Moth", description = "Just the time, huge and calm.",
            face = "clock", tags = listOf("clock", "minimal"), themePreset = "Vantablack",
            config = JSONObject(),
            sourceUrl = "https://github.com/murphys-l4w/moth"
        )
    )

    private val ALLOWED_KEYS = listOf(
        "title", "openLabel", "statusPrefix", "terminalTextSizeSp", "terminalLines",
        "fg", "accent", "dim", "bg", "bgGradientEnd",
        "frostEnabled", "frostOpacity", "grain", "face", "contentCommand", "wallpaperEnabled",
        "cornerRadiusDp", "borderWidthDp", "widgetPaddingDp",
        "showClock", "showQuickButtons", "quickButtons"
    )

    /**
     * Applies a store widget: theme preset first (if named), then merges the
     * pack's whitelisted config keys over the current widget config and
     * re-renders all widgets. Remote values are length-capped; numeric
     * ranges are re-clamped by WidgetConfig.load.
     */
    fun applyWidget(context: Context, widget: StoreWidget) {
        widget.themePreset?.let { presetName ->
            MothSettings.PRESETS.firstOrNull { it.name.equals(presetName, ignoreCase = true) }
                ?.let { MothSettings.applyPreset(context, it) }
        }
        val slot = dev.moth.MothSession.activeSlot
        if (slot > 0) {
            // Per-widget tab: overlay the pack onto this slot only, leaving
            // the main tab and other widgets untouched.
            val patch = JSONObject()
            for (key in ALLOWED_KEYS) {
                if (!widget.config.has(key)) continue
                val value = widget.config.opt(key)
                val sanitized: Any? = when (value) {
                    is String -> value.take(if (key == "quickButtons") 300 else 160)
                    is JSONArray -> sanitizeButtons(value)
                    else -> value
                }
                if (sanitized != null) patch.put(key, sanitized)
            }
            if (!widget.config.has("face") && widget.face.isNotBlank()) {
                patch.put("face", widget.face)
            }
            dev.moth.widget.WidgetConfig.saveOverlay(context, slot, patch)
            MothWidgetProvider.updateAll(context)
            markInstalled(context, widget.id)
            val effCmd = dev.moth.widget.WidgetConfig.loadForSlot(context, slot).contentCommand.trim()
            if (effCmd.isNotBlank()) {
                dev.moth.arch.ProotShell.runWidgetContent(context, slot, effCmd) {
                    MothWidgetProvider.updateAll(context)
                }
            }
            return
        }
        // Slot 0 (main tab): merge into the global config file as before.
        // Start from the current config file so unmentioned keys survive.
        val file = ArchBootstrap.widgetConfigFile(context)
        val current = try {
            JSONObject(file.readText())
        } catch (_: Exception) {
            JSONObject(dev.moth.widget.WidgetConfig.DEFAULT_JSON)
        }
        for (key in ALLOWED_KEYS) {
            if (!widget.config.has(key)) continue
            val value = widget.config.opt(key)
            val sanitized: Any? = when (value) {
                is String -> value.take(if (key == "quickButtons") 300 else 160)
                is JSONArray -> sanitizeButtons(value)
                else -> value
            }
            if (sanitized != null) current.put(key, sanitized)
        }
        // A pack's declared face wins if its config didn't carry one.
        if (!widget.config.has("face") && widget.face.isNotBlank()) {
            current.put("face", widget.face)
        }
        file.parentFile?.mkdirs()
        file.writeText(current.toString(2) + "\n")
        MothWidgetProvider.updateAll(context)
        markInstalled(context, widget.id)
        // Real widgets do things: run their content command now.
        val cmd = current.optString("contentCommand").trim()
        if (cmd.isNotBlank()) {
            dev.moth.arch.ProotShell.runWidgetContent(context, 0, cmd) {
                MothWidgetProvider.updateAll(context)
            }
        }
    }

    // -- installed tracking ----------------------------------------------------

    fun installedIds(context: Context): Set<String> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet("installed_ids", emptySet()).orEmpty()

    fun markInstalled(context: Context, id: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val set = prefs.getStringSet("installed_ids", emptySet()).orEmpty().toMutableSet()
        set.add(id)
        prefs.edit().putStringSet("installed_ids", set).apply()
    }

    fun isInstalled(context: Context, id: String): Boolean = installedIds(context).contains(id)

    // -- make-a-widget wizard ---------------------------------------------------

    fun slugify(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            .ifBlank { "widget" } + "-" + System.currentTimeMillis().toString(36)

    /** Builds (but does not apply) a user-made widget pack. */
    fun buildCustomWidget(
        name: String,
        author: String,
        description: String,
        face: String,
        contentCommand: String,
        quickLabel: String,
        quickCommand: String,
        themePreset: String?
    ): StoreWidget {
        val cfg = JSONObject()
        if (face.isNotBlank()) cfg.put("face", face)
        if (contentCommand.isNotBlank()) cfg.put("contentCommand", contentCommand.take(400))
        if (quickLabel.isNotBlank() && quickCommand.isNotBlank()) {
            cfg.put(
                "quickButtons",
                org.json.JSONArray()
                    .put(JSONObject().put("label", quickLabel.take(40)).put("command", quickCommand.take(300)))
            )
        }
        return StoreWidget(
            id = slugify(name),
            name = name,
            author = author.ifBlank { "me" },
            description = description,
            face = face.ifBlank { "terminal" },
            tags = listOf("custom"),
            themePreset = themePreset,
            config = cfg,
            sourceUrl = "",
            category = "custom",
            size = "4x3",
            rating = 0.0,
            version = "1.0.0",
            license = "MIT",
            previewUrl = "",
            packages = emptyList(),
            commands = listOfNotNull(contentCommand.takeIf { it.isNotBlank() }),
            permissions = emptyList()
        )
    }

    /** The catalog.json entry for [widget], ready to paste into a fork's store/catalog.json. */
    fun catalogEntryJson(widget: StoreWidget): JSONObject {
        val entry = JSONObject()
            .put("id", widget.id)
            .put("name", widget.name)
            .put("author", widget.author)
            .put("description", widget.description)
            .put("category", widget.category)
            .put("size", widget.size)
            .put("rating", 0)
            .put("version", widget.version)
            .put("license", widget.license)
            .put("face", widget.face)
            .put("tags", org.json.JSONArray(widget.tags))
            .put("previewUrl", widget.previewUrl)
            .put("packages", org.json.JSONArray(widget.packages))
            .put("commands", org.json.JSONArray(widget.commands))
            .put("permissions", org.json.JSONArray(widget.permissions))
            .put("config", widget.config)
            .put("sourceUrl", "https://github.com/murphys-l4w/moth")
        widget.themePreset?.let { entry.put("themePreset", it) }
        return entry
    }

    /** Renders a preview bitmap for a widget (no caching — for live wizard preview). */
    fun renderPreviewBitmap(context: Context, widget: StoreWidget): android.graphics.Bitmap? {
        return try {
            renderPreviewBitmapFull(context, widget)
        } catch (_: Exception) {
            null
        }
    }

    private fun renderPreviewBitmapFull(context: Context, widget: StoreWidget): android.graphics.Bitmap? {
        run {
            try {
            fun color(key: String, fallback: Int): Int = try {
                android.graphics.Color.parseColor(widget.config.optString(key))
            } catch (_: Exception) {
                fallback
            }
            val bg = color("bg", 0xFF000000.toInt())
            val end = color("bgGradientEnd", 0xFF1C1C1C.toInt())
            val fg = color("fg", 0xFFFFFFFF.toInt())
            val accent = color("accent", 0xFFFFFFFF.toInt())
            val bmp = android.graphics.Bitmap.createBitmap(800, 500, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.shader = android.graphics.LinearGradient(
                0f, 0f, 800f, 500f, bg, end, android.graphics.Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, 800f, 500f, paint)
            paint.shader = android.graphics.RadialGradient(
                620f, 120f, 320f,
                (40 shl 24) or (accent and 0xFFFFFF), accent and 0x00FFFFFF,
                android.graphics.Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, 800f, 500f, paint)
            paint.shader = null
            paint.typeface = android.graphics.Typeface.MONOSPACE
            paint.color = fg
            paint.textSize = 40f
            canvas.drawText(widget.name.take(28), 48f, 96f, paint)
            paint.textSize = 26f
            paint.color = accent
            when (widget.face) {
                "clock" -> {
                    paint.textSize = 120f
                    paint.color = fg
                    val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date())
                    canvas.drawText(time, 48f, 300f, paint)
                }
                "sysinfo" -> {
                    paint.color = fg
                    dev.moth.widget.MothWidgetProvider.sysinfoText(context)
                        .lines().take(6).forEachIndexed { i, line ->
                            canvas.drawText(line.take(44), 48f, 180f + i * 44f, paint)
                        }
                }
                else -> {
                    val cmd = widget.config.optString("contentCommand").replace("%-", "")
                    val sample = if (cmd.isNotBlank()) "❯ ${cmd.take(30)}" else "❯ ls"
                    canvas.drawText(sample, 48f, 210f, paint)
                    paint.color = fg
                    canvas.drawText("Documents   Projects", 48f, 262f, paint)
                    canvas.drawText("notes.md   run.sh", 48f, 306f, paint)
                }
            }
            return bmp
        } catch (_: Exception) { /* preview is cosmetic */
            return null
        }
        }
    }

    /** Renders and caches a preview bitmap for [widget] (store cards/detail). */
    fun generateAndCachePreview(context: Context, widget: StoreWidget) {
        val bmp = renderPreviewBitmap(context, widget) ?: return
        try {
            val dir = java.io.File(context.cacheDir, "store-previews").apply { mkdirs() }
            val safeId = widget.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
            java.io.FileOutputStream(java.io.File(dir, "$safeId.img")).use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
        } catch (_: Exception) { /* preview is cosmetic */
        }
    }

    private fun sanitizeButtons(array: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until minOf(array.length(), 3)) {
            val item = array.optJSONObject(i) ?: continue
            val label = item.optString("label").take(40)
            val command = item.optString("command").take(300)
            if (label.isBlank() || command.isBlank()) continue
            out.put(JSONObject().put("label", label).put("command", command))
        }
        return out
    }
}
