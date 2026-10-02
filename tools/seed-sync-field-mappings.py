#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""把同步引擎里**代码形式**的字段映射导出到 `sync_field_mapping` 表。

背景：「设置 → 外链同步 → 字段映射」页读的是 `sync_field_mapping`，
按 `source_config_id + bill_type` 过滤。但映射规则一直只写在同步引擎的
Python 代码里（`ql361_mapping.py` 的 COMMON_HEADER_FIELDS / DETAIL_FIELD_MAPPINGS、
`master_sync.py` 的 TARGETS），从没导出过 —— 所以该租户的表里 0 行，页面空白。

本脚本把两边都导出：
  · **单据类**：31 种 bill_type，各含「表头（通用 58 + 该类型专属覆盖）」与「明细（通用 56）」
  · **资料类**：9 种（客户/供应商/物流/商品/品牌/单位/区域/仓库/银行账户），
    在代码里走的是独立入口（`master_*`，不是 getdatalist），
    这里用 `master:<kind>` 作为伪 bill_type 存放，便于将来前端分组展示。

幂等：先删本配置的全部旧记录再插（重复跑不会翻倍）。

用法：
    python tools/seed-sync-field-mappings.py            # 写入
    python tools/seed-sync-field-mappings.py --dry      # 只预览数量
