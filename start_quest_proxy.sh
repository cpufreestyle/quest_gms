#!/bin/bash
# Quest 3 外网代理网关控制脚本
#   ./start_quest_proxy.sh on      启动 mihomo 网关 + 把代理指到本机
#   ./start_quest_proxy.sh off     清除头显代理 (回到直连, 防止 Mac 掉线后整机没网)
#   ./start_quest_proxy.sh ensure  只把头显代理对齐到当前本机 IP (LaunchAgent 周期调用)
#   ./start_quest_proxy.sh hosts [正则]  从头显流量里认目标 App 的域名
#   ./start_quest_proxy.sh reload    改完 quest-lan.yaml 后热加载
#   ./start_quest_proxy.sh status  看链路状态
#   ./start_quest_proxy.sh test    从 Mac 侧走网关拉一批真实 URL 验可用性
set -u
# launchd 环境的 PATH 很窄, adb 在 /opt/homebrew/bin, 这里补齐
BASE="$(cd "$(dirname "$0")" && pwd)"
CONF="$BASE/quest-lan.yaml"
RUN="$BASE/run"
CTRL="http://127.0.0.1:9090"
PORT=7890
export PATH="/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin:$PATH"
pick_dev() {
  # 无线 adb 优先(不占线、休眠重启后只要 tcpip 还开着就在), 其次 USB, 可用 DEV=xxx 覆盖
  [ -n "${DEV:-}" ] && { alive "$DEV" && echo "$DEV" || return 1; }
  local d
  d=$(adb devices -l 2>/dev/null | awk '/model:Quest_3/ && $1 ~ /:/ {print $1; exit}')
  [ -n "$d" ] && alive "$d" && { echo "$d"; return; }
  d=$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" && $1 ~ /:/ {print $1; exit}')
  [ -n "$d" ] && alive "$d" && { echo "$d"; return; }
  d=$(adb devices -l 2>/dev/null | awk '/model:Quest_3/ {print $1; exit}')
  [ -n "$d" ] && alive "$d" && { echo "$d"; return; }
  d=$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1; exit}')
  [ -n "$d" ] && alive "$d" && { echo "$d"; return; }
  return 1
}
alive() { adb -s "$1" shell getprop ro.product.model >/dev/null 2>&1; }
DEV="${DEV:-}"
DEV="$(pick_dev)"

lan_ip() { ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1; }
running() { lsof -nP -iTCP:$PORT -sTCP:LISTEN 2>/dev/null | grep -q mihomo; }
qp() { [ -n "$DEV" ] || return 1; adb -s "$DEV" shell "$1" 2>/dev/null | tr -d '\r'; }
enc() { python3 -c 'import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=""))' "$1"; }
# 开关状态落盘, 否则 proxy-sync 定时任务会把 off 又改回来
want_on() { [ "$(cat "$RUN/proxy.state" 2>/dev/null)" != "disabled" ]; }
set_state() { mkdir -p "$RUN"; echo "$1" > "$RUN/proxy.state"; }

