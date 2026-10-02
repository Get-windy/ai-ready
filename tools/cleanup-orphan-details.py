# -*- coding: utf-8 -*-
"""
存量「孤儿明细」清理（默认 dry-run，只报不改）

背景：删除主表时没有级联软删明细，日积月累在明细表里留下「主表已软删/不存在、明细仍在」
的行（审计实测：601 出库单 5 条、605 退货申请 22 条、733 组装单 1 条）。
代码侧已改成「删除主表时级联软删明细」，本脚本负责把**存量**这类行补软删。

判定与 audit-detail-integrity.py 一致：明细行 d 的 {fk} 指向的主表行不存在，或主表行 deleted<>0
（跨租户匹配，只要任意租户下存在未删主表行即不算孤儿）。

用法：
    python tools/cleanup-orphan-details.py            # dry-run：只列出会动哪些行
    python tools/cleanup-orphan-details.py --apply    # 真删（软删：deleted=1）
    python tools/cleanup-orphan-details.py --table erp_sale_return_item   # 只处理指定明细表

⚠️ 只做软删（deleted=1），不做物理删除；明细表没有 deleted 列的会被跳过并报出。
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

import psycopg2

try:
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:
    pass

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"
MAPPING_FILE = Path(__file__).resolve().parent.parent / "backend/sync-engine/adapters/mapping/ql361_mapping.py"

GENERIC = {"id", "tenant_id", "product_id", "warehouse_id", "location_id", "to_location_id",
           "from_location_id", "to_account_id", "from_account_id", "account_id", "user_id",
           "create_by", "update_by", "dept_id", "role_id", "customer_id", "supplier_id",
           "order_item_id", "source_id", "biz_id", "party_id", "staff_id", "warehouse_location_id"}


def load_pairs():
    text = MAPPING_FILE.read_text(encoding="utf-8")
    m = re.search(r"BILL_TYPE_TABLE_MAPPING[^=]*=\s*\{(.*?)\n\}", text, re.S)
    if not m:
        raise SystemExit("未找到 BILL_TYPE_TABLE_MAPPING")
    pairs = []
    for line in m.group(1).splitlines():
        line = line.strip()
        if line.startswith("#") or ":" not in line:
            continue
        bt = line.split(":", 1)[0].strip().strip('"')
        tables = re.findall(r'"([a-z_0-9]+)"', line)
        if len(tables) >= 3:
            pairs.append((bt, tables[1], tables[2:]))
    return pairs


def resolve_fk(cur, main: str, det: str):
    cur.execute("""SELECT column_name FROM information_schema.columns
                   WHERE table_name=%s AND column_name LIKE '%%\\_id' ORDER BY ordinal_position""", (det,))
    for c in [r[0] for r in cur.fetchall()]:
        if c in GENERIC:
            continue
        base = c[:-3]
        if base and base in main:
            return c
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apply", action="store_true", help="真正执行软删（默认只报告）")
    ap.add_argument("--table", default=None, help="只处理指定明细表")
    args = ap.parse_args()

    conn = psycopg2.connect(DSN)
    cur = conn.cursor()

    print("=" * 90)
    print("孤儿明细清理" + ("（APPLY：将执行软删）" if args.apply else "（dry-run：只报告）"))
    print("=" * 90)

    total_orphans = 0
    total_cleaned = 0
    skipped = []

    for bt, main, details in load_pairs():
        for det in details:
            if args.table and det != args.table:
                continue
            fk = resolve_fk(cur, main, det)
            if not fk:
                continue

            # 软删列名不统一：多数表是 deleted，财务几张表是 deleted_flag
            cur.execute("""SELECT table_name, column_name FROM information_schema.columns
                           WHERE table_name IN (%s,%s) AND column_name IN ('deleted','deleted_flag')""",
                        (main, det))
            delcol = {}
            for t, c in cur.fetchall():
                delcol.setdefault(t, c)
            mc = f" AND m.{delcol[main]}=0" if main in delcol else ""
            orphan_where = (f"NOT EXISTS (SELECT 1 FROM {main} m WHERE m.id=d.{fk}{mc})")

            if det not in delcol:
                cur.execute(f"SELECT count(*) FROM {det} d WHERE {orphan_where}")
                n = cur.fetchone()[0]
                if n:
                    skipped.append((bt, main, det, fk, n, "明细表无软删列，无法软删"))
                continue

            dc = delcol[det]
            cur.execute(f"SELECT count(*) FROM {det} d WHERE d.{dc}=0 AND {orphan_where}")
            n = cur.fetchone()[0]
            if not n:
                continue
            total_orphans += n
            print(f"[{bt}] {main} → {det} ({fk}): 孤儿明细 {n} 条")

            if args.apply:
                cur.execute(f"UPDATE {det} d SET {dc}=1 WHERE d.{dc}=0 AND {orphan_where}")
                total_cleaned += cur.rowcount
                print(f"      已软删 {cur.rowcount} 条")

    if args.apply:
        conn.commit()

    print()
    print("=" * 90)
    print(f"孤儿明细合计 {total_orphans} 条；本次软删 {total_cleaned} 条")
    for bt, main, det, fk, n, why in skipped:
        print(f"[skip] [{bt}] {main} → {det}: {n} 条孤儿（{why}）")
    print("=" * 90)

    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
