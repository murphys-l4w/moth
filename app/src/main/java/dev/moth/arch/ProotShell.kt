package dev.moth.arch

import android.content.Context
import dev.moth.widget.WidgetState
import java.util.concurrent.TimeUnit

/**
 * Builds the PRoot command lines that enter the Arch rootfs, and runs
 * headless one-shot commands for the widget's quick-action buttons.
 *
 * Interactive shell:  proot -0 -r <rootfs> -b /dev -b /proc -b /sys
 *                     -b <filesDir>:/host -w /root /bin/bash -l
 * `-0` fakes uid 0 so pacman accepts being run; `--link2symlink` makes
 * hard-linked files in the tarball behave like symlinks (Android's
 * filesystem handling in app storage needs this).
 */
object ProotShell {

    data class SessionSpec(val program: String, val args: Array<String>, val cwd: String, val env: Array<String>)

    fun interactiveSession(context: Context, slot: Int = 0): SessionSpec? {
        val proot = ArchBootstrap.prootFile(context) ?: return null
        if (!ArchBootstrap.isReady(context)) return null
        // Persistent tabs: each slot runs inside its own tmux session
        // (moth-<slot>), so shells survive tab switches, activity restarts
        // and client (re)connects. tmux is installed at Arch install time;
        // until it lands (or if the install failed) we fall back to bash.
        val shellArgv: Array<String> = if (ArchBootstrap.tmuxAvailable(context)) {
            arrayOf(
                "/bin/bash", "-lc",
                // -A attaches if the session exists (survived process death),
                // creates it otherwise. Guard against a dead/empty session
                // whose shell exited (attach would show a blank pane).
                "tmux has-session -t moth-$slot 2>/dev/null && " +
                    "tmux list-panes -t moth-$slot -F '#{pane_dead}' 2>/dev/null | grep -qv '^1$' " +
                    "|| tmux kill-session -t moth-$slot 2>/dev/null; " +
                    "exec tmux new-session -A -s moth-$slot -e TERM=xterm-256color /bin/bash -l"
            )
        } else {
            ensureTmuxAsync(context)
            arrayOf("/bin/bash", "-l")
        }
        val args = prootArgs(context, proot).toTypedArray() + shellArgv
        return SessionSpec(
            program = proot.absolutePath,
            args = args,
            cwd = context.filesDir.absolutePath,
            env = env(context)
        )
    }

    @Volatile
    private var tmuxInstallStarted = false

    /** Installs tmux in the background (one attempt per process) if missing. */
    fun ensureTmuxAsync(context: Context) {
        if (tmuxInstallStarted || ArchBootstrap.tmuxAvailable(context)) return
        tmuxInstallStarted = true
        val appCtx = context.applicationContext
        Thread {
            try {
                val (code, out) = runInArch(appCtx, "pacman -Sy --noconfirm --needed tmux", 900)
                android.util.Log.i("Moth", "tmux install exit=$code ${out.take(200)}")
            } catch (t: Throwable) {
                android.util.Log.w("Moth", "tmux install failed (non-fatal)", t)
            }
        }.apply { name = "moth-tmux-install"; isDaemon = true }.start()
    }

