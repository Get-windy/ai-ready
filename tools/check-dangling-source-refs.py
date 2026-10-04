#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""单据来源引用巡检（**只读**）：`source_order` 有值却解析不到源单的行。

背景
----
外链同步把源单号写进业务表的文本列 `source_order`，外键 `source_order_id` 由同步
管线末步按单号前缀分流补全（见 `backend/sync-engine/core/source_ref.py`）。
若下游单**先于**源单同步，`source_order` 有值但补不出引用 —— 这就是「导入顺序错」
唯一可观测的量。本脚本只扫描、只打印，不写任何数据。

判定分三类：
  · 可补引用   —— 目标单据已在库，补全没跑到（随下次同步自动消除）；
  · 悬空       —— 目标单据不在库（源单未同步 / 导入顺序错）；
  · 前缀未登记 —— 单号前缀不在路由表里（需人工确认后补 SOURCE_NUMBER_ROUTES）。

用法：
    python tools/check-dangling-source-refs.py                 # 全部租户，人类可读
    python tools/check-dangling-source-refs.py --tenant 210... # 只看某租户
    python tools/check-dangling-source-refs.py --json          # 输出 JSON

退出码：悬空 + 前缀未登记 > 0 → 1；否则 0（便于挂进巡检/CI）。
"""
from __future__ import annotations

import argparse
import asyncio
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from core.source_ref import scan_dangling_source_refs  # noqa: E402


def _print_report(result: dict) -> None:
    print("=" * 60)
    print("单据来源引用巡检（只读）")
    print("=" * 60)
    print(f"候选行（source_order 有值、source_order_id 为空）: {result['candidates']}")
    print(f"  可补引用（目标单已在库）: {result['resolvable']}")
    print(f"  悬空（目标单不在库）    : {result['dangling']}")
    print(f"  前缀未登记              : {result['unknown_prefix']}")

    if result["by_prefix"]:
        print("\n按前缀汇总（悬空 + 未登记）:")
        for prefix, n in sorted(result["by_prefix"].items(), key=lambda kv: -kv[1]):
            print(f"  {prefix:16} {n}")

    if result["details"]:
        print("\n明细（最多 200 条）:")
        for d in result["details"]:
            label = d["prefixLabel"] or d["prefix"] or "无前缀"
            print(f"  [{d['table']}] tenant={d['tenantId']} {d['sourceOrder']} "
                  f"({label}) -> {d['reason']}")
    print("=" * 60)


async def main() -> int:
    parser = argparse.ArgumentParser(description="单据来源引用巡检（只读）")
    parser.add_argument("--tenant", type=int, default=None, help="只检查某个租户")
    parser.add_argument("--json", action="store_true", help="以 JSON 输出")
    args = parser.parse_args()

    result = await scan_dangling_source_refs(tenant_id=args.tenant)
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2, default=str))
    else:
        _print_report(result)

    return 1 if (result["dangling"] or result["unknown_prefix"]) else 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
