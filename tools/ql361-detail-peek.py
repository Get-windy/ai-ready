# -*- coding: utf-8 -*-
"""
看某类单据的**详情原始报文字段**（只读，不改任何数据）。

为什么需要它：`sync_records.data` 存的是**列表行**（单据头），明细体只来自详情接口，
而字段映射（`ql361_mapping.DETAIL_FIELD_MAPPINGS`）是按**明细行的源字段名**写的。
要给一张"列名与通用规则不一致"的明细表补映射（例如 707 成本调价的 current_quantity /
old_cost / new_cost / diff_amount），必须先看到详情报文里到底有哪些字段、值长什么样，
否则只能靠猜 —— 猜出来的映射会把错误的值写进错误列，比落空更糟。

用法::

    # 租户与账号取自 sync_data_source（与同步引擎同一来源，不在这里存密码）
    python tools/ql361-detail-peek.py 707
    python tools/ql361-detail-peek.py 709 --limit 3
    python tools/ql361-detail-peek.py 707 --raw        # 打印完整 JSON
"""
from __future__ import annotations

import argparse
import asyncio
import io
import json
import sys
from pathlib import Path

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"


def load_source_conf():
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    cur.execute("SELECT tenant_id, source_username, source_password, base_url "
                "FROM sync_data_source WHERE source_type='ql361' AND status=1 AND deleted=0 "
                "ORDER BY last_sync_time DESC NULLS LAST LIMIT 1")
    row = cur.fetchone()
    conn.close()
    if not row:
        raise SystemExit("没有启用的 ql361 同步配置")
    tenant_id, username, password, base_url = row
    return tenant_id, username, password, base_url


def pick_bill_ids(cur, tenant_id: int, bill_type: str, limit: int):
    cur.execute(
        "SELECT source_id FROM sync_records "
        "WHERE tenant_id=%s AND bill_type=%s ORDER BY created_at DESC LIMIT %s",
        (tenant_id, bill_type, limit),
    )
    return [r[0] for r in cur.fetchall()]


async def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("bill_type", help="单据类型代码，如 707")
    ap.add_argument("--limit", type=int, default=1, help="看几条（默认 1）")
    ap.add_argument("--raw", action="store_true", help="打印完整 JSON")
    args = ap.parse_args()

    tenant_id, username, password, base_url = load_source_conf()
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    ids = pick_bill_ids(cur, tenant_id, args.bill_type, args.limit)
    cur.close()
    conn.close()
    if not ids:
        raise SystemExit(f"sync_records 里没有 {args.bill_type} 的记录，先跑一次同步")

    from adapters.sources import create_source

    source = create_source("ql361", username=username, password=password, base_url=base_url)
    await source.authenticate()
    try:
        for bid in ids:
            detail = await source.get_bill_detail(args.bill_type, bid)
            print("=" * 96)
            print(f"bill_id={bid}")
            if args.raw:
                print(json.dumps(detail, ensure_ascii=False, indent=2))
                continue
            if not isinstance(detail, dict):
                print("  <详情为空>")
                continue
            # 详情一般是 {header..., body: [...]}；逐层打印字段名与样例值
            for key, value in detail.items():
                if isinstance(value, list):
                    print(f"  {key}: list[{len(value)}]")
                    for i, row in enumerate(value[:2]):
                        if isinstance(row, dict):
                            print(f"    [行{i}] {len(row)} 个字段：")
                            for k2 in sorted(row.keys()):
                                v = row.get(k2)
                                if v in (None, "", 0, "0"):
                                    continue
                                print(f"        {k2} = {v!r}")
                        else:
                            print(f"    [行{i}] {row!r}")
                elif isinstance(value, dict):
                    print(f"  {key}: dict({len(value)}) keys={sorted(value.keys())[:20]}")
                else:
                    print(f"  {key} = {value!r}")
    finally:
        await source.close()


if __name__ == "__main__":
    asyncio.run(main())
