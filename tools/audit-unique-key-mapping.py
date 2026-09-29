#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""检查每种单据的**目标主键列**是否真有映射来源（只读）。

由来：602 销售退货单的目标表从 `erp_sale_outbound` 改到 `erp_sale_return_doc` 后，
整批 3005 条全失败 —— `NotNullViolationError: null value in column "return_doc_no"`。
根因是 `billcode` 的通用候选列表里**没有 `return_doc_no`**，而它是 NOT NULL 主键列：
源字段无处可落 ⇒ 写入时该列为 NULL ⇒ 整批违约。

这类问题编译期、日志里都不显眼（只在真正写库时才炸），所以静态扫一遍：
对每个单据类型，把它的**幂等键列**（= 业务主键）拿出来，看当前映射里
有没有哪个源字段能落到它（要么在通用候选里、要么由该类型的专属声明指定）。

用法: python tools/audit-unique-key-mapping.py
"""
import io
import os
import sys

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "backend", "sync-engine")
sys.path.insert(0, ROOT)

from adapters.mapping.ql361_mapping import (              # noqa: E402
    BILL_TYPE_TABLE_MAPPING, COMMON_HEADER_FIELDS, BILL_TYPE_HEADER_OVERRIDES,
)
from adapters.targets.ai_ready.adapter import MAIN_UNIQUE_KEYS   # noqa: E402

DB = dict(host="localhost", port=5432, user="devuser", password="devuser123", dbname="devdb")

conn = psycopg2.connect(**DB)
cur = conn.cursor()
cur.execute("SELECT table_name, column_name, is_nullable FROM information_schema.columns "
            "WHERE table_schema='public'")
cols = {}
nullable = {}
for t, c, n in cur.fetchall():
    cols.setdefault(t, set()).add(c)
    nullable[(t, c)] = (n == 'YES')
cur.close()
conn.close()

problems = []
for bt, tables in sorted(BILL_TYPE_TABLE_MAPPING.items()):
    main = tables[0]
    key = MAIN_UNIQUE_KEYS.get(main)
    if not key:
        problems.append((bt, main, key, "该表未登记 MAIN_UNIQUE_KEYS（重跑会重复插单）"))
        continue
    # 汇总该类型可用的映射：通用 + 专属（专属覆盖通用）
    merged = {}
    for src, targets, _conv in COMMON_HEADER_FIELDS:
        if targets:
            merged[src] = targets
    for src, targets, _conv in BILL_TYPE_HEADER_OVERRIDES.get(bt, []):
        merged[src] = targets
    # 有没有哪个源字段的候选里包含主键列，且该列真的存在于目标表
    hit = [(src, tg) for src, tg in merged.items() if key in tg and key in cols.get(main, set())]
    if not hit:
        problems.append((bt, main, key,
                         f"没有任何源字段映射到 `{key}`（该列存在={key in cols.get(main, set())}）"))

print(f"检查了 {len(BILL_TYPE_TABLE_MAPPING)} 种单据的目标主键列映射：\n")
if not problems:
    print("  ✅ 全部都能落到主键列")
for bt, main, key, why in problems:
    print(f"  ❌ {bt:5} → {main:28} key={key}")
    print(f"        {why}")
print(f"\n共 {len(problems)} 处需要处理")
