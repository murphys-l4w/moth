package dev.moth.arch

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.system.Os
import android.util.Log
import dev.moth.MothSettings
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Downloads and installs a real Arch Linux rootfs (Arch Linux ARM) into the
 * app's private storage, and locates/extracts the bundled PRoot binary.
 *
 * No root required: PRoot fakes the rootfs view of the filesystem for the
 * shell process. Real phones are arm64-v8a; x86_64 (most emulators) has no
 * upstream Arch Linux ARM build, so it reports "unsupported" for now instead
 * of silently installing an ARM image that cannot run.
 */
object ArchBootstrap {

    fun rootfsDir(context: Context): File = File(context.filesDir, "arch-rootfs")

    /** True when running inside Waydroid (desktop-like host, /data shared). */
    fun isWaydroid(): Boolean =
        android.os.Build.FINGERPRINT.contains("waydroid", ignoreCase = true) ||
            android.os.Build.MODEL.contains("waydroid", ignoreCase = true) ||
            File("/system/etc/waydroid.ini").exists() ||
            File("/init.waydroid.rc").exists()

    /**
     * A rootfs backup previously saved to shared storage
     * (Downloads/moth-arch-backup.tar.gz via MediaStore on Android 10+,
     * or the app's external download dir on older versions). Lets a fresh
     * install (e.g. in Waydroid) reuse a host/phone backup instead of
     * re-downloading ~800 MB.
     */
    fun findSharedBackup(context: Context): Uri? {
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val projection = arrayOf(android.provider.MediaStore.Downloads._ID)
                val selection = "${android.provider.MediaStore.Downloads.DISPLAY_NAME} = ?"
                context.contentResolver.query(
                    collection, projection, selection,
                    arrayOf("moth-arch-backup.tar.gz"), null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        android.content.ContentUris.withAppendedId(collection, id)
                    } else null
                }
            } else {
                val f = File(
                    context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS),
                    "moth-arch-backup.tar.gz"
                )
                if (f.exists()) android.net.Uri.fromFile(f) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Widget customisation JSON; inside Arch it appears at ~/.moth/widget.json. */
    fun widgetConfigFile(context: Context): File = File(context.filesDir, "moth-widget.json")

    /** User-picked widget wallpaper image (frosted behind the widget tint). */
    fun wallpaperFile(context: Context): File = File(context.filesDir, "wallpaper.img")

    /**
     * Exports the active theme into Arch at ~/.config/moth/theme.env (+ theme.conf),
     * so Linux-side tools/shells share the phone theme. No-op without a rootfs.
     */
    fun writeThemeEnv(context: Context, theme: MothSettings.Theme, root: File = rootfsDir(context)) {
        try {
            if (!root.exists()) return
            fun hex(c: Int): String = String.format("#%06X", c and 0xFFFFFF)
            val dir = File(root, "root/.config/moth").apply { mkdirs() }
            val lines = listOf(
                "MOTH_THEME=\"${theme.name}\"",
                "MOTH_BG=\"${hex(theme.bg)}\"",
                "MOTH_SURFACE=\"${hex(theme.surface)}\"",
                "MOTH_FG=\"${hex(theme.fg)}\"",
                "MOTH_DIM=\"${hex(theme.dim)}\"",
                "MOTH_ACCENT=\"${hex(theme.accent)}\"",
                "MOTH_GRADIENT_END=\"${hex(theme.gradientEnd)}\""
            )
            File(dir, "theme.env").writeText(lines.joinToString("\n") { "export $it" } + "\n")
            File(dir, "theme.conf").writeText(lines.joinToString("\n") + "\n")
        } catch (_: Exception) { /* theme export is best-effort */
        }
    }

    private fun marker(context: Context): File = File(rootfsDir(context), ".moth-ready")

    fun isReady(context: Context): Boolean =
        marker(context).exists() && File(rootfsDir(context), "bin/bash").exists()

    /** tmux inside the rootfs (persistent per-tab sessions; installed at finalize). */
    fun tmuxAvailable(context: Context): Boolean =
        File(rootfsDir(context), "usr/bin/tmux").exists()

    fun abi(): String =
        Build.SUPPORTED_ABIS.firstOrNull { it in SUPPORTED } ?: Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"

    /**
     * Rootfs tarball sources for this device, best first. The canonical
     * os.archlinuxarm.org host currently serves an SSL certificate whose
     * name doesn't match the hostname, which Android rejects outright —
     * so the well-known ALARM mirrors go first and upstream is the fallback.
     * x86_64 (Waydroid/emulators) uses the official archlinux-bootstrap
     * .tar.zst instead — native-speed Arch on x86_64 hosts.
     */
    fun rootfsUrls(): List<String> {
        return when (abi()) {
            "arm64-v8a" -> listOf(
                "https://mirror.csclub.uwaterloo.ca/archlinuxarm/os/ArchLinuxARM-aarch64-latest.tar.gz",
                "https://mirrors.dotsrc.org/archlinuxarm/os/ArchLinuxARM-aarch64-latest.tar.gz",
                "https://os.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz"
            )
            "armeabi-v7a" -> listOf(
                "https://mirror.csclub.uwaterloo.ca/archlinuxarm/os/ArchLinuxARM-armv7-latest.tar.gz",
                "https://mirrors.dotsrc.org/archlinuxarm/os/ArchLinuxARM-armv7-latest.tar.gz",
                "https://os.archlinuxarm.org/os/ArchLinuxARM-armv7-latest.tar.gz"
            )
            "x86_64" -> listOf(
                "https://mirror.csclub.uwaterloo.ca/archlinux/archlinux-bootstrap.tar.zst",
                "https://mirrors.dotsrc.org/archlinux/archlinux-bootstrap.tar.zst",
                "https://geo.mirror.pkgbuild.com/archlinux-bootstrap.tar.zst"
            )
            else -> emptyList()
        }
    }

    /** True for the x86_64 bootstrap (.tar.zst) rootfs. */
    fun isBootstrapTar(): Boolean = abi() == "x86_64"

    fun rootfsUrl(): String? = rootfsUrls().firstOrNull()

    /**
     * The extracted PRoot prefix: filesDir/moth-prefix/{bin,lib,libexec},
     * mirroring the layout tools/get-proot.sh bundles under
     * assets/proot/<abi>/prefix/. Termux-built PRoot binaries hardcode the
     * com.termux loader/library paths, so callers must also apply [prootEnv].
     */
    fun prefixDir(context: Context): File = File(context.filesDir, "moth-prefix")

    fun prootFile(context: Context): File? {
        installProot(context)
        val bin = File(prefixDir(context), "bin/proot")
        return if (bin.exists()) bin else null
    }

    /** Env vars that repoint a Termux PRoot binary at our extracted prefix. */
    fun prootEnv(context: Context): Map<String, String> {
        val prefix = prefixDir(context)
        if (!File(prefix, "bin/proot").exists()) return emptyMap()
        val tmpDir = File(context.filesDir, "tmp").apply { mkdirs() }
        return mapOf(
            "LD_LIBRARY_PATH" to File(prefix, "lib").absolutePath,
            "PROOT_LOADER" to File(prefix, "libexec/proot/loader").absolutePath,
            "PROOT_LOADER_32" to File(prefix, "libexec/proot/loader32").absolutePath,
            "PROOT_TMP_DIR" to tmpDir.absolutePath,
            // Seccomp acceleration intermittently kills PRoot on some Android
            // kernels; ptrace-only mode is slower but reliable for a shell.
            "PROOT_NO_SECCOMP" to "1"
        )
    }

    private fun installProot(context: Context) {
        val prefix = prefixDir(context)
        val bin = File(prefix, "bin/proot")
        if (bin.exists() && File(prefix, "libexec/proot/loader").exists()) return
        try {
            copyAssetTree(context, "proot/${abi()}/prefix", prefix)
            bin.setExecutable(true, true)
            File(prefix, "libexec/proot/loader").setExecutable(true, true)
            File(prefix, "libexec/proot/loader32").setExecutable(true, true)
        } catch (_: Exception) {
            // Not bundled (run tools/get-proot.sh, then rebuild) — callers
            // treat a missing binary as "setup needed", not a crash.
        }
    }

    private fun copyAssetTree(context: Context, assetPath: String, dest: File) {
        val children = context.assets.list(assetPath)
        if (children.isNullOrEmpty()) {
            dest.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                FileOutputStream(dest).use { input.copyTo(it) }
            }
            try { Os.chmod(dest.absolutePath, 0b111_101_101) } catch (_: Exception) {}
            return
        }
        dest.mkdirs()
        children.forEach { child -> copyAssetTree(context, "$assetPath/$child", File(dest, child)) }
    }

    /**
     * Downloads the rootfs and extracts it. Blocking — call from a background
     * thread. [onProgress] is (downloadedBytes, totalBytes); total may be -1.
     */
    fun install(
        context: Context,
        onProgress: (downloaded: Long, total: Long) -> Unit,
        onExtracting: (files: Int, extractedBytes: Long) -> Unit = { _, _ -> }
    ) {
        val urls = rootfsUrls()
        if (urls.isEmpty()) {
            throw IllegalStateException("No Arch Linux ARM rootfs exists for ABI ${abi()} yet (x86_64 emulator support is on the roadmap).")
        }

        val root = rootfsDir(context)

        // Rescue path: a previous attempt finished extracting but died before
        // finalising (e.g. the v1.0.0 resolv.conf bug). Don't re-download ~800 MB.
        if (looksComplete(root)) {
            finalizeInstall(context, root)
            return
        }

        val tarball = File(context.cacheDir, if (isBootstrapTar()) "arch-rootfs.tar.zst" else "arch-rootfs.tar.gz")
        var lastError: Exception? = null
        val sharedBackup = findSharedBackup(context)
        if (sharedBackup != null) {
            try {
                context.contentResolver.openInputStream(sharedBackup)?.use { input ->
                    FileOutputStream(tarball).use { output ->
                        val buf = ByteArray(256 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            output.write(buf, 0, n)
                            done += n
                            onProgress(done, -1)
                        }
                    }
                } ?: throw java.io.IOException("couldn't open shared backup")
                lastError = null
            } catch (e: Exception) {
                lastError = e
                tarball.delete()
            }
        }
        if (lastError != null || !tarball.exists() || tarball.length() == 0L) {
            for (url in urls) {
                try {
                    download(url, tarball, onProgress)
                    lastError = null
                    break
                } catch (e: Exception) {
                    lastError = e
                    tarball.delete()
                }
            }
            if (lastError != null) throw lastError
        }

        root.deleteRecursively()
        root.mkdirs()
        extractArchive(tarball, root, onExtracting)
        tarball.delete()
        // The x86 bootstrap tarball nests everything under root.x86_64/;
        // flatten it to the rootfs root our code expects.
        if (isBootstrapTar()) {
            val nested = File(root, "root.x86_64")
            if (nested.isDirectory) {
                nested.listFiles()?.forEach { child ->
                    if (!child.renameTo(File(root, child.name))) {
                        child.copyRecursively(File(root, child.name), overwrite = true)
                        child.deleteRecursively()
                    }
                }
                nested.deleteRecursively()
            }
        }

        finalizeInstall(context, root)
    }

    /**
     * Streams the whole rootfs as .tar.gz to [out] (backup). Blocking —
     * call from a thread. [onProgress] reports extracted-so-far bytes.
     */
    fun backupRootfs(context: Context, out: java.io.OutputStream, onProgress: (Long) -> Unit) {
        val root = rootfsDir(context)
        require(root.exists()) { "Arch rootfs not found (nothing to back up)" }
        val tar = org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(
            org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream(
                java.io.BufferedOutputStream(out, 256 * 1024)
            )
        )
        tar.setLongFileMode(org.apache.commons.compress.archivers.tar.TarArchiveOutputStream.LONGFILE_POSIX)
        var done = 0L
        var lastReport = 0L
        val buf = ByteArray(256 * 1024)
        root.walkTopDown().forEach { file ->
            val rel = file.relativeTo(root).path.replace(File.separatorChar, '/')
            if (rel.isEmpty()) return@forEach
            val isLink = try { Files.isSymbolicLink(file.toPath()) } catch (_: Exception) { false }
            val name = if (file.isDirectory && !isLink) "./$rel/" else "./$rel"
            val entry = org.apache.commons.compress.archivers.tar.TarArchiveEntry(name)
            entry.mode = try {
                var mode = 0
                for (p in Files.getPosixFilePermissions(file.toPath())) {
                    mode = mode or when (p) {
                        java.nio.file.attribute.PosixFilePermission.OWNER_READ -> 256
                        java.nio.file.attribute.PosixFilePermission.OWNER_WRITE -> 128
                        java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE -> 64
                        java.nio.file.attribute.PosixFilePermission.GROUP_READ -> 32
                        java.nio.file.attribute.PosixFilePermission.GROUP_WRITE -> 16
                        java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE -> 8
                        java.nio.file.attribute.PosixFilePermission.OTHERS_READ -> 4
                        java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE -> 2
                        java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE -> 1
                        else -> 0
                    }
                }
                if (mode == 0) throw IllegalStateException("no mode") else mode
            } catch (_: Exception) {
                if (file.isDirectory) 493 else 420 // 0755 / 0644
            }
            when {
                isLink -> {
                    entry.linkName = Files.readSymbolicLink(file.toPath()).toString()
                    entry.size = 0
                    tar.putArchiveEntry(entry)
                    tar.closeArchiveEntry()
                }
                file.isDirectory -> {
                    entry.size = 0
                    tar.putArchiveEntry(entry)
                    tar.closeArchiveEntry()
                }
                else -> {
                    entry.size = file.length()
                    tar.putArchiveEntry(entry)
                    file.inputStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            tar.write(buf, 0, n)
                            done += n
                            if (done - lastReport > 16 * 1024 * 1024) {
                                lastReport = done
                                onProgress(done)
                            }
                        }
                    }
                    tar.closeArchiveEntry()
                }
            }
        }
        tar.finish()
        tar.close()
        onProgress(done)
    }

    /**
     * Restores a backup made by [backupRootfs]: replaces the rootfs, then
     * finalizes (resolv.conf, helpers, keyring, tmux). Blocking.
     */
    fun restoreRootfs(context: Context, input: java.io.InputStream, onProgress: (Long) -> Unit) {
        val cacheFile = File(context.cacheDir, "restore.tar.gz")
        var copied = 0L
        input.use { ins ->
            FileOutputStream(cacheFile).use { outStream ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n == -1) break
                    outStream.write(buf, 0, n)
                    copied += n
                    onProgress(copied)
                }
            }
        }
        val root = rootfsDir(context)
        root.deleteRecursively()
        root.mkdirs()
        extractArchive(cacheFile, root) { _, bytes -> onProgress(bytes) }
        cacheFile.delete()
        finalizeInstall(context, root)
    }

    private fun looksComplete(root: File): Boolean =
        (File(root, "usr/bin/bash").exists() || File(root, "bin/bash").exists()) &&
            File(root, "etc/os-release").exists() &&
            File(root, "usr/bin/pacman").exists()

    private fun finalizeInstall(context: Context, root: File) {
        // The ALARM image ships /etc/resolv.conf as a symlink to
        // /run/systemd/resolve/resolv.conf, which doesn't exist in the
        // extracted tree (writing through it throws ENOENT). Remove the
        // link itself first, then write plain nameservers (PRoot has no
        // systemd-resolved, so a regular file is what pacman needs).
        val resolv = File(root, "etc/resolv.conf").toPath()
        try { Files.deleteIfExists(resolv) } catch (_: Exception) {}
        resolv.toFile().writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")

        ensureHelpers(context, root)

        // One-time pacman keyring init inside Arch (background thread here).
        // Without it, `pacman -Sy` fails signature/trust checks on a fresh
        // rootfs — a common reason "pacman can't download anything".
        try {
            val (code, out) = ProotShell.runInArch(
                context,
                "pacman-key --init && pacman-key --populate archlinuxarm",
                240
            )
            if (code != 0) Log.w("Moth", "pacman-key init exited $code: ${out.take(300)}")
        } catch (e: Exception) {
            Log.w("Moth", "pacman-key init failed (non-fatal)", e)
        }

        // tmux for persistent per-tab sessions (best effort; sessions fall
        // back to plain bash until it lands, then ensureTmuxAsync retries).
        try {
            val (code, out) = ProotShell.runInArch(
                context,
                "pacman -Sy --noconfirm --needed tmux",
                900
            )
            if (code != 0) Log.w("Moth", "tmux install exited $code: ${out.take(300)}")
        } catch (e: Exception) {
            Log.w("Moth", "tmux install failed (non-fatal)", e)
        }

        File(root, ".moth-extracted").createNewFile()
        marker(context).createNewFile()
    }

    /**
     * Installs/updates the in-Arch helpers: ~/.moth/widget.json symlink and
     * /usr/local/bin/moth-widget + moth-setup-opencode. Idempotent; also
     * called on app start so rootfses installed by older Moth versions get
     * backfilled without reinstalling Arch.
     */
    fun ensureHelpers(context: Context, root: File = rootfsDir(context)) {
        // Widget customisation, editable from inside Arch (e.g. by OpenCode):
        // ~/.moth/widget.json -> /host/moth-widget.json (filesDir is bound at /host).
        try {
            val mothDir = File(root, "root/.moth").apply { mkdirs() }
            val link = File(mothDir, "widget.json").toPath()
            if (!Files.isSymbolicLink(link)) {
                Files.deleteIfExists(link)
                Files.createSymbolicLink(link, Paths.get("/host/moth-widget.json"))
            }
        } catch (_: Exception) { /* cosmetic; /host/moth-widget.json still works */ }

        // PATH for user-installed tools. Login shells source /etc/profile
        // (and profile.d), which resets PATH — so both profile.d and .bashrc
        // get the export; ProotShell.env also seeds it for non-login shells.
        // This is what makes curl-installed OpenCode (~/.opencode/bin) runnable.
        try {
            val profileDir = File(root, "etc/profile.d").apply { mkdirs() }
            File(profileDir, "moth.sh").writeText(
                "export PATH=\"\$HOME/.opencode/bin:\$HOME/.local/bin:\$PATH\"\n" +
                    "[ -f \"\$HOME/.config/moth/theme.env\" ] && . \"\$HOME/.config/moth/theme.env\"\n"
            )
        } catch (_: Exception) { }
        try {
            MothSettings.init(context)
            writeThemeEnv(context, MothSettings.theme(context), root)
        } catch (_: Exception) { }
        try {
            val bashrc = File(root, "root/.bashrc")
            val existing = if (bashrc.exists()) bashrc.readText() else ""
            if (!existing.contains(".opencode/bin")) {
                bashrc.parentFile?.mkdirs()
                bashrc.appendText(
                    "\n# Moth: user-installed tools (OpenCode etc.)\n" +
                        "export PATH=\"\$HOME/.opencode/bin:\$HOME/.local/bin:\$PATH\"\n"
                )
            }
        } catch (_: Exception) { }

        // pacman in PRoot: its sandbox (user namespaces / download-user
        // dropping) cannot work under ptrace fake-root, so disable it.
        // Without this `pacman -Sy/-S` fails inside PRoot on modern Arch.
        try {
            val conf = File(root, "etc/pacman.conf")
            if (conf.exists()) {
                val lines = conf.readLines().toMutableList()
                if (lines.none { it.trim() == "DisableSandbox" }) {
                    val optionsIdx = lines.indexOfFirst { it.trim() == "[options]" }
                    if (optionsIdx >= 0) {
                        lines.add(optionsIdx + 1, "DisableSandbox")
                        conf.writeText(lines.joinToString("\n") + "\n")
                    }
                }
            }
        } catch (_: Exception) { }

        // Helper commands inside Arch: moth-widget (edit widget config) and
        // moth-setup-opencode (install OpenCode CLI).
        for (script in listOf("moth-widget", "moth-setup-opencode")) {
            try {
                val dest = File(root, "usr/local/bin/$script")
                dest.parentFile?.mkdirs()
                context.assets.open("scripts/$script").use { input ->
                    FileOutputStream(dest).use { input.copyTo(it) }
                }
                dest.setExecutable(true, false)
                try { Os.chmod(dest.absolutePath, 0b111_101_101) } catch (_: Exception) {}
            } catch (_: Exception) { /* helpers are optional */ }
        }
    }

    private fun download(url: String, dest: File, onProgress: (Long, Long) -> Unit) {
        dest.delete()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 30_000
        conn.readTimeout = 120_000
        conn.setRequestProperty("User-Agent", "Moth/1.0 (Android; Arch Linux installer)")
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw java.io.IOException("HTTP $code downloading rootfs from $url")
        }
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(256 * 1024)
                var downloaded = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    output.write(buf, 0, n)
                    downloaded += n
                    onProgress(downloaded, total)
                }
            }
        }
    }

    private fun extractArchive(
        archive: File,
        destRoot: File,
        onExtracting: (files: Int, extractedBytes: Long) -> Unit = { _, _ -> }
    ) {
        val raw: java.io.InputStream = BufferedInputStream(FileInputStream(archive), 256 * 1024)
        val stream: java.io.InputStream = if (archive.name.endsWith(".zst")) {
            io.airlift.compress.zstd.ZstdInputStream(raw)
        } else {
            GzipCompressorInputStream(raw)
        }
        TarArchiveInputStream(stream).use { tar ->
            val buf = ByteArray(256 * 1024)
            var fileCount = 0
            var extractedBytes = 0L
            while (true) {
                val entry = tar.nextTarEntry ?: break
                val dest = File(destRoot, entry.name)
                // Zip-slip guard: never write outside the rootfs.
                if (!dest.canonicalPath.startsWith(destRoot.canonicalPath + File.separator) &&
                    dest.canonicalPath != destRoot.canonicalPath
                ) continue

                when {
                    entry.isDirectory -> dest.mkdirs()
                    entry.isSymbolicLink -> {
                        dest.parentFile?.mkdirs()
                        try {
                            if (dest.exists() || Files.isSymbolicLink(dest.toPath())) dest.delete()
                            Files.createSymbolicLink(dest.toPath(), Paths.get(entry.linkName))
                        } catch (_: Exception) { /* a broken link beats a crashed install */ }
                    }
                    entry.isLink -> {
                        // Hard link: tar carries no data for these, and the old
                        // symlink-with-archive-path fallback produced dangling
                        // links (e.g. coreutils applets). Copy the already
                        // extracted target's bytes instead.
                        dest.parentFile?.mkdirs()
                        try {
                            val target = File(destRoot, entry.linkName.removePrefix("./"))
                            if (target.exists() && target.isFile) {
                                if (dest.exists()) dest.delete()
                                target.inputStream().use { input ->
                                    FileOutputStream(dest).use { input.copyTo(it) }
                                }
                                extractedBytes += target.length()
                                try { Os.chmod(dest.absolutePath, entry.mode and 0x1FF) } catch (_: Exception) {}
                            }
                        } catch (_: Exception) { /* missing applet beats a crashed install */ }
                    }
                    else -> {
                        dest.parentFile?.mkdirs()
                        FileOutputStream(dest).use { out ->
                            while (true) {
                                val n = tar.read(buf)
                                if (n == -1) break
                                out.write(buf, 0, n)
                                extractedBytes += n
                            }
                        }
                        try { Os.chmod(dest.absolutePath, entry.mode and 0x1FF) } catch (_: Exception) {}
                    }
                }

                fileCount++
                if (fileCount % 250 == 0) onExtracting(fileCount, extractedBytes)
            }
            onExtracting(fileCount, extractedBytes)
        }
    }

    private val SUPPORTED = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
}
