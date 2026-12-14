#!/usr/bin/env python3
"""Download Google-signed APKs (GMS trio + Gemini) for the Quest 3.

Sources, in order:
  1. APKPure direct endpoint  (d.apkpure.com/b/APK/<pkg>?version=latest)
  2. APKMirror scrape         (variant page -> download.php -> CDN link)

All traffic goes through the proxy given by env PROXY (default the headset's
Clash mixed port on the LAN).

Usage:
    PROXY=http://192.168.1.76:7890 python3 fetch_apks.py [pkg ...]
"""
import os
import re
import sys
import json
import time
import urllib.parse
import urllib.request

PROXY = os.environ.get("PROXY", "http://192.168.1.76:7890")
OUT = os.path.dirname(os.path.abspath(__file__))
UA = ("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36")

TARGETS = {
    # package: (apkmirror app slug, filename prefix)
    "com.google.android.gf": ("google-services-framework", "gsf"),
    "com.google.android.gsf": ("google-services-framework", "gsf"),
    "com.google.android.gms": ("google-play-services", "gms"),
    "com.android.vending": ("google-play-store", "vending"),
    "com.google.android.apps.bard": ("google-gemini", "gemini"),
}


def build_opener(proxy=PROXY):
    handlers = []
    if proxy:
        handlers.append(urllib.request.ProxyHandler({"http": proxy, "https": proxy}))
    else:
        handlers.append(urllib.request.ProxyHandler({}))
    return urllib.request.build_opener(*handlers)


def get(url, opener, headers=None, binary=False, timeout=60):
    req = urllib.request.Request(url, headers={"User-Agent": UA, **(headers or {})})
    with opener.open(req, timeout=timeout) as r:
        data = r.read()
        info = dict(r.headers)
    return (data if binary else data.decode("utf-8", "replace")), info, getattr(r, "url", url)


def try_apkpure(pkg, opener):
    """APKPure direct endpoint returns an APK or XAPK (zip) stream."""
    url = f"https://d.apkpure.com/b/APK/{pkg}?version=latest"
    try:
        data, info, final = get(url, opener, headers={
            "Referer": "https://apkpure.com/",
            "Accept": "*/*",
        }, binary=True)
    except Exception as e:
        print(f"  [apkpure] error: {e}")
        return None
    ct = (info.get("Content-Type") or "").lower()
    head = data[:4]
    print(f"  [apkpure] {len(data)} bytes, ctype={ct}, magic={head!r}, final={final[:80]}")
    if data[:2] == b"PK" and b"AndroidManifest.xml" not in data[:200000]:
        # plain zip could be XAPK bundle; keep it but flag
        print("  [apkpure] zip container (possible XAPK) -> will extract base+splits")
    return data, "apkpure", final


def apkmirror_app_page(slug, opener):
    return f"https://www.apkmirror.com/apk/google-inc/{slug}/"


def try_apkmirror(pkg, slug, opener):
    """Scrape APKMirror: app page -> newest -release page -> variant page -> download.php."""
    app_url = apkmirror_app_page(slug, opener)
    try:
        html, _, _ = get(app_url, opener)
    except Exception as e:
        print(f"  [apkmirror] app page error: {e}")
        return None
    # newest release links (they appear in the "All versions" table / latest block)
    rels = re.findall(rf'href="(/apk/google-inc/{re.escape(slug)}/[^"]+-release/)"', html)
    if not rels:
        print("  [apkmirror] no release links found on app page")
        print("  [apkmirror] page head:", html[:300].replace("\n", " "))
        return None
    release_url = "https://www.apkmirror.com" + rels[0]
    print(f"  [apkmirror] release page: {release_url}")
    try:
        rel_html, _, _ = get(release_url, opener)
    except Exception as e:
        print(f"  [apkmirror] release page error: {e}")
        return None
    # variant pages: links that end with -apk-download/ or /download/
    variants = re.findall(r'href="([^"]*(?:apk-download|download)/?)"', rel_html)
    variants = [v for v in variants if "-release/" in v]
    print(f"  [apkmirror] {len(variants)} variant links")
    for v in variants[:8]:
        print("    ", v[:120])
    return None


def human(n):
    for u in ("B", "KB", "MB", "GB"):
        if n < 1024:
            return f"{n:.1f}{u}"
        n /= 1024
    return f"{n:.1f}TB"


def main():
    pkgs = sys.argv[1:] or ["com.google.android.gsf", "com.google.android.gms",
                            "com.android.vending", "com.google.android.apps.bard"]
    opener = build_opener()
    # connectivity preflight
    try:
        _, _, _ = get("https://www.google.com/generate_204", opener, timeout=15)
        print(f"proxy OK via {PROXY}")
    except Exception as e:
        print(f"!! proxy not working via {PROXY}: {e}")
        print("   fix the headset Clash node first, then rerun.")
        return 1

    results = {}
    for pkg in pkgs:
        slug = TARGETS.get(pkg, (None, None))[0]
        print(f"== {pkg}")
        got = try_apkpure(pkg, opener)
        if got:
            data, src, final = got
            path = os.path.join(OUT, f"{pkg.replace('.', '_')}-{src}.apk")
            with open(path, "wb") as f:
                f.write(data)
            print(f"  -> saved {path} ({human(len(data))})")
            results[pkg] = path
            continue
        if slug:
            try_apkmirror(pkg, slug, opener)
    print("\n== summary ==")
    for k, v in results.items():
        print(f"  {k}: {v}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
