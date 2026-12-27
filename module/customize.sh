#!/system/bin/sh
SKIPUNZIP=0
ui_print "=========================================="
ui_print "  NekoAudioMax v1.0.0"
ui_print "  Hi-Res / Dolby-grade mastering engine"
ui_print "=========================================="

VENDOR=$(detect_vendor_brand 2>/dev/null || true)
_BRAND=$(getprop ro.product.brand) $(getprop ro.product.manufacturer)
if echo "$_BRAND" | grep -qiE "xiaomi|redmi|poco" || [ -n "$(getprop ro.miui.ui.version.name)" ]; then
  VENDOR=xiaomi
elif echo "$_BRAND" | grep -qiE "oppo|oneplus|realme" || [ -n "$(getprop ro.build.version.oplusrom)" ]; then
  VENDOR=oplus
else
  VENDOR=generic
fi
ui_print "- Detected brand family: $VENDOR (target: Xiaomi & OPlus)"

case "$ARCH" in
  arm64) LIBD=lib64 ;;
  arm)   LIBD=lib ;;
  x64)   LIBD=lib64 ;;
  x86)   LIBD=lib ;;
  *) abort "! Unsupported ARCH $ARCH" ;;
esac

SRC_SO="$MODPATH/native/arm64-v8a/libnekoaudio.so"
[ "$LIBD" = "lib" ] && SRC_SO="$MODPATH/native/armeabi-v7a/libnekoaudio.so"
if [ ! -f "$SRC_SO" ]; then
  SRC_SO=$(find "$MODPATH/native" -name libnekoaudio.so 2>/dev/null | head -n1)
fi
[ -f "$SRC_SO" ] || abort "! libnekoaudio.so missing in package (use GitHub Actions release zip)"

mkdir -p "$MODPATH/system/$LIBD/soundfx"
cp -f "$SRC_SO" "$MODPATH/system/$LIBD/soundfx/libnekoaudio.so"
# also mirror into vendor/lib64/soundfx for vendor-partition AudioFlinger effect search paths
mkdir -p "$MODPATH/system/vendor/$LIBD/soundfx"
cp -f "$SRC_SO" "$MODPATH/system/vendor/$LIBD/soundfx/libnekoaudio.so"

. "$MODPATH/common/functions.sh"
mkdir -p "$DIR"
cp -f "$MODPATH/common/functions.sh" "$DIR/functions.sh"
chmod 0755 "$DIR/functions.sh"
init_conf
sync_props

ui_print "- Patching audio_effects*.xml (overlay)..."
LOGP=$(patch_all_effects_xml "$MODPATH")
echo "$LOGP" | while read -r l; do ui_print "  $l"; done
echo "$LOGP" > "$DIR/patch.log"

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/system/$LIBD/soundfx/libnekoaudio.so" 0 0 0644
set_perm "$MODPATH/system/vendor/$LIBD/soundfx/libnekoaudio.so" 0 0 0644
if [ "$(getprop ro.product.device)" = "nabu" ] && [ -f "$MODPATH/optional/action.sh" ]; then
  mkdir -p /data/adb/nekoaudio/optional
  cp -f "$MODPATH/optional/"* /data/adb/nekoaudio/optional/
  chmod 0755 /data/adb/nekoaudio/optional/action.sh
  ui_print "- nabu 声学校准资源已就位，可选执行 /data/adb/nekoaudio/optional/action.sh"
fi
rm -rf "$MODPATH/native" "$MODPATH/.tmp"

cp -f "$MODPATH/sonic_audit.sh" /data/local/tmp/nekoaudio_audit.sh 2>/dev/null || true
chmod 0755 /data/local/tmp/nekoaudio_audit.sh 2>/dev/null || true
ui_print "- 只读审计脚本: /data/local/tmp/nekoaudio_audit.sh"
ui_print "- Done. Reboot, then open KernelSU WebUI or install the NekoAudioMax APK."
