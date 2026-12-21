# 🦋 Moth

**An Arch Linux terminal that lives on your Android home screen — as a widget, not a launcher.**

Like omalauncher-style "terminal on the home screen" ideas, but Moth doesn't replace your
launcher. It's a home-screen *widget*, so it works on top of One UI, Pixel Launcher, Nova,
or anything else. Add it once, and Arch is always one glance (and one tap) away.

```
┌──────────────────────────────┐
│ 🦋 MOTH        Arch  14:32   │   ← live output tail (updates while you type)
│ [moth@arch ~]$ neofetch      │   ← tap anywhere → full terminal
│ OS: Arch Linux ARM aarch64   │
│ Kernel: …  Uptime: …         │
│ ⌨ Open  ⚡ fastfetch  ↻      │   ← headless quick commands in real Arch
└──────────────────────────────┘
```

## How it works

| Piece | What it is |
|---|---|
| **Widget** (`MothWidgetProvider`) | Plain Android AppWidget (RemoteViews). Shows the last 14 lines of terminal output, a status line, and quick-action buttons. Works on every launcher. |
| **Terminal** (`TerminalActivity`) | Full-screen interactive terminal using the same terminal-emulator/view libraries as Termux (real VT parsing, IME keyboard, scrollback, extra-keys row). |
| **Arch** (`ArchBootstrap` + `ProotShell`) | On first run, downloads the official **Arch Linux ARM** rootfs (~300 MB) and runs it with **PRoot** — no root required. Real `bash`, real `pacman`. |
| **Live bridge** (`WidgetState`) | The terminal mirrors its screen into a tiny store; the widget re-renders from it. That's how the widget stays "live" despite Android's RemoteViews limits. |

### Why isn't the terminal *inside* the widget?

Android widgets are rendered by your launcher from a fixed set of views
(`TextView`, `Button`, …). Custom interactive views like a real terminal
**cannot** run inside a widget on stock launchers — One UI included. So Moth
does the honest version of the idea: the widget is a live window onto the
terminal, tap it and you're in the real one. Quick buttons (`fastfetch`,
`pacman -Q`) run headlessly inside Arch and stream their output back to the
widget without even opening the app.

## Build

Requirements: JDK 17+, Android SDK 35.

```sh
# 1. (once) fetch PRoot binaries into assets/proot/<abi>/proot
bash tools/get-proot.sh

# 2. build
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Without step 1 the APK still builds and runs — with a clear "PRoot missing"
note and an Android `sh` fallback terminal.

## Use

1. Install the APK, open **Moth**, tap **Download & install** (~300 MB, Wi-Fi recommended).
2. You're in real Arch: `pacman -Syu`, `pacman -S fastfetch`, whatever you like. It persists in app storage.
3. Long-press your home screen → **Widgets** → **Moth** → drop it anywhere. Any launcher, stock One UI included.

## Status / roadmap

- [x] Widget with live output + tap-to-open + headless quick commands
- [x] Interactive terminal (Termux VT libraries), extra-keys row
- [x] First-run Arch Linux ARM (aarch64/armv7) download + PRoot execution
- [ ] **x86_64 support** (emulators): needs the official `archlinux-bootstrap` `.tar.zst` + zstd decompression
- [ ] Background terminal service so sessions survive closing the activity (foreground service)
- [ ] Widget themes / user-selectable quick commands / multiple widgets per session
- [ ] `pacman` keyring init on first boot, `sudo`-style helper inside PRoot

## License

App code: MIT-ish, do what you want. PRoot is GPL-3.0 (upstream
[proot-me/proot](https://github.com/proot-me/proot)); the binaries fetched by
`tools/get-proot.sh` come from Termux's official packages. Terminal libraries
are MPL-2.0 (Termux). Arch Linux ARM rootfs is GPLv2.