case "${1:-status}" in
  on)
    mkdir -p "$RUN"
    [ -f "$RUN/geoip.metadb" ] || cp "$HOME/.config/mihomo/geoip.metadb" "$RUN/" 2>/dev/null
    if running; then echo "mihomo 已在运行"; else
      nohup "$BASE/mihomo" -d "$RUN" -f "$CONF" > "$RUN/mihomo.log" 2>&1 &
      sleep 4
    fi
    running || { echo "启动失败, 看 $RUN/mihomo.log"; tail -5 "$RUN/mihomo.log"; exit 1; }
    IP="$(lan_ip)"; [ -n "$IP" ] || { echo "拿不到本机局域网 IP"; exit 1; }
    set_state enabled
    qp "settings put global http_proxy $IP:$PORT"
    qp "settings put global auto_time 1"
    echo "网关: $IP:$PORT   头显代理: $(qp 'settings get global http_proxy')"
    curl -sS -m 20 -x "http://127.0.0.1:$PORT" -o /dev/null -w "Google 出口: %{http_code}\n" https://www.google.com/generate_204
    curl -sS -m 20 -x "http://127.0.0.1:$PORT" -o /dev/null -w "jsdelivr 出口: %{http_code}\n" https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.module.js
    echo "注意: Mac 关机/休眠后头显会连带没网, 不用了跑 $0 off"
    ;;
  off)
    set_state disabled
    qp "settings put global http_proxy :0"
    echo "头显代理已清除: $(qp 'settings get global http_proxy')  (proxy-sync 不再改回, on 可恢复)"
    ;;
  test)
    for u in http://www.google.com/generate_204 https://www.google.com/search?q=test \
             https://accounts.google.com https://dl.google.com https://www.youtube.com \
             https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.module.js; do
      printf "  %-56s " "$u"
      curl -sS -m 20 -x "http://127.0.0.1:$PORT" -o /dev/null -w "%{http_code} %{size_download}B\n" "$u" 2>/dev/null || echo FAIL
    done
    ;;
  ensure)
    # 供 LaunchAgent 周期调用: 本机 IP 变了就把头显代理改过来, 没变什么都不做
    want_on || exit 0
    IP="$(lan_ip)"; [ -n "$IP" ] || exit 0
    [ "$(qp 'getprop ro.build.version.release')" != "" ] || exit 0
    WANT="$IP:$PORT"; CUR="$(qp 'settings get global http_proxy')"
    if [ "$CUR" != "$WANT" ]; then
      qp "settings put global http_proxy $WANT"
      qp "settings put global auto_time 1"
      echo "$(date '+%F %T') 头显代理 $CUR -> $WANT" >> "$RUN/proxy-sync.log"
    fi
    ;;
  reload)
    curl -sS -m 8 -X PUT "$CTRL/configs" -H 'Content-Type: application/json' \
      -d "{\"path\":\"$CONF\"}" >/dev/null && echo "规则已热加载 ($(date '+%T'))" || echo "热加载失败"
    curl -sS -m 5 "$CTRL/proxies/$(enc 外网)" | python3 -c 'import json,sys;print("上游:",json.load(sys.stdin).get("now"))' 2>/dev/null
    ;;
  hosts)
    # 从头显(192.168.1.76)走过的流量里挑目标 App 的域名, 用来定位升级检查接口
    PAT="${2:-larus|doubao|zijieapi|bytedance|volces|douyin|snssdk|ixigua}"
    echo "匹配: $PAT"
    grep -hoE '192\.168\.1\.76:[0-9]+ --> [a-zA-Z0-9._-]+:[0-9]+' "$RUN/launchd.log" "$RUN/mihomo.log" 2>/dev/null \
      | sed 's/.*--> //; s/:[0-9]*$//' | grep -iE "$PAT" | sort | uniq -c | sort -rn | head -25
    echo "--- 头显命中过的全部域名 (前 25, 按次数)"
    grep -hoE '192\.168\.1\.76:[0-9]+ --> [a-zA-Z0-9._-]+:[0-9]+' "$RUN/launchd.log" "$RUN/mihomo.log" 2>/dev/null \
      | sed 's/.*--> //; s/:[0-9]*$//' | sort | uniq -c | sort -rn | head -25
    ;;
  status|*)
    running && echo "mihomo: 运行中 ($(curl -sS -m 4 $CTRL/version 2>/dev/null))" || echo "mihomo: 未运行"
    echo "本机 IP: $(lan_ip):$PORT   上游: $(curl -sS -m 4 $CTRL/proxies/$(enc 外网) 2>/dev/null | python3 -c 'import json,sys;print(json.load(sys.stdin).get("now"))' 2>/dev/null)"
    echo "头显: ${DEV:-未连接}   代理: $(qp 'settings get global http_proxy')   时间: $(qp date)"
    echo "开关: $(cat "$RUN/proxy.state" 2>/dev/null || echo 未设置)   (off 后 proxy-sync 不会把代理改回来)"
    echo "近期头显流量:"
    grep -hoE '192\.168\.1\.[0-9]+:[0-9]+ --> [a-zA-Z0-9._-]+:[0-9]+.*外网\[[^]]+\]' "$RUN/launchd.log" "$RUN/mihomo.log" 2>/dev/null | tail -6 | sed 's/^/  /'
    ;;
esac
