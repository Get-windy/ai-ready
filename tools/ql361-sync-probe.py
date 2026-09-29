# -*- coding: utf-8 -*-
"""
ql361 同步能力探针（只读）

用途：在配置「外链同步」前，先搞清 ql361 的账号到底能拉到哪些业务对象
（销售 / 采购 / 库存 / 资金 / 商品 / 客户 …），避免凭猜写 bill_types。

只读：仅调用 getdatalist / getfulldata / getlist 这类查询接口
（写入侧被 core/readonly.py 的方法名白名单挡死）。

用法:
    cd backend/sync-engine
    python ../../tools/ql361-sync-probe.py            # 用默认账号
    QL361_USER=xxx QL361_PWD=yyy python ../../tools/ql361-sync-probe.py
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path
from credentials import cred

# 允许从任意 cwd 运行
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager          # noqa: E402
from adapters.sources.ql361.client import QLAPIClient          # noqa: E402

USER = cred("ql361", "username", "QL361_USER")
PWD = cred("ql361", "password", "QL361_PWD")

# 待探测的单据类型：已知 4 种 + 映射表里其余可能的编码
CANDIDATES = ["601", "602", "603", "604", "605", "607",
              "501", "502", "504",
              "702", "901", "903", "904", "905",
              "801", "802", "803", "804", "805"]

# 基础资料（商品/客户/供应商）通常不走 billtype，单独探测
BASIC_METHODS = {
    "商品档案": "cc.erp.bll.bas.goods.getlist",
    "客户档案": "cc.erp.bll.bas.client.getlist",
    "供应商档案": "cc.erp.bll.bas.supplier.getlist",
    "仓库档案": "cc.erp.bll.bas.stock.getlist",
    "职员档案": "cc.erp.bll.bas.employee.getlist",
    "会计科目": "cc.erp.bll.bas.account.getlist",
}


async def main() -> None:
    auth = QLAuthManager(username=USER, password=PWD, timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)

    print("=" * 70)
    print(f"登录成功，子域名 = {auth.subdomain}")

    try:
        status = await client.get_login_status()
        user = status.get("user", {})
        print(f"公司: {user.get('companyname')}  用户: {user.get('username')}  "
              f"版本: {user.get('productversion')}")
    except Exception as e:
        print("获取登录状态失败:", e)

    # ── 1. 单据类型 ──
    print("\n" + "=" * 70)
    print("单据类型（billtype）可用性：")
    ok_types = []
    for bt in CANDIDATES:
        try:
            data = await client.get_bill_list(int(bt), page=0, page_size=2)
            total = data.get("total", 0)
            sample_keys = sorted(data["records"][0].keys())[:8] if data.get("records") else []
            flag = "OK " if total > 0 else "空 "
            if total > 0:
                ok_types.append(bt)
            print(f"  [{flag}] {bt}: total={total}  样例字段={sample_keys}")
        except Exception as e:
            print(f"  [ERR] {bt}: {str(e)[:90]}")

    print("\n有数据的单据类型:", ",".join(ok_types) or "(无)")

    # ── 2. 基础资料 ──
    print("\n" + "=" * 70)
    print("基础资料接口可用性：")
    for name, method in BASIC_METHODS.items():
        try:
            result = await client.call(method, {"reportparam": {"pagerow": 2, "pagenumber": 0}})
            data = result.get("data", {}) if isinstance(result, dict) else {}
            rows = data.get("datasource") or data.get("rows") or []
            print(f"  [OK ] {name} ({method}): 返回 {len(rows)} 行, "
                  f"样例字段={sorted(rows[0].keys())[:8] if rows else []}")
        except Exception as e:
            print(f"  [ERR] {name} ({method}): {str(e)[:90]}")

    # ── 3. 单据子类型清单 ──
    print("\n" + "=" * 70)
    try:
        subtypes = await client.get_bill_subtypes()
        print(f"getbillsubtype.getlist 返回 {len(subtypes)} 项，前 30 项：")
        for s in subtypes[:30]:
            print("   ", json.dumps(s, ensure_ascii=False)[:160])
    except Exception as e:
        print("获取单据子类型失败:", str(e)[:120])

    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
