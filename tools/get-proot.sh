#!/usr/bin/env bash
# Downloads the official Termux packages that make up a working PRoot setup
# (proot binary + its loader + libtalloc + libandroid-shmem) for each Android
# ABI and arranges them, mirroring Termux's prefix layout, under:
#
#   app/src/main/assets/proot/<abi>/prefix/
#     bin/proot
#     libexec/proot/loader{,32}
#     lib/libtalloc.so*  lib/libandroid-shmem.so
#
# Moth extracts that tree to its filesDir and points PRoot at it via
# PROOT_LOADER / PROOT_LOADER_32 / LD_LIBRARY_PATH / PROOT_TMP_DIR env vars
# (the Termux binaries have the com.termux prefix baked in as defaults).
#
# Run from the repo root:  bash tools/get-proot.sh    then rebuild the APK.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD/app/src/main/assets/proot"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
BASE="https://packages.termux.dev/apt/termux-main"

deb_for() { # termux-arch package -> Filename: from the Packages index
  curl -fsSL "$BASE/dists/stable/main/binary-$1/Packages" \
    | grep -A15 "^Package: $2\$" | grep -m1 "^Filename:" | awk '{print $2}'
}

fetch_pkg() { # termux-arch package dest-prefix  (extra tar paths as args 3+)
  local arch="$1" pkg="$2" dest="$3"; shift 3
  local deb; deb="$(deb_for "$arch" "$pkg")"
  [ -n "$deb" ] || { echo "could not resolve $pkg for $arch" >&2; exit 1; }
  echo "  $pkg <- $deb"
  curl -fsSL -o "$TMP/pkg.deb" "$BASE/$deb"
  rm -rf "$TMP/x"; mkdir -p "$TMP/x"
  ( cd "$TMP" && ar x pkg.deb && tar -xf data.tar.xz -C x )
  local f
  for f in "$@"; do
    # $f is relative to data/data/com.termux/files/usr/, e.g. bin/proot
    cp -L "$TMP/x/data/data/com.termux/files/usr/$f" "$dest/$f" 2>/dev/null || true
  done
}

fetch_abi() { # android-abi termux-arch
  local abi="$1" arch="$2"
  local dest="$ROOT/$abi/prefix"
  echo "== $abi ($arch) -> $dest"
  mkdir -p "$dest/bin" "$dest/libexec/proot" "$dest/lib"
  fetch_pkg "$arch" proot "$dest" bin/proot libexec/proot/loader libexec/proot/loader32
  fetch_pkg "$arch" libtalloc "$dest" lib/libtalloc.so lib/libtalloc.so.2
  fetch_pkg "$arch" libandroid-shmem "$dest" lib/libandroid-shmem.so
  chmod +x "$dest/bin/proot" "$dest/libexec/proot/loader" "$dest/libexec/proot/loader32" 2>/dev/null || true
  find "$dest" -type f -exec ls -l {} +
}

fetch_abi arm64-v8a aarch64
fetch_abi armeabi-v7a arm
fetch_abi x86_64 x86_64
echo "Done. Rebuild: ./gradlew assembleDebug"
