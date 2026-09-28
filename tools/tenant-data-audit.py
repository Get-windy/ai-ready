#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""统计某个租户在各业务表里的实际行数（承接审计用）。

做法：从 information_schema 里把所有「带 tenant_id 列」的表捞出来，逐表计数，
只打印非零的 —— 用来回答「同步过来的数据，我们系统里究竟落了多少」。
主数据（租户 0 的 sys_* 字典）不计入。

用法：
    python tools/tenant-data-audit.py                  # 默认读 tools/out/erp-session.json 的 tenantId
    python tools/tenant-data-audit.py 2104228493089542145
    python tools/tenant-data-audit.py --all            # 连零行表也打印
"""
import json
import os
import sys

import psycopg2

DB = dict(host="localhost", port=5432, user="devuser", password="devuser123", dbname="devdb")
HERE = os.path.dirname(os.path.abspath(__file__))


def tenant_id_from_session():
    with open(os.path.join(HERE, "out", "erp-session.json"), encoding="utf-8") as f:
        return json.load(f)["tenantId"]


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    show_all = "--all" in sys.argv
    tid = args[0] if args else tenant_id_from_session()
    print(f"租户 tenant_id = {tid}\n")

    conn = psycopg2.connect(**DB)
    cur = conn.cursor()
    cur.execute("""
        SELECT c.table_name
        FROM information_schema.columns c
        JOIN information_schema.tables t
          ON t.table_name = c.table_name AND t.table_schema = c.table_schema
        WHERE c.table_schema = 'public'
          AND c.column_name = 'tenant_id'
          AND t.table_type = 'BASE TABLE'
        ORDER BY c.table_name
    """)
    tables = [r[0] for r in cur.fetchall()]

    # 每张表 deleted 列的类型（有的表是 boolean，有的是 smallint —— 字面量写法不一样）
    cur.execute("""
        SELECT table_name, data_type FROM information_schema.columns
        WHERE table_schema='public' AND column_name='deleted'
    """)
    deleted_type = {r[0]: r[1] for r in cur.fetchall()}

    rows, total = [], 0
    for t in tables:
        # 用字符串字面量：tenant_id 有的表是 bigint 有的表是 varchar，加引号两边都吃得下
        where = f"tenant_id = '{tid}'"
        if t in deleted_type:
            where += " AND deleted = false" if deleted_type[t] == "boolean" else " AND deleted = 0"
        try:
            cur.execute(f'SELECT count(*) FROM "{t}" WHERE {where}')
            n = cur.fetchone()[0]
        except Exception as e:
            conn.rollback()
            rows.append((t, -1, str(e)[:60]))
            continue
        rows.append((t, n, ""))
        total += n

    nonzero = [r for r in rows if r[1] != 0]
    zero = [r for r in rows if r[1] == 0]
    print(f"带 tenant_id 的表共 {len(rows)} 张，非零 {len(nonzero)} 张，合计 {total} 行\n")
    for t, n, err in nonzero:
        print(f"  {n:>9,}  {t}" + (f"   <错误: {err}>" if err else ""))
    if show_all and zero:
        print(f"\n-- 零行表 ({len(zero)}) --")
        for t, _, _ in zero:
            print(f"      0  {t}")
    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
