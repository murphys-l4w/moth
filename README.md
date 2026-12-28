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
| **Arch** (`ArchBootstrap` + `ProotShell`) | On first run, downloads the official **Arch Linux ARM** rootfs (~800 MB) and runs it with **PRoot** — no root required. Real `bash`, real `pacman`. |
| **Live bridge** (`WidgetState`) | The terminal mirrors its screen into a tiny store; the widget re-renders from it. That's how the widget stays "live" despite Android's RemoteViews limits. |

### Why isn't the terminal *inside* the widget?

Android widgets are rendered by your launcher from a fixed set of views
(`TextView`, `Button`, …). Custom interactive views like a real terminal
**cannot** run inside a widget on stock launchers — One UI included. So Moth
does the honest version of the idea: the widget is a live window onto the
terminal. Tap it and a mini terminal card slides up over your home screen
with the keyboard already open — same live session, no full-screen app
switch (dismiss with ✕, backdrop tap, or Back; **⛶ Full** opens the
full-screen terminal). Quick buttons (`fastfetch`, `pacman -Q`) run
headlessly inside Arch and stream their output back to the widget without
even opening the app.

One shared session manager (`MothSession`) backs both surfaces, so shells
keep running while you're back on the home screen. **Every widget instance
gets its own slot/tab** (own session, own content, own quick buttons):
tap a widget to open its tab in the mini terminal, switch tabs from the
mini's ▦ menu or the full terminal's tab strip (+ creates a tab,
long-press closes it). Applying a store pack from a widget's mini
customizes that widget's tab only.

**Samsung One UI:** the live widget depends on the app process staying
alive. Moth runs a small foreground service while a session is active, but
One UI may still sleep it — if the widget freezes, remove Moth from
Settings → Battery → Background usage limits → Sleeping/Deep sleeping apps
(or set battery to Unrestricted).

## Settings — make it yours

Tap **⚙** in the terminal header (or the mini terminal) for an
Omalauncher-style settings list: system updates, style, linux, coding
agents, packages, gestures, permissions, Android settings, licenses.

The **style** page is the customization hub: theme presets (Vantablack,
White, Graphite, Ember — applied to app, widget, mini, and the terminal
palette), a live widget preview, and controls for frosted glass
(on/off, opacity, grain), corner radius, border width, inner gaps,
widget title/labels/quick-button commands, clock/visibility toggles,
terminal font size, cursor style, keyboard suggestions, and the
extra-keys bar. Everything writes through to the same
`~/.moth/widget.json` / settings store, so values set in the app and
values edited in the terminal (e.g. by OpenCode) stay in sync.

### Omarchy-style themes, faces, drawer & files

- **14 built-in themes** (Vantablack, White, Graphite, Ember, Tokyo Night,
  Catppuccin Mocha/Latte, Gruvbox (+Light), Nord, Rose Pine (+Moon),
  Kanagawa, Everforest). A preset recolors the app, widget, mini terminal,
  and terminal palette — and is exported into Arch at
  `~/.config/moth/theme.env` (sourced by login shells) so Linux-side tools
  share it. **Moth live wallpaper** (animated theme gradient) is available
  in the system wallpaper picker and follows the selected theme.
- **Widget faces**: `terminal` (live output), `clock` (big time + date),
  `sysinfo` (device/battery/storage/Arch status) — Settings → Style → face.
  Up to **3 quick-command buttons**, editable in Style.
- **Widget wallpaper**: pick any image; it's downscaled (blurred) and
  frosted under the widget tint. Or set the live wallpaper instead.
- **Apps drawer** (Settings → apps): searchable list of all Android apps.
- **Files** (Settings → files): browse the Linux home (`/root`) and phone
  folders you pick; open in terminal, share, rename, delete.
- **Packages**: one-tap pacman installs, custom package names, and an
  experimental AUR helper (yay-bin) install.

By design Moth stays a widget + terminal (it runs on top of your stock
launcher — One UI, Pixel, anything) rather than replacing the home screen;
there's no Wayland compositor or graphical Linux apps. Graphical apps via
Termux:X11-style bridges are a possible future direction.

## Waydroid

