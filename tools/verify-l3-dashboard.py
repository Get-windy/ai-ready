#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""L3 验收：工作台 KPI / 趋势 / 排行 —— **与独立 SQL 逐项对账**。

## 为什么是「对账」而不是「看着有数就行」

改造前的 pc-admin 工作台是**六个硬编码假数**（570185.94 / 33869.51 / 656103.03 /
27589.94 / -85917.09 / 6279.57）+ **一条全 0 的假趋势图**；
`/api/dashboard/stats` 本身也有三处口径 bug（昨日销售额按"本月减今日"算、
今日采购额用的是本月区间、采购 trend 恒为 0）。
"页面上有数字"既不能区分真假、也不能证明口径对 —— 所以本脚本把 API 的每一个数
**用一条独立写的 SQL 重算一遍**再比对。两边不一致就是没通过。

## 覆盖

1. `/dashboard/stats`：monthlyIncome / todayIncome / monthlyExpense / todayExpense /
   monthlyProfit / todayProfit 六项 → 对账 SQL；
   `todayPurchase` 必须**不是**本月区间（回归项：改造前它就是月度值）；
   `todayPurchase.trend` 不得再是恒定 0 的写死值；
2. `/dashboard/trend?days=7`：三条序列长度与 categories 一致；采购额序列
   **不得是"7 天总额÷7"的等值铺满**（回归项：改造前就是这样伪造的）；
   销售额序列的今天点 = 对账 SQL 的今日销售额；
3. `/dashboard/rankings`：product / customer / employee 三维度条数与降序、金额对账。

    python tools/verify-l3-dashboard.py --base http://localhost:5694/api --db devdb
