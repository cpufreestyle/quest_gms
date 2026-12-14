#!/usr/bin/env python3
"""Resolve final APKMirror CDN URLs (no download) for the Google apps we need.

Chain:
  app page -> newest release page (with an acceptable variant)
  -> variant page -> <variant>/download/?key=... -> download.php?id=..&key=..
  -> 302 Location -> https://downloadr2.apkmirror.com/...apk

Usage: PROXY=http://192.168.1.251:7890 python3 resolve_apks.py
"""
import os
import re
import sys
import json
import urllib.error
import urllib.request

PROXY = os.environ.get("PROXY", "http://192.168.1.251:7890")
UA = ("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36")
BASE = "https://www.apkmirror.com"

# package -> apkmirror slug
TARGETS = [
    ("com.google.android.gsf", "google-services-framework"),
    ("com.google.android.gms", "google-play-services"),
    ("com.android.vending", "google-play-store"),
    ("com.google.android.apps.bard", "google-gemini"),
]

MAX_MIN_ANDROID = 14   # Quest 3 = Android 14 (API 34)
DENSITY = 200          # Quest 3 density


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: N802
        raise urllib.error.HTTPError(req.full_url, code, newurl, headers, fp)


def opener(follow=False):
    handlers = [urllib.request.ProxyHandler({"http": PROXY, "https": PROXY})]
    if not follow:
        handlers.append(NoRedirect())
    return urllib.request.build_opener(*handlers)


def get(url, ref=None, follow=False, timeout=20):
    hd = {"User-Agent": UA}
    if ref:
        hd["Referer"] = ref
    req = urllib.request.Request(url, headers=hd)
    try:
        r = opener(follow).open(req, timeout=timeout)
        return r.read().decode("utf-8", "replace"), r.url, None
    except urllib.error.HTTPError as e:
        loc = e.headers.get("Location") if e.headers else None
        body = b""
        try:
            body = e.read()
        except Exception:
            pass
        return body.decode("utf-8", "replace"), e.url, loc


def parse_variants(rel_html):
    out = []
    for r in re.split(r'<div class="table-row', rel_html):
        m = re.search(r'href="(/apk/[^"]+-android-apk-download/)"', r)
        if not m:
            continue
        t = re.sub(r"<[^>]+>", " ", r)
        t = re.sub(r"\s+", " ", t)
        a = re.search(r"Android (\d+)(?:\.\d+)?\+", t)
        d = re.search(r"(\d+-\d+dpi|nodpi)", t)
        sz = re.search(r"([\d.]+ (?:K|M|G)B)", t)
        out.append({
            "href": m.group(1),
            "min": int(a.group(1)) if a else None,
            "dpi": d.group(1) if d else "?",
            "size": sz.group(1) if sz else "?",
            "kind": "BUNDLE" if "BUNDLE" in t else "APK",
            "arch": "arm64" if "arm64" in t else "other",
        })
    return out


def score(v):
    """Lower is better. Only arm64 + non-BUNDLE + Android<=14 are usable."""
    if v["arch"] != "arm64" or v["kind"] != "APK":
        return None
    if v["min"] is None or v["min"] > MAX_MIN_ANDROID:
        return None
    dpi = v["dpi"]
    if dpi == "nodpi":
        d = 0
    elif dpi == "?":
        d = 1
    else:
        lo, hi = (int(x) for x in re.match(r"(\d+)-(\d+)dpi", dpi).groups())
        d = 1 if lo <= DENSITY <= hi else 2
    return (d, -v["min"])   # prefer nodpi, then newest min-android


def version_key(rel_href):
    m = re.search(r"-(\d+(?:-\d+)+)-release/$", rel_href)
    if not m:
        return (0, 0, 0)
    parts = [int(x) for x in m.group(1).split("-")]
    parts += [0] * (3 - len(parts))
    return tuple(parts[:3])


def resolve(pkg, slug):
    app, _, _ = get(f"{BASE}/apk/google-inc/{slug}/")
    rels = []
    for r in re.findall(rf'href="(/apk/google-inc/{re.escape(slug)}/[^"]+-release/)"', app):
        if r not in rels:
            rels.append(r)
    rels.sort(key=version_key, reverse=True)
    if not rels:
        return {"error": "no releases found on app page"}
    for rel in rels[:4]:
        rel_html, _, _ = get(BASE + rel)
        variants = parse_variants(rel_html)
        picked = None
        for v in sorted([v for v in variants if score(v)], key=score):
            picked = v
            break
        if not picked:
            print(f"   [dbg] {rel.split('/')[-2][:36]} variants={len(variants)}", flush=True)
            for v in variants[:6]:
                print(f"        {v['kind']:6s} {v['arch']:6s} min={v['min']} dpi={v['dpi']}", flush=True)
            continue
        var_url = BASE + picked["href"]
        var_html, _, _ = get(var_url, ref=BASE + rel)
        m = re.search(r'href="(' + re.escape(picked["href"]) + r'download/\?[^"]*)"', var_html)
        if not m:
            return {"error": "no download/?key= link", "variant": picked}
        dl_page = BASE + m.group(1)
        dl_html, _, _ = get(dl_page, ref=var_url)
        m2 = re.search(r'href="(/wp-content/themes/APKMirror/download\.php\?[^"]+)"', dl_html)
        if not m2:
            return {"error": "no download.php link", "variant": picked, "dl_page": dl_page}
        php_url = BASE + m2.group(1).replace("&amp;", "&")
        _, _, loc = get(php_url, ref=dl_page)
        if not loc:
            # maybe page body contains the cdn link instead of a redirect
            body, _, _ = get(php_url, ref=dl_page, follow=True)
            mm = re.search(r'(https?://downloadr2\.apkmirror\.com/[^\s"\'<>)]+\.apk)', body)
            loc = mm.group(1) if mm else None
        return {
            "release": rel,
            "variant": picked,
            "size_reported": picked["size"],
            "download_url": loc,
        }
    return {"error": "no Android<=14 arm64 APK variant in newest releases"}


def main():
    out = {}
    for pkg, slug in TARGETS:
        print(f"== {pkg} ({slug})", flush=True)
        try:
            res = resolve(pkg, slug)
        except Exception as e:
            res = {"error": f"{type(e).__name__}: {e}"}
        out[pkg] = res
        if res.get("download_url"):
            print(f"   OK  {res['size_reported']:>10s}  min={res['variant']['min']}+ dpi={res['variant']['dpi']} v={res['release'].split('/')[-2]}", flush=True)
            print(f"       {res['download_url'][:150]}", flush=True)
        else:
            print("   FAIL:", json.dumps(res, ensure_ascii=False)[:300], flush=True)
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "resolved.json"), "w") as f:
        json.dump(out, f, ensure_ascii=False, indent=2)
    print("\nsaved resolved.json")


if __name__ == "__main__":
    main()
