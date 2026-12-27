#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
STAGE="$ROOT/build/ksu_stage"
OUT="$ROOT/build/NekoAudioMax-KSU-Magisk.zip"
python3 - "$STAGE" "$OUT" <<'PY'
import os, sys, shutil, stat, zipfile

stage, out = sys.argv[1], sys.argv[2]
root = os.path.abspath(os.path.join(stage, "..", ".."))
mod = os.path.join(root, "module")
native_out = os.path.join(root, "native", "build")

if os.path.exists(stage):
    shutil.rmtree(stage)
os.makedirs(stage)

for item in os.listdir(mod):
    s = os.path.join(mod, item)
    d = os.path.join(stage, item)
    if os.path.isdir(s):
        shutil.copytree(s, d)
    else:
        shutil.copy2(s, d)

# Place per-ABI native binaries in native/<abi>/libnekoaudio.so
for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
    so = os.path.join(native_out, abi, "libnekoaudio.so")
    if os.path.exists(so):
        dest = os.path.join(stage, "native", abi)
        os.makedirs(dest, exist_ok=True)
        shutil.copy2(so, os.path.join(dest, "libnekoaudio.so"))

# Clean legacy path placeholders if any
for p in ("common/clarifae-ctl",):
    pass

# Update customize.sh to pick x86_64 too
cust = os.path.join(stage, "customize.sh")
txt = open(cust).read()
txt = txt.replace('SRC_SO="$MODPATH/native/arm64-v8a/libnekoaudio.so"\n[ "$LIBD" = "lib" ] && SRC_SO="$MODPATH/native/armeabi-v7a/libnekoaudio.so"',
'''SRC_SO="$MODPATH/native/arm64-v8a/libnekoaudio.so"
case "$ARCH" in
  arm64) SRC_SO="$MODPATH/native/arm64-v8a/libnekoaudio.so" ;;
  arm) SRC_SO="$MODPATH/native/armeabi-v7a/libnekoaudio.so" ;;
  x64) SRC_SO="$MODPATH/native/x86_64/libnekoaudio.so" ;;
  x86) SRC_SO="$MODPATH/native/x86_64/libnekoaudio.so" ;;
esac''')
open(cust, "w").write(txt)

# Remove empty native staged placeholder inside module/native if present (we put module/native/ABI)
os.makedirs(os.path.join(stage, "native"), exist_ok=True)

os.makedirs(os.path.dirname(out), exist_ok=True)
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    for base, dirs, files in os.walk(stage):
        dirs.sort()
        for name in sorted(files):
            full = os.path.join(base, name)
            rel = os.path.relpath(full, stage).replace("\\", "/")
            z.write(full, rel)
print("Packaged KSU module:", out, os.path.getsize(out), "bytes")
PY
