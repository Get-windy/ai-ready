# -*- coding: utf-8 -*-
"""
单据「主表 ↔ 明细表」数据完整性体检（只读）

依据同步引擎的权威注册表 `BILL_TYPE_TABLE_MAPPING`（主表 + 明细表），逐对检查：
  ① 覆盖率：主表有多少行**至少有一条明细**，有多少行**一条明细都没有**（明细整块缺失）
  ② 孤儿：明细行的主表引用指向不存在（或已软删）的主表行
  ③ 空明细主表按状态分布（看是不是集中在已过账/已完成 —— 越晚发现越贵）

用法: python tools/audit-detail-integrity.py
"""
from __future__ import annotations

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

# 通用列，不可能是主表外键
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
        # tables[0] 是冒号左边的单据类型（如 "601"），主表从索引 1 开始
        if len(tables) >= 3:
            pairs.append((bt, tables[1], tables[2:]))
    return pairs


def main():
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    pairs = load_pairs()

    print("=" * 100)
    print("单据 主表↔明细 完整性体检（依据 BILL_TYPE_TABLE_MAPPING）")
    print("=" * 100)

    problems = []
    for bt, main, details in pairs:
        for det in details:
            # 推断外键列
            cur.execute("""SELECT column_name FROM information_schema.columns
                           WHERE table_name=%s AND column_name LIKE '%%\\_id' ORDER BY ordinal_position""", (det,))
            cols = [r[0] for r in cur.fetchall()]
            fk = None
            for c in cols:
                if c in GENERIC:
                    continue
                base = c[:-3]
                if base and base in main:
                    fk = c
                    break
            if not fk:
                print(f"[skip] {bt} {main} → {det}: 无法推断外键列（候选 {cols}）")
                continue

            # 软删列不是每张表都有（如 erp_sale_order_item 无 deleted），
            # 且**列名不统一**：多数表是 `deleted`，财务几张表是 `deleted_flag`
            # （2026-10-01 修正：原先只认 `deleted`，于是 finance_voucher_item 那条
            #  恒被判成孤儿 —— 已被 `cleanup-orphan-details.py` 软删（deleted_flag=1）的行
            #  仍被本脚本算进来，两个脚本口径不一致，复查时会看到"清了还有"的假残留）。
            cur.execute("""SELECT table_name, column_name FROM information_schema.columns
                           WHERE table_name IN (%s,%s) AND column_name IN ('deleted','deleted_flag')""",
                        (main, det))
            delcol = {}
            for t, c in cur.fetchall():
                delcol.setdefault(t, c)
            mc = f" AND m.{delcol[main]}=0" if main in delcol else ""
            dc = f" AND d.{delcol[det]}=0" if det in delcol else ""

            cur.execute(f"""SELECT
                (SELECT count(*) FROM {main} m WHERE 1=1{mc}),
                (SELECT count(*) FROM {main} m WHERE 1=1{mc}
                   AND EXISTS (SELECT 1 FROM {det} d WHERE d.{fk}=m.id{dc})),
                (SELECT count(*) FROM {main} m WHERE 1=1{mc}
                   AND NOT EXISTS (SELECT 1 FROM {det} d WHERE d.{fk}=m.id{dc})),
                (SELECT count(*) FROM {det} d WHERE 1=1{dc}
                   AND NOT EXISTS (SELECT 1 FROM {main} m WHERE m.id=d.{fk}{mc}))""")
            total, with_detail, no_detail, orphan = cur.fetchone()
            if total == 0 and orphan == 0:
                continue
            pct = (with_detail / total * 100) if total else 0
            flag = ""
            if no_detail:
                flag = "  ⚠ 明细缺失"
            if orphan:
                flag += "  ⚠ 孤儿明细"
            print(f"[{bt}] {main} → {det} ({fk})")
            print(f"      主表 {total} 行 | 有明细 {with_detail} ({pct:.1f}%) | 无明细 {no_detail} | 孤儿明细 {orphan}{flag}")

            if no_detail:
                # 空明细主表的状态分布
                cur.execute(f"""SELECT m.status, count(*) FROM {main} m WHERE 1=1{mc}
                    AND NOT EXISTS (SELECT 1 FROM {det} d WHERE d.{fk}=m.id{dc})
                    GROUP BY m.status ORDER BY 2 DESC LIMIT 8""")
                dist = ", ".join(f"status={s}:{c}" for s, c in cur.fetchall())
                print(f"      无明细行状态分布：{dist}")
                problems.append((bt, main, det, total, no_detail, orphan))

    print()
    print("=" * 100)
    print("汇总：存在问题的主表↔明细对")
    print("=" * 100)
    for bt, main, det, total, no_detail, orphan in problems:
        print(f"  [{bt}] {main} → {det}: 主表 {total}，无明细 {no_detail}，孤儿 {orphan}")

    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
