# -*- coding: utf-8 -*-
"""
ql361 单据类型（billtype）编码空间扫描（只读）

为什么需要：`SOURCE_REGISTRY` 里的 19 种是**人工试出来的候选**，不是穷举。
用户点名的「期初 / 盘点 / 报溢 / 调账」等如果编码不在候选清单里，就会**整类单据漏迁**，
而同步日志不会报任何错（配置里没勾的当然不同步）。

本脚本对编码空间做区间扫描，把「存在且账号有权限」的类型找出来，
再区分「有数据」与「存在但无数据」。

只读：仅调用 getdatalist（列表查询），写入侧被 core/readonly.py 挡死。

用法: python tools/ql361-billtype-scan.py [起始] [结束]
      默认扫描已知类型周围的邻域（不扫全 1-999，避免触发风控）
"""
from __future__ import annotations

import asyncio
import os
import sys
from pathlib import Path
from credentials import cred

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

USER = cred("ql361", "username", "QL361_USER")
PWD = cred("ql361", "password", "QL361_PWD")

KNOWN = {"501", "502", "504", "601", "602", "603", "604", "605", "607",
         "702", "901", "903", "904", "801", "802", "803", "804", "805", "905"}

# 默认扫描：各百位区间的前段 + 已知类型的邻居
DEFAULT = (
    [f"1{i:02d}" for i in range(1, 13)]
    + [f"2{i:02d}" for i in range(1, 13)]
    + [f"3{i:02d}" for i in range(1, 13)]
    + [f"4{i:02d}" for i in range(1, 13)]
    + [f"6{i:02d}" for i in range(1, 15)]
    + [f"7{i:02d}" for i in range(1, 15)]
    + [f"8{i:02d}" for i in range(1, 15)]
    + [f"9{i:02d}" for i in range(1, 16)]
)


async def main() -> None:
    auth = QLAuthManager(username=USER, password=PWD, timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）\n")

    candidates = ([str(i) for i in range(int(sys.argv[1]), int(sys.argv[2]) + 1)]
                  if len(sys.argv) > 2 else DEFAULT)

    exists, has_data, errors = [], [], []
    for bt in candidates:
        try:
            r = await client.get_bill_list(billtype=int(bt), page=0, page_size=1)
            total = r.get("total") or 0
            n = len(r.get("records") or [])
            tag = "已知" if bt in KNOWN else "★新"
            if total or n:
                has_data.append((bt, total))
                print(f"  {bt:5} {tag}  有数据 total={total}")
            else:
                exists.append(bt)
                print(f"  {bt:5} {tag}  存在但 0 行")
        except Exception as e:
            msg = str(e).strip().splitlines()[0][:70]
            errors.append((bt, msg))
        await asyncio.sleep(0.15)

    print(f"\n{'='*66}")
    print(f"有数据 {len(has_data)} 个 / 存在但无数据 {len(exists)} 个 / 报错 {len(errors)} 个")
    new_ones = [bt for bt, _ in has_data if bt not in KNOWN]
    if new_ones:
        print(f"\n★★ 有数据但不在当前注册表里的类型: {', '.join(new_ones)}")
    if errors:
        msgs = {}
        for bt, m in errors:
            msgs.setdefault(m, []).append(bt)
        print("\n报错分布（同一条消息的多半是「类型不存在」）：")
        for m, bts in msgs.items():
            print(f"  {m}  ← {len(bts)} 个: {', '.join(bts[:12])}{' …' if len(bts) > 12 else ''}")


if __name__ == "__main__":
    asyncio.run(main())
