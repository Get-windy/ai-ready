# -*- coding: utf-8 -*-
"""字段映射体检：`sync_field_mapping` 里有多少规则是**静默失效**的。

运行时映射以 `sync_field_mapping` 表为准（代码只是种子）。落库前会按目标表实际列
`_filter_by_columns` 裁剪 —— 于是**规则写了个目标表没有的列名，不会报错，只会悄悄丢掉**。
表现是「同步显示成功，但某个字段永远是空的」（2026-09-30 费用单 `doc_date` 全空就是这么来的：
表里写的是 `bill_date`，而 `erp_expense_doc` 只有 `doc_date`）。

本脚本查三类：
  ① 静默失效：`target_field` 不在该单据类型任何目标表的列里
  ② 日期列没被填：目标表的日期/时间列，没有任何规则往它写（列表页默认按日期筛选 ⇒ 列表恒空）
  ③ 主键/单号列没被填：目标表的 NOT NULL 单号列没有规则（会让整批 INSERT 失败）

用法：python tools/audit-field-mapping-coverage.py [--bill 903]
"""
from __future__ import annotations

import io
import os
import sys

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8")

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "backend", "sync-engine"))

from adapters.mapping.ql361_mapping import BILL_TYPE_TABLE_MAPPING  # noqa: E402

DSN = "host=localhost port=5432 user=devuser password=devuser123 dbname=devdb"


def main() -> None:
    only = None
    if "--bill" in sys.argv:
        only = sys.argv[sys.argv.index("--bill") + 1]

    conn = psycopg2.connect(DSN)
    cur = conn.cursor()

    # 目标表列清单
    cur.execute(
        "select table_name, column_name, is_nullable, data_type "
        "from information_schema.columns where table_schema='public'"
    )
    cols: dict[str, dict[str, tuple[str, str]]] = {}
    for t, c, nullable, dtype in cur.fetchall():
        cols.setdefault(t, {})[c] = (nullable, dtype)

    cur.execute(
        "select bill_type, source_field, target_field, transform_type "
        "from sync_field_mapping "
        "where deleted=0 and source_config_id=0 and profile='default' "
        "order by bill_type, sort_order, id"
    )
    rules: dict[str, list[tuple[str, str, str]]] = {}
    for bt, sf, tf, tt in cur.fetchall():
        rules.setdefault(bt, []).append((sf, tf, tt))

    print(f"映射规则：{sum(len(v) for v in rules.values())} 条，覆盖 {len(rules)} 种单据类型\n")

    dead: dict[str, list[str]] = {}
    date_gap: dict[str, list[str]] = {}
    key_gap: dict[str, list[str]] = {}

    for bt, rs in sorted(rules.items()):
        if only and bt != only:
            continue
        tables = BILL_TYPE_TABLE_MAPPING.get(bt)
        if not tables:
            print(f"⚠ {bt}: 无目标表登记，跳过")
            continue
        allowed = set()
        for t in tables:
            allowed |= set(cols.get(t, {}).keys())

        for sf, tf, _tt in rs:
            if tf not in allowed:
                dead.setdefault(bt, []).append(f"{sf} → {tf}")

        for t in tables:
            tcols = cols.get(t, {})
            written = {tf for _sf, tf, _tt in rs}
            # ② 日期列
            for c, (_n, dtype) in tcols.items():
                if not (c.endswith("_date") or c.endswith("_time") or c.endswith("date")):
                    continue
                if c not in written:
                    date_gap.setdefault(bt, []).append(f"{t}.{c}（{dtype}）")
            # ③ NOT NULL 的单号类列
            for c, (nullable, _dtype) in tcols.items():
                if nullable != "NO":
                    continue
                if not (c.endswith("_no") or c.endswith("_code") or c in {"doc_no", "order_no"}):
                    continue
                if c not in written:
                    key_gap.setdefault(bt, []).append(f"{t}.{c}")

    print("=== ① 静默失效的规则（target_field 不在目标表列里，永远不落库）===")
    n1 = sum(len(v) for v in dead.values())
    for bt in sorted(dead):
        print(f"  [{bt}] {BILL_TYPE_TABLE_MAPPING.get(bt)}")
        for x in dead[bt]:
            print(f"      {x}")
    print(f"  合计: {n1} 条\n")

    print("=== ② 目标表有日期列、但没有任何规则往它写（列表页按日期筛选 ⇒ 恒空）===")
    n2 = sum(len(v) for v in date_gap.values())
    for bt in sorted(date_gap):
        print(f"  [{bt}]")
        for x in date_gap[bt]:
            print(f"      {x}")
    print(f"  合计: {n2} 个列\n")

    print("=== ③ NOT NULL 单号列没有任何规则（会让整批 INSERT 失败）===")
    n3 = sum(len(v) for v in key_gap.values())
    for bt in sorted(key_gap):
        print(f"  [{bt}]")
        for x in key_gap[bt]:
            print(f"      {x}")
    print(f"  合计: {n3} 个列")


if __name__ == "__main__":
    main()
