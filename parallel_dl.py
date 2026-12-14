#!/usr/bin/env python3
"""Parallel segmented (Range) downloader - no proxy, direct.

Usage: python3 parallel_dl.py <url> <outfile> [workers]
Writes segments to <outfile>.partN, then concatenates and verifies.
"""
import os
import sys
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor

PROXY = os.environ.get('PROXY')
_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({'http': PROXY, 'https': PROXY} if PROXY else {}))


def _open(req, timeout):
    return _OPENER.open(req, timeout=timeout)

def head_size(url):
    """R2 signed urls reject HEAD (method is part of the SigV4 signature),
    so probe with a 1-byte GET and read Content-Range."""
    req = urllib.request.Request(url, headers={"Range": "bytes=0-0", "User-Agent": "curl/8"})
    with _open(req, 30) as r:
        cr = r.headers.get("Content-Range")   # bytes 0-0/312345678
        if cr and "/" in cr:
            return int(cr.split("/")[-1])
        n = r.headers.get("Content-Length")
        return int(n) if n else None

def fetch_range(url, start, end, path, tries=5):
    for i in range(tries):
        try:
            req = urllib.request.Request(url, headers={
                "Range": f"bytes={start}-{end}", "User-Agent": "Mozilla/5.0"})
            with _open(req, 60) as r:
                data = r.read()
            want = end - start + 1
            if len(data) != want:
                raise IOError(f"short read {len(data)} != {want}")
            with open(path, "wb") as f:
                f.write(data)
            return len(data)
        except Exception as e:
            print(f"   seg {start}-{end} try {i+1} failed: {e}", flush=True)
            time.sleep(2 + i * 2)
    raise IOError(f"segment {start}-{end} failed")

def main():
    url, out = sys.argv[1], sys.argv[2]
    workers = int(sys.argv[3]) if len(sys.argv) > 3 else 12
    total = head_size(url)
    if not total:
        print("no content-length; aborting"); return 1
    print(f"total {total/1024/1024:.1f} MB with {workers} workers", flush=True)
    chunk = total // workers + 1
    jobs = []
    for i in range(workers):
        s = i * chunk
        e = min(total - 1, s + chunk - 1)
        if s > e:
            break
        jobs.append((s, e, f"{out}.part{i}"))
    t0 = time.time()
    with ThreadPoolExecutor(max_workers=workers) as ex:
        futs = [ex.submit(fetch_range, url, s, e, p) for s, e, p in jobs]
        done = 0
        for f in futs:
            f.result()
            done += 1
            el = time.time() - t0
            print(f"   {done}/{len(jobs)} segments, {el:.0f}s elapsed", flush=True)
    with open(out, "wb") as w:
        for _s, _e, p in jobs:
            with open(p, "rb") as r:
                w.write(r.read())
            os.remove(p)
    got = os.path.getsize(out)
    dt = time.time() - t0
    print(f"done {got/1024/1024:.1f} MB in {dt:.0f}s ({got/dt/1024:.0f} KB/s)", flush=True)
    return 0 if got == total else 2

if __name__ == "__main__":
    sys.exit(main())
