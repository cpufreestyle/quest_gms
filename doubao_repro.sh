#!/bin/bash
# 豆包(com.larus.nova) Quest 3 安装复现 + 崩溃抓取
#   ./doubao_repro.sh /path/to/base.apk [split1.apk ...]      直接装本地包并抓栈
#   ./doubao_repro.sh --device      直接在头显上装 /sdcard/Download 里的豆包并抓崩溃栈(推荐, 免拉 300MB)
#   ./doubao_repro.sh --inspect /path/to/x.apk                 只看包信息不装
set -u
export PATH="/opt/homebrew/bin:$PATH:$HOME/Library/Android/sdk/build-tools/36.1.0"
PKG=com.larus.nova
PHONE="${PHONE:-}"
alive() { adb -s "$1" shell getprop ro.product.model >/dev/null 2>&1; }
pick_dev() {
  # 无线 adb 优先, 其次 USB; 可用 DEV=xxx 覆盖
  [ -n "${DEV:-}" ] && { alive "$DEV" && { echo "$DEV"; return; }; return 1; }
  local d
  for d in $(adb devices -l 2>/dev/null | awk '/model:Quest_3/ && $1 ~ /:/ {print $1}
                                             $1 ~ /:/ && $2=="device" {print $1}
                                             /model:Quest_3/ {print $1}'); do
    alive "$d" && { echo "$d"; return; }
  done
  return 1
}
pick_phone() {
  [ -n "${PHONE:-}" ] && { alive "$PHONE" && { echo "$PHONE"; return; }; return 1; }
  local d
  for d in $(adb devices 2>/dev/null | awk '$1 ~ /:/ && $2=="device" {print $1}'); do
    alive "$d" && adb -s "$d" shell getprop ro.product.model 2>/dev/null | grep -qi SM && { echo "$d"; return; }
  done
  return 1
}
DEV="${DEV:-}"; DEV="$(pick_dev)"
[ -n "$DEV" ] || { echo "头显不在线: 开无线 adb 后 adb connect <ip>:5555, 或用 DEV=<串口> 指定"; exit 1; }
ADB="adb -s $DEV"

inspect() {
  local f="$1"
  echo "--- $(basename "$f") ($(du -h "$f" | cut -f1))"
  if command -v aapt >/dev/null 2>&1; then
    aapt dump badging "$f" 2>/dev/null | grep -E "^package:|native-code|sdkVersion|targetSdkVersion|uses-feature|launchable-activity|application-label:'" | head -14
  else
    unzip -l "$f" 2>/dev/null | grep -E "lib/[^/]+/" | awk -F/ '{print "  abi:",$2}' | sort -u | head
  fi
}

case "${1:-}" in
  --from-phone)
    # 从手机的正式版直接把豆包搬到头显: 手机 16.0.0 跑在 Android 16 不崩, 说明已适配
    # Android 14 的新 Looper$Observer 签名, 装到 head显上验的就是这个假设
    PH="${PHONE:-$(pick_phone)}"
    [ -n "$PH" ] || { echo "手机不在线; 先开无线调试并 adb connect <ip>:<port>, 或 PHONE=<串口>"; exit 1; }
    PV=$(adb -s "$PH" shell 'dumpsys package com.larus.nova | grep -m1 versionName' | tr -d '\r' | grep -oE '[0-9][0-9.]+')
    echo "手机 $PH 上的豆包: ${PV:-未知}"
    DIR=$(mktemp -d /tmp/larus.XXXX); echo "中转目录: $DIR"
    adb -s "$PH" shell 'pm path com.larus.nova' | tr -d '\r' | sed 's/^package://' | while read -r f; do
      [ -n "$f" ] || continue
      echo "  拉取 $(basename "$f") ..."
      adb -s "$PH" pull "$f" "$DIR/" >/dev/null 2>&1 || { echo "  拉取失败: $f"; continue; }
    done
    ls -lh "$DIR" | tail -n +2
    N=$(ls "$DIR" | wc -l | tr -d ' ')
    [ "$N" -gt 0 ] || { echo "没拉到任何 apk"; exit 1; }
    echo "===== 卸载头显旧版 ====="; $ADB uninstall $PKG 2>&1 | tr -d '\r' | tail -1
    echo "===== 安装 ($N 个包) ====="
    if [ "$N" -eq 1 ]; then $ADB install -t -g "$DIR"/*.apk 2>&1 | tr -d '\r' | tail -2
    else $ADB install-multiple -t -g "$DIR"/*.apk 2>&1 | tr -d '\r' | tail -2; fi
    $ADB shell "dumpsys package $PKG | grep -m1 versionName" | tr -d '\r'
    exit 0
    ;;
  --device)
    # 直接在头显上装 /sdcard/Download 里的豆包, 适合无线 adb, 不把 300MB 拉回 PC
    echo "===== 0) 在设备上认包 ====="
    CAND=$($ADB shell 'ls -t /sdcard/Download/*.ap* 2>/dev/null' | tr -d '\r')
    FILE=""; SPLITS=""
    for f in $CAND; do
      P=$($ADB shell "cd /data/local/tmp && ./aapt-arm-pie dump badging '$f' 2>/dev/null" | tr -d '\r' \
          | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -1)
      [ -n "$P" ] && echo "  $(basename "$f") -> $P"
      if [ "$P" = "$PKG" ]; then
        V=$($ADB shell "cd /data/local/tmp && ./aapt-arm-pie dump badging '$f' 2>/dev/null" | tr -d '\r' | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
        ABI=$($ADB shell "cd /data/local/tmp && ./aapt-arm-pie dump badging '$f' 2>/dev/null" | tr -d '\r' | grep '^native-code')
        echo "  >>> 命中: $f  版本 $V"; echo "      $ABI"
        FILE="$f"
      fi
    done
    [ -n "$FILE" ] || { echo "设备上没找到 $PKG 的包"; exit 1; }

    echo "===== 1) 卸掉旧安装 (残留状态会干扰判断) ====="
    $ADB uninstall $PKG 2>&1 | tr -d '\r' | tail -1
    echo "===== 2) 设备内拷贝并安装 ====="
    $ADB shell "cp '$FILE' /data/local/tmp/doubao.apk && pm install /data/local/tmp/doubao.apk" 2>&1 | tr -d '\r' | tail -2
    $ADB shell "dumpsys package $PKG | grep -m1 versionName" | tr -d '\r'

    echo "===== 3) 启动 + 抓崩溃 ====="
    $ADB logcat -c 2>/dev/null; $ADB logcat -b crash -c 2>/dev/null
    LA=$($ADB shell "cmd package resolve-activity --brief $PKG" | tr -d '\r' | tail -1)
    $ADB shell "am start -n $LA" 2>&1 | tr -d '\r' | grep -iE "Status|Error" | head -2
    echo "等 60s 让网络线程跑起来 (崩点在线程启动后, 不在首帧)"
    for i in 1 2 3 4 5 6; do
      sleep 10
      PID=$($ADB shell "pidof $PKG" | tr -d '\r')
      echo "  +$((i*10))s pid=${PID:-已退出}"
      [ -z "$PID" ] && break
    done
    echo "===== 4) crash 栈 ====="
    $ADB logcat -b crash -d 2>/dev/null | tr -d '\r' | grep -E "FATAL|AbstractMethod|ClassNotFound|UnsatisfiedLink|_signal|Process:|at android.os.Looper" | head -25
    exit 0
    ;;
  --inspect) shift; for f in "$@"; do inspect "$f"; done; exit 0 ;;
  --pull)
    TMP="$(mktemp -d /tmp/doubao_pull.XXXX)"; echo "拉取目录: $TMP"
    $ADB shell 'for d in /sdcard/Android/data/com.apkpure.aegon/files/download /sdcard/APKPure /sdcard/Download; do ls "$d"/*.ap* "$d"/*/*.ap* 2>/dev/null; done' 2>/dev/null \
      | tr -d '\r' | while read -r f; do
        [ -n "$f" ] || continue
        $ADB pull "$f" "$TMP/" >/dev/null 2>&1 && echo "pulled: $f"
      done
    echo "== 捞到的文件 =="; ls -lh "$TMP" | tail -n +2
    [ -n "$(ls "$TMP" 2>/dev/null)" ] || { echo "设备上没找到 apk/xapk, 先在头显 APKPure 里下完别删"; exit 1; }
    KEEP=(); FOUND=""
    for f in "$TMP"/*.ap*; do
      [ -e "$f" ] || continue
      P=$(aapt dump badging "$f" 2>/dev/null | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -1)
      echo "  $(basename "$f") -> ${P:-解析失败}"
      if [ "$P" = "$PKG" ]; then KEEP+=("$f"); FOUND=1; fi
    done
    [ -n "${FOUND:-}" ] || { echo "这些包里没找到 $PKG, 请在头显里把豆包下完(别删)再跑"; exit 1; }
    set -- "${KEEP[@]}"
    ;;
esac
FILES=("$@")
[ ${#FILES[@]} -gt 0 ] || { echo "用法: $0 base.apk [split...]  |  --pull  |  --inspect f"; exit 1; }

echo "===== 1) 包信息 ====="
for f in "${FILES[@]}"; do inspect "$f"; done
XAPK=$(printf '%s\n' "${FILES[@]}" | grep -i '\.xapk$' | head -1)
if [ -n "$XAPK" ]; then
  echo "--- 解压 xapk 里的 split"
  D=$(dirname "$XAPK")/unz; mkdir -p "$D"; unzip -o -q "$XAPK" -d "$D"
  FILES=("$D"/*.apk)
  for f in "${FILES[@]}"; do inspect "$f"; done
fi

echo "===== 2) 彻底卸载旧包 (split 残留是秒退的头号嫌疑) ====="
$ADB shell "pm list packages -u | grep -q $PKG" && { echo "存在残留, 卸载"; $ADB uninstall $PKG; } || echo "当前未安装"
$ADB shell "cmd package install-existing $PKG" >/dev/null 2>&1

echo "===== 3) 一次性装 base + 全部 split ====="
$ADB install-multiple -t -g --force-queryable "${FILES[@]}" 2>&1 | tail -5

echo "===== 4) 抓 logcat 同时启动 ====="
$ADB logcat -c 2>/dev/null
$ADB shell "monkey -p $PKG 1" >/dev/null 2>&1 || $ADB shell "am start -n $($ADB shell "cmd package resolve-activity --brief $PKG" 2>/dev/null | tr -d '\r' | tail -1)" >/dev/null 2>&1
sleep 10
$ADB logcat -d -v brief 2>/dev/null | tr -d '\r' | grep -iE "$PKG|AndroidRuntime|FATAL|doubao|larus|splitcompat|UnsatisfiedLink|ClassNotFound|libc .*signal|DEBUG|tombstone" | head -60
echo "===== 5) 进程是否还活着 ====="
$ADB shell "pidof $PKG" | tr -d '\r' | sed 's/^/pid: /'
