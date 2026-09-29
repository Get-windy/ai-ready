# -*- coding: utf-8 -*-
"""
导出 ql361 API 登录得到的 cookie（供浏览器免滑块注入）

背景：ql361 的浏览器登录有滑块验证，自动化过不去；但 **API 通道一直是通的**
（同步引擎天天在用）。把 API session 的 cookie 注入无头浏览器，
就能免验证直接进入应用界面去抓 XHR —— 这是找「库存查询 / 应收应付余额」
真实接口的唯一可靠路径（首页 JS 里没有方法名，靠猜也都猜错了）。

用法: python tools/ql361-cookie-export.py
输出: tools/out/ql361-cookies.json
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path
from credentials import cred

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402

OUT = ROOT / "tools" / "out"


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    cookies = [
        {"name": c.name, "value": c.value, "domain": c.domain, "path": c.path or "/"}
        for c in auth.client.cookies.jar
    ]
    OUT.mkdir(exist_ok=True)
    p = OUT / "ql361-cookies.json"
    p.write_text(json.dumps(cookies, ensure_ascii=False), encoding="utf-8")
    print(f"子域名={auth.subdomain}  已导出 {len(cookies)} 个 cookie → {p}")
    for c in cookies:
        print(f"  {c['name']:24} domain={c['domain']}")
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