Moth works in [Waydroid](https://waydroid.io) for desktop testing (handy
when your phone isn't handy):

- Install the APK as usual (`waydroid app install moth-vX.apk` or via adb).
- On x86_64 it downloads the official **archlinux-bootstrap** (`.tar.zst`)
  and runs native x86_64 Arch under PRoot — no ARM translation.
- Each Moth activity becomes its own desktop window, titled
  ("Moth — Arch terminal", "Moth — settings", …).
- If `Downloads/moth-arch-backup.tar.gz` exists in shared storage, install
  reuses it instead of downloading ~800 MB again.
- Note: Waydroid's own launcher may not host AppWidgets in all setups —
  the terminal/Settings/Store surfaces are the way to test there; the
  widget itself is best tested on a phone or emulator with a launcher that
  supports widgets.

## Updates (in-app)

Moth checks GitHub Releases for a newer version on launch (throttled to
12 h; the **⬆** header button checks on demand). If one exists, an update
card offers a one-tap download + system-installer handoff — no more trips
to GitHub in the browser. Builds still ship from this repo's releases;
the app just fetches them itself. (First update on Android 8+ may ask you
to allow Moth to install apps once, in system Settings.)

## Customise the widget — from inside the terminal

The widget's look is driven by one JSON file. In the Arch terminal it's
`~/.moth/widget.json` (the same file OpenCode can edit — see below):

```sh
moth-widget show                       # print current config
moth-widget set title "🦋 CASEY"
moth-widget set bg "#160B26"           # background (gradient starts here)
moth-widget set bgGradientEnd "#3B1470"
moth-widget set accent "#C792EA"       # status line + Open button
moth-widget set terminalTextSizeSp 13
moth-widget set terminalLines 10
moth-widget set cornerRadiusDp 28
moth-widget set frostOpacity 0.62      # frosted-glass widget + mini terminal
moth-widget set grain 30               # frost grain (0 = smooth)
moth-widget set frostEnabled false     # solid backgrounds instead
moth-widget reset                      # back to defaults (black & white + frost)
```

Styling notes: the default theme is black & white; every colour above is
yours to change (existing installs keep their current config until you
edit it or run `moth-widget reset`). The widget background is a generated
frosted-glass bitmap (translucent gradient + soft glows + grain — a live
blur of the wallpaper isn't possible inside RemoteViews, which run in the
launcher). The mini terminal gets *real* frost: Android 12+ backdrop blur
behind its translucent window, with the card tinted from the same config.
The mini card also fills all the height left above the keyboard.

Keys: `title`, `openLabel`, `statusPrefix`, `terminalTextSizeSp`,
`terminalLines`, `fg`, `accent`, `dim`, `bg`, `bgGradientEnd` (may be
`null` for a solid background), `cornerRadiusDp`, `showClock`,
`showQuickButtons`, and `quickButtons` (`[{"label": "...", "command": "..."}]`
— the two widget buttons run these commands headlessly in Arch).

An OpenCode (or any editor) can change any of it. The widget re-reads the
file on every update, so changes appear live while the terminal is active,
or immediately when you tap **↻** on the widget.

## Run OpenCode inside Moth

```sh
moth-setup-opencode   # installs nodejs/npm + the OpenCode CLI (one-time)
opencode              # then just talk to it
```

Ask it things like *"restyle my Moth widget: purple gradient, title
'🦋 CASEY', bigger terminal text"* and it edits `~/.moth/widget.json`;
tap **↻** on the widget to see the result. It can also work on any code
you keep in the Arch rootfs.

Notes on getting OpenCode working in PRoot (handled by
`moth-setup-opencode` and the installer): `PATH` includes
`~/.opencode/bin` (where the official curl installer puts the binary) via
`/etc/profile.d/moth.sh`, `~/.bashrc`, and the session env; pacman gets
`DisableSandbox` (its namespace sandbox can't work under PRoot ptrace)
and a `pacman-key --init/--populate` at install time. If the npm-installed
binary won't execute, the setup script falls back to the official
installer and re-tests with `opencode --version`.

## If the session ends ("press Enter")

If a shell session exits, Moth no longer strands you: press the **⏎ ENTER**
extra key (bottom row) or the **↻** button in the top bar to start a fresh
session. If Arch/PRoot itself dies immediately on launch, Moth runs a
diagnostic (`proot --version` + a rootfs smoke test), drops to a working
shell, and prints the reason in the terminal — send that output if it persists.

## Build

Requirements: JDK 17+, Android SDK 35. (The app *targets* API 28 on purpose —
see the comment in `app/build.gradle.kts`: at targetSdk 29+ Android's SELinux
domains forbid executing PRoot from app storage, the same reason Termux
targets 28. It still installs and runs on current Android versions.)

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

1. Install the APK, open **Moth**, tap **Download & install** (~800 MB, Wi-Fi recommended).
2. You're in real Arch: `pacman -Syu`, `pacman -S fastfetch`, whatever you like. It persists in app storage.
3. Long-press your home screen → **Widgets** → **Moth** → drop it anywhere. Any launcher, stock One UI included.

## Status / roadmap

- [x] Widget with live output + tap-to-open + headless quick commands
- [x] Interactive terminal (Termux VT libraries), extra-keys row
- [x] First-run Arch Linux ARM (aarch64/armv7) download + PRoot execution
- [ ] **x86_64 support** (emulators): needs the official `archlinux-bootstrap` `.tar.zst` + zstd decompression
- [ ] Background terminal service so sessions survive closing the activity (foreground service)
- [x] Widget customisation via `~/.moth/widget.json` (editable from the terminal / OpenCode)
- [ ] Multiple widgets per session
- [ ] `pacman` keyring init on first boot, `sudo`-style helper inside PRoot

## License

App code: MIT-ish, do what you want. PRoot is GPL-3.0 (upstream
[proot-me/proot](https://github.com/proot-me/proot)); the binaries fetched by
`tools/get-proot.sh` come from Termux's official packages. Terminal libraries
are MPL-2.0 (Termux). Arch Linux ARM rootfs is GPLv2.
