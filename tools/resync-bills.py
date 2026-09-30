# -*- coding: utf-8 -*-
"""按单据类型重跑同步（全量 / 小样），用于「明细表补登记后回填明细」。

背景：`BILL_TYPE_TABLE_MAPPING` 原先只登记主表，而落库时
`detail_tables = tables[1:]` ⇒ 14 种单据的明细**整块不写**且不报错
（见 `backend/docs/单据列表页看不到数据-体检报告-20260930.md` §3.3）。
补登记之后必须**重跑同步**才会有明细行 —— 明细是随主表一起 upsert 的。

为什么不用 `tools/smoke-sync-all-bills.py`：那个脚本的 detail_map 用 **billcode**
作键，而落库侧按 **billid** 取详情（红冲单与原单共用单据号，见 pipeline._fetch_details），
键对不上 ⇒ 明明会跑成「无明细」。

用法：
    python tools/resync-bills.py 903                # 全量重跑 903
    python tools/resync-bills.py 903 901 --limit 3  # 只跑前 3 条（小样验证）
    python tools/resync-bills.py --batch            # 体检报告里 14 类全部全量重跑
"""
from __future__ import annotations

import asyncio
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

CONFIG_ID = 2104228493900000001

# 体检报告 §3.3「只登记主表、明细一条都没有」的 14 种单据
DETAIL_GAP_BILL_TYPES = [
    "502", "504",                                  # 采购退货 / 采购订单
    "702", "705", "706", "707", "709", "711",      # 调拨 / 报损 / 报溢 / 成本调价 / 抽盘 / 其他出库
    "807", "808", "809",                           # 预收款 / 预付款 / 预订货收款
    "901", "903", "904",                           # 提存转款 / 费用单 / 其他收入
]

from config import settings                       # noqa: E402
from core.db import get_config_by_id              # noqa: E402


async def main() -> None:
    argv = sys.argv[1:]
    limit = None
    if "--limit" in argv:
        i = argv.index("--limit")
        limit = int(argv[i + 1])
        del argv[i : i + 2]
    types = DETAIL_GAP_BILL_TYPES if (not argv or argv[0] == "--batch") else argv

    config = await get_config_by_id(CONFIG_ID)
    if config is None:
        print(f"同步配置 {CONFIG_ID} 不存在")
        sys.exit(1)
    tenant_id = int(config["tenant_id"])
    mapping_profile = config.get("mapping_profile") or "default"
    print(f"配置 {CONFIG_ID} → tenantId={tenant_id} / 单据 {len(types)} 类"
          f"{'（小样前 %d 条）' % limit if limit else '（全量）'}\n")

    from adapters.sources import create_source
    from adapters.targets.ai_ready import AiReadyTargetAdapter
    from core.pipeline import SyncPipeline

    source = create_source(
        config["source_type"],
        username=config["source_username"] or "",
        password=config["source_password"] or "",
        base_url=config["base_url"] or None,
        bill_types=types,
    )
    target = AiReadyTargetAdapter(db_url=settings.db_url)

    try:
        await target.init_storage()
        await source.authenticate()

        if limit is None:
            pipe = SyncPipeline(
                source, target,
                tenant_id=tenant_id,
                config_id=int(config["id"]),
                config_name=config.get("display_name") or "",
                mapping_profile=mapping_profile,
                trigger_type="manual",
            )
            results = await pipe.run_full_sync(types)
            print(f"\n{'=' * 70}")
            for bt, r in results.items():
                errs = " | ".join(r.error_messages[:2])
                print(f"  {bt:4} {r.status:8} 主表 {r.biz_success} 成功 / {r.biz_failed} 失败 "
                      f"拉取 {r.total_records}  {errs[:110]}")
            return

        # ── 小样：只处理第一页的前 N 条（走与正式同步同一段落库代码）──
        pipe = SyncPipeline(
            source, target, tenant_id=tenant_id, config_id=int(config["id"]),
            mapping_profile=mapping_profile, trigger_type="manual",
        )
        for bt in types:
            t0 = time.monotonic()
            page = await source.fetch_page(bill_type=bt, page=0, page_size=limit, last_sync=None)
            records = (page.get("records") or [])[:limit]
            detail_map = await pipe._fetch_details(bt, records)
            body_rows = sum(len((v or {}).get("body") or []) for v in detail_map.values())
            ok, fail, errs = await target.import_to_business_tables(
                tenant_id=tenant_id, bill_type=bt, records=records,
                source_name=source.name, details=detail_map,
                mapping_profile=mapping_profile,
            )
            print(f"  {bt:4} 拉取 {len(records)} 条 / 详情 {len(detail_map)} 单({body_rows} 明细行) "
                  f"→ 成功 {ok} 失败 {fail}  ({time.monotonic() - t0:.1f}s)")
            for e in errs[:3]:
                print(f"        {e[:150]}")
    finally:
        await source.close()
        await target.close()


if __name__ == "__main__":
    asyncio.run(main())
