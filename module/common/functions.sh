#!/system/bin/sh
DIR=/data/adb/nekoaudio
CONF=$DIR/config.conf
LOG=$DIR/nekoaudio.log

keys="enabled preset width exciter bass treble target_lufs ceiling vendor_mode nabu_assets"

defaults() {
cat <<EOF2
enabled=1
preset=0
width=118
exciter=45
bass=0.0
treble=0.0
target_lufs=-14.0
ceiling=-1.0
vendor_mode=auto
nabu_assets=0
EOF2
}

init_conf() {
  mkdir -p "$DIR" 2>/dev/null
  chmod 0777 "$DIR" 2>/dev/null
  [ -f "$CONF" ] || defaults > "$CONF"
  chmod 0666 "$CONF" 2>/dev/null
}

get_conf() {
  _v=$(grep "^$1=" "$CONF" 2>/dev/null | tail -n1 | cut -d= -f2-)
  [ -z "$_v" ] && _v=$(defaults | grep "^$1=" | cut -d= -f2-)
  printf '%s' "$_v"
}

set_conf() {
  init_conf
  if grep -q "^$1=" "$CONF" 2>/dev/null; then
    sed "s|^$1=.*|$1=$2|" "$CONF" > "$CONF.tmp" && mv "$CONF.tmp" "$CONF"
  else
    echo "$1=$2" >> "$CONF"
  fi
  chmod 0666 "$CONF" 2>/dev/null
}

set_prop() {
  if command -v resetprop >/dev/null 2>&1; then
    resetprop -n -p "$1" "$2" 2>/dev/null || resetprop "$1" "$2" 2>/dev/null
  else
    setprop "$1" "$2" 2>/dev/null
  fi
}

sync_props() {
  init_conf
  for k in $keys; do
    set_prop "persist.nekoaudio.$k" "$(get_conf "$k")"
  done
  chmod 0666 "$CONF" 2>/dev/null
  chmod 0777 "$DIR" 2>/dev/null
}

detect_vendor() {
  _m=$(getprop ro.product.manufacturer)
  _b=$(getprop ro.product.brand)
  _s=$(getprop ro.miui.ui.version.name)
  _c=$(getprop ro.build.version.oplusrom)
  if [ -n "$_s" ] || echo "$_m $_b" | grep -qiE "xiaomi|redmi|poco"; then
    echo xiaomi; return
  fi
  if [ -n "$_c" ] || echo "$_m $_b" | grep -qiE "oppo|oneplus|realme"; then
    echo oplus; return
  fi
  echo generic
}

apply_vendor_props() {
  _v="$(get_conf vendor_mode)"
  [ "$_v" = "auto" ] && _v=$(detect_vendor)
  if [ "$_v" = "xiaomi" ]; then
    # MiSound Harman Kardon / Audio Visual / Hi-Res flags (fuck_misound + MiSound behavior)
    set_prop ro.vendor.audio.sfx.harmankardon true
    set_prop ro.vendor.audio.sfx.audiovisual true
    set_prop persist.vendor.audio.hifi.enable true
    set_prop persist.vendor.audio.hires.enable true
    set_prop ro.vendor.audio.sdk.hires true
    set_prop persist.audio.hifi.provision 1
    set_prop persist.vendor.audio.dolby.enable true
  elif [ "$_v" = "oplus" ]; then
    # OPlus AudioX / OReality / Spatializer / Dolby flags
    set_prop persist.sys.rianixia.audiox_leveler true
    set_prop ro.oplus.audio.audiox.support true
    set_prop persist.sys.oplus.audio.audiox true
    set_prop persist.vendor.audio.dolby.dolby.enable true
    set_prop persist.vendor.audio.dolbyds.enable true
    set_prop ro.oplus.audio.dolby.enable true
    set_prop persist.audio.spatializer.enable true
  fi
}

