# -*- coding: utf-8 -*-
"""调试：为什么 BFS 用 isparent 过滤会漏掉 khml009（单位客户）下面的子分类。

现象：客户叶子 3360 条里有 11 条的 pnode = 000011000910001/2/3（政府单位/企业单位/部队），
但 BFS 展开出来的 60 个分类节点里没有它们。

用法: python tools/ql361-cat-gap-debug.py
"""
from __future__ import annotations

import asyncio
import sys
from pathlib import Path

from credentials import cred

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402

R_PAGE = {"orders": "", "parid": 0, "pagetype": "erp", "displaytype": "tree",
          "pagerow": 1000, "pagenumber": 0}
CP_BASE = {"pnode": "00000", "root": "00000", "keywords": "", "showline": False,
           "showtree": False, "showstop": False}


def _c(**kw):
    d = dict(CP_BASE)
    d.update(kw)
    return d


async def show(client, label, cond):
    r = await client.call("cc.erp.bll.bas.customer.getlist",
                          {"reportparam": dict(R_PAGE), "conditionparam": cond})
    d = (r.get("data") or {}) if isinstance(r, dict) else {}
    rows = d.get("datasource") or []
    print(f"\n── {label} ── {len(rows)} 行 (rowcount={d.get('rowcount')})")
    for x in rows[:40]:
        print(f"   stage={x.get('stage')!s:>3} isparent={x.get('isparent')!s:>5} "
              f"code={str(x.get('code')):14} name={str(x.get('fullname')):14} "
              f"tnode={x.get('tnode')} pnode={x.get('pnode')} "
              f"pfull={x.get('parentfullname')} sons={x.get('totalsons')}")


async def main() -> None:
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    print(f"登录 OK（{auth.subdomain}）")

    # khml009「单位客户」本身
    await show(client, "pnode=00001 里 khml009 那条（只看它）",
               _c(root="00001", bastype="customer", showstop=False,
                  showline=False, showtree=True))
    # 它的下级
    await show(client, "pnode=0000110009 showtree=True",
               _c(root="00001", bastype="customer", pnode="0000110009", showstop=False,
                  showline=False, showtree=True))
    await show(client, "pnode=0000110009 showtree=False showline=False",
               _c(root="00001", bastype="customer", pnode="0000110009", showstop=False,
                  showline=False, showtree=False))
    await show(client, "pnode=0000110009 showline=True",
               _c(root="00001", bastype="customer", pnode="0000110009", showstop=False,
                  showline=True))
    # 对照组：khml004（能正常展开的）
    await show(client, "pnode=0000110004 showtree=True（对照组）",
               _c(root="00001", bastype="customer", pnode="0000110004", showstop=False,
                  showline=False, showtree=True))
    # 未命中 pnode 本身：直接用 000011000910001 当 pnode 看能不能展开
    await show(client, "pnode=000011000910001 showtree=True",
               _c(root="00001", bastype="customer", pnode="000011000910001", showstop=False,
                  showline=False, showtree=True))
    # 用 showstop=2 试试（有些源要传才能看到停用节点）
    await show(client, "pnode=0000110009 showtree=True showstop=2",
               _c(root="00001", bastype="customer", pnode="0000110009", showstop="2",
                  showline=False, showtree=True))
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
