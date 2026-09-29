#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""扫「同步进来的表里整列为空」的列 —— 找漏映射（只读）。

由来：会计科目同步漏了 `subject_type`（214 条全 NULL），导致试算平衡表接口
`Map.getOrDefault(null,…)` 抛 NPE 全场 500。这类"漏一个字段 ⇒ 页面炸"的问题
静态看映射表看不出来（映射表里压根没写这个字段），只能反着查：
**表里的列哪些一行都没填上**。

用法：
    python tools/audit-sync-nulls.py                  # 用登录态里的租户
    python tools/audit-sync-nulls.py 2104228493089542145
    python tools/audit-sync-nulls.py --min-rows 20    # 只报表内行数 >= 20 的（默认 5）
"""
import os
import sys

import psycopg2

DB = dict(host="localhost", port=5432, user="devuser", password="devuser123", dbname="devdb")

# 同步写不进去、或本来就该空的列，不必报
IGNORE_COLS = {
    "id", "tenant_id", "deleted", "deleted_flag", "create_time", "update_time",
    "created_at", "updated_at", "create_by", "update_by", "created_by", "updated_by",
    "version", "revision", "ext_info", "remark",
}


def main():
    # 逐项解析：`--min-rows 20` 的 20 不能落到位置参数里去当租户 ID
    min_rows = 5
    positional = []
    argv = sys.argv[1:]
    i = 0
    while i < len(argv):
        a = argv[i]
        if a.startswith("--min-rows"):
            if "=" in a:
                min_rows = int(a.split("=")[1])
            else:
                min_rows = int(argv[i + 1])
                i += 1
        elif not a.startswith("--"):
            positional.append(a)
        i += 1
    tid = positional[0] if positional else None
    if tid is None:
        import json
        sess = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out", "erp-session.json")
        with open(sess, encoding="utf-8") as f:
            tid = json.load(f)["tenantId"]

    conn = psycopg2.connect(**DB)
    cur = conn.cursor()
    cur.execute("""
        SELECT c.table_name, c.column_name, c.data_type
        FROM information_schema.columns c
        JOIN information_schema.tables t
          ON t.table_name = c.table_name AND t.table_schema = c.table_schema
        WHERE c.table_schema='public' AND t.table_type='BASE TABLE'
          AND c.table_name IN (
            SELECT table_name FROM information_schema.columns
            WHERE table_schema='public' AND column_name='tenant_id')
        ORDER BY c.table_name, c.ordinal_position
    """)
    cols_by_table = {}
    for t, col, dt in cur.fetchall():
        cols_by_table.setdefault(t, []).append((col, dt))

    def deleted_pred(table):
        cols = {c for c, _ in cols_by_table[table]}
        if "deleted" in cols:
            cur.execute("""SELECT data_type FROM information_schema.columns
                           WHERE table_schema='public' AND table_name=%s AND column_name='deleted'""",
                        (table,))
            return " AND deleted = false" if cur.fetchone()[0] == "boolean" else " AND deleted = 0"
        if "deleted_flag" in cols:
            return " AND deleted_flag = 0"
        return ""

    print(f"租户 {tid}：扫描整列为 NULL 的业务列（表内行数 >= {min_rows}）\n")
    findings = []
    for table, cols in sorted(cols_by_table.items()):
        names = [c for c, _ in cols]
        where = f"tenant_id = '{tid}'" + deleted_pred(table)
        try:
            cur.execute(f'SELECT count(*) FROM "{table}" WHERE {where}')
            n = cur.fetchone()[0]
        except Exception:
            conn.rollback()
            continue
        if n < min_rows:
            continue
        empties = []
        for col, _ in cols:
            if col in IGNORE_COLS:
                continue
            try:
                cur.execute(f'SELECT count("{col}") FROM "{table}" WHERE {where}')
                filled = cur.fetchone()[0]
            except Exception:
                conn.rollback()
                continue
            if filled == 0:
                empties.append(col)
        if empties:
            findings.append((table, n, empties))

    for table, n, empties in findings:
        print(f"  {table}  ({n} 行) → 整列为空 {len(empties)} 列")
        print(f"      {', '.join(empties)}")
    print(f"\n共 {len(findings)} 张表存在整列为空的列")
    print("（注意：有些列业务上本就不填，需人工判断是否属于漏映射）")
    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
