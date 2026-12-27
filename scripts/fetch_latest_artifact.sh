#!/usr/bin/env bash
set -euo pipefail
# Usage: GH_TOKEN=... bash scripts/fetch_latest_artifact.sh [run_id] [output_dir]
RUN_ID="${1:-}"
OUT_DIR="${2:-/sdcard/.16/Bulid/NekoAudioMax构建产物/latest}"
API="https://api.github.com/repos/NekoMymaomao/NekoAudioMax"
AUTH=()
[ -n "${GH_TOKEN:-}" ] && AUTH=(-H "Authorization: Bearer ${GH_TOKEN}")
if [ -z "$RUN_ID" ]; then
  RUN_ID=$(curl -sL --max-time 20 "${AUTH[@]}" -H 'Accept: application/vnd.github+json' "$API/actions/runs?per_page=1" \
    | python3 -c 'import sys,json; print(json.load(sys.stdin)["workflow_runs"][0]["id"])')
fi
ART_ID=$(curl -sL --max-time 20 "${AUTH[@]}" -H 'Accept: application/vnd.github+json' "$API/actions/runs/$RUN_ID/artifacts" \
  | python3 -c 'import sys,json; d=json.load(sys.stdin); print(next(a["id"] for a in d["artifacts"] if a["name"]=="NekoAudioMax-Packages"))')
URL=$(curl -sI --max-time 20 "${AUTH[@]}" -H 'Accept: application/vnd.github+json' "$API/actions/artifacts/$ART_ID/zip" \
  | awk 'tolower($1)=="location:"{print $2}' | tr -d '\r')
mkdir -p "$OUT_DIR" /tmp/neko_art
aria2c -x16 -s16 -k1M --max-connection-per-server=16 --split=16 --file-allocation=none \
  --allow-overwrite=true --auto-file-renaming=false -d /tmp/neko_art -o packages.zip "$URL"
unzip -o -q /tmp/neko_art/packages.zip -d /tmp/neko_art/unpacked
cp -f /tmp/neko_art/unpacked/build/NekoAudioMax-KSU-Magisk.zip "$OUT_DIR/"
cp -f /tmp/neko_art/unpacked/app/build/outputs/apk/release/app-release.apk "$OUT_DIR/"
cp -f /tmp/neko_art/unpacked/app/build/outputs/apk/debug/app-debug.apk "$OUT_DIR/"
ls -lh "$OUT_DIR"
