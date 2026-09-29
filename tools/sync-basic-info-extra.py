# -*- coding: utf-8 -*-
"""
ql361 基础资料补充同步：商品分类 / 商品标签 / 客户等级 / 价格等级 / 客户等级价格关联

前一个脚本（sync-basic-info.py）管商品·客户·供应商·仓库·银行账户；
本脚本管这几张"配置型"资料，它们的数据源全部来自抓包定位的真实接口
（见记忆 ql361-api-map.md，方法名与直觉完全不同）：

  商品分类   bas.baseinfomanager.getlist  + bastype:goods + showtree:True  → 树，13 节点
  商品标签   bas.basgoodstags.getcanusedatalist                            → 19 个（fvalue 是位掩码）
  客户等级   bas.dealertype.getlist                                        → 21 条
  价格等级   ← 从客户等级的 salepricetype(1~12) 去重得到
  等级价格关联 ← 客户等级的 salepricetype + defaultprice("方案名*系数") 解析

依赖顺序：**分类要先于商品**、**等级与价格等级要先于关联**，脚本内部已按此顺序执行。

用法: python tools/sync-basic-info-extra.py [kinds...]
      kinds ∈ category tag grade pricegrade gradeprice      默认全部
"""
from __future__ import annotations

import asyncio
import json
import os
import re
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

RP = {"orders": "", "parid": 0, "pagetype": "erp", "displaytype": "tree",
      "pagerow": 1000, "pagenumber": 0}
CP_BASE = {"showtree": True, "showstop": False, "pnode": "00000", "root": "00000",
           "keywords": "", "showline": False}


def conn():
    return psycopg2.connect(DSN)


def cols_of(cur, table):
    cur.execute("SELECT column_name FROM information_schema.columns "
                "WHERE table_schema='public' AND table_name=%s", (table,))
    return {r[0] for r in cur.fetchall()}


def upsert(cur, table, cols, data, keycol, tenant=True):
    """按 keycol 幂等写入；返回 id"""
    if tenant and "tenant_id" in cols:
        data["tenant_id"] = TENANT
    for fl in ("deleted",):
        if fl in cols and fl not in data:
            data[fl] = 0
    cur.execute(f"SELECT id FROM {table} WHERE {keycol} = %s AND tenant_id = %s LIMIT 1",
                (data[keycol], TENANT))
    found = cur.fetchone()
    if found:
        sets = ", ".join(f"{k} = %s" for k in data)
        cur.execute(f"UPDATE {table} SET {sets} WHERE id = %s", list(data.values()) + [found[0]])
        return found[0]
    if "id" in cols:
        data["id"] = next_id()
    ks = list(data)
    cur.execute(f"INSERT INTO {table} ({','.join(ks)}) VALUES ({','.join(['%s'] * len(ks))})",
                [data[k] for k in ks])
    return data["id"]


async def fetch(client, method, cp):
    r = await client.call(method, {"reportparam": dict(RP), "conditionparam": dict(cp)})
    return (r.get("data") or {}).get("datasource") or []


