# -*- coding: utf-8 -*-
"""
ql361 详情接口字段全集探测（只读）

用途：为「同步字段完整性」提供事实依据 —— 拿到 getfulldata 返回的
      ① head（单据头）字段全集  ② body（商品明细行）字段全集 + 样本值，
      据此决定哪些源字段能映射到 AI-Ready 业务列、哪些必须进 ext_info 兜底。

只调用 getdatalist / getfulldata（只读，不触碰写方法）。

用法：
    python tools/ql361-detail-fields.py [bill_type] [bill_id]
    默认 bill_type=604，bill_id 缺省时自动取该类型第一页第一条。
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path
from credentials import cred

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager          # noqa: E402
from adapters.sources.ql361.client import QLAPIClient          # noqa: E402

USER = cred("ql361", "username", "QL361_USER")
PWD = cred("ql361", "password", "QL361_PWD")

OUT_DIR = Path(__file__).resolve().parent / "out"


def dump_json(name: str, obj) -> None:
    OUT_DIR.mkdir(exist_ok=True)
    p = OUT_DIR / name
    p.write_text(json.dumps(obj, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
    print(f"  → 已写出 {p}")


async def main() -> None:
    bill_type = int(sys.argv[1]) if len(sys.argv) > 1 else 604
    bill_id = int(sys.argv[2]) if len(sys.argv) > 2 else None

    auth = QLAuthManager(username=USER, password=PWD, timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录成功 subdomain={auth.subdomain}\n")

    if bill_id is None:
        page = await client.get_bill_list(billtype=bill_type, page=0, page_size=1)
        recs = page.get("records") or []
        if not recs:
            print(f"billtype={bill_type} 第一页无数据")
            return
        bill_id = int(recs[0].get("billid") or recs[0].get("billId"))
        print(f"取到单据 {recs[0].get('billcode')} billid={bill_id}\n")
        dump_json(f"list_{bill_type}.json", recs[0])
        print(f"【列表接口字段数】{len(recs[0])}\n")

    detail = await client.get_bill_detail(bill_type, bill_id)
    if not detail:
        print("详情为空")
        return

    dump_json(f"detail_{bill_type}_{bill_id}.json", detail)

    print(f"【详情顶层键】{sorted(detail.keys())}\n")

    head = detail.get("head") or detail.get("bill") or {}
    body = detail.get("body") or detail.get("rows") or detail.get("details") or []
    if isinstance(head, list):
        head = head[0] if head else {}

    if head:
        print(f"【详情头字段数】{len(head)}")
        for k in sorted(head):
            print(f"  {k:22} = {head[k]!r}")
        print()
    else:
        print("（未找到详情头，可能是顶层平铺）")
        flat = {k: v for k, v in detail.items() if not isinstance(v, list)}
        print(f"  顶层非列表字段数={len(flat)}")
        for k in sorted(flat):
            print(f"  {k:22} = {flat[k]!r}")
        print()

    if body:
        row = body[0]
        print(f"【明细行数】{len(body)}   【明细行字段数】{len(row)}")
        for k in sorted(row):
            print(f"  {k:22} = {row[k]!r}")
    else:
        print("（body 为空）")


if __name__ == "__main__":
    asyncio.run(main())
