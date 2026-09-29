# -*- coding: utf-8 -*-
"""
ql361 基础资料参数探测（第三轮，只读）

第二轮结论：
- `cc.erp.bll.bas.goods.getlist` 报「请求数据库时发生错误」→ **方法存在**，参数不对
- `cc.erp.bll.bas.client.getlist` 报「请求关键字不存在值对」→ **方法存在**，缺必填条件
- `cc.erp.bll.bas.customer.getlist` / `supplier.getlist` 可调用（返回 0 行）

本轮穷举 conditionparam，定位必填条件键。
"""
from __future__ import annotations

import asyncio
import os
import sys
from pathlib import Path
from credentials import cred

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager          # noqa: E402
from adapters.sources.ql361.client import QLAPIClient          # noqa: E402

USER = cred("ql361", "username", "QL361_USER")
PWD = cred("ql361", "password", "QL361_PWD")

COND_VARIANTS = [
    ("{}", {}),
    ("keyword", {"keyword": ""}),
    ("begindate/enddate", {"begindate": "2000-01-01", "enddate": "2030-12-31"}),
    ("classid", {"classid": 0}),
    ("stockid", {"stockid": 0}),
    ("showstop", {"showstop": 1}),
    ("keyword+begindate", {"keyword": "", "begindate": "2000-01-01", "enddate": "2030-12-31"}),
    ("classid+stockid", {"classid": 0, "stockid": 0}),
    ("all", {"keyword": "", "classid": 0, "stockid": 0, "showstop": 1,
             "begindate": "2000-01-01", "enddate": "2030-12-31"}),
]

TARGETS = {
    "商品": "cc.erp.bll.bas.goods.getlist",
    "客户": "cc.erp.bll.bas.client.getlist",
    "仓库": "cc.erp.bll.bas.stock.getlist",
    "职员": "cc.erp.bll.bas.employee.getlist",
    "供应商": "cc.erp.bll.bas.supplier.getlist",
    "会计科目": "cc.erp.bll.bas.account.getlist",
}


async def main() -> None:
    auth = QLAuthManager(username=USER, password=PWD, timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录成功 subdomain={auth.subdomain}\n")

    for entity, method in TARGETS.items():
        print("=" * 70)
        print(f"【{entity}】{method}")
        for label, cond in COND_VARIANTS:
            body = {
                "reportparam": {"pagerow": 2, "pagenumber": 0},
                "conditionparam": cond,
            }
            try:
                result = await client.call(method, body)
                data = result.get("data", {}) if isinstance(result, dict) else {}
                rows = data.get("datasource") or data.get("rows") or []
                total = data.get("rowcount", "?")
                if rows:
                    print(f"  [OK ] {label}: {len(rows)} 行 total={total} "
                          f"字段={sorted(rows[0].keys())[:10]}")
                else:
                    print(f"  [  0] {label}: 0 行 total={total}")
            except Exception as e:
                print(f"  [--] {label}: {str(e)[:70]}")

    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
