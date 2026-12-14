#!/system/bin/sh
# Magisk post-fs-data.d：开机伪装 bootloader 解锁状态，防止运营商/银行 App 检测 Root
# 原理：resetprop 只改运行时属性，不改分区；App 读取到 green/locked 即认为设备未解锁

resetprop ro.boot.verifiedbootstate green
resetprop ro.boot.flash.locked 1
resetprop ro.boot.vbmeta.device_state locked
resetprop ro.boot.vbmeta.invalidate_on_error 0
resetprop ro.boot.veritymode enforcing
resetprop ro.boot.unlock_state 0 2>/dev/null
resetprop ro.boot.bootloader_unlocked 0 2>/dev/null
