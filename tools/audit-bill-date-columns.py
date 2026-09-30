# -*- coding: utf-8 -*-
"""单据主表「业务日期列」填充率体检。

用途：列表页普遍默认按日期范围筛选（如费用单默认「本周/近一周」）。若该表的
**单据日期列全为 NULL**，则 `WHERE doc_date BETWEEN dateStart AND dateEnd` 命中 0 行
—— 页面表现为「同步显示成功、列表一条看不到」，而接口不带日期时其实有数据。

本脚本对每种单据类型的目标主表，列出所有日期列及其填充率，并标出：
  · 全空但属于「单据主日期」命名（*_date / bill_date / doc_date …）的列 → 高危
  · 填充率 100% 的列 → 正常

用法：python tools/audit-bill-date-columns.py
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
TENANT = "2104228493089542145"

# 不进体检的时间列（审计字段、且本就不该由同步填）
SKIP = {"create_time", "update_time", "print_time", "update_by"}


def main() -> None:
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()

    print(f"租户 {TENANT}：各单据主表的日期列填充率\n")
    print(f"{'单据':6} {'目标主表':26} 日期列（有值/总数）")
    print("-" * 100)

    suspects = []
    for bt in sorted(BILL_TYPE_TABLE_MAPPING):
        table = BILL_TYPE_TABLE_MAPPING[bt][0]
        cur.execute(
            "select column_name from information_schema.columns "
            "where table_name=%s and column_name like '%%date%%' order by ordinal_position",
            (table,),
        )
        dcols = [r[0] for r in cur.fetchall()]
        if not dcols:
            print(f"{bt:6} {table:26} （无日期列）")
            continue
        parts = []
        for c in dcols:
            if c in SKIP:
                continue
            cur.execute(f"select count(*), count({c}) from {table} where tenant_id=%s", (TENANT,))
            tot, nn = cur.fetchone()
            mark = ""
            if tot and nn == 0:
                mark = " ⚠全空"
                suspects.append((bt, table, c, tot))
            parts.append(f"{c}={nn}/{tot}{mark}")
        print(f"{bt:6} {table:26} " + "\n" + "\n" if False else f"{bt:6} {table:26} " + parts[0])
        for p in parts[1:]:
            print(f"{'':6} {'':26} {p}")

    print("\n=== ⚠ 高危：单据主表的日期列全空（列表页按日期筛 ⇒ 恒空）===")
    if not suspects:
        print("  无")
    for bt, table, c, tot in suspects:
        print(f"  [{bt}] {table}.{c}（{tot} 行全空）")


if __name__ == "__main__":
    main()
