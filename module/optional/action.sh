#!/system/bin/sh
MODDIR=${0%/*}
OPT=/data/adb/nekoaudio/optional
[ -d "$OPT" ] || exit 0
ui_print() { echo "$1"; }
ui_print "NekoAudioMax nabu 可选校准资源："
ui_print "  音量+ 启用 Harman MiSound + CS35L41 扬声器校准"
ui_print "  音量- 保持原厂配置（不覆盖）"
key_click=""
while [ "$key_click" = "" ]; do
  key_click="$(getevent -qlc 1 | awk '{print $3}' | grep KEY_ | head -n1)"
  sleep 0.2
done
case "$key_click" in
  KEY_VOLUMEUP)
    set_prop() { resetprop -n -p "$1" "$2" 2>/dev/null || setprop "$1" "$2"; }
    set_prop persist.nekoaudio.nabu_assets 1
    ui_print "已启用，重启生效"
    ;;
  *) ui_print "已跳过，保持原厂配置" ;;
esac