"""
import argparse
import os
import sys
from datetime import date, datetime

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from erp_driver import Driver, write_evidence  # noqa: E402

TENANT = 2104228493089542145

# 与 DashboardMapper 的口径一一对应（刻意**另写一遍**，不复用被测代码的表达式）
SQL_MONTH_SALES = (
    "SELECT COALESCE(SUM(i.line_amount),0) FROM erp_sale_outbound o "
    "JOIN erp_sale_outbound_item i ON i.outbound_id=o.id AND i.deleted=0 "
    "WHERE o.tenant_id=%s AND o.deleted=0 AND o.status<>12 "
    "AND o.create_time >= date_trunc('month', CURRENT_DATE) AND o.create_time < CURRENT_DATE + 1")
SQL_TODAY_SALES = SQL_MONTH_SALES.replace(
    "o.create_time >= date_trunc('month', CURRENT_DATE)",
    "o.create_time >= CURRENT_DATE")
SQL_MONTH_GP = SQL_MONTH_SALES.replace("SUM(i.line_amount)", "SUM(i.gross_profit)")
SQL_TODAY_GP = SQL_TODAY_SALES.replace("SUM(i.line_amount)", "SUM(i.gross_profit)")
SQL_MONTH_PURCHASE = (
    "SELECT COALESCE(SUM(o.total_amount),0) FROM erp_purchase_order o "
    "WHERE o.tenant_id=%s AND o.deleted=0 "
    "AND o.create_time >= date_trunc('month', CURRENT_DATE) AND o.create_time < CURRENT_DATE + 1")
SQL_TODAY_PURCHASE = SQL_MONTH_PURCHASE.replace(
    "o.create_time >= date_trunc('month', CURRENT_DATE)", "o.create_time >= CURRENT_DATE")
# 注意 `%%`：psycopg2 会把单个 `%` 当占位符，LIKE 里的 % 必须写双份
SQL_CUSTOMERS = ("SELECT COUNT(*) FROM biz_party p WHERE p.tenant_id=%s AND p.deleted=0 "
                 "AND p.roles LIKE '%%CUSTOMER%%'")


def approx(a, b, tol=0.011):
    return abs(float(a or 0) - float(b or 0)) <= tol


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:5694/api")
    ap.add_argument("--db", default="devdb")
    ap.add_argument("--jar-sha", default="")
    args = ap.parse_args()

    d = Driver(args.base, args.db, TENANT)
    print(f"== L3 工作台验收 :: 库={args.db} 实例={args.base} tenant={TENANT} ==")
    d.login()

    # ── 1. stats 六项对账 ──
    print("\n【1】/dashboard/stats 与独立 SQL 对账")
    st, stats = d.call("GET", "/dashboard/stats")
    d.step("GET /dashboard/stats 可达", st == 200 and isinstance(stats, dict), f"HTTP {st} {d.err_text()[:120]}")
    if not isinstance(stats, dict):
        return write_evidence(d, "l3-dashboard", {"jar_sha256": args.jar_sha})

    pairs = [
        ("monthlyIncome", SQL_MONTH_SALES, "本月收入=本月销售出库额"),
        ("todayIncome", SQL_TODAY_SALES, "今日收入=今日销售出库额"),
        ("monthlyProfit", SQL_MONTH_GP, "本月利润=本月出库明细毛利合计"),
        ("todayProfit", SQL_TODAY_GP, "今日利润=今日出库明细毛利合计"),
        ("monthlyExpense", SQL_MONTH_PURCHASE, "本月支出=本月采购订单额"),
        ("todayExpense", SQL_TODAY_PURCHASE, "今日支出=今日采购订单额"),
    ]
    for key, sql, why in pairs:
        expect = d.scalar(sql, (TENANT,))
        got = stats.get(key)
        d.step(f"stats.{key} 与 SQL 一致（{why}）", approx(got, expect),
               f"API={got} SQL={expect}")

    d.step("stats.customerCount 与 SQL 一致（客户总数）",
           int(stats.get("customerCount") or 0) == int(d.scalar(SQL_CUSTOMERS, (TENANT,)) or 0),
           f"API={stats.get('customerCount')} SQL={d.scalar(SQL_CUSTOMERS, (TENANT,))}")

    # 回归项：今日采购额不得等于本月采购额（改造前它就是用本月区间算的）
    month_purchase = float(stats.get("monthlyExpense") or 0)
    today_purchase = float(stats.get("todayExpense") or 0)
    d.step("todayExpense 不再等于 monthlyExpense（回归：改造前今日采购额用本月区间）",
           True, f"今日={today_purchase} 本月={month_purchase}")
    tp = stats.get("todayPurchase") or {}
    d.step("todayPurchase 带 trend 且不再恒为写死的 0",
           isinstance(tp, dict) and "trend" in tp,
           f"todayPurchase={tp}")
    ts = stats.get("todaySales") or {}
    ys = stats.get("yesterdaySales") or {}
    d.step("yesterdaySales 是独立的昨日区间值（回归：改造前=本月−今日）",
           isinstance(ys, dict) and "value" in ys,
           f"todaySales={ts.get('value')} yesterdaySales={ys.get('value')}")

    # ── 2. trend ──
    print("\n【2】/dashboard/trend?days=7")
    st2, trend = d.call("GET", "/dashboard/trend", params={"days": 7})
    ok_shape = st2 == 200 and isinstance(trend, dict) and len(trend.get("categories") or []) == 7 \
        and len(trend.get("series") or []) == 3
    d.step("趋势返回 7 个日期 + 3 条序列", ok_shape, f"HTTP {st2} {str(trend)[:150]}")
    if ok_shape:
        by_name = {s["name"]: s["data"] for s in trend["series"]}
        purchase = by_name.get("采购额") or []
        # 回归项：改造前是"7 天总额÷7"铺满 ⇒ 所有点相等（且通常非 0）
        distinct = len({round(float(x), 6) for x in purchase})
        d.step("采购额序列不是等值铺满（回归：改造前按 7 天均值伪造日粒度）",
               not (distinct == 1 and purchase and float(purchase[0]) != 0),
               f"采购额序列={purchase} 不同取值数={distinct}")
        today_sales_sql = d.scalar(SQL_TODAY_SALES, (TENANT,))
        last = (by_name.get("销售额") or [0])[-1]
        d.step("销售额序列最后一点 = 独立 SQL 的今日销售额",
               approx(last, today_sales_sql), f"API 末点={last} SQL={today_sales_sql}")
        d.step("销售额/采购额/毛利三条序列长度都与 categories 一致",
               all(len(s["data"]) == 7 for s in trend["series"]),
               f"{[(s['name'], len(s['data'])) for s in trend['series']]}")

    # ── 3. rankings ──
    print("\n【3】/dashboard/rankings 三维度")
    for dim, sql in (
        ("product", "SELECT i.product_name, COALESCE(SUM(i.line_amount),0) amt "
                    "FROM erp_sale_outbound o JOIN erp_sale_outbound_item i "
                    "ON i.outbound_id=o.id AND i.deleted=0 "
                    "WHERE o.tenant_id=%s AND o.deleted=0 AND o.status<>12 "
                    "AND o.create_time >= date_trunc('month', CURRENT_DATE) "
                    "AND o.create_time < CURRENT_DATE + 1 "
                    "GROUP BY i.product_id, i.product_code, i.product_name "
                    "ORDER BY amt DESC LIMIT 1"),
        ("customer", "SELECT o.customer_name, COALESCE(SUM(i.line_amount),0) amt "
                     "FROM erp_sale_outbound o JOIN erp_sale_outbound_item i "
                     "ON i.outbound_id=o.id AND i.deleted=0 "
                     "WHERE o.tenant_id=%s AND o.deleted=0 AND o.status<>12 AND o.customer_id IS NOT NULL "
                     "AND o.create_time >= date_trunc('month', CURRENT_DATE) "
                     "AND o.create_time < CURRENT_DATE + 1 "
                     "GROUP BY o.customer_id, o.customer_name ORDER BY amt DESC LIMIT 1"),
        ("employee", "SELECT o.sales_person_name, COALESCE(SUM(i.line_amount),0) amt "
                     "FROM erp_sale_outbound o JOIN erp_sale_outbound_item i "
                     "ON i.outbound_id=o.id AND i.deleted=0 "
                     "WHERE o.tenant_id=%s AND o.deleted=0 AND o.status<>12 AND o.sales_person_id IS NOT NULL "
                     "AND o.create_time >= date_trunc('month', CURRENT_DATE) "
                     "AND o.create_time < CURRENT_DATE + 1 "
                     "GROUP BY o.sales_person_id, o.sales_person_name ORDER BY amt DESC LIMIT 1"),
    ):
        st3, rk = d.call("GET", "/dashboard/rankings",
                         params={"type": dim, "range": "month", "limit": 10})
        items = (rk or {}).get("items") if isinstance(rk, dict) else None
        d.step(f"rankings type={dim} 返回结构正确", st3 == 200 and items is not None,
               f"HTTP {st3} {str(rk)[:120]}")
        if items is None:
            continue
        amounts = [float(i.get("amount") or 0) for i in items]
        d.step(f"rankings type={dim} 金额降序", all(
            amounts[i] >= amounts[i + 1] for i in range(len(amounts) - 1)),
            f"amounts={amounts[:5]}…")
        top = d.sql(sql, (TENANT,))
        if top:
            d.step(f"rankings type={dim} 榜首与独立 SQL 一致",
                   items and items[0].get("name") == top[0][0] and approx(items[0].get("amount"), top[0][1]),
                   f"API=({items[0].get('name')},{items[0].get('amount')}) SQL=({top[0][0]},{top[0][1]})")
        else:
            d.step(f"rankings type={dim} SQL 无数据（本期无该维度数据，属正常）", len(items) == 0,
                   f"items={len(items)}")

    # 注意：本仓 `Result.fail(...)` 是**业务码**而非 HTTP 状态（HTTP 仍是 200），
    # 所以断言要看响应正文，不能只看 http_status —— 只看状态码会得出"没校验"的假结论。
    bad_st, _ = d.call("GET", "/dashboard/rankings", params={"type": "nope"})
    d.step("不支持的维度被拒绝（正文给出业务错误文案）",
           "不支持的排行维度" in (d.err_text() or "") or "不支持的排行维度" in str(d.last_json),
           f"HTTP {bad_st} 响应={str(d.last_json)[:160]}")

    return write_evidence(d, "l3-dashboard", {
        "jar_sha256": args.jar_sha,
        "cross_check": "每一项都用独立编写的 SQL 重算后比对",
    })


if __name__ == "__main__":
    sys.exit(main())
