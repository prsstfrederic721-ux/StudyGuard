#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
学习监督 v3.0 电脑端上报拉取脚本（兼容 v2.1 / v3.0）
用法：python sync_reports.py
默认从 ntfy 拉取最近 24 小时上报记录，去重追加到同目录 数据/手机上报归档.csv。
"""
import csv
import json
import os
import sys
import urllib.request
from datetime import datetime

DEFAULT_TOPIC = "YOUR_NTFY_TOPIC"
ROOT = os.path.dirname(os.path.abspath(__file__))
DATA_DIR = os.path.join(ROOT, "数据")
OUT_CSV = os.path.join(DATA_DIR, "手机上报归档.csv")


def load_seen_ids(csv_path: str) -> set:
    seen = set()
    if not os.path.exists(csv_path):
        return seen
    with open(csv_path, "r", encoding="utf-8-sig", newline="") as f:
        for row in csv.reader(f):
            if row and row[0] != "id":
                seen.add(row[0])
    return seen


def main():
    topic = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_TOPIC
    since = sys.argv[2] if len(sys.argv) > 2 else "24h"
    url = f"https://ntfy.sh/{topic}/json?poll=1&since={since}"

    os.makedirs(DATA_DIR, exist_ok=True)
    seen = load_seen_ids(OUT_CSV)

    req = urllib.request.Request(url, headers={"User-Agent": "StudyGuard-Sync/3.0"})
    with urllib.request.urlopen(req, timeout=15) as resp:
        raw_lines = resp.read().decode("utf-8", errors="replace").splitlines()

    new_rows = []
    for line in raw_lines:
        line = line.strip()
        if not line:
            continue
        try:
            obj = json.loads(line)
        except json.JSONDecodeError:
            continue
        if obj.get("event") != "message":
            continue
        mid = str(obj.get("id", ""))
        if not mid or mid in seen:
            continue
        seen.add(mid)
        ts = obj.get("time", 0)
        ts_str = datetime.fromtimestamp(ts).strftime("%Y-%m-%d %H:%M:%S") if ts else ""
        title = obj.get("title", "")
        msg = obj.get("message", "")
        new_rows.append([mid, ts_str, title, msg])

    file_exists = os.path.exists(OUT_CSV)
    with open(OUT_CSV, "a", encoding="utf-8-sig", newline="") as f:
        w = csv.writer(f)
        if not file_exists:
            w.writerow(["id", "时间", "标题", "内容"])
        w.writerows(new_rows)

    print(f"同步完成：新增 {len(new_rows)} 条记录 -> {OUT_CSV}")


if __name__ == "__main__":
    main()
