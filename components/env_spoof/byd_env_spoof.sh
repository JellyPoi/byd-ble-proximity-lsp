#!/system/bin/sh
# byd_env_spoof.sh  —  added 2026-12-25 (3T / LineageOS 22.2 Android 15)
# Purpose: BYD 9.19's bouncy SDK root/env check fired on this userdebug LineageOS build
#          ("当前为不安全环境，即将关闭APP").  Spoof build/boot props to release-like values.
# Reversible: delete this file + reboot.
RP=/product/bin/resetprop
[ -x "$RP" ] || RP=resetprop

$RP ro.boot.verifiedbootstate green
$RP ro.boot.flash.locked 1
$RP ro.boot.vbmeta.device_state locked
$RP ro.build.type user
$RP ro.build.tags release-keys
$RP ro.debuggable 0
$RP ro.build.flavor lineage_oneplus3-user
$RP ro.build.display.id "lineage_oneplus3-user 15 BP1A.250505.005 eng.arved release-keys"
$RP ro.product.build.type user
$RP ro.product.build.tags release-keys
$RP ro.system.build.type user
$RP ro.system.build.tags release-keys
$RP ro.system_ext.build.type user
$RP ro.system_ext.build.tags release-keys
$RP ro.vendor.build.type user
$RP ro.vendor.build.tags release-keys
$RP ro.vendor_dlkm.build.type user
$RP ro.vendor_dlkm.build.tags release-keys
$RP ro.odm.build.type user
$RP ro.odm.build.tags release-keys
