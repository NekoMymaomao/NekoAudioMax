#!/system/bin/sh
# NekoAudioMax 只读音频审计（借鉴 ChengYin 的只读采集思路，独立实现）
OUT=/sdcard/Download/nekoaudio-audit.txt
exec > "$OUT" 2>&1
echo "=== NekoAudioMax 设备音频审计 ==="
date
echo
echo "--- 系统 ---"
getprop ro.product.model; getprop ro.product.device
getprop ro.build.version.release; getprop ro.build.version.sdk
getprop ro.build.display.id; getprop ro.build.fingerprint
uname -m
echo
echo "--- 厂商音频属性 ---"
getprop | grep -iE "audio|dirac|dolby|dts|sound|nekoaudio" | sort
echo
echo "--- 音频策略 / AudioFlinger ---"
dumpsys media.audio_policy 2>/dev/null | head -n 160
dumpsys media.audio_flinger 2>/dev/null | grep -iE "effect|library|uuid|nekoaudio" | head -n 100
echo
echo "--- 音效配置 ---"
for f in /vendor/etc/audio_effects.xml /vendor/etc/audio_effects.conf \
         /odm/etc/audio_effects.xml /product/etc/audio_effects.xml \
         /system_ext/etc/audio_effects.xml /system/etc/audio_effects.xml \
         /system/vendor/etc/audio_effects.xml; do
  [ -f "$f" ] && { echo "FOUND: $f"; ls -l "$f"; grep -n nekoaudio "$f" | head -5; }
done
echo
echo "--- HAL 服务 ---"
lshal 2>/dev/null | grep -i audio
service list 2>/dev/null | grep -iE "audio|sound"
echo "=== 审计结束（未修改任何系统文件）==="