"""
from __future__ import annotations

import io
import sys
from pathlib import Path

import psycopg2

from field_labels import cn_source, cn_target

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

TENANT = "2104228493089542145"
CONFIG_ID = 2104228493900000001
DB = dict(host="localhost", port=5432, user="devuser", password="devuser123", dbname="devdb")

# ★ 映射是**同步平台级**的（用户 2026-09-29）：「所有租户都可以通用，只是 a 租户同步过来的
#   就同步到自己的租户内」。所以这里灌的是**通用记录**：tenant_id=0 + source_config_id=NULL，
#   引擎按 (source_type, bill_type) 读它 —— 改一处，全部租户生效。
#   同步过来的**数据**仍按租户隔离（写入时盖各自的 tenant_id）；
#   **登录账号**属于各租户的 sync_data_source。
GLOBAL_TENANT = 0
# 表里 source_config_id 是 NOT NULL，所以用**约定值 0**表示"该同步平台通用"（不挂任何租户配置）。
GLOBAL_CONFIG_ID = 0


# 候选列一个都不在目标表里时的告警落点（种子跑完统一打印）。
# 这类规则在同步落库时会被 `_filter_by_columns` 按目标表列**静默裁掉** —— 必须显式暴露，
# 否则表现是「同步日志显示成功、但某字段永远是空的」，极难定位：
# 2026-09-30 费用单 `doc_date` 全空（列表页按日期筛一条看不到）就是这么来的。
_MISSES: list = []


def _pick(targets, cols, ctx: str = "", src: str = ""):
    """
    从候选目标列里挑出**该表真实存在**的那个。

    ⚠️ 不能直接取 `targets[0]`：`billcode` 的候选有 17 个（outbound_no / order_no /
    inbound_no …），取第一个会让「604 销售订单」显示成映射到 `outbound_no`。
    同步时真正的落点是由 `_filter_by_columns` 按目标表实际列裁剪出来的，
    页面要准确必须用同一套口径。
    """
    for t in targets:
        if t in cols:
            return t
    # 一个都不匹配：要么候选漏了该表的列名，要么该表根本没有这一列的业务含义。
    # 记下来并保留首个，让页面/日志能看出「这条映射配不到表」；带上源字段，
    # 后面的报告才能判出"落空的到底是不是核心业务字段"。
    _MISSES.append((ctx, targets[0], tuple(targets[:6]), src))
    return targets[0]


def collect_bill_mappings():
    """单据类：{bill_type: [(源字段, 目标字段, 转换, 是否明细), ...]}"""
    from adapters.mapping.ql361_mapping import (
        BILL_TYPE_TABLE_MAPPING, COMMON_HEADER_FIELDS, DETAIL_FIELD_MAPPINGS,
        BILL_TYPE_HEADER_OVERRIDES,
    )
    # 目标表列（按目标表裁剪候选，与同步侧 _filter_by_columns 同口径）
    conn = psycopg2.connect(**DB)
    cur = conn.cursor()
    cols_of = {}
    cur.execute("SELECT table_name, column_name FROM information_schema.columns WHERE table_schema='public'")
    for t, c in cur.fetchall():
        cols_of.setdefault(t, set()).add(c)
    cur.close()
    conn.close()

    out = {}
    for bt, tables in BILL_TYPE_TABLE_MAPPING.items():
        main_cols = cols_of.get(tables[0], set())
        detail_cols = cols_of.get(tables[1], set()) if len(tables) > 1 else set()
        # ⚠️ 专属声明**覆盖**通用声明（dict 后写覆盖前写）。
        #    不能简写成"按顺序去重保留首个" —— 那样 `billcode` 会保留通用的
        #    `outbound_no`，把 604/612/504 专属声明的 `order_no` 挡掉，
        #    页面上就显示成"销售订单的单据号映射到出库单号"。
        merged = {}
        for src, targets, conv in COMMON_HEADER_FIELDS:
            if targets:
                merged[src] = (targets, conv)
        # 专属声明**覆盖**通用声明。空列表 = **显式删除**（该表的这个源字段没有可落的目标列），
        # 必须让它覆盖掉 —— 早先这里写的是 `if targets:`，空列表被跳过 ⇒ 通用规则照旧生效、
        # 值被 _filter_by_columns 静默裁掉，还会刷一串"目标列不存在"的告警（2026-09-30 实测 903）。
        for src, targets, conv in BILL_TYPE_HEADER_OVERRIDES.get(bt, []):
            merged[src] = (targets or [], conv)
        # 表头与明细同一口径：候选一个都不在目标表里的行**不导出**（导出了也不会落库，
        # 运行时按 `_filter_by_columns` 裁剪，只留下"看着有、实际永远不生效"的规则 + 每次同步刷一遍告警）。
        # 2026-09-30 实测的样本：807 预收款表头映射出 total_amount_with_tax / settled_amount /
        # settlement_method / settle_status / salesman_name / source_bill_no 六处，
        # 在 erp_pre_receipt 上都不存在。
        rows = []
        for _src, (_tg, _cv) in merged.items():
            if not _tg:
                continue
            _picked = _pick(_tg, main_cols, f"{bt} 表头", _src)
            if _picked not in main_cols:
                continue
            rows.append((_src, _picked, _cv or "direct", False))
        # 明细：与表头同一套口径 —— 专属规则**覆盖**通用，且只导出**真正能落库**的规则。
        #
        # 为什么要覆盖：707 成本调价 / 709 抽盘的核心列名（current_quantity / old_cost /
        # check_quantity / diff_amount…）与通用商品行完全不同，通用候选一个都配不上该表；
        # 不覆盖就会出现「同一条源字段两行规则」，其中通用那行指向不存在的列。
        #
        # 为什么要跳过落空的行：导出了也不会落库（运行时 `_filter_by_columns` 按目标表列裁剪），
        # 只会在「字段映射」页显示成一条看着有、实际永远不生效的规则，
        # 并让每次同步都刷一遍"目标列不存在"的告警 —— 真正的问题反被淹掉。
        # 落空的规则仍会进 `_MISSES`，由下面的报告列出来（那是"该补候选"的信号）。
        merged_detail = {}
        for src, targets, conv in DETAIL_FIELD_MAPPINGS.get("*", []):
            if targets:
                merged_detail[src] = (targets, conv)
        for src, targets, conv in DETAIL_FIELD_MAPPINGS.get(bt, []):
            if targets:
                merged_detail[src] = (targets, conv)
        for src, (targets, conv) in merged_detail.items():
            picked = _pick(targets, detail_cols, f"{bt} 明细", src)
            if picked not in detail_cols:
                continue
            rows.append((src, picked, conv or "direct", True))
        out[bt] = rows
    return out


def collect_master_mappings():
    """
    资料类：{kind: (目标表, 幂等键, [(源字段, 目标列), ...])}

    `TARGETS` 里只有 9 个 kind（goods/customer/supplier/logistics/store/account/
    brand/unit/region）—— 它们是"批量 upsert 型"、映射写在数据里。
    其余 16 个 kind 走**自定义函数**（`_sync_category` / `_sync_subject` / …），
    映射写在函数体里，`TARGETS` 里没有。

    这里把自定义那批的映射**照代码补登**（`MASTER_EXTRA_MAPS`），否则「字段映射」页
    里看不到资料类的绝大多数项。**改动这些函数时记得同步这里**。
    """
    from core.master_sync import TARGETS
    merged = dict(TARGETS)
    for kind, (table, key, pairs) in MASTER_EXTRA_MAPS.items():
        merged.setdefault(kind, (table, key, pairs))
    return merged


# ── 自定义同步函数的字段映射（对照 core/master_sync.py 的 _sync_* 函数维护）──
# 格式同 TARGETS：(目标表, 幂等键, [(源字段, 目标列), ...])
# 源字段取自各函数里的 `x.get("...")`；标 `?` 的是写在函数里、字段名随分支变化、
# 需要人工核对才能定死的（先留着占位，别当成准确值）。
MASTER_EXTRA_MAPS = {
    "category": ("erp_product_category", "category_code", [
        ("code", "category_code"), ("fullname", "category_name"),
        ("stage", "category_level"), ("pnode", "parent_id"), ("sonno", "sort_order"),
    ]),
    "tag": ("erp_mall_tag", "tag_code", [
        ("fullname", "tag_name"), ("gtid", "tag_code"), ("weight", "sort_order"),
    ]),
    "barcode": ("erp_product_barcode", "barcode", [
        ("gcode", "product_code"), ("barcode", "barcode"),
        ("ufullname", "unit_name"), ("isdefault", "is_default"),
    ]),
    "productunit": ("erp_product_unit", "product_id", [
        ("uid", "unit_id"), ("uname", "unit_name"), ("urate", "conversion_rate"),
        ("unitbarcode", "barcode"), ("urtailprice", "retail_price"),
        ("upurchaseprice", "preset_purchase_price"), ("uminsaleprice", "min_sale_price"),
    ]),
    "productprice": ("erp_product_grade_price", "product_id", [
        ("code", "product_code"), ("presaleprice", "base_price"),
        ("grade", "grade_code"), ("presaleprice1", "grade_price"),
        ("discount", "discount_rate"),
    ]),
    "grade": ("biz_customer_grade", "grade_code", [
        ("fullname", "grade_name"), ("dealertypeid", "grade_code"),
        ("defaultprice", "discount_rate"),
    ]),
    "pricegrade": ("erp_product_grade", "grade_code", [
        ("dealertypeid", "grade_code"), ("fullname", "grade_name"),
        ("stage", "grade_level"), ("sonno", "sort_order"),
    ]),
    "gradeprice": ("erp_customer_grade_price", "grade_code", [
        ("grade_name", "grade_name"), ("price_rule", "price_rule"),
        ("calc_operator", "calc_operator"), ("calc_value", "calc_value"),
    ]),
    "pricerule": ("erp_customer_grade_price", "price_rule", [
        ("product_code", "product_code"), ("product_name", "product_name"),
        ("grade_name", "grade_name"), ("price_rule", "price_rule"),
        ("calc_operator", "calc_operator"), ("calc_value", "calc_value"),
        ("base_price_type", "base_price_type"), ("is_active", "is_active"),
    ]),
    "partygrade": ("biz_party_grade_relation", "party_id", [
        ("code", "party_code"), ("dealertypeid", "grade_code"),
        ("dealertypefullname", "grade_name"),
    ]),
    "partybalance": ("biz_party", "party_code", [
        ("code", "party_code"), ("fullname", "party_name"),
        ("前期(借)", "opening_receivable"), ("本期(借)", "current_debt"),
    ]),
    "acctbalance": ("finance_account", "easy_code", [
        ("easycode", "easy_code"), ("fullname", "account_name"),
        ("balance", "balance"),
    ]),
    "subject": ("finance_account_subject", "subject_code", [
        ("code", "subject_code"), ("fullname", "subject_name"),
        ("stage", "level"), ("pnode", "parent_id"), ("jd", "direction"),
        ("isparent", "is_leaf"), ("easycode", "mnemonic_code"),
        ("subject_type", "subject_type"),
    ]),
    "acctperiod": ("fin_accounting_period", "period_code", [
        ("year", "period_year"), ("monthvalue", "period_month"),
        ("month", "period_code"), ("begindate", "start_date"), ("enddate", "end_date"),
    ]),
    "stock": ("erp_stock", "product_code", [
        ("gcode", "product_code"), ("gfullname", "product_name"),
        ("sid", "warehouse_id"), ("sname", "warehouse_name"),
        ("qty", "quantity"), ("realqty", "available_quantity"),
        ("price", "unit_price"),
    ]),
    "contact": ("biz_party_contact", "contact_name", [
        ("c_dutyofficer", "contact_name"), ("c_tel", "mobile"),
        ("c_region", "region"), ("c_address", "detail_address"),
        ("c_weixin", "wechat"), ("c_qq", "qq"),
    ]),
}


def main():
    dry = "--dry" in sys.argv
    conn = psycopg2.connect(**DB)
    cur = conn.cursor()

    bills = collect_bill_mappings()
    masters = collect_master_mappings()

    rows = []      # (bill_type, source_field, target_field, transform, sort, source_label, target_label)
    for bt, items in sorted(bills.items()):
        for i, (src, tgt, conv, is_detail) in enumerate(items):
            # source_label 用中文名（页面上一眼看懂）；`明细.` 前缀仍用于区分行级字段，
            # 所以写成「明细.<中文名>」，解析端只判断前缀。
            cn = cn_source(src)
            label = f"明细.{cn}" if is_detail else cn
            rows.append((bt, src, tgt, conv, i, label, cn_target(tgt)))
    for kind, (tbl, key, pairs) in sorted(masters.items()):
        for i, pair in enumerate(pairs):
            src, tgt = pair[0], pair[1]
            rows.append((f"master:{kind}", src, tgt, "direct", i, cn_source(src), cn_target(tgt)))

    print(f"单据类 {len(bills)} 种 / 资料类 {len(masters)} 种 ⇒ 合计 {len(rows)} 条字段映射")
    for bt, items in sorted(bills.items()):
        n_detail = sum(1 for x in items if x[3])
        print(f"   {bt:6} 表头{len(items) - n_detail:3} + 明细{n_detail:3}")
    for kind, (tbl, key, pairs) in sorted(masters.items()):
        print(f"   master:{kind:12} → {tbl:22} {len(pairs)} 个字段")

    # ⚠️ 候选列一个都配不到目标表的规则：同步落库时会被 `_filter_by_columns` 静默裁掉，
    #    症状是「同步日志显示成功、但字段永远为空」——必须显式报出来，不能悄悄过去。
    #    重点看 `<类型> 表头` 里有没有**日期列**：那会让列表页按日期筛时一条都查不到。
    if _MISSES:
        # 分三类看：
        #   · **日期/时间列** 配不到表 —— 列表页按日期筛时一条都查不到，高危；
        #   · **核心业务字段**（商品标识/数量/价格/金额）配不到表 —— 整段业务值丢失、
        #     明细行只剩商品名，同样高危。**不能**按"通用规则对该表不适用"打发：
        #     2026-09-30 实测 707 成本调价、709 抽盘的 qty/price/totalmoney 全部落空。
        #   · 其余（赠品标记/积分/包装/入库专用列……）确属"通用规则套到该表本就不适用"，可忽略。
        CORE_MISS_SOURCES = {
            "gcode", "gfullname", "barcode", "qty", "mqty", "price", "mprice", "taxedprice",
            "totalmoney", "taxedmoney", "taxmoney", "costmoney", "costprice",
            "acode", "afullname",
        }
        date_miss = [m for m in _MISSES if "date" in m[1] or "time" in m[1]]
        core_miss = [m for m in _MISSES
                     if m not in date_miss and m[3] in CORE_MISS_SOURCES]
        print(f"\n⚠️ 目标列配不到目标表：{len(_MISSES)} 条"
              f"（去重后 {len({(c, f) for c, f, *_ in _MISSES})} 处）")
        if date_miss:
            print(f"   🔴 {len(date_miss)} 条是**日期列** —— 会让列表页按日期筛时一条都查不到：")
            for ctx, fallback, cands, _src in date_miss:
                print(f"      [{ctx}] 源字段退化为 {fallback!r}（候选 {list(cands)}）")
        if core_miss:
            print(f"   🔴 {len(core_miss)} 条是**核心业务字段**（数量/价格/金额/商品标识）"
                  f"—— 落库时整段值被裁掉，明细行只剩商品名：")
            for ctx, fallback, cands, src in core_miss:
                print(f"      [{ctx}] {src} 退化为 {fallback!r}（候选 {list(cands)}）—— 候选缺该表真实列名")
        print(f"   其余 {len(_MISSES) - len(date_miss) - len(core_miss)} 条为非核心列"
              f"（赠品/积分/包装/别类单据专用列，通用规则对该表不适用，可忽略）")

    if dry:
        print("\n（--dry 预览，未写入）")
        return

    # 只清"通用那一份"；早期按 config 灌的旧记录一并清掉（避免两份并存互相干扰）
    cur.execute("DELETE FROM sync_field_mapping WHERE source_config_id = 0 "
                "OR source_config_id IN (SELECT id FROM sync_data_source WHERE source_type = 'ql361')")
    print(f"\n清掉旧记录 {cur.rowcount} 条")
    sql = ("INSERT INTO sync_field_mapping "
           "(id, tenant_id, source_config_id, bill_type, source_field, source_label, "
           " target_field, target_label, transform_type, required, sort_order, status, "
           " profile, deleted, create_time) "
           "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,0,now())")
    import time
    base = int(time.time() * 1000)
    for n, (bt, src, tgt, conv, sort, sl, tl) in enumerate(rows):
        # required 是 **boolean**（传 0 会报 "字段 required 类型为 boolean，但表达式类型为 integer"）
        # profile='default' = 平台通用方案；同步配置里不选方案时用的就是它
        cur.execute(sql, (base + n, GLOBAL_TENANT, GLOBAL_CONFIG_ID, bt, src, sl, tgt, tl,
                          conv, False, sort, 1, "default"))
    conn.commit()
    print(f"写入 {len(rows)} 条")
    cur.execute("SELECT bill_type, count(*) FROM sync_field_mapping WHERE source_config_id=%s "
                "GROUP BY 1 ORDER BY 1", (CONFIG_ID,))
    print("落库分布:", dict(cur.fetchall()))
    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
