# -*- coding: utf-8 -*-
"""生成双入口菜单的运行时巡检清单（供 erp-ui-sweep.cjs 使用）。

每条 display_mode=1 菜单产出两项：主入口 path、标签入口 list_path。

用法：python tools/gen-dual-entry-paths.py
输出：tools/out/ui-paths-dual.json
"""
from __future__ import annotations

import io
import json
import os
import sys

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8")

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out", "ui-paths-dual.json")
DSN = "host=localhost port=5432 user=devuser password=devuser123 dbname=devdb"

conn = psycopg2.connect(DSN)
cur = conn.cursor()
cur.execute(
    "select id, menu_name, path, list_path, tag_label from sys_menu "
    "where deleted=0 and display_mode=1 order by parent_id, sort"
)
rows = cur.fetchall()

items = []
for mid, name, path, lp, tag in rows:
    if path:
        items.append({"path": path, "name": f"{name}（主入口）", "client": "pc"})
    if lp:
        items.append({"path": lp, "name": f"{name}（{tag or '历史'}标签）", "client": "pc"})

os.makedirs(os.path.dirname(OUT), exist_ok=True)
with open(OUT, "w", encoding="utf-8") as f:
    json.dump(items, f, ensure_ascii=False, indent=2)

print(f"双入口菜单 {len(rows)} 条 → 巡检 URL {len(items)} 项")
print(f"输出: {OUT}")