patch_all_effects_xml() {
  _mp="$1"
  # Search all standard mount sources AND already mounted vendor/odm partitions
  for base in /vendor/etc /odm/etc /system/etc /system/vendor/etc; do
    [ -d "$base" ] || continue
    for real in "$base"/audio_effects*.xml; do
      [ -f "$real" ] || continue
      grep -qE "<libraries|libraries>" "$real" 2>/dev/null || continue
      case "$real" in
        /system/vendor/etc/*) _ov="$_mp/system/vendor/etc/$(basename "$real")" ;;
        /vendor/*) _ov="$_mp/system/vendor/etc/$(basename "$real")" ;;
        /odm/*) _ov="$_mp/system/odm/etc/$(basename "$real")" ;;
        /product/*) _ov="$_mp/system/product/etc/$(basename "$real")" ;;
        /system_ext/*) _ov="$_mp/system/system_ext/etc/$(basename "$real")" ;;
        /system/*) _ov="$_mp$(echo "$real")" ;;
        *) _ov="$_mp/system$real" ;;
      esac
      if grep -q "libnekoaudio.so" "$real"; then
        echo "already: $real"
        continue
      fi
      mkdir -p "$(dirname "$_ov")"
      case "$real" in
        *.conf)
          awk '
            /^libraries *\{/ { sec="lib" }
            /^effects *\{/ { sec="eff" }
            /^output_session_processing *\{/ { sec="out" }
            /^pre_processing *\{/ { sec="pre" }
            /^\}/ { if (sec=="lib" && !ld) {
                print "  nekoaudio {";
                print "    path /system/lib64/soundfx/libnekoaudio.so";
                print "  }";
                ld=1
              } else if (sec=="eff" && !ed) {
                print "  nekoaudio_master {";
                print "    library nekoaudio";
                print "    uuid a7a10a11-7b2c-4c3d-8e4f-a09b10c11d12";
                print "  }";
                ed=1
              } else if (sec=="out" && !pd) {
                print "    music {";
                print "      nekoaudio_master {";
                print "      }";
                print "    }";
                pd=1
              }
              sec=""
            }
            { print }
            /^ *music *\{/ && sec=="out" && !pd {
              print "      nekoaudio_master {";
              print "      }";
              pd=1
            }
            END {
              if (!ld) { print "libraries {"; print "  nekoaudio { path /system/lib64/soundfx/libnekoaudio.so }"; print "}" }
              if (!ed) { print "effects {"; print "  nekoaudio_master { library nekoaudio; uuid a7a10a11-7b2c-4c3d-8e4f-a09b10c11d12 }"; print "}" }
              if (!pd) { print "output_session_processing {"; print "  music { nekoaudio_master { } }"; print "}" }
            }
          ' "$real" > "$_ov" 2>/dev/null
          ;;
        *)
          awk '
            /<\/libraries>/ && !ld { print "        <library name=\"nekoaudio\" path=\"libnekoaudio.so\"/>"; ld=1 }
            /<\/effects>/ && !ed { print "        <effect name=\"nekoaudio_master\" library=\"nekoaudio\" uuid=\"a7a10a11-7b2c-4c3d-8e4f-a09b10c11d12\"/>"; ed=1 }
            /<\/postprocess>/ {
              if (!pd) {
                print "        <stream type=\"music\">";
                print "            <apply effect=\"nekoaudio_master\"/>";
                print "        </stream>";
              }
              pd=1
            }
            { print }
            /<\/audio_effects_conf>/ && !pd {
              print "    <postprocess>";
              print "        <stream type=\"music\"><apply effect=\"nekoaudio_master\"/></stream>";
              print "    </postprocess>";
              pd=1
            }
          ' "$real" > "$_ov" 2>/dev/null
          ;;
      esac
      if [ -s "$_ov" ] && grep -q "libnekoaudio.so" "$_ov" && grep -q "nekoaudio_master" "$_ov"; then
        chmod 0644 "$_ov"
        chcon u:object_r:vendor_configs_file:s0 "$_ov" 2>/dev/null || true
        echo "patched: $real -> $_ov"
      else
        rm -f "$_ov"
      fi
    done
  done
}

apply_nabu_assets() {
  [ "$(getprop ro.product.device)" = "nabu" ] || return 0
  [ "$(get_conf nabu_assets)" = "1" ] || return 0
  OPT=/data/adb/nekoaudio/optional
  [ -d "$OPT" ] || return 0
  if [ -f "$OPT/misound_res_spk4ch.bin" ] && [ -f /odm/etc/audio/misound_res_spk4ch.bin ]; then
    mount --bind "$OPT/misound_res_spk4ch.bin" /odm/etc/audio/misound_res_spk4ch.bin 2>/dev/null || true
  fi
  if [ -f "$OPT/misound_res_spk.bin" ] && [ -f /odm/etc/audio/misound_res_spk.bin ]; then
    mount --bind "$OPT/misound_res_spk.bin" /odm/etc/audio/misound_res_spk.bin 2>/dev/null || true
  fi
  for fw in "$OPT"/*-cs35l41-dsp1-spk-*.bin; do
    [ -f "$fw" ] || continue
    [ -f "/vendor/firmware/$(basename "$fw")" ] && mount --bind "$fw" "/vendor/firmware/$(basename "$fw")" 2>/dev/null || true
  done
}