# ── 商品分类（树 → 平铺，父节点先写） ──
async def sync_category(client, cur, c):
    rows = await fetch(client, "cc.erp.bll.bas.baseinfomanager.getlist",
                       {**CP_BASE, "bastype": "goods"})
    tcols = cols_of(cur, "erp_product_category")
    # ⚠️ 必须按层级从浅到深写：子节点要引用父节点在我们库里的 id
    rows.sort(key=lambda x: (int(x.get("stage") or 0), str(x.get("tnode") or "")))
    idmap = {}
    ok = 0
    for row in rows:
        code = str(row.get("code") or row.get("easycode") or row.get("gid") or "").strip()
        name = str(row.get("fullname") or "").strip()
        if not code or not name:
            continue
        data = {"category_code": code, "category_name": name}
        if "category_level" in tcols:
            data["category_level"] = int(row.get("stage") or 1)
        if "sort_order" in tcols:
            data["sort_order"] = int(row.get("sonno") or 0)
        pid = idmap.get(str(row.get("pnode") or ""))
        if "parent_id" in tcols:
            data["parent_id"] = pid or 0
        try:
            oid = upsert(cur, "erp_product_category", tcols, data, "category_code")
            idmap[str(row.get("tnode") or "")] = oid
            ok += 1
        except Exception as e:
            c.rollback()
            print(f"    ✗ 分类 {name[:20]}: {str(e).splitlines()[0][:90]}")
    c.commit()
    # 把分类 id 回填到商品（现在 erp_product.category 只有名字、没有 id 关联）
    linked = 0
    try:
        cur.execute("""
            UPDATE erp_product p SET category_id = cat.id, category = cat.category_name
            FROM erp_product_category cat
            WHERE p.tenant_id = %s AND cat.tenant_id = %s
              AND cat.category_name = p.category
        """, (TENANT, TENANT))
        linked = cur.rowcount
        c.commit()
    except Exception as e:
        c.rollback()
        print(f"    （回填商品分类失败: {str(e).splitlines()[0][:80]}）")
    return f"分类 {ok}/{len(rows)} 条；回填商品 category_id {linked} 条"


# ── 商品标签 ──
async def sync_tag(client, cur, c):
    rows = await fetch(client, "cc.erp.bll.bas.basgoodstags.getcanusedatalist", {})
    tcols = cols_of(cur, "erp_mall_tag")
    ok = 0
    for row in rows:
        name = str(row.get("fullname") or "").strip()
        if not name:
            continue
        data = {"tag_name": name, "tag_code": str(row.get("gtid") or "")}
        if "sort_order" in tcols:
            data["sort_order"] = int(row.get("weight") or 0)
        if "status" in tcols:
            data["status"] = int(row.get("status") or 1)
        try:
            upsert(cur, "erp_mall_tag", tcols, data, "tag_code")
            ok += 1
        except Exception as e:
            c.rollback()
            print(f"    ✗ 标签 {name}: {str(e).splitlines()[0][:90]}")
    c.commit()
    return f"标签 {ok}/{len(rows)} 条（源侧 fvalue 是位掩码，商品标签关系另算）"


def _parse_default_price(s: str):
    """'餐饮店*1.22' → ('餐饮店', 1.22)"""
    s = (s or "").strip()
    m = re.match(r"^(.*?)\*([0-9.]+)$", s)
    if m:
        try:
            return m.group(1), float(m.group(2))
        except ValueError:
            pass
    return s or "默认价", 1.0


# ── 客户等级 ──
async def sync_grade(client, cur, c):
    rows = await fetch(client, "cc.erp.bll.bas.dealertype.getlist",
                       {**CP_BASE, "bastype": "dealertype"})
    tcols = cols_of(cur, "biz_customer_grade")
    ok = 0
    for i, row in enumerate(rows, 1):
        name = str(row.get("fullname") or "").strip()
        if not name:
            continue
        plan, rate = _parse_default_price(str(row.get("defaultprice") or ""))
        data = {"grade_code": str(row.get("dealertypeid") or ""), "grade_name": name}
        if "grade_level" in tcols:
            data["grade_level"] = i
        if "discount_rate" in tcols:
            data["discount_rate"] = rate
        if "description" in tcols:
            data["description"] = f"{row.get('defaultprice')}（价格类型 {row.get('salepricetype')}）"
        if "status" in tcols:
            data["status"] = 1
        try:
            upsert(cur, "biz_customer_grade", tcols, data, "grade_code")
            ok += 1
        except Exception as e:
            c.rollback()
            print(f"    ✗ 等级 {name}: {str(e).splitlines()[0][:90]}")
    c.commit()
    return f"客户等级 {ok}/{len(rows)} 条"


