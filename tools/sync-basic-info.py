# -*- coding: utf-8 -*-
"""
ql361 基础资料全量同步（商品 / 客户 / 供应商 / 仓库 / 银行账户）

为什么单开这个脚本：单据同步只能"顺带"建出被单据用到的资料
（实测商品 28、客户 15、供应商 10），而 ql361 侧真实档案是
**商品 3283 / 客户 3357 / 供应商 211 / 仓库 3 / 银行账户 2** ——
没被单据用到的资料一条也进不来。用户要的「完整同步」必须走这一步。

方法名来自抓包（见记忆 ql361-api-map.md），**与直觉完全不同**：
客户是 `bas.customer.getlist`、仓库是 `bas.store.getlist`、
商品是 `bas.baseinfomanager.getlist?bastype=goods`。

用法: python tools/sync-basic-info.py [kinds...]     默认全部
      kinds ∈ goods customer supplier store account
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path

import psycopg2
from credentials import cred

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.sources.ql361.auth import QLAuthManager      # noqa: E402
from adapters.sources.ql361.client import QLAPIClient      # noqa: E402
from core.ids import next_id                               # noqa: E402

TENANT = 2104228493089542145
DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

R_PAGE = {"orders": "", "parid": 0, "pagetype": "erp", "displaytype": "tree",
          "pagerow": 1000, "pagenumber": 0}


def _c(**kw):
    base = {"pnode": "00000", "keywords": "", "showline": False}
    base.update(kw)
    return base


# kind → (方法, reportparam, conditionparam)
SOURCES = {
    "goods": ("cc.erp.bll.bas.baseinfomanager.getlist", R_PAGE,
              _c(root="00000", bastype="goods", showtree=False, showstop="2", showline=True)),
    "customer": ("cc.erp.bll.bas.customer.getlist", R_PAGE,
                 _c(root="00001", bastype="customer", showtree=False, showstop=False, showline=True)),
    "supplier": ("cc.erp.bll.bas.supplier.getlist", R_PAGE,
                 _c(root="00002", bastype="supplier", showtree=False, showstop="2", showline=True)),
    "store": ("cc.erp.bll.bas.store.getlist", R_PAGE,
              _c(root="00000", bastype="store", showtree=True, showstop=False)),
    # ⚠️ 银行账户：关键在 `pnode` 要指到「银行存款」节点 `0000100002`。
    #    pnode="00000"（根）只会返回 4 个顶层科目（资产类/负债类/…）；
    #    pnode="0000100002" 才把该节点下的**全部叶子账户**列出来（实测 34 个）。
    #    等价于界面上取消「显示层次结构」勾选后看到的那一屏。
    "account": ("cc.erp.bll.bas.account.getlist",
                {**R_PAGE, "pagetype": "bank", "displaytype": "list"},
                _c(pnode="0000100002", root="00000", bastype="bank",
                   showtree=False, showstop=False, pagetype="bank")),
}

# kind → (目标表, 名称列, 编码列, [ (ql361字段, 目标列) ... ])
TARGETS = {
    "goods": ("erp_product", "product_name", "product_code", [
        ("fullname", "product_name"), ("code", "product_code"), ("spec", "spec"),
        ("ufullname", "unit"), ("bufullname", "unit"), ("brandfullname", "brand"),
        ("goodsclassname", "category"), ("shelf life", "shelf_life_days"),
        ("shelflife", "shelf_life_days"), ("saletaxrate", "tax_rate"),
        ("remark", "remark"), ("easycode", "product_code_alias"),
        ("batchno", "is_batch_managed"), ("isstandard", "is_standard_product"),
        ("urtailprice", "retail_price"), ("origin", "origin"), ("pattern", "model"),
        ("imgurl", "image_url"), ("qty", "available_stock"),
    ]),
    "customer": ("crm_customer", "customer_name", "customer_code", [
        ("fullname", "customer_name"), ("code", "customer_code"),
        ("briefname", "short_name"), ("address", "address"),
        ("tel", "phone"), ("linkman", "business_contact"),
        ("linkmantel", "business_contact_phone"), ("taxno", "tax_number"),
        ("bankname", "bank_name"), ("accountno", "bank_account"),
        ("memo", "remark"), ("dealertypename", "customer_level"),
        ("businessdate", "first_trade_date"), ("artotal", "trade_amount"),
    ]),
    "supplier": ("erp_supplier", "supplier_name", "supplier_code", [
        ("fullname", "supplier_name"), ("code", "supplier_code"),
        ("briefname", "short_name"), ("address", "company_address"),
        ("tel", "contact_phone"), ("linkman", "contact_person"),
        ("taxno", "tax_number"), ("bankname", "bank_name"),
        ("accountno", "bank_account"), ("memo", "remark"),
    ]),
    "store": ("erp_warehouse", "warehouse_name", "warehouse_code", [
        ("fullname", "warehouse_name"), ("code", "warehouse_code"),
        ("address", "address"), ("fulladdr", "address"),
        ("dutyofficer", "contact_person"), ("easycode", "easy_code"),
        ("memo", "remark"),
    ]),
    "account": ("finance_account", "account_name", "account_code", [
        ("fullname", "account_name"), ("briefname", "brief_name"),
        ("bankaccount", "bank_account"), ("bankaccountname", "account_holder"),
        ("bankaddress", "bank_name"), ("code", "account_code"),
        ("easycode", "easy_code"), ("memo", "remark"),
        ("nature", "account_type"),
    ]),
}


def conn():
    return psycopg2.connect(DSN)


def cols_of(cur, table):
    cur.execute("SELECT column_name, data_type FROM information_schema.columns "
                "WHERE table_schema='public' AND table_name=%s", (table,))
    return {r[0]: r[1] for r in cur.fetchall()}


def coerce(v, t):
    if v is None or v == "":
        return None
    if t in ("integer", "bigint", "smallint"):
        try:
            return int(float(str(v)))
        except (ValueError, TypeError):
            return None
    if t in ("numeric", "real", "double precision"):
        try:
            return float(str(v).replace(",", ""))
        except (ValueError, TypeError):
            return None
    return str(v)[:4000]


async def main() -> None:
    kinds = sys.argv[1:] or list(SOURCES)
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    c = conn(); cur = c.cursor()

    for kind in kinds:
        method, rp, cp = SOURCES[kind]
        table, name_col, code_col, pairs = TARGETS[kind]
        # ⚠️ 必须翻页：ql361 单页上限 1000，商品 3283 / 客户 3357 只取第一页会漏掉 2/3
        rows, page = [], 0
        while True:
            pr = dict(rp)
            pr["pagenumber"] = page
            r = await client.call(method, {"reportparam": pr, "conditionparam": dict(cp)})
            data = r.get("data") or {}
            batch = data.get("datasource") or []
            rows.extend(batch)
            total = int(data.get("rowcount") or 0)
            if not batch or len(rows) >= total or page > 20:
                break
            page += 1
            await asyncio.sleep(0.4)
        tcols = cols_of(cur, table)
        name_key = "fullname"

        ok = skip = fail = 0
        for row in rows:
            nm = str(row.get(name_key) or "").strip()
            if not nm:
                skip += 1
                continue
            data = {}
            for src, dst in pairs:
                if dst not in tcols:
                    continue
                val = coerce(row.get(src), tcols[dst])
                if val is not None:
                    data[dst] = val
            data.setdefault(name_col, nm)
            if code_col in tcols and code_col not in data:
                data[code_col] = str(row.get("code") or row.get("easycode") or f"QL-{row.get('gid') or row.get('did') or row.get('sid') or row.get('aid')}")
            if "tenant_id" in tcols:
                data["tenant_id"] = TENANT
            for fl in ("deleted", "deleted_flag"):
                if fl in tcols:
                    data[fl] = 0
            try:
                # 幂等：同租户同名/同码则更新
                keycol = code_col if code_col in data else name_col
                cur.execute(f"SELECT id FROM {table} WHERE {keycol} = %s AND tenant_id = %s LIMIT 1",
                            (data[keycol], TENANT))
                found = cur.fetchone()
                if found:
                    sets = ", ".join(f"{k} = %s" for k in data)
                    cur.execute(f"UPDATE {table} SET {sets} WHERE id = %s",
                                list(data.values()) + [found[0]])
                else:
                    if "id" in tcols:
                        data["id"] = next_id()
                    ks = list(data)
                    cur.execute(f"INSERT INTO {table} ({','.join(ks)}) VALUES ({','.join(['%s']*len(ks))})",
                                [data[k] for k in ks])
                ok += 1
            except Exception as e:
                c.rollback()
                fail += 1
                if fail <= 2:
                    print(f"    ✗ {nm[:24]}: {str(e).splitlines()[0][:110]}")
        c.commit()
        print(f"  {kind:10} {table:20} 拉到 {len(rows):5} 条 → 写入 {ok:5} / 跳过 {skip} / 失败 {fail}")

    cur.close(); c.close()
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
