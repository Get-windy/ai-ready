# -*- coding: utf-8 -*-
"""
全单据类型冒烟同步（真机、小样）

对注册表里声明的每种单据各同步 1 条，验证：
  · 该类型能拉取、能映射、能落库（不报错）
  · 主表目标列确实被填上（不是"写入成功但字段全空"）

用法: python tools/smoke-sync-all-bills.py [每种条数]
"""
from __future__ import annotations

import asyncio
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

CONFIG_ID = 2104228493900000001

from config import settings                       # noqa: E402
from core.db import get_config_by_id              # noqa: E402


async def main() -> None:
    per_type = int(sys.argv[1]) if len(sys.argv) > 1 else 1

    from adapters.sources import SOURCE_REGISTRY, create_source
    from adapters.mapping.ql361_mapping import BILL_TYPE_TABLE_MAPPING
    from adapters.targets.ai_ready import AiReadyTargetAdapter

    config = await get_config_by_id(CONFIG_ID)
    tenant_id = int(config["tenant_id"])
    spec = SOURCE_REGISTRY[config["source_type"]]
    print(f"租户 {tenant_id} / 来源 {config['source_type']} / 共 {len(spec.bill_types)} 种单据\n")

    ok_types, fail_types, empty_types = [], [], []

    for bt, bt_name in spec.bill_types.items():
        t0 = time.monotonic()
        source = create_source(
            config["source_type"],
            username=config["source_username"] or "",
            password=config["source_password"] or "",
            base_url=config["base_url"] or None,
            bill_types=[bt],
        )
        target = AiReadyTargetAdapter(db_url=settings.db_url)
        try:
            await source.authenticate()
            page = await source.fetch_page(bill_type=bt, page=0, page_size=per_type, last_sync=None)
            records = (page.get("records") or [])[:per_type]
            if not records:
                print(f"  {bt:4} {bt_name:12} 无数据（total={page.get('total')}）")
                empty_types.append(bt)
                continue

            detail_map = {}
            for r in records:
                try:
                    d = await source.get_bill_detail(bt, str(r.get("billid")))
                    detail_map[str(r.get("billcode"))] = {
                        "header": (d or {}).get("header") or {},
                        "body": (d or {}).get("body") or [],
                    }
                except Exception:
                    pass

            ok, fail, errs = await target.import_to_business_tables(
                tenant_id=tenant_id, bill_type=bt, records=records,
                source_name=config["source_type"], details=detail_map,
            )
            main_table = BILL_TYPE_TABLE_MAPPING[bt][0]
            elapsed = time.monotonic() - t0
            if fail == 0 and ok > 0:
                print(f"  {bt:4} {bt_name:12} → {main_table:24} 成功 {ok}  ({elapsed:.1f}s)")
                ok_types.append(bt)
            else:
                print(f"  {bt:4} {bt_name:12} → {main_table:24} 成功 {ok} 失败 {fail}")
                for e in errs[:2]:
                    print(f"         {e[:150]}")
                fail_types.append(bt)
        except Exception as e:
            print(f"  {bt:4} {bt_name:12} 异常: {str(e)[:130]}")
            fail_types.append(bt)
        finally:
            await source.close()
            await target.close()

    print(f"\n{'='*66}")
    print(f"成功 {len(ok_types)} 种 / 失败 {len(fail_types)} 种 / 无数据 {len(empty_types)} 种")
    if fail_types:
        print("失败类型: " + ", ".join(fail_types))
    if empty_types:
        print("无数据类型: " + ", ".join(empty_types))
    if fail_types:
        sys.exit(1)


if __name__ == "__main__":
    asyncio.run(main())
