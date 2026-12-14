#!/usr/bin/env python3
"""Rank every proxy node by real-world reliability against the assets the
Gemini web app needs. Drives the local mihomo core's REST API.

Usage: python3 test_nodes.py [rounds]
"""
import json
from pathlib import Path
import sys
import time
import urllib.request

BASE_DIR = Path(__file__).resolve().parent

API = "http://127.0.0.1:9099"
GROUP = "一元机场"
PROXY = "http://127.0.0.1:7896"
ROUNDS = int(sys.argv[1]) if len(sys.argv) > 1 else 2

TARGETS = [
    ("jsbundle", "https://www.gstatic.com/bg3/boq-bard-web/islands/assets/islands-DlB6G201.js"),
]

_op = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def api(path, method="GET", body=None):
    req = urllib.request.Request(API + path, method=method,
                                 data=json.dumps(body).encode() if body else None,
                                 headers={"Content-Type": "application/json"})
    with _op.open(req, timeout=15) as r:
        return json.loads(r.read().decode() or "{}")


def http_via_proxy(url, timeout=5):
    op = urllib.request.build_opener(urllib.request.ProxyHandler({"http": PROXY, "https": PROXY}))
    t0 = time.time()
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
        with op.open(req, timeout=timeout) as r:
            r.read(2048)
            code = r.status
        return code in (200, 204, 206, 302), (time.time() - t0) * 1000
    except Exception:
        return False, (time.time() - t0) * 1000


def main():
    nodes = api("/proxies")["proxies"]
    names = [k for k, v in nodes.items()
             if v.get("type") in ("Vless", "Trojan", "Vmess", "Shadowsocks", "Hysteria2", "Http", "Socks5")
             and k != "PHONE-代理" and not k.startswith("FREE-")]
    print(f"testing {len(names)} nodes x {len(TARGETS)} targets x {ROUNDS} rounds", flush=True)
    results = []
    for i, n in enumerate(names, 1):
        try:
            api(f"/proxies/{urllib.parse.quote(GROUP)}", "PUT", {"name": n})
        except Exception as e:
            results.append((n, 0.0, 0, 0, f"select-fail {e}"))
            continue
        time.sleep(0.4)
        ok = 0
        total = 0
        lat = []
        for _ in range(ROUNDS):
            for label, url in TARGETS:
                good, ms = http_via_proxy(url)
                total += 1
                if good:
                    ok += 1
                    lat.append(ms)
        rate = ok / total if total else 0.0
        avg = sum(lat) / len(lat) if lat else 0
        results.append((n, rate, ok, total, f"{avg:.0f}ms" if lat else "-"))
        print(f"  [{i}/{len(names)}] {n[:34]:36s} {ok}/{total}  {avg:6.0f}ms" if lat else
              f"  [{i}/{len(names)}] {n[:34]:36s} {ok}/{total}  -", flush=True)

    results.sort(key=lambda r: (-r[1], r[4]))
    print("\n== ranking ==", flush=True)
    for n, rate, ok, total, l in results:
        print(f"  {rate*100:5.0f}%  {ok}/{total}  {l:>8s}  {n}", flush=True)
    with open(BASE_DIR / "node_ranking.json", "w", encoding="utf-8") as f:
        json.dump([{"node": n, "rate": r, "ok": ok, "total": t, "lat": l} for n, r, ok, t, l in results],
                  f, ensure_ascii=False, indent=1)
    print("saved node_ranking.json", flush=True)


if __name__ == "__main__":
    import urllib.parse  # noqa: E402
    main()
