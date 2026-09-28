# -*- coding: utf-8 -*-
"""
同步映射列名核对（只读）

用途：映射里写错目标列名**不会报错** —— `_filter_by_columns` 会把不存在的列静默裁掉，
表现只是"某个字段一直空着"。本脚本把映射里用到的所有目标列名与数据库真实列比对，
一次性揪出这类静默失效。

检查两件事：
  1. **完全落空**的规则：某个源字段的所有候选列都不存在于目标表 ⇒ 该字段只能进 ext_info
  2. **拼错的列名**：候选列里既不在该表、也不在任何一张目标表里的（大概率是笔误）

用法: python tools/audit-sync-columns.py
"""
from __future__ import annotations

import sys
from pathlib import Path

import psycopg2

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.mapping.ql361_mapping import (      # noqa: E402
    BILL_TYPE_TABLE_MAPPING,
    DETAIL_FIELD_MAPPINGS,
    header_rules,
)

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"


def load_all_columns() -> dict:
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    cur.execute(
        "SELECT table_name, column_name FROM information_schema.columns "
        "WHERE table_schema='public'")
    out: dict = {}
    for t, c in cur.fetchall():
        out.setdefault(t, set()).add(c)
    cur.close(); conn.close()
    return out


def main() -> None:
    cols_by_table = load_all_columns()
    all_target_tables = set()
    for tables in BILL_TYPE_TABLE_MAPPING.values():
        all_target_tables.update(tables)
    every_target_col = set()
    for t in all_target_tables:
        every_target_col |= cols_by_table.get(t, set())

    problems = 0

    print("=" * 78)
    print("【主表】每个单据类型的头部映射落点核对")
    print("=" * 78)
    for bt, tables in sorted(BILL_TYPE_TABLE_MAPPING.items()):
        main = tables[0]
        real = cols_by_table.get(main, set())
        if not real:
            print(f"  {bt} → {main}: 表不存在！")
            problems += 1
            continue
        rules = header_rules(bt)
        dead = [(src, tg) for src, tg, _f in rules if not any(c in real for c in tg)]
        typo = sorted({c for _s, tg, _f in rules for c in tg
                       if c not in every_target_col})
        flag = "" if not dead and not typo else "  ⚠️"
        print(f"  {bt:4} → {main:26} 规则 {len(rules):3} 落空 {len(dead):2} 疑似笔误 {len(typo):2}{flag}")
        for src, tg in dead:
            print(f"        落空: {src} → {tg}（该表无这些列，只能进 ext_info）")
            problems += 1
        if typo:
            print(f"        笔误: {', '.join(typo)}（不在任何目标表里）")
            problems += len(typo)

    print()
    print("=" * 78)
    print("【明细表】明细映射落点核对")
    print("=" * 78)
    detail_rules = DETAIL_FIELD_MAPPINGS.get("*") or []
    for t in sorted({tt for tables in BILL_TYPE_TABLE_MAPPING.values()
                     for tt in tables[1:]}):
        real = cols_by_table.get(t, set())
        if not real:
            continue
        dead = [(src, tg) for src, tg, _f in detail_rules if not any(c in real for c in tg)]
        print(f"  {t:32} 规则 {len(detail_rules):3} 落空 {len(dead):2}")
        for src, tg in dead:
            print(f"        落空: {src} → {tg}")
            problems += 1

    print()
    print("=" * 78)
    print(f"合计问题 {problems} 处")
    print("=" * 78)


if __name__ == "__main__":
    main()
