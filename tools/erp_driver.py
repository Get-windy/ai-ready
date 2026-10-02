#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""验收脚本共用的「登录 + 直连库 + 调接口」驱动（从 verify-t4-business-flow.py 抽出来）。

抽出来的原因：`verify-t4-business-flow.py` 与 `verify-l0-erp-direct-stock.py` 需要
**完全一样**的登录（验证码 SVG 解析）、直连 PG、以及带证据留痕的 step 记录 ——
复制一份必然会漂移（验证码/登录口径在本仓改过不止一次）。

用法（在验收脚本里）：

    from erp_driver import Driver          # 脚本与 tools/ 同目录时
    d = Driver(base="http://localhost:5694/api", db="devdb", tenant=2104228493089542145)
    d.login()
    d.step("某断言", True, "细节")

约定：
  · `call()` 返回 `(http_status, data)`，data 已经剥掉 Result/ApiResponse 的 `data` 外层；
  · `step()` 只是把结论收进 `evidence`，**不做断言** —— 断言由各验收脚本自己写；
  · 只读 + 夹具准备（夹具必须由调用脚本显式执行，驱动不做任何隐式写库）。
"""
import base64
import io
import os
import re
import sys

import psycopg2
import requests

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from credentials import cred  # noqa: E402

# Windows 控制台默认 GBK，接口返回里的中文/符号会直接抛 UnicodeEncodeError。
# 只包一次：重复包会把上一层的底层 buffer 一起关掉（ValueError: I/O operation on closed file）。
# 各验收脚本**不要再包一次**，import 本模块即已生效。
if hasattr(sys.stdout, "buffer") and not isinstance(sys.stdout, io.TextIOWrapper):
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

DSN_TMPL = "host=localhost port=5432 dbname={db} user=devuser password=devuser123"


class Driver:
    """登录态 + 直连库 + 带证据留痕的接口调用。"""

    def __init__(self, base, db, tenant):
        self.base = base.rstrip("/")
        self.db = db
        self.tenant = tenant
        self.conn = psycopg2.connect(DSN_TMPL.format(db=db))
        self.conn.autocommit = True
        self.cur = self.conn.cursor()
        self.token = None
        self.evidence = []

    # ---------- 库 ----------
    def sql(self, q, args=None):
        self.cur.execute(q, args or ())
        return self.cur.fetchall() if self.cur.description else []

    def scalar(self, q, args=None):
        r = self.sql(q, args)
        return r[0][0] if r else None

    def close(self):
        try:
            self.cur.close()
            self.conn.close()
        except Exception:
            pass

    # ---------- 登录 ----------
    def _captcha(self):
        r = requests.get(f"{self.base}/auth/captcha", timeout=30).json()
        d = r.get("data", r)
        svg = base64.b64decode(d["img"].split(",")[1]).decode("utf-8", "replace")
        return "".join(re.findall(r"<text[^>]*>([^<]+)</text>", svg)), d["uuid"]

    def login(self):
        code, uuid = self._captcha()
        tenant_name = self.scalar("SELECT tenant_name FROM sys_tenant WHERE id=%s", (self.tenant,))
        body = {"username": cred("erp", "username"), "password": cred("erp", "password"),
                "tenantName": tenant_name, "captcha": code, "captchaKey": uuid}
        r = requests.post(f"{self.base}/auth/login", json=body, timeout=60).json()
        d = r.get("data", r)
        self.token = d.get("token") or d.get("accessToken")
        if not self.token:
            raise SystemExit(f"登录失败: {str(r)[:300]}")
        print(f"✅ 登录成功（tenant={tenant_name}）")
        return tenant_name

    # ---------- 接口 ----------
    def call(self, method, path, body=None, params=None):
        """返回 `(http_status, data)`；**完整响应体**留在 `self.last_json`。

        保留 last_json 的原因：错误响应的正文通常在顶层 `message` 上，而 `data` 是 null
        —— 只看剥壳后的 data 会得到一句没用的「None」（2026-10-02 实踩：出库 ship 返回
        400 但打印出来是 `None`，真正的拒绝原因藏在 message 里）。
        """
        h = {"Authorization": f"Bearer {self.token}", "Content-Type": "application/json"}
        r = requests.request(method, f"{self.base}{path}", json=body, params=params,
                             headers=h, timeout=120)
        try:
            j = r.json()
        except Exception:
            j = {"raw": r.text[:500]}
        self.last_json = j
        return r.status_code, (j.get("data", j) if isinstance(j, dict) else j)

    def err_text(self):
        """最近一次响应的「人类可读错误」：优先 message/msg，其次整段 JSON。"""
        j = getattr(self, "last_json", None)
        if isinstance(j, dict):
            for k in ("message", "msg", "error", "detail"):
                if j.get(k):
                    return str(j[k])[:300]
        return str(j)[:300]

    # ---------- 证据 ----------
    def step(self, name, ok, detail=""):
        self.evidence.append((name, bool(ok), str(detail)[:300]))
        print(f"  {'✅' if ok else '❌'} {name}" + (f" — {str(detail)[:200]}" if detail else ""))
        return bool(ok)


def write_evidence(driver, path_prefix, extra=None):
    """把 evidence 落成 JSON（含库名/端口/时间，便于回溯是哪次运行）。"""
    import json
    import time
    ok = sum(1 for _, o, _ in driver.evidence if o)
    total = len(driver.evidence)
    out = {"db": driver.db, "base": driver.base, "tenant": driver.tenant,
           "ran_at": time.strftime("%Y-%m-%d %H:%M:%S"),
           "passed": ok, "total": total,
           "steps": [{"name": n, "ok": o, "detail": dt} for n, o, dt in driver.evidence]}
    if extra:
        out.update(extra)
    os.makedirs(os.path.join(HERE, "logs"), exist_ok=True)
    path = os.path.join(HERE, "logs", f"{path_prefix}-{time.strftime('%Y%m%d-%H%M%S')}.json")
    with io.open(path, "w", encoding="utf-8") as fh:
        json.dump(out, fh, ensure_ascii=False, indent=1)
    print(f"\n== 汇总：{ok}/{total} 通过 ==")
    for name, o, detail in driver.evidence:
        if not o:
            print(f"  ❌ {name} — {detail}")
    print(f"证据已写 {path}")
    return 0 if ok == total and total > 0 else 1
