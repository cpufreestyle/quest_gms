#!/usr/bin/env python3
"""Resolve the GMS CDN url from APKMirror with a cookie jar + polite pacing.

Tries a list of (release, variant) candidates newest-first; for each, walks
variant page -> download/?key= -> download.php and captures the redirect
Location (full, unsigned, saved to gms_url.txt).
"""
import http.cookiejar
from pathlib import Path
import re
import sys
import time
import urllib.error
import urllib.request

BASE_DIR = Path(__file__).resolve().parent

PROXY = "http://192.168.1.251:7890"
UA = ("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36")
BASE = "https://www.apkmirror.com"
SLUG = "google-play-services"

# (release slug, variant slug) - known Android<=14 arm64 nodpi APK variants
CANDIDATES = [
    ("google-play-services-26-40-32-release",
     "google-play-services-26-40-32-190400-995630914-2-android-apk-download/"),
    ("google-play-services-26-39-33-release",
     "google-play-services-26-39-33-190400-995470952-2-android-apk-download/"),
    ("google-play-services-26-37-37-release",
     "google-play-services-26-37-37-190400-994713346-2-android-apk-download/"),
    ("google-play-services-26-36-35-release",
     "google-play-services-26-36-35-190400-991383798-2-android-apk-download/"),
    ("google-play-services-26-37-68-release",
     "google-play-services-26-37-68-190400-995428298-android-apk-download/"),
]


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: N802
        raise urllib.error.HTTPError(req.full_url, code, newurl, headers, fp)


jar = http.cookiejar.CookieJar()
op_follow = urllib.request.build_opener(
    urllib.request.ProxyHandler({"http": PROXY, "https": PROXY}),
    urllib.request.HTTPCookieProcessor(jar))
op_stop = urllib.request.build_opener(
    urllib.request.ProxyHandler({"http": PROXY, "https": PROXY}),
    urllib.request.HTTPCookieProcessor(jar),
    NoRedirect())


def fetch(op, url, ref=None, timeout=25):
    hd = {"User-Agent": UA, "Accept": "text/html,application/xhtml+xml,*/*"}
    if ref:
        hd["Referer"] = ref
    try:
        r = op.open(urllib.request.Request(url, headers=hd), timeout=timeout)
        return r.read().decode("utf-8", "replace"), r.url, None
    except urllib.error.HTTPError as e:
        loc = e.headers.get("Location") if e.headers else None
        body = b""
        try:
            body = e.read()
        except Exception:
            pass
        return body.decode("utf-8", "replace"), e.url, loc


for rel, var in CANDIDATES:
    var_url = f"{BASE}/apk/google-inc/{SLUG}/{rel}/{var}"
    rel_url = f"{BASE}/apk/google-inc/{SLUG}/{rel}/"
    print(f"== try {var[:60]}", flush=True)
    html, _, _ = fetch(op_follow, var_url, ref=rel_url)
    m = re.search(r'href="([^"]*' + re.escape(var) + r'download/\?[^"]*)"', html)
    if not m:
        print(f"   no download/?key link (page {len(html)}B)", flush=True)
        time.sleep(4)
        continue
    dl_page = BASE + m.group(1).replace("&amp;", "&")
    print("   dl page ok", flush=True)
    time.sleep(3)
    h2, _, _ = fetch(op_follow, dl_page, ref=var_url)
    m2 = re.search(r'href="(/wp-content/themes/APKMirror/download\.php\?[^"]+)"', h2)
    if not m2:
        print(f"   no download.php link (page {len(h2)}B)", flush=True)
        time.sleep(4)
        continue
    php = BASE + m2.group(1).replace("&amp;", "&")
    print("   php url ok", flush=True)
    time.sleep(3)
    _h3, _u3, loc = fetch(op_stop, php, ref=dl_page)
    if loc:
        print("   FINAL:", loc, flush=True)
        (BASE_DIR / "gms_url.txt").write_text(loc)
        sys.exit(0)
    print("   no redirect; body", len(_h3), flush=True)
    time.sleep(4)

print("all candidates failed")
sys.exit(1)
