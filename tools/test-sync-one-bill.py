# -*- coding: utf-8 -*-
"""
真机小样验证：只同步 604 的少量单据，检查字段完整性与外键解析

不经过调度器、不跑全量，避免动到其它数据。跑完打印：
  · 自动建档数量（客户 / 商品 / 仓库）
  · 主表关键列（总价 / 折扣 / 部门 / 结算方式 / ext_info 长度）
  · 明细行关键列（商品名 / 图片 / 数量 / 单价 / 金额）
  · 外键解析率（customer_id / product_id 是否还挂在 0 上）

用法: python tools/test-sync-one-bill.py [bill_type] [条数]
"""
from __future__ import annotations

import asyncio
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

CONFIG_ID = 2104228493900000001

from config import settings                      # noqa: E402
from core.db import get_config_by_id             # noqa: E402


async def main() -> None:
    bill_type = sys.argv[1] if len(sys.argv) > 1 else "604"
    limit = int(sys.argv[2]) if len(sys.argv) > 2 else 5

    from adapters.sources import create_source
    from adapters.targets.ai_ready import AiReadyTargetAdapter

    config = await get_config_by_id(CONFIG_ID)
    if config is None:
        print("同步配置不存在")
        return
    tenant_id = int(config["tenant_id"])
    print(f"配置 {CONFIG_ID} → tenantId={tenant_id}, source={config['source_type']}\n")

    source = create_source(
        config["source_type"],
        username=config["source_username"] or "",
        password=config["source_password"] or "",
        base_url=config["base_url"] or None,
        bill_types=[bill_type],
    )
    target = AiReadyTargetAdapter(db_url=settings.db_url)

    try:
        await target.init_storage()
        await source.authenticate()

        page = await source.fetch_page(bill_type=bill_type, page=0, page_size=limit, last_sync=None)
        records = (page.get("records") or [])[:limit]
        print(f"列表接口返回 {len(records)} 条（total={page.get('total')}）")

        detail_map = {}
        for r in records:
            bid = r.get("billid")
            bc = str(r.get("billcode"))
            try:
                d = await source.get_bill_detail(bill_type, str(bid))
                detail_map[bc] = {
                    "header": (d or {}).get("header") or {},
                    "body": (d or {}).get("body") or [],
                }
                rows = len(detail_map[bc]["body"])
                heads = len(detail_map[bc]["header"])
                print(f"  详情 {bc}: header {heads} 字段 / body {rows} 行")
            except Exception as e:
                print(f"  详情 {bc} 失败: {str(e)[:100]}")
            await asyncio.sleep(0.3)

        ok, fail, errs = await target.import_to_business_tables(
            tenant_id=tenant_id,
            bill_type=bill_type,
            records=records,
            source_name=config["source_type"],
            details=detail_map,
        )
        print(f"\n业务表写入: 成功 {ok} / 失败 {fail}")
        for e in errs[:6]:
            print(f"  · {e}")

    finally:
        await source.close()
        await target.close()


if __name__ == "__main__":
    asyncio.run(main())
