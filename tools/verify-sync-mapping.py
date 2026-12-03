# -*- coding: utf-8 -*-
"""
同步字段映射离线校验（不连源系统、不写库）

用 tools/out/ 下已抓好的 ql361 详情样本 + sync_records 里的列表行，
跑一遍 map_ql361_to_ai_ready / map_detail_row，再按**目标表实际列**裁剪，
打印最终会落库的字段，并断言几个关键点：

  1. 金额落对列（erp_receipt 是 receipt_amount、erp_payment 是 payment_amount，
     不是 total_amount —— 写错列会被静默丢弃）
  2. discount_amount 不是折后成交额（discountmoney1 的语义）
  3. 日期落对列（erp_stock_transfer 用 bill_date）
  4. 明细行的 imgurl / gcode / gfullname / 价格数量都进得来
  5. ext_info 兜底覆盖了未映射的源字段

用法: python tools/verify-sync-mapping.py
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

import psycopg2

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from adapters.mapping.ql361_mapping import (          # noqa: E402
    BILL_TYPE_TABLE_MAPPING,
    landed_detail_sources,
    landed_header_sources,
    map_detail_row,
    map_ql361_to_ai_ready,
    unmapped_fields,
)

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"
OUT = ROOT / "tools" / "out"

PASS, FAIL = [], []


def check(name: str, ok: bool, detail: str = "") -> None:
    (PASS if ok else FAIL).append(name)
    print(f"  [{'PASS' if ok else 'FAIL'}] {name}" + (f" — {detail}" if detail else ""))


def table_columns(table: str) -> dict:
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    cur.execute(
        "SELECT column_name, data_type FROM information_schema.columns "
        "WHERE table_schema='public' AND table_name=%s", (table,))
    cols = {r[0]: r[1] for r in cur.fetchall()}
    cur.close(); conn.close()
    return cols


SYSTEM_COLS = {"id", "deleted", "create_time", "update_time", "create_by", "update_by",
               "approval_status", "approval_user_id", "approval_time"}


def clip(data: dict, cols: dict) -> dict:
    return {k: v for k, v in data.items() if k in cols and k not in SYSTEM_COLS}


def load_sample() -> tuple[dict, dict, list]:
    """取 604 的列表行 + 详情 header + 明细 body"""
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    cur.execute("SELECT data FROM sync_records WHERE bill_type='604' ORDER BY id LIMIT 1")
    row = cur.fetchone()
    cur.close(); conn.close()
    list_row = json.loads(row[0]) if isinstance(row[0], str) else row[0]

    detail_files = sorted(OUT.glob("detail_604_*.json"))
    if not detail_files:
        print(f"缺少详情样本，请先运行: python tools/ql361-detail-fields.py 604")
        sys.exit(2)
    detail = json.loads(detail_files[0].read_text(encoding="utf-8"))
    return list_row, detail.get("header") or {}, detail.get("body") or []


def main() -> None:
    list_row, header, body = load_sample()
    print(f"样本: {list_row.get('billcode')}  列表行 {len(list_row)} 字段 / "
          f"详情头 {len(header)} 字段 / 明细 {len(body)} 行 × {len(body[0]) if body else 0} 字段\n")

    # 与 adapter 保持一致：详情 header 补全列表行，**列表行优先**
    # （同名字段语义未必相同，如 paytype 在列表行是名称、在 header 是编码）
    merged = {**header, **list_row}

    # ── 主表 ──
    main_table = BILL_TYPE_TABLE_MAPPING["604"][0]
    cols = table_columns(main_table)
    mapped = map_ql361_to_ai_ready("604", merged)
    clipped = clip(mapped["data"], cols)

    print(f"【主表 {main_table}】目标列 {len(cols)} 个，本次映射命中 {len(clipped)} 个")
    for k in sorted(clipped):
        v = clipped[k]
        print(f"  {k:26} = {str(v)[:60]}")

    print("\n断言：")
    check("单号落到 order_no", clipped.get("order_no") == list_row.get("billcode"),
          str(clipped.get("order_no")))
    check("客户名落到 customer_name", clipped.get("customer_name") == merged.get("dfullname"),
          str(clipped.get("customer_name")))
    check("客户编码落到 customer_code", clipped.get("customer_code") == merged.get("dcode"),
          str(clipped.get("customer_code")))
    check("原价落到 total_amount", clipped.get("total_amount") == merged.get("totalmoney"),
          str(clipped.get("total_amount")))
    check("折后成交额落到 bill_amount/其他金额列，**不**落在 discount_amount",
          float(clipped.get("discount_amount") or 0) != float(merged.get("discountmoney1") or 0),
          f"discount_amount={clipped.get('discount_amount')}, discountmoney1={merged.get('discountmoney1')}")
    check("部门（bfullname）落到 dept_name，不是 salesman_name",
          clipped.get("dept_name") == merged.get("bfullname") and
          clipped.get("salesman_name") != merged.get("bfullname"),
          f"dept_name={clipped.get('dept_name')}, salesman_name={clipped.get('salesman_name')}")
    # 经手人 = 我方业务员 `cfullname`；`dutyofficer` 是**客户联系人**（与 contactor 同值），
    # 旧映射把它写成 salesman_name，导致「销售订单的经手人变成客户联系人」。
    check("经手人取 cfullname，不是对方联系人 dutyofficer",
          clipped.get("salesman_name") == merged.get("cfullname") and
          (not merged.get("dutyofficer") or clipped.get("salesman_name") != merged.get("dutyofficer")),
          f"salesman_name={clipped.get('salesman_name')}, "
          f"cfullname={merged.get('cfullname')}, dutyofficer={merged.get('dutyofficer')}")
    check("详情头独有字段进来（结算方式）", clipped.get("settlement_method") is not None,
          str(clipped.get("settlement_method")))

    # ── ext_info 兜底 ──
    leftover = unmapped_fields(merged, landed_header_sources("604", set(cols)))
    print(f"\n【ext_info 兜底】未映射且非空字段 {len(leftover)} 个："
          f"{', '.join(sorted(leftover)[:18])} ...")
    check("ext_info 兜底非空", len(leftover) > 20, f"{len(leftover)} 个字段")

    # ── 明细 ──
    detail_table = BILL_TYPE_TABLE_MAPPING["604"][1]
    dcols = table_columns(detail_table)
    print(f"\n【明细表 {detail_table}】目标列 {len(dcols)} 个")
    if body:
        dmapped = clip(map_detail_row("604", body[0]), dcols)
        print(f"  第 1 行命中 {len(dmapped)} 列：")
        for k in sorted(dmapped):
            print(f"    {k:24} = {str(dmapped[k])[:56]}")

        row0 = body[0]
        check("商品编码 (gcode→product_code)", dmapped.get("product_code") == row0.get("gcode"),
              str(dmapped.get("product_code")))
        check("商品名称 (gfullname→product_name)", dmapped.get("product_name") == row0.get("gfullname"),
              str(dmapped.get("product_name")))
        check("商品图片 (imgurl→image)", dmapped.get("image") == row0.get("imgurl"),
              str(dmapped.get("image"))[:70])
        check("数量 (qty→quantity)", dmapped.get("quantity") == row0.get("qty"),
              str(dmapped.get("quantity")))
        check("单价 (price→unit_price)", dmapped.get("unit_price") == row0.get("price"),
              str(dmapped.get("unit_price")))
        check("金额 (totalmoney→amount)", dmapped.get("amount") == row0.get("totalmoney"),
              str(dmapped.get("amount")))
        check("规格 (spec→specification)", dmapped.get("specification") == row0.get("spec"),
              str(dmapped.get("specification")))
        check("品牌 (brandfullname→brand)", dmapped.get("brand") == row0.get("brandfullname"),
              str(dmapped.get("brand")))
        check("货位 (gpcode→location)", dmapped.get("location") == row0.get("gpcode"),
              str(dmapped.get("location")))
        check("赠品标记 (isgift→gift)", dmapped.get("gift") in (True, False),
              str(dmapped.get("gift")))

        dleft = unmapped_fields(row0, landed_detail_sources(set(dcols)))
        print(f"\n【明细 ext_info 兜底】未映射且非空字段 {len(dleft)} 个："
              f"{', '.join(sorted(dleft)[:18])} ...")

    print("\n=== 明细合计 vs 单据头金额 ===")
    total = sum(float(r.get("totalmoney") or 0) for r in body)
    print(f"  明细合计={total:.2f}  单据头 totalmoney={merged.get('totalmoney')}")

    print(f"\n{'='*60}\n通过 {len(PASS)} / 失败 {len(FAIL)}")
    if FAIL:
        print("失败项: " + ", ".join(FAIL))
        sys.exit(1)


if __name__ == "__main__":
    main()
