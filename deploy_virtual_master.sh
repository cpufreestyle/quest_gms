#!/usr/bin/env bash
set -euo pipefail

BASE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ADB_BIN="/opt/homebrew/bin/adb"
if [ ! -x "$ADB_BIN" ]; then
  ADB_BIN="$(command -v adb || true)"
fi

if [ -z "$ADB_BIN" ]; then
  echo "[!] 未找到 adb，请确认已安装 Android Platform Tools。"
  exit 1
fi

echo "=== 1. 检查 Quest 3 连接状态 ==="
"$ADB_BIN" devices -l

echo "=== 2. 侧载本地已有的 Virtual Master (virtual_master.apk) ==="
"$ADB_BIN" install -r "$BASE_DIR/virtual_master.apk"

echo "=== 3. 解除 Quest 3 (Android 14) 幽灵进程限制 (免无线调试直接激活) ==="
"$ADB_BIN" shell "/system/bin/device_config set_sync_disabled_for_tests persistent"
"$ADB_BIN" shell "/system/bin/device_config put activity_manager max_phantom_processes 2147483647"
"$ADB_BIN" shell settings put global settings_enable_monitor_phantom_procs false

echo "=== 4. 将本地 Gemini (phone/bard) 安装包推送到头显 Download/gemini_apks 供虚拟机导入 ==="
"$ADB_BIN" shell mkdir -p /sdcard/Download/gemini_apks
for apk in "$BASE_DIR"/phone/bard/*.apk; do
  echo "  -> 推送 $(basename "$apk")"
  "$ADB_BIN" push "$apk" /sdcard/Download/gemini_apks/
done

echo ""
echo "[✓] 部署完成！接下来请在 Quest 3 头显中："
echo "    1. 打开「应用库 -> 未知来源 -> Virtual Master」"
echo "    2. 创建并启动 Android 9 或 Android 11 (64-bit) 虚拟机"
echo "    3. 打开虚拟机内的「VM Settings -> Google Services」开启谷歌服务并重启虚拟机"
echo "    4. 在虚拟机内的 Google Play Store 登录账号并搜索安装 Google 与 Google Gemini"
