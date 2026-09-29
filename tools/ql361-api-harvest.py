# -*- coding: utf-8 -*-
"""
从 ql361 前端 JS 里搜出全部 API 方法名（只读）

为什么要这样：ql361 的浏览器登录被滑块挡着（API 通道一直正常），
而基础资料的接口方法名**靠猜不可靠** —— `bas.client/stock/employee.getlist`
全都报"给定关键字不在字典中"（= 方法不存在），只有 `bas.supplier.getlist` 蒙对了。
前端页面的 JS 里必然硬编码着它真正调用的方法名，直接把它们捞出来最省事。

做法：用已登录的 session 抓 desktop.html → 找出它引用的 JS → 下载 → 正则提取
      `cc.erp.<...>`。不做任何写操作。

用法: python tools/ql361-api-harvest.py
"""
from __future__ import annotations

import asyncio
import os
import re
import sys
from pathlib import Path
from credentials import cred

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402

OUT = ROOT / "tools" / "out"
API_RE = re.compile(r"cc\.erp\.[A-Za-z0-9_.]{3,80}")
ASSET_RE = re.compile(r'(?:src|href)\s*=\s*["\']([^"\']+\.(?:js|html))(?:\?[^"\']*)?["\']', re.I)


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                        password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    base = f"https://{auth.subdomain}.ql361.com"
    print(f"登录 OK（{auth.subdomain}） base={base}\n")

    found: set[str] = set()
    assets: set[str] = set()

    pages = ["/desktop.html", "/main.html", "/index.html", "/"]
    for p in pages:
        try:
            r = await auth.client.get(base + p, timeout=30.0)
        except Exception as e:
            print(f"  {p} 请求失败: {str(e)[:80]}")
            continue
        print(f"  {p} → HTTP {r.status_code}, {len(r.text)} 字节")
        if r.status_code != 200:
            continue
        for m in ASSET_RE.findall(r.text):
            assets.add(m if m.startswith("http") else (base + "/" + m.lstrip("/")))
        found |= set(API_RE.findall(r.text))

    # JS 也要抓（方法名多半在 JS 里）
    js_list = sorted(a for a in assets if a.lower().endswith(".js"))[:40]
    print(f"\n发现 JS {len(js_list)} 个，开始下载并提取…")
    for url in js_list:
        try:
            r = await auth.client.get(url, timeout=40.0)
            if r.status_code == 200:
                hits = set(API_RE.findall(r.text))
                if hits:
                    print(f"  {url.split('/')[-1][:50]:52} {len(hits):4} 个方法名")
                found |= hits
        except Exception:
            pass

    OUT.mkdir(exist_ok=True)
    p = OUT / "ql361-api-methods.txt"
    p.write_text("\n".join(sorted(found)), encoding="utf-8")
    print(f"\n共提取 {len(found)} 个方法名 → {p}")

    # 只打印「基础资料 / 报表 / 库存 / 账户」相关的
    print("\n关注的方法（bas / report / stock / account）：")
    for m in sorted(found):
        low = m.lower()
        if any(k in low for k in ("bas.", "report", "stock", "account", "bank",
                                  "client", "customer", "goods", "arap", "balance")):
            print("   ", m)


if __name__ == "__main__":
    asyncio.run(main())
