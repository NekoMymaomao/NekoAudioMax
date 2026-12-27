#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/common/functions.sh"
init_conf
sync_props
apply_vendor_props
apply_nabu_assets
