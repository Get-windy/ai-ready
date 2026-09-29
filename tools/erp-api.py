#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""带登录态调用 AI-Ready 接口（只读用途）。

先用 tools/erp-login.py 落盘登录态，再用本脚本调任意接口。

用法：
    python tools/erp-api.py GET  /erp/md/customer/page pageNum=1 pageSize=5 partnerType=LOGISTICS
    python tools/erp-api.py POST /erp/partner/query '{"roles":"LOGISTICS"}'
    python tools/erp-api.py GET  /erp/md/customer/page pageNum=1 --raw   # 输出完整 JSON（不截断）

约定：参数 `k=v` 作为 query；单个以 `{` 开头的参数作为 JSON body。
"""
import io
import json
import os
import sys

import requests

# Windows 控制台默认 GBK，接口返回里的中文/符号（⚠ 等）会直接抛 UnicodeEncodeError
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
SESSION = os.path.join(HERE, "out", "erp-session.json")


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 1
    method, path = sys.argv[1].upper(), sys.argv[2]
    if not path.startswith("/api"):
        path = "/api" + path  # 前端 request 的 baseURL 就是 /api，这里补齐免得每次手写
    raw = "--raw" in sys.argv
    args = [a for a in sys.argv[3:] if a != "--raw"]

    with open(SESSION, encoding="utf-8") as f:
        sess = json.load(f)

    query, body = {}, None
    for a in args:
        if a.startswith("{"):
            body = json.loads(a)
        elif "=" in a:
            k, v = a.split("=", 1)
            # 数字/布尔自动转，便于分页参数
            query[k] = int(v) if v.isdigit() else (v.lower() in ("true", "false") and v.lower() == "true" or v)

    r = requests.request(
        method,
        sess["base"] + path,
        params=query or None,
        json=body,
        headers={sess["tokenName"]: f"Bearer {sess['token']}"},
        timeout=60,
    )
    print(f"HTTP {r.status_code}")
    try:
        data = r.json()
    except Exception:
        print(r.text[:2000])
        return 0
    text = json.dumps(data, ensure_ascii=False, indent=1)
    print(text if raw else text[:4000])
    if not raw and len(text) > 4000:
        print(f"... (截断，共 {len(text)} 字符；加 --raw 看全部)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
