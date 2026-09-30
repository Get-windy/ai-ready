# -*- coding: utf-8 -*-
"""单据明细承接体检：主表有数据、明细表却一条没有的单据有哪些。

**为什么会整块没有**：落库时明细表取自 `BILL_TYPE_TABLE_MAPPING[bill_type][1:]`
（`adapters/targets/ai_ready/adapter.py` 的 `detail_tables = tables[1:]`）——
注册表只写了主表，明细就一个字段都不会写，而且**不报错、不告警**。

本脚本查三类：
  ① 已登记明细表、但明细 0 行（主表有数据）→ 明细写入链路的问题
  ② **未登记**明细表、库里有同名表且 0 行 → 注册表漏登记（2026-09-30 费用单即此）
  ③ 明细行数 ≪ 主表行数（部分单据明细缺失）

用法：python tools/audit-bill-detail-coverage.py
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

# 明细表命名习惯：<主表>_item / <主表>_detail；主表带 _doc/_order 时明细名常把这段去掉
DETAIL_SUFFIXES = ("_item", "_detail")
STRIPPABLE_TAILS = ("_doc", "_order", "_master", "_bill")

# ⚠️ 这些单据**源系统就没有明细行**，不该补登明细表（补了也不会有一条数据）
NO_DETAIL_SOURCES = {
    "801": "ql361 收款单的详情 body 恒为 0 —— 它不返回商品行，核销信息全在 header 里",
    "802": "同 801：ql361 付款单的详情 body 也恒为 0",
    "803": "落 finance_receivable（往来台账），本身不是「主表 + 明细」结构",
    "804": "同上",
    "805": "同 803（finance_payable）",
    "806": "同 803（finance_payable）",
}


def guess_detail_tables(main: str, all_tables: set) -> list:
    """猜「长得像该主表明细」的表名，返回库里真实存在的那些。"""
    cands = [f"{main}{s}" for s in DETAIL_SUFFIXES]
    for tail in STRIPPABLE_TAILS:
        if main.endswith(tail):
            base = main[: -len(tail)]
            cands += [f"{base}{s}" for s in DETAIL_SUFFIXES]
    return [c for c in cands if c in all_tables]


def count(cur, table: str, tenant: str | None = None) -> int | None:
    try:
        if tenant:
            cur.execute(f"select count(*) from {table} where tenant_id=%s", (tenant,))
        else:
            cur.execute(f"select count(*) from {table}")
        return cur.fetchone()[0]
    except Exception:
        cur.connection.rollback()
        return None


def main() -> None:
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()

    cur.execute(
        "select table_name from information_schema.tables where table_schema='public'"
    )
    all_tables = {r[0] for r in cur.fetchall()}

    registered_detail = set()
    for tables in BILL_TYPE_TABLE_MAPPING.values():
        registered_detail |= set(tables[1:])

    print(f"租户 {TENANT}\n")
    print(f"{'单据':7} {'主表':26} {'主表行':>8}  {'明细表':30} {'明细行':>8}")
    print("-" * 92)

    gap_registered, gap_unregistered, partial = [], [], []

    for bt in sorted(BILL_TYPE_TABLE_MAPPING):
        tables = BILL_TYPE_TABLE_MAPPING[bt]
        main = tables[0]
        mc = count(cur, main, TENANT) or 0
        if len(tables) > 1:
            det = tables[1]
            dc = count(cur, det, TENANT) or 0
            print(f"{bt:7} {main:26} {mc:>8}  {det:30} {dc:>8}")
            if mc and not dc:
                gap_registered.append((bt, main, mc, det))
            elif mc and dc < mc:
                partial.append((bt, main, mc, det, dc))
        else:
            # 没登记明细：看看库里有没有「长得像它明细」的表
            guess = guess_detail_tables(main, all_tables)
            if guess:
                det = guess[0]
                dc = count(cur, det, TENANT) or 0
                note = "  ← ⚠ 未登记"
                if bt in NO_DETAIL_SOURCES:
                    note = "  ← 源系统无明细，不必登记"
                print(f"{bt:7} {main:26} {mc:>8}  {det:30} {dc:>8}{note}")
                if mc and not dc and bt not in NO_DETAIL_SOURCES:
                    gap_unregistered.append((bt, main, mc, det))
            else:
                print(f"{bt:7} {main:26} {mc:>8}  {'（注册表未登记明细表）':30} {'-':>8}")

    print("\n=== ① 已登记明细表、却一条都没写进去（主表有数据）===")
    for bt, main, mc, det in gap_registered:
        print(f"  [{bt}] {main}（{mc} 行） → {det}（0 行）")
    print(f"  数量: {len(gap_registered)}")

    print("\n=== ② ⚠ 明细表存在但**注册表漏登记** ⇒ 明细整块不写 ===")
    for bt, main, mc, det in gap_unregistered:
        print(f"  [{bt}] {main}（{mc} 行） → 应登记 {det}")
    print(f"  数量: {len(gap_unregistered)}")

    print("\n=== ③ 明细行数少于主表行数（部分单据缺明细，可能正常：允许一张单多行/零行明细）===")
    for bt, main, mc, det, dc in partial:
        print(f"  [{bt}] {main}（{mc}） → {det}（{dc}）")
    print(f"  数量: {len(partial)}")

    print("\n提示：未登记的明细表，补进 `BILL_TYPE_TABLE_MAPPING[bill_type]` 的第二项，")
    print("      并**重跑该类型的同步**才会产生明细（明细随主表一起写）。")


if __name__ == "__main__":
    main()
