# -*- coding: utf-8 -*-
"""
同步字段完整性验收（真机、只读）

「写入成功」不等于「字段填上了」—— 映射写错列名会被静默裁掉，
表现为"任务成功、列全空"。本脚本对每种单据的目标表逐列检查非空率，
把"看似成功实则空写"的类型揪出来。

新代码写的记录以 `ext_info IS NOT NULL` 标识（旧代码没写 ext_info）；
没有 ext_info 列的表（erp_purchase_return）退回按 create_time 过滤。

用法: python tools/verify-sync-completeness.py
"""
from __future__ import annotations

import sys

import psycopg2

TENANT = 2104228493089542145
DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

# 表 → [(列, 是否必需)]；必需列全空视为该表映射失效
CHECKS: dict = {
    "erp_sale_order": [
        ("order_no", 1), ("order_date", 1), ("customer_name", 1), ("total_amount", 1),
        ("total_quantity", 0), ("warehouse_name", 0), ("salesman_name", 0), ("dept_name", 0),
        ("ext_info", 1),
    ],
    "erp_sale_outbound": [
        ("outbound_no", 1), ("outbound_date", 1), ("customer_name", 1), ("total_amount", 1),
        ("warehouse_name", 0), ("ext_info", 1),
    ],
    "erp_purchase_order": [
        ("order_no", 1), ("order_date", 1), ("supplier_name", 1), ("total_amount", 1),
        ("ext_info", 1),
    ],
    "erp_purchase_inbound": [
        ("inbound_no", 1), ("inbound_date", 1), ("supplier_name", 1), ("total_amount", 1),
        ("warehouse_name", 0), ("ext_info", 1),
    ],
    "erp_purchase_return": [
        ("return_no", 1), ("return_date", 0), ("supplier_name", 1), ("total_amount", 1),
    ],
    "erp_receipt": [
        ("receipt_no", 1), ("receipt_date", 1), ("receipt_amount", 1), ("customer_name", 1),
        ("payment_method", 0), ("ext_info", 1),
    ],
    "erp_payment": [
        ("payment_no", 1), ("payment_date", 1), ("payment_amount", 1), ("supplier_name", 1),
        ("ext_info", 1),
    ],
    "erp_stock_transfer": [
        ("transfer_no", 1), ("bill_date", 1), ("ext_info", 1),
    ],
}

FK_CHECKS = [
    ("erp_sale_order", "customer_id"),
    ("erp_sale_outbound", "customer_id"),
    ("erp_purchase_order", "supplier_id"),
    ("erp_purchase_inbound", "supplier_id"),
    ("erp_receipt", "customer_id"),
    ("erp_payment", "supplier_id"),
]

# 追加过滤：某些单据类型**源数据本身就没有对方单位**，不该算作映射失败。
# 904 领料出库单是内部领料（领料部门/人员），ql361 侧 dfullname 与仓库字段均为空。
EXTRA_WHERE = {
    "erp_sale_outbound": " AND (ext_info::jsonb)->'_source'->>'billType' <> '904'",
}

PASS, FAIL = [], []


def q(conn, sql):
    cur = conn.cursor()
    cur.execute(sql)
    r = cur.fetchall()
    cur.close()
    return r


def main() -> None:
    conn = psycopg2.connect(DSN)

    print("=" * 76)
    print("主表关键列非空率（仅统计本次新代码写入的记录）")
    print("=" * 76)
    for table, cols in CHECKS.items():
        has_ext = q(conn, f"SELECT count(*) FROM information_schema.columns "
                          f"WHERE table_schema='public' AND table_name='{table}' "
                          f"AND column_name='ext_info'")[0][0] > 0
        where = (f"tenant_id={TENANT} AND ext_info IS NOT NULL" if has_ext
                 else f"tenant_id={TENANT}") + EXTRA_WHERE.get(table, "")
        total = q(conn, f"SELECT count(*) FROM {table} WHERE {where}")[0][0]
        if not total:
            print(f"  {table:24} 无新记录，跳过")
            continue
        print(f"  {table:24} 记录 {total} 条")
        for col, required in cols:
            n = q(conn, f"SELECT count({col}) FROM {table} WHERE {where}")[0][0]
            mark = "PASS" if n == total else ("FAIL" if required else "warn")
            if mark == "FAIL":
                FAIL.append(f"{table}.{col}")
            else:
                PASS.append(f"{table}.{col}")
            if mark != "PASS" or n < total:
                print(f"      [{mark}] {col:24} 非空 {n}/{total}")
        print()

    print("=" * 76)
    print("外键解析率（客户/供应商是否还挂在 0 上）")
    print("=" * 76)
    for table, fk in FK_CHECKS:
        has_ext = q(conn, f"SELECT count(*) FROM information_schema.columns "
                          f"WHERE table_schema='public' AND table_name='{table}' "
                          f"AND column_name='ext_info'")[0][0] > 0
        where = (f"tenant_id={TENANT} AND ext_info IS NOT NULL" if has_ext
                 else f"tenant_id={TENANT}") + EXTRA_WHERE.get(table, "")
        total, resolved = q(conn,
            f"SELECT count(*), count(*) FILTER (WHERE COALESCE({fk},0) > 0) "
            f"FROM {table} WHERE {where}")[0]
        if not total:
            continue
        ok = resolved == total
        (PASS if ok else FAIL).append(f"{table}.{fk}")
        print(f"  [{'PASS' if ok else 'FAIL'}] {table:24} {fk:14} {resolved}/{total}")

    print()
    print("=" * 76)
    print(f"通过 {len(PASS)} / 失败 {len(FAIL)}")
    if FAIL:
        print("失败项: " + ", ".join(FAIL))
    print("=" * 76)
    conn.close()
    if FAIL:
        sys.exit(1)


if __name__ == "__main__":
    main()
