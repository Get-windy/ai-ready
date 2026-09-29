#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""直接调用同步引擎的「基础资料」逻辑跑指定项（不经 9800 服务，便于改完代码即时验证）。

同步引擎是常驻进程，改完 master_sync.py 要重启才生效；本脚本用同一份模块现调现跑。

用法：
    python tools/run-master-sync.py                      # 只跑 customer（默认）
    python tools/run-master-sync.py customer partygrade  # 跑多项（注意顺序依赖）
    python tools/run-master-sync.py --all                # 按 MASTER_ORDER 全跑
"""
from __future__ import annotations

import asyncio
import os
import sys
from pathlib import Path
from credentials import cred

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402
from core.master_sync import run_master_sync, MASTER_ORDER  # noqa: E402

DSN = os.environ.get("ERP_DSN", "host=localhost port=5432 user=devuser password=devuser123 dbname=devdb")
TENANT = os.environ.get("ERP_TENANT", "2104228493089542145")


async def main() -> None:
    args = sys.argv[1:]
    kinds = None if "--all" in args else (args or ["customer"])

    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"ql361 登录 OK（{auth.subdomain}），租户 {TENANT}")
    print(f"本次同步: {kinds or 'MASTER_ORDER 全量'}\n")

    results = await run_master_sync(client, DSN, int(TENANT), kinds)
    for k, v in results.items():
        print(f"  {k:14} {v}")
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