    /** Headless: runs [command] in Arch, saves its tail to the widget slot, then [onDone]. */
    fun runQuickCommand(context: Context, slot: Int, command: String, onDone: () -> Unit) {
        Thread {
            try {
                val proot = ArchBootstrap.prootFile(context)
                if (proot == null || !ArchBootstrap.isReady(context)) {
                    WidgetState.save(
                        context, slot,
                        "\$ $command\n\n" + if (proot == null) {
                            "PRoot binary missing:\nrun tools/get-proot.sh\nthen rebuild Moth."
                        } else {
                            "Arch not installed yet.\nOpen Moth and tap\n\"Download & install\"."
                        },
                        status = "needs setup"
                    )
                    return@Thread
                }
                WidgetState.save(context, slot, WidgetState.lines(context, slot), status = "running: ${command.take(28)}…")

                val argv = prootArgs(context, proot) + listOf("/bin/bash", "-lc", command)
                val processBuilder = ProcessBuilder(argv)
                    .directory(context.filesDir)
                    .redirectErrorStream(true)
                env(context).forEach {
                    val (k, v) = it.split("=", limit = 2)
                    processBuilder.environment()[k] = v
                }
                val process = processBuilder.start()

                // Watchdog BEFORE reading: a command that hangs silently would
                // otherwise block the reader forever and the timeout below
                // would never be reached.
                Thread {
                    try {
                        Thread.sleep(180_000)
                        if (process.isAlive) process.destroyForcibly()
                    } catch (_: InterruptedException) {
                    }
                }.apply { name = "moth-quick-watchdog"; isDaemon = true }.start()

                val tail = ArrayDeque<String>()
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> tail.addLast(line); while (tail.size > 13) tail.removeFirst() }
                }
                if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()

                val output = "\$ $command\n" + tail.joinToString("\n")
                WidgetState.save(context, slot, output, status = "Arch Linux")
            } catch (e: Exception) {
                WidgetState.save(context, slot, "\$ $command\n\nfailed: ${e.message}", status = "error")
            } finally {
                onDone()
            }
        }.apply { name = "moth-quick-command" }.start()
    }

    /**
     * Runs a store widget's content command in Arch and stores its output
     * tail as the widget body (WidgetState.contentLines). Blocking work is
     * done on a thread; [onDone] runs when finished (any thread).
     */
    fun runWidgetContent(context: Context, slot: Int, command: String, onDone: () -> Unit = {}) {
        Thread {
            try {
                val proot = ArchBootstrap.prootFile(context)
                if (proot == null || !ArchBootstrap.isReady(context)) {
                    WidgetState.saveContent(
                        context, slot,
                        if (proot == null) "PRoot binary missing:\nrun tools/get-proot.sh\nthen rebuild Moth."
                        else "Arch not installed yet.\nOpen Moth and tap\n\"Download & install\"."
                    )
                } else {
                    val argv = prootArgs(context, proot) + listOf("/bin/bash", "-lc", command)
                    val (code, text) = captureProcess(context, argv, 120)
                    val tail = text.lines().dropLastWhile { it.isBlank() }.takeLast(14)
                    WidgetState.saveContent(
                        context, slot,
                        if (tail.isEmpty()) "(no output — exit $code)" else tail.joinToString("\n")
                    )
                }
            } catch (e: Exception) {
                WidgetState.saveContent(context, slot, "content command failed:\n${e.message}")
            } finally {
                onDone()
            }
        }.apply { name = "moth-widget-content" }.start()
    }

    /**
     * Runs the configured content command if it exists and hasn't run within
     * [minIntervalMs]. Called from terminal surfaces + widget updates.
     */
    fun runWidgetContentIfStale(context: Context, slot: Int, minIntervalMs: Long) {
        val cfg = dev.moth.widget.WidgetConfig.loadForSlot(context, slot)
        val command = cfg.contentCommand.trim()
        if (command.isBlank()) return
        val last = WidgetState.contentUpdatedAt(context, slot)
        if (System.currentTimeMillis() - last < minIntervalMs) return
        runWidgetContent(context, slot, command) {
            dev.moth.widget.MothWidgetProvider.updateAll(context)
        }
    }

    /**
     * Runs PRoot itself (not under a PTY) to find out why an interactive Arch
     * session might have died instantly. Blocking — call from a thread.
     * Returns a short human-readable diagnostic for the terminal/widget.
     */
    fun diagnoseProot(context: Context): String {
        val proot = ArchBootstrap.prootFile(context)
            ?: return "proot binary missing (assets not bundled?)"
        val out = StringBuilder()
        fun attempt(label: String, argv: List<String>, seconds: Long) {
            try {
                val (code, text) = captureProcess(context, argv, seconds)
                out.append("$label: exit=${if (code == -1) "timeout" else code}")
                val first = text.lineSequence().firstOrNull()?.trim().orEmpty()
                if (first.isNotEmpty()) out.append(" — ").append(first.take(160))
                out.append("\n")
            } catch (e: Exception) {
                out.append("$label: FAILED to exec: $e\n")
            }
        }
        attempt("proot --version", listOf(proot.absolutePath, "--version"), 10)
        if (ArchBootstrap.isReady(context)) {
            attempt(
                "proot -r rootfs /bin/true",
                prootArgs(context, proot) + listOf("/bin/true"), 20
            )
        }
        return out.toString().trim()
    }

    /** Runs a shell command inside Arch, capturing output. Blocking. */
    fun runInArch(context: Context, shellCommand: String, timeoutSeconds: Long): Pair<Int, String> {
        val proot = ArchBootstrap.prootFile(context) ?: return -1 to "proot binary missing"
        if (!ArchBootstrap.isReady(context)) return -1 to "Arch rootfs not ready"
        return captureProcess(
            context,
            prootArgs(context, proot) + listOf("/bin/bash", "-lc", shellCommand),
            timeoutSeconds
        )
    }

    /** Runs [argv] with the Arch/PRoot env, capturing combined output. Blocking. */
    fun captureProcess(context: Context, argv: List<String>, timeoutSeconds: Long): Pair<Int, String> {
        val pb = ProcessBuilder(argv)
            .directory(context.filesDir)
            .redirectErrorStream(true)
        env(context).forEach {
            val (k, v) = it.split("=", limit = 2)
            pb.environment()[k] = v
        }
        val process = pb.start()
        // Watchdog first: readText() blocks until EOF, so a hung process
        // with no output would otherwise block forever.
        Thread {
            try {
                Thread.sleep(timeoutSeconds * 1000)
                if (process.isAlive) process.destroyForcibly()
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true }.start()
        val text = process.inputStream.bufferedReader().readText()
        val done = process.waitFor(5, TimeUnit.SECONDS)
        val code = if (done) process.exitValue() else {
            process.destroyForcibly()
            -1
        }
        return code to text
    }

    private fun prootArgs(context: Context, proot: java.io.File): List<String> = listOf(
        proot.absolutePath,
        "-0",
        "--link2symlink",
        "-r", ArchBootstrap.rootfsDir(context).absolutePath,
        "-b", "/dev",
        "-b", "/proc",
        "-b", "/sys",
        "-b", "${context.filesDir.absolutePath}:/host",
        "-w", "/root"
    )

    fun env(context: Context): Array<String> {
        val map = LinkedHashMap(System.getenv())
        map["HOME"] = "/root"
        map["USER"] = "root"
        map["LOGNAME"] = "root"
        map["SHELL"] = "/bin/bash"
        map["TERM"] = "xterm-256color"
        map["LANG"] = "C.UTF-8"
        // ~/.opencode/bin: where the official OpenCode curl installer puts
        // the binary ("command not found" without it); ~/.local/bin: user apps.
        map["PATH"] = "/root/.opencode/bin:/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/bin:/bin"
        map["MOTH"] = "1"
        map.putAll(ArchBootstrap.prootEnv(context))
        return map.entries.map { "${it.key}=${it.value}" }.toTypedArray()
    }
}
