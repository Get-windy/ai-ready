# -*- coding: utf-8 -*-
"""
ql361 基础资料接口探测（只读）

商品 / 客户 / 仓库 / 职员 这几类档案不走 billtype 单据接口，
需要各自的基础资料方法名与参数。本脚本用多种候选方法名 + 参数组合探测。

用法:
    cd backend/sync-engine
    python ../../tools/ql361-basic-probe.py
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

# 参数组合候选
PARAM_VARIANTS = [
    ("空", {}),
    ("reportparam", {"reportparam": {"pagerow": 2, "pagenumber": 0}}),
    ("report+condition", {
        "reportparam": {"pagerow": 2, "pagenumber": 0},
        "conditionparam": {},
    }),
    ("report+cond+order", {
        "reportparam": {"pagerow": 2, "pagenumber": 0},
        "conditionparam": {},
        "orderbyparam": {},
    }),
]

METHOD_CANDIDATES = {
    "商品": [
        "cc.erp.bll.bas.goods.getlist",
        "cc.erp.bll.bas.product.getlist",
        "cc.erp.bll.bas.goodsinfo.getlist",
        "cc.erp.bll.bas.basegoods.getlist",
        "cc.erp.bll.bas.mdgoods.getlist",
    ],
    "客户": [
        "cc.erp.bll.bas.client.getlist",
        "cc.erp.bll.bas.customer.getlist",
        "cc.erp.bll.bas.partner.getlist",
    ],
    "仓库": [
        "cc.erp.bll.bas.stock.getlist",
        "cc.erp.bll.bas.warehouse.getlist",
        "cc.erp.bll.bas.stockinfo.getlist",
    ],
    "职员": [
        "cc.erp.bll.bas.employee.getlist",
        "cc.erp.bll.bas.user.getlist",
        "cc.erp.bll.bas.person.getlist",
    ],
    "供应商(对照)": [
        "cc.erp.bll.bas.supplier.getlist",
    ],
}


async def main() -> None:
    auth = QLAuthManager(username=USER, password=PWD, timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录成功 subdomain={auth.subdomain}\n")

    for entity, methods in METHOD_CANDIDATES.items():
        print("=" * 70)
        print(f"【{entity}】")
        for method in methods:
            for pname, params in PARAM_VARIANTS:
                try:
                    result = await client.call(method, params)
                    data = result.get("data", {}) if isinstance(result, dict) else {}
                    rows = data.get("datasource") or data.get("rows") or []
                    print(f"  [OK ] {method} / {pname}: {len(rows)} 行, "
                          f"字段={sorted(rows[0].keys())[:6] if rows else []}")
                    break  # 该方法的第一个可用参数组合即可
                except Exception as e:
                    msg = str(e)
                    print(f"  [--] {method} / {pname}: {msg[:70]}")

    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
