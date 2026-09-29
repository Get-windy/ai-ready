#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
把单据上的往来单位外键（customer_id / supplier_id）重新指回 `biz_party`。

**为什么需要它（2026-09-29 实测）**：
同步引擎的 NameResolver 原先把「客户」解析到 `crm_customer`、「供应商」解析到 `erp_supplier`，
而 ERP 全链路（客户下拉 `/erp/md/customer/list`、客户档案、信用额度、价格跟踪、报表按客户分组）
一律以 `biz_party` 为准 ⇒ 同步进来的单据外键全部悬空：

    erp_sale_outbound.customer_id  45220 行，只有 32 行指向 biz_party（45185 行指向 crm_customer）
    erp_purchase_inbound.supplier_id 40 行，0 行指向 biz_party（erp_supplier 已在 V11.544.0 被 DROP）
    ...

前端加「名称快照兜底」只能让详情页**显示**出名字，外键依然是错的
（信用额度查不到、价格跟踪对不上、按客户统计全丢）。本脚本按**名称**把外键改回正确档案。

默认 **dry-run（只统计不改）**；确认数字后再加 `--apply`。
回滚用的原值快照写在 `tools/out/party-fk-backup-<时间>.json`。

用法：
    python tools/fix-sync-party-fk.py              # 只看会改多少行
    python tools/fix-sync-party-fk.py --apply      # 真的改
"""
import argparse
import json
import os
import sys
from datetime import datetime

import psycopg2

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# (表, 外键列, 单据自带的名称快照列, biz_party.party_type)
TARGETS = [
    # ── 客户（party_type=1）──
    ("erp_sale_order", "customer_id", "customer_name", 1),
    ("erp_sale_outbound", "customer_id", "customer_name", 1),
    ("erp_sale_pre_order", "customer_id", "customer_name", 1),
    ("erp_sale_return", "customer_id", "customer_name", 1),
    ("erp_sale_exchange", "customer_id", "customer_name", 1),
    ("erp_retail_order", "customer_id", "customer_name", 1),
    ("erp_receipt", "customer_id", "customer_name", 1),
    ("erp_pre_receipt", "customer_id", "customer_name", 1),
    ("finance_receivable", "customer_id", "customer_name", 1),
    ("erp_customer_product_price", "customer_id", None, 1),
    # ── 供应商（party_type=2）──
    ("erp_purchase_order", "supplier_id", "supplier_name", 2),
    ("erp_purchase_inbound", "supplier_id", "supplier_name", 2),
    ("erp_purchase_return", "supplier_id", "supplier_name", 2),
    ("erp_payment", "supplier_id", "supplier_name", 2),
    ("erp_pre_payment", "supplier_id", "supplier_name", 2),
    ("finance_payable", "supplier_id", "supplier_name", 2),
]

# 名称快照为空时，还能从这些「旧档案表」按 id 取到名称（表还在才用）
LEGACY_NAME_SOURCE = {
    1: ("crm_customer", "customer_name"),
}


def q(cur, sql, params=None):
    cur.execute(sql, params or ())
    return cur.fetchall()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apply", action="store_true", help="真的执行 UPDATE（默认只统计）")
    ap.add_argument("--create-missing", action="store_true",
                    help="名称在 biz_party 里完全没有对应档案时，顺手建档（默认不改档案）")
    args = ap.parse_args()

    conn = psycopg2.connect(DSN)
    conn.autocommit = False
    cur = conn.cursor()
    backup = []
    total_upd = 0
    total_left = 0

    print(f"{'表.列':<42}{'悬空':>8}{'可按名回指':>12}{'仍悬空':>8}")
    print("-" * 72)

    for table, fk, name_col, ptype in TARGETS:
        cols = {r[0] for r in q(cur, """select column_name from information_schema.columns
                                       where table_schema='public' and table_name=%s""", (table,))}
        if fk not in cols:
            print(f"{table}.{fk:<30} 列不存在，跳过")
            continue
        cur.execute("""select data_type from information_schema.columns
                       where table_schema='public' and table_name=%s and column_name=%s""",
                    (table, fk))
        fk_type = cur.fetchone()[0]
        # varchar 外键（finance_receivable.customer_id 实测就是 varchar）要显式转文本
        cast = "" if fk_type in ("bigint", "integer") else "::text"

        dangling = f"""x."{fk}" is not null and x."{fk}"::text <> ''
                       and not exists (select 1 from biz_party q where q.id::text = x."{fk}"::text)"""
        n_dangling = q(cur, f'select count(*) from "{table}" x where {dangling}')[0][0]
        if not n_dangling:
            continue

        # 名称来源：① 单据自带快照列 ② 旧档案表（crm_customer 等）按 id 反查（相关子查询，
        #    这样同一份 where 能同时用在 select 与 update ... from 里）
        if name_col and name_col in cols:
            name_expr = f'x."{name_col}"'
        elif ptype in LEGACY_NAME_SOURCE:
            lt, ln = LEGACY_NAME_SOURCE[ptype]
            name_expr = f'(select l.{ln} from {lt} l where l.id::text = x."{fk}"::text)'
        else:
            print(f"{table}.{fk:<30} 无名称来源，跳过（悬空 {n_dangling}）")
            total_left += n_dangling
            continue

        where = (f'{dangling} and {name_expr} is not null and {name_expr} <> \'\' '
                 f'and p.party_name = {name_expr} and p.tenant_id = x.tenant_id '
                 f'and p.party_type = {ptype} and p.deleted = 0')
        # ⚠️ **同名多档案时不许自动选**：误并/误指是不可逆的串账损伤。
        #    只回指「唯一命中」的行，歧义的单独列出来人工处理。
        cur.execute(f"""select count(*) filter (where n = 1) as uniq,
                              count(*) filter (where n > 1) as amb
                       from (select x.id, count(distinct p.id) as n
                             from "{table}" x, biz_party p where {where}
                             group by x.id) s""")
        n_fix, n_amb = cur.fetchone()
        n_left = n_dangling - n_fix - n_amb

        print(f"{table}.{fk:<30}{n_dangling:>8}{n_fix:>12}{n_left:>8}"
              + (f"   （同名歧义 {n_amb}）" if n_amb else ""))
        total_upd += n_fix
        total_left += n_left + n_amb

        if args.apply and n_fix:
            cur.execute(f"""select x.id, x."{fk}"::text, min(p.id)::text
                            from "{table}" x, biz_party p where {where}
                            group by x.id, x."{fk}" having count(distinct p.id) = 1""")
            rows = cur.fetchall()
            backup.append({"table": table, "column": fk,
                           "rows": [{"id": r[0], "old": r[1]} for r in rows]})
            cur.execute(f'update "{table}" x set "{fk}" = p.id{cast} '
                        f'from biz_party p where x.id = any(%s) and {where}',
                        ([r[0] for r in rows],))
            print(f"{'':<42}→ 已更新 {cur.rowcount} 行")

    print("-" * 72)
    print(f"合计可回指 {total_upd} 行；回指后仍悬空 {total_left} 行")

    if args.apply and backup:
        os.makedirs(os.path.join(REPO, "tools", "out"), exist_ok=True)
        path = os.path.join(REPO, "tools", "out",
                            f"party-fk-backup-{datetime.now():%Y%m%d-%H%M%S}.json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump(backup, f, ensure_ascii=False)
        conn.commit()
        print(f"回滚快照：{path}")
    else:
        conn.rollback()
        if not args.apply:
            print("（dry-run，未改任何数据；确认后加 --apply）")

    cur.close()
    conn.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
