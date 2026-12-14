#!/bin/bash
# Quest 3 性能整理（无 root 可做的部分，可重复执行）
#   ./optimize_quest.sh            整理缓存 + 停后台大户 + 报告前后差值
#   ./optimize_quest.sh --dexopt   额外触发一次后台 AOT 重编（耗时几分钟）
#   ./optimize_quest.sh --snappy   额外把动画缩放压到 0.5
#   ./optimize_quest.sh --check    只测不改
set -u
export PATH="/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin:$PATH"

# 常驻吃内存又非必需的包（Meta 浏览器是日常主力，不列进来；Edge 已 disable-user）
HOARDERS="com.apkpure.aegon com.vrzwk.QuestTool com.qprobe.net com.qprobe.gemini"
DEXOPT=0; SNAPPY=0; CHECK=0
for a in "$@"; do
  case "$a" in --dexopt) DEXOPT=1 ;; --snappy) SNAPPY=1 ;; --check) CHECK=1 ;; esac
done

alive() { adb -s "$1" shell getprop ro.product.model >/dev/null 2>&1; }
T="${DEV:-}"
if [ -z "$T" ]; then
  for d in $(adb devices 2>/dev/null | awk '$1 ~ /:/ && $2=="device" {print $1}') $(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1}'); do
    alive "$d" && adb -s "$d" shell getprop ro.product.model 2>/dev/null | grep -qi Quest && { T="$d"; break; }
  done
fi
[ -n "$T" ] || { echo "没找到在线头显（DEV=<串口> 可指定）"; exit 1; }
A="adb -s $T"
echo "设备: $T"

snap() {
  local dfline kills
  dfline=$($A shell df /data 2>/dev/null | tr -d '\r' | tail -1)
  echo "$dfline" | awk '{printf "  存储可用 %.2f GB  已用 %s\n", $4/1048576, $5}'
  $A shell 'grep -E "MemFree|MemAvailable" /proc/meminfo' 2>/dev/null | tr -d '\r' \
    | awk '{printf "  %s %s MB\n", $1, int($2/1024)}'
  kills=$($A shell 'logcat -d -b events 2>/dev/null | grep -cE "am_kill|am_proc_died"' | tr -d '\r')
  echo "  近期进程被回收事件: ${kills:-0}"
}
echo "== 前"; snap
[ "$CHECK" = 1 ] && exit 0

$A shell "pm trim-caches 20G" >/dev/null 2>&1
for p in $HOARDERS; do $A shell "am force-stop $p" 2>/dev/null; done
echo "已清应用缓存并停掉后台大户: $(echo $HOARDERS | tr ' ' ',')"

[ "$SNAPPY" = 1 ] && $A shell 'for k in window_animation_scale transition_animation_scale animator_duration_scale; do settings put global $k 0.5; done' && echo "动画缩放 -> 0.5"

if [ "$DEXOPT" = 1 ]; then
  echo "触发后台 AOT 重编（需要几分钟，期间可能略卡）"
  nohup $A shell 'cmd package bg-dexopt-job' >/dev/null 2>&1 &
fi

sleep 15
echo "== 后"; snap
cat <<'TIP'

还没做、但更管用的两件事:

1. 存储仍然 95% 满。系统刷机和闪存的写性能都被这个拖着。
   可回收: /storage/emulated/0/Android/obb/ 里前 10 个游戏约 36GB,
   /sdcard/Download 里约 2.1GB 安装包(装完就没用了)。要清单先说, 我不擅自删你的东西。
2. 8GB 内存且没有 zram/swap, 所以进程被回收后只能冷启(事件日志里已有一百多次 am_proc_died)。
   治本是少留常驻 Chromium。已按「只用 Meta 浏览器」把 Edge 禁掉:
     adb -s <serial> pm disable-user --user 0 com.microsoft.emmx
   要恢复(Edge 是头显上唯一声明了 MediaProjection 的, 想试 Copilot 共享屏幕就得开回来):
     adb -s <serial> pm enable com.microsoft.emmx
TIP
