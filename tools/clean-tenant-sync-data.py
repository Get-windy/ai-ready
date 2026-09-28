# -*- coding: utf-8 -*-
"""
清理某租户的**同步测试数据**（备份 → 删除）

用途：用户要求「正式同步前把测试数据都清理了，保证真正同步时该租户内没有脏数据」。
清理范围**严格限定**为「同步模块会写的表」，不碰其它模块：

  · 业务表：BILL_TYPE_TABLE_MAPPING 里声明的全部目标表（主表 + 明细表）
  · 档案表：同步时自动建的 客户 / 供应商 / 仓库 / 商品 / 商品图片
  · 同步元数据：sync_records（原始行）/ sync_history（执行日志）

明细表若没有 tenant_id（如 erp_sale_order_item），改用「指向主表的外键」子查询删除。

⚠️ 删除前**必定先导出备份**到 tools/out/，并打印每个表的行数；备份失败则不删。

用法:
    python tools/clean-tenant-sync-data.py              # 备份并删除
    python tools/clean-tenant-sync-data.py --dry-run    # 只看会删多少
"""
from __future__ import annotations

import json
import sys
from datetime import datetime
from pathlib import Path

import psycopg2

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.mapping.ql361_mapping import BILL_TYPE_TABLE_MAPPING   # noqa: E402

TENANT = 2104228493089542145
DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"
OUT = ROOT / "tools" / "out"

ARCHIVE_TABLES = ["crm_customer", "erp_supplier", "erp_warehouse", "erp_product",
                  "erp_product_image"]
META_TABLES = ["sync_records", "sync_history"]


def main() -> None:
    dry = "--dry-run" in sys.argv

    conn = psycopg2.connect(DSN)
    conn.autocommit = False
    cur = conn.cursor()

    def cols_of(table: str) -> set:
        cur.execute(
            "SELECT column_name FROM information_schema.columns "
            "WHERE table_schema='public' AND table_name=%s", (table,))
        return {r[0] for r in cur.fetchall()}

    def fk_to_main(detail: str, main: str, detail_cols: set):
        """找明细表里指向主表的外键列"""
        base = main.replace("erp_", "")
        for cand in (f"{base}_id", f"{base.replace('_order', '')}_id",
                     "order_id", "voucher_id", "main_id", "bill_id"):
            if cand in detail_cols:
                return cand
        return None

    # ── 1. 收集要清理的 (表, WHERE 子句) ──
    targets = []
    for tables in BILL_TYPE_TABLE_MAPPING.values():
        main, details = tables[0], tables[1:]
        targets.append((main, None))
        for d in details:
            targets.append((d, main))
    for t in ARCHIVE_TABLES + META_TABLES:
        targets.append((t, None))

    seen, plan = set(), []
    for table, main in targets:
        if table in seen:
            continue
        seen.add(table)
        tcols = cols_of(table)
        if not tcols:
            continue
        if "tenant_id" in tcols:
            plan.append((table, "tenant_id = %s", (TENANT,)))
        elif main:
            fk = fk_to_main(table, main, tcols)
            if fk:
                plan.append((table, f"EXISTS (SELECT 1 FROM {main} m "
                                    f"WHERE m.id = {table}.{fk} AND m.tenant_id = %s)",
                             (TENANT,)))
            else:
                print(f"  [跳过] {table}: 无 tenant_id 也找不到指向 {main} 的外键")

    # ── 2. 统计 + 备份 ──
    backup = {}
    total = 0
    print(f"租户 {TENANT} 待清理表 {len(plan)} 张\n")
    for table, where, params in plan:
        cur.execute(f"SELECT count(*) FROM {table} WHERE {where}", params)
        n = cur.fetchone()[0]
        total += n
        if n:
            cur.execute(f"SELECT row_to_json(x) FROM {table} x WHERE {where}", params)
            backup[table] = [r[0] for r in cur.fetchall()]
            print(f"  {table:28} {n:6} 行")
    print(f"\n合计 {total} 行")

    if dry:
        print("\n--dry-run：未做任何删除")
        conn.rollback()
        return

    if total == 0:
        print("没有需要清理的数据")
        conn.rollback()
        return

    OUT.mkdir(exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    bpath = OUT / f"tenant-{TENANT}-sync-data-backup-{stamp}.json"
    bpath.write_text(json.dumps(backup, ensure_ascii=False, indent=1, default=str),
                     encoding="utf-8")
    size_mb = bpath.stat().st_size / 1024 / 1024
    print(f"\n已备份 → {bpath}（{size_mb:.1f} MB）")

    # ── 3. 删除（子表先删：明细表带外键子查询，主表后删） ──
    deleted = 0
    for table, where, params in reversed(plan):
        try:
            cur.execute(f"DELETE FROM {table} WHERE {where}", params)
            deleted += cur.rowcount
        except Exception as e:
            print(f"  [失败] {table}: {str(e).splitlines()[0][:120]}")
            conn.rollback()
            raise
    conn.commit()
    print(f"已删除 {deleted} 行，事务已提交")
    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
