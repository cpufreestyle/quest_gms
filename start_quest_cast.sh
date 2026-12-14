#!/bin/bash
# Quest 3 Scrcpy 投屏 (双眼 / 单眼 HD / 录制)
#   ./start_quest_cast.sh          单眼 HD 实时投屏
#   ./start_quest_cast.sh full     双眼完整画面
#   ./start_quest_cast.sh rec      单眼投屏并同时录到 quest_cast.mp4
#   ./start_quest_cast.sh probe    只录 4 秒, 验证链路通不通(不开窗口)
#
# 实测要点:
#   1. 头显摘下后 mWakefulness=Asleep / display OFF, 采集会失败;
#      KEYCODE_WAKEUP 可以远程点亮面板, 脚本每次自动执行。
#   2. screencap 在 VR 合成器下永远返回 0 字节, 只能用 scrcpy 这条路。
#   3. 面板点亮但系统判定「没戴上」时, VR 壳层不渲染, 抓出来是全黑加透镜漏光边——
#      要看真画面必须戴上, 或者把头显面朝下放着骗过佩戴检测。
set -u
export PATH="/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin:$PATH"
MODE="${1:-eye}"

alive() { adb -s "$1" shell getprop ro.product.model >/dev/null 2>&1; }
pick() {
  [ -n "${DEV:-}" ] && { alive "$DEV" && { echo "$DEV"; return; }; return 1; }
  local d
  for d in $(adb devices 2>/dev/null | awk '$1 ~ /:/ && $2=="device" {print $1}') $(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1}'); do
    alive "$d" && adb -s "$d" shell getprop ro.product.model 2>/dev/null | grep -qi Quest && { echo "$d"; return; }
  done
  return 1
}
T="$(pick)" || { echo "没找到在线头显; 开无线 adb: adb connect <ip>:5555, 或 DEV=<串口> 指定"; exit 1; }
echo "设备: $T"

# 点亮面板, 保持唤醒
adb -s "$T" shell 'input keyevent KEYCODE_WAKEUP; svc power stayon true' >/dev/null 2>&1
sleep 1
adb -s "$T" shell 'dumpsys power | grep -m1 -oE "mWakefulness=[A-Za-z]+"' 2>/dev/null | tr -d '\r' | sed 's/^/  电源状态: /'
pkill -x scrcpy 2>/dev/null

ARGS=(-s "$T" --video-codec=h265 --video-bit-rate=25M --max-fps=60 --max-size=1600
      --window-title="Meta Quest 3 Screen" --stay-awake)
case "$MODE" in
  full)  ;;
  rec)   ARGS+=(--crop=2064:2208:0:0 --record=quest_cast.mp4) ;;
  probe) ARGS=( -s "$T" --no-playback --video-codec=h264 --max-size=1600 --time-limit 4
               --record=/tmp/quest_probe.mp4) ;;
  *)     ARGS+=(--crop=2064:2208:0:0) ;;
esac

if [ "$MODE" = probe ]; then
  timeout 60 scrcpy "${ARGS[@]}" 2>&1 | tail -4
  ls -l /tmp/quest_probe.mp4 2>/dev/null && echo "链路正常, 有文件就说明能出帧"
else
  exec scrcpy "${ARGS[@]}"
fi
