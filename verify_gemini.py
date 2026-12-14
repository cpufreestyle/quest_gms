#!/usr/bin/env python3
"""Render https://gemini.google.com/ through the local mihomo core and report
whether the JS app actually boots (this is what "缺少 js" was about).

Usage: python3 verify_gemini.py [node_name]
       (no node -> use whatever the core currently selects)

Drives: chrome-headless-shell from the Playwright cache + the local core API.
"""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request

BASE_DIR = Path(__file__).resolve().parent

API = "http://127.0.0.1:9099"
PROXY = "http://127.0.0.1:7896"
GROUP = "一元机场"
SHELL_BIN = os.path.expanduser(
    "~/Library/Caches/ms-playwright/chromium_headless_shell-1248/"
    "chrome-headless-shell-mac-arm64/chrome-headless-shell")
SHOT = str(BASE_DIR / "gemini_verify.png")

_op = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def api(path, method="GET", body=None):
    req = urllib.request.Request(API + path, method=method,
                                 data=json.dumps(body).encode() if body else None,
                                 headers={"Content-Type": "application/json"})
    with _op.open(req, timeout=10) as r:
        return json.loads(r.read().decode() or "{}")


def main():
    if len(sys.argv) > 1:
        node = sys.argv[1]
        api(f"/proxies/{urllib.parse.quote(GROUP)}", "PUT", {"name": node})
        time.sleep(1)
        print("pinned node:", node)
    now = api("/proxies")["proxies"][GROUP]["now"]
    print("selected node:", now, flush=True)

    if not os.path.exists(SHELL_BIN):
        print("headless shell not found:", SHELL_BIN)
        return 1

    cmd = [SHELL_BIN, "--disable-gpu", "--no-sandbox", "--hide-scrollbars",
           f"--proxy-server={PROXY}",
           "--user-agent=Mozilla/5.0 (Linux; Android 14; Quest 3) AppleWebKit/537.36 "
           "(KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36",
           "--virtual-time-budget=25000",
           f"--screenshot={SHOT}",
           "--dump-dom", "https://gemini.google.com/"]
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=180)
    dom = p.stdout or ""
    print("dom bytes:", len(dom), "| exit:", p.returncode, flush=True)
    (BASE_DIR / "gemini_dom.html").write_text(dom, encoding="utf-8")

    low = dom.lower()
    checks = {
        "js_app_shell (richliterals/csrf/js bundle)": any(k in low for k in
            ("csie", "richliterals", "boq-bard", "_/mss/", "wiz_global_data")),
        "needs_javascript_fallback": ("javascript" in low and "enable" in low) or "noscript" in low,
        "sign_in_prompt": ("sign in" in low or "登录" in dom or "登录" in low),
    }
    for k, v in checks.items():
        print(f"  {k}: {v}")
    txt = re.sub(r"<script.*?</script>", " ", dom, flags=re.S)
    txt = re.sub(r"<[^>]+>", " ", txt)
    txt = re.sub(r"\s+", " ", txt).strip()
    print("visible text (first 300):", txt[:300])
    print("screenshot:", SHOT, os.path.exists(SHOT))
    return 0


if __name__ == "__main__":
    sys.exit(main())
