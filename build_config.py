#!/usr/bin/env python3
"""Build a Quest config from the node ranking produced by test_nodes.py.

- nodes that failed the Gemini-asset test are dropped from the auto group
- the select group defaults to the single most reliable node
- fallback group lists the top reliable nodes in order

Usage: python3 build_config.py [top_n]   -> writes quest-google-v2.yaml
"""
import json
from pathlib import Path
import sys

import yaml

BASE_DIR = Path(__file__).resolve().parent
SRC = str(BASE_DIR / "quest-google.yaml")
RANK = str(BASE_DIR / "node_ranking.json")
OUT = str(BASE_DIR / "quest-google-v2.yaml")


def main():
    top_n = int(sys.argv[1]) if len(sys.argv) > 1 else 5
    rank = json.load(open(RANK, encoding="utf-8"))
    good = [r["node"] for r in rank if r["rate"] >= 0.99]
    if len(good) < 2:
        good = [r["node"] for r in rank if r["rate"] >= 0.8]
    if not good:
        good = [r["node"] for r in rank[:top_n]]
    good = good[:max(top_n, 3)]
    print("reliable nodes:", good)

    cfg = yaml.safe_load(open(SRC, encoding="utf-8"))
    # drop the dead phone fallback
    cfg["proxies"] = [p for p in cfg["proxies"] if p["name"] != "PHONE-代理"]
    names = [p["name"] for p in cfg["proxies"]]
    # keep only names that exist
    good = [g for g in good if g in names]

    best = good[0]
    cfg["proxy-groups"] = [
        {"name": "一元机场", "type": "select",
         "proxies": [best] + good[1:] + ["自动选择", "故障转移", "DIRECT"] + names},
        {"name": "自动选择", "type": "url-test",
         "url": "http://www.gstatic.com/generate_204",
         "interval": 120, "tolerance": 50, "lazy": False,
         "proxies": good},
        {"name": "故障转移", "type": "fallback",
         "url": "http://www.gstatic.com/generate_204",
         "interval": 120,
         "proxies": good},
    ]
    yaml.safe_dump(cfg, open(OUT, "w", encoding="utf-8"),
                   allow_unicode=True, sort_keys=False, default_flow_style=False)
    print(f"wrote {OUT}: default={best!r}, auto/fallback group has {len(good)} nodes, "
          f"{len(cfg['proxies'])} proxies, {len(cfg['rules'])} rules")


if __name__ == "__main__":
    main()
