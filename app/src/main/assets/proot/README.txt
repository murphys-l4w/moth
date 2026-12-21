Run tools/get-proot.sh on a Linux host to populate, per ABI:

  proot/arm64-v8a/prefix/{bin/proot, libexec/proot/loader{,32}, lib/*.so}
  proot/armeabi-v7a/prefix/...
  proot/x86_64/prefix/...

(from the official Termux packages; PRoot is GPL-3.0.)

Without them Moth still builds and runs: the terminal falls back to
Android's /system/bin/sh and the UI explains that Arch needs the binary.
