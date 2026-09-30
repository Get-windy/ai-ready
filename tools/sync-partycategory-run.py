# -*- coding: utf-8 -*-
"""单独跑「往来单位分类」同步（不动其他资料），并回查结果。

背景：客户/供应商左侧分类树为空 —— 根因是同步时没传 `showtree=True`（拿回的全是叶子）。
修复见 `backend/sync-engine/core/master_sync.py::_sync_party_category`。

用法:
    python tools/sync-partycategory-run.py            # 真跑
    python tools/sync-partycategory-run.py --dry      # 只看源端会拉到什么，不写库
"""
from __future__ import annotations

import asyncio
import sys
from pathlib import Path

from credentials import cred

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager          # noqa: E402
from adapters.sources.ql361.client import QLAPIClient          # noqa: E402
from config import settings                                    # noqa: E402
from core import master_sync                                   # noqa: E402

TENANT_ID = 2104228493089542145


async def main() -> None:
    dry = "--dry" in sys.argv
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}），租户 {TENANT_ID}，模式={'dry' if dry else '写入'}\n")

    only = None
    for a in sys.argv:
        if a.startswith("--only="):
            only = a.split("=", 1)[1]

    for method, root, bastype, showstop, party_type, roles in master_sync.PARTY_CATEGORY_ROOTS:
        if only and bastype != only:
            continue
        nodes = await master_sync._collect_party_category_tree(client, method, root,
                                                               bastype, showstop)
        print(f"[{bastype}] 分类节点 {len(nodes)} 个：")
        for n in sorted(nodes.values(), key=lambda x: (len(x['tnode']), x['tnode'])):
            print(f"    L{master_sync._category_level(n['tnode'])} code={n['code']:14} "
                  f"name={n['name'][:18]:20} pnode={n['pnode']}")

    if dry:
        await auth.close()
        return

    print()
    results = await master_sync.run_master_sync(client, settings.db_url_sync,
                                                TENANT_ID, ["partycategory"])
    for k, v in results.items():
        print(f"  {k}: {v}")
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
