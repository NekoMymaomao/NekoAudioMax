#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/common/functions.sh"
init_conf
sleep 5
sync_props
apply_vendor_props
# Re-apply late props after audio service settles
sleep 10
apply_vendor_props