# ── 价格等级（从客户等级的 salepricetype 去重） ──
async def sync_pricegrade(client, cur, c):
    rows = await fetch(client, "cc.erp.bll.bas.dealertype.getlist",
                       {**CP_BASE, "bastype": "dealertype"})
    plans = {}
    for row in rows:
        ptype = row.get("salepricetype")
        plan, _rate = _parse_default_price(str(row.get("defaultprice") or ""))
        if ptype is not None:
            plans.setdefault(int(ptype), plan)
    tcols = cols_of(cur, "erp_product_grade")
    ok = 0
    for ptype, plan in sorted(plans.items()):
        data = {"grade_code": str(ptype), "grade_name": plan}
        if "grade_level" in tcols:
            data["grade_level"] = ptype
        if "sort_order" in tcols:
            data["sort_order"] = ptype
        if "status" in tcols:
            data["status"] = 1
        try:
            upsert(cur, "erp_product_grade", tcols, data, "grade_code")
            ok += 1
        except Exception as e:
            c.rollback()
            print(f"    ✗ 价格等级 {plan}: {str(e).splitlines()[0][:90]}")
    c.commit()
    return f"价格等级 {ok} 个（{', '.join(f'{p}={n}' for p, n in sorted(plans.items()))}）"


# ── 客户等级 ↔ 价格等级 关联 ──
async def sync_gradeprice(client, cur, c):
    rows = await fetch(client, "cc.erp.bll.bas.dealertype.getlist",
                       {**CP_BASE, "bastype": "dealertype"})
    tcols = cols_of(cur, "erp_customer_grade_price")
    ok = 0
    for row in rows:
        name = str(row.get("fullname") or "").strip()
        raw = str(row.get("defaultprice") or "")
        plan, rate = _parse_default_price(raw)
        cur.execute("SELECT id FROM biz_customer_grade WHERE grade_code = %s AND tenant_id = %s LIMIT 1",
                    (str(row.get("dealertypeid") or ""), TENANT))
        g = cur.fetchone()
        if not g or not name:
            continue
        data = {
            "grade_id": g[0], "grade_name": name,
            "base_price_type": plan, "calc_operator": "*", "calc_value": rate,
            "price_rule": raw, "status": 1,
        }
        try:
            cur.execute("""SELECT id FROM erp_customer_grade_price
                           WHERE tenant_id = %s AND grade_id = %s AND base_price_type = %s LIMIT 1""",
                        (TENANT, g[0], plan))
            found = cur.fetchone()
            if found:
                sets = ", ".join(f"{k} = %s" for k in data)
                cur.execute(f"UPDATE erp_customer_grade_price SET {sets} WHERE id = %s",
                            list(data.values()) + [found[0]])
            else:
                data2 = dict(data)
                if "id" in tcols:
                    data2["id"] = next_id()
                if "tenant_id" in tcols:
                    data2["tenant_id"] = TENANT
                ks = list(data2)
                cur.execute(f"INSERT INTO erp_customer_grade_price ({','.join(ks)}) "
                            f"VALUES ({','.join(['%s'] * len(ks))})", [data2[k] for k in ks])
            ok += 1
        except Exception as e:
            c.rollback()
            print(f"    ✗ 关联 {name}: {str(e).splitlines()[0][:90]}")
    c.commit()
    return f"客户等级↔价格关联 {ok}/{len(rows)} 条"


HANDLERS = {
    "category": sync_category,
    "tag": sync_tag,
    "grade": sync_grade,
    "pricegrade": sync_pricegrade,
    "gradeprice": sync_gradeprice,
}


async def main() -> None:
    kinds = sys.argv[1:] or list(HANDLERS)
    auth = QLAuthManager(username=cred("ql361", "username", "QL361_USER"),
                         password=cred("ql361", "password", "QL361_PWD"), timeout=30.0)
    await auth.login()
    client = QLAPIClient(auth)
    c = conn(); cur = c.cursor()
    for kind in kinds:
        fn = HANDLERS.get(kind)
        if not fn:
            print(f"未知 kind: {kind}"); continue
        try:
            msg = await fn(client, cur, c)
            print(f"  {kind:12} {msg}")
        except Exception as e:
            c.rollback()
            print(f"  {kind:12} ❌ {str(e).splitlines()[0][:130]}")
    cur.close(); c.close()
    await auth.close()


if __name__ == "__main__":
    asyncio.run(main())
