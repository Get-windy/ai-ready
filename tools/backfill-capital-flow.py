#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
从已同步的业务单据回填 `erp_capital_flow`（资金流水）。

背景（2026-10-19）：
    `erp_capital_flow` 只由 Java 的收款/付款/预收/预付/费用单 Service 在业务动作里写入。
    外链同步用 asyncpg 直写 `erp_receipt` / `erp_payment` / `erp_pre_receipt` /
    `erp_pre_payment` / `erp_expense_doc`，绕过了 Java ⇒ 单据有数据、资金流水 0 行，
    「查资金」的「收支汇总」「资金流水」两个 Tab 必然为空。

口径：
    · 收款 → IN / RECEIPT；付款 → OUT / PAYMENT
    · 预收 → IN / PRE_RECEIPT；预付 → OUT / PRE_PAYMENT
    · 费用单 → OUT / EXPENSE_DOC（按 pay_account1~4 拆分）
    · 只取已过账单据（收款/付款 status>=2 且非拒绝/取消；预收/预付 confirmed；费用 status=1）
    · 业务日期取单据日期，不取同步入库时间
    · flow_no 由「单据类型 + 单据 id + 账户槽」确定性生成，可重复执行（NOT EXISTS 去重）

用法：
    python tools/backfill-capital-flow.py [tenant_id]
"""

from __future__ import annotations

import sys

import psycopg2

DSN = "host=localhost port=5432 user=devuser password=devuser123 dbname=devdb"

# 收/付款的账户拆分：优先按 account1~4 的金额拆；四个槽都为空时退回单据总额 + 主账户。
RECEIPT_SQL = """
INSERT INTO erp_capital_flow
    (id, tenant_id, flow_no, flow_type, direction, ref_id, ref_no, ref_type, amount,
     party_type, party_id, party_name, business_type, occur_date,
     bank_account, bank_name, remark, create_time, reconcile_flag)
SELECT base.max_id + row_number() OVER (ORDER BY r.id, s.idx), r.tenant_id,
       'CF' || to_char(r.receipt_date, 'YYYYMMDD') || '-R' || r.id || '-' || s.idx,
       'RECEIPT', 'IN', r.id, r.receipt_no, 'Receipt', s.amt,
       'customer', r.customer_id, r.customer_name, 'receipt',
       r.receipt_date::timestamp, s.acct, s.acct,
       '收款 - ' || r.receipt_no, NOW(), 0
FROM erp_receipt r
CROSS JOIN (SELECT COALESCE(MAX(id), 9000000000000000000) AS max_id FROM erp_capital_flow) base
CROSS JOIN LATERAL (
    SELECT 1 AS idx, r.receipt_amount1 AS amt, r.receipt_account1 AS acct
     WHERE COALESCE(r.receipt_amount1, 0) > 0
    UNION ALL
    SELECT 2, r.receipt_amount2, r.receipt_account2
     WHERE COALESCE(r.receipt_amount2, 0) > 0
    UNION ALL
    SELECT 3, r.receipt_amount3, r.receipt_account3
     WHERE COALESCE(r.receipt_amount3, 0) > 0
    UNION ALL
    SELECT 4, r.receipt_amount4, r.receipt_account4
     WHERE COALESCE(r.receipt_amount4, 0) > 0
    UNION ALL
    SELECT 0, r.receipt_amount, COALESCE(r.receipt_account1, r.bank_name, r.bank_account)
     WHERE COALESCE(r.receipt_amount1, 0) + COALESCE(r.receipt_amount2, 0)
         + COALESCE(r.receipt_amount3, 0) + COALESCE(r.receipt_amount4, 0) = 0
       AND COALESCE(r.receipt_amount, 0) > 0
) s
WHERE r.tenant_id = %(tid)s AND r.deleted = 0
  AND r.status >= 2 AND r.status NOT IN (3, 8)
  AND NOT EXISTS (
      SELECT 1 FROM erp_capital_flow f
       WHERE f.flow_no = 'CF' || to_char(r.receipt_date, 'YYYYMMDD')
                        || '-R' || r.id || '-' || s.idx
  )
"""

PAYMENT_SQL = """
INSERT INTO erp_capital_flow
    (id, tenant_id, flow_no, flow_type, direction, ref_id, ref_no, ref_type, amount,
     party_type, party_id, party_name, business_type, occur_date,
     bank_account, bank_name, remark, create_time, reconcile_flag)
SELECT base.max_id + row_number() OVER (ORDER BY p.id, s.idx), p.tenant_id,
       'CF' || to_char(p.payment_date, 'YYYYMMDD') || '-P' || p.id || '-' || s.idx,
       'PAYMENT', 'OUT', p.id, p.payment_no, 'Payment', s.amt,
       'supplier', p.supplier_id, p.supplier_name, 'payment',
       p.payment_date::timestamp, s.acct, s.acct,
       '付款 - ' || p.payment_no, NOW(), 0
FROM erp_payment p
CROSS JOIN (SELECT COALESCE(MAX(id), 9000000000000000000) AS max_id FROM erp_capital_flow) base
CROSS JOIN LATERAL (
    SELECT 1 AS idx, p.payment_amount1 AS amt, p.payment_account1 AS acct
     WHERE COALESCE(p.payment_amount1, 0) > 0
    UNION ALL
    SELECT 2, p.payment_amount2, p.payment_account2
     WHERE COALESCE(p.payment_amount2, 0) > 0
    UNION ALL
    SELECT 3, p.payment_amount3, p.payment_account3
     WHERE COALESCE(p.payment_amount3, 0) > 0
    UNION ALL
    SELECT 4, p.payment_amount4, p.payment_account4
     WHERE COALESCE(p.payment_amount4, 0) > 0
    UNION ALL
    SELECT 0, p.payment_amount, COALESCE(p.payment_account1, p.bank_name, p.bank_account)
     WHERE COALESCE(p.payment_amount1, 0) + COALESCE(p.payment_amount2, 0)
         + COALESCE(p.payment_amount3, 0) + COALESCE(p.payment_amount4, 0) = 0
       AND COALESCE(p.payment_amount, 0) > 0
) s
WHERE p.tenant_id = %(tid)s AND p.deleted = 0
  AND p.status >= 2 AND p.status NOT IN (3, 8)
  AND NOT EXISTS (
      SELECT 1 FROM erp_capital_flow f
       WHERE f.flow_no = 'CF' || to_char(p.payment_date, 'YYYYMMDD')
                        || '-P' || p.id || '-' || s.idx
  )
"""

PRE_RECEIPT_SQL = """
INSERT INTO erp_capital_flow
    (id, tenant_id, flow_no, flow_type, direction, ref_id, ref_no, ref_type, amount,
     party_type, party_id, party_name, business_type, occur_date,
     bank_account, bank_name, remark, create_time, reconcile_flag)
SELECT base.max_id + row_number() OVER (ORDER BY r.id), r.tenant_id,
       'CF' || to_char(r.receipt_date, 'YYYYMMDD') || '-PR' || r.id,
       'PRE_RECEIPT', 'IN', r.id, r.pre_receipt_no, 'PreReceipt',
       COALESCE(NULLIF(r.pre_receipt_amount, 0), r.amount),
       'customer', r.customer_id, r.customer_name, 'pre_receipt',
       r.receipt_date::timestamp,
       COALESCE(r.bank_account, r.bank_name), COALESCE(r.bank_name, r.bank_account),
       '预收款 - ' || r.pre_receipt_no, NOW(), 0
FROM erp_pre_receipt r
CROSS JOIN (SELECT COALESCE(MAX(id), 9000000000000000000) AS max_id FROM erp_capital_flow) base
WHERE r.tenant_id = %(tid)s AND r.deleted = 0 AND r.status = 'confirmed'
  AND COALESCE(NULLIF(r.pre_receipt_amount, 0), r.amount, 0) > 0
  AND NOT EXISTS (
      SELECT 1 FROM erp_capital_flow f
       WHERE f.flow_no = 'CF' || to_char(r.receipt_date, 'YYYYMMDD') || '-PR' || r.id
  )
"""

PRE_PAYMENT_SQL = """
INSERT INTO erp_capital_flow
    (id, tenant_id, flow_no, flow_type, direction, ref_id, ref_no, ref_type, amount,
     party_type, party_id, party_name, business_type, occur_date,
     bank_account, bank_name, remark, create_time, reconcile_flag)
SELECT base.max_id + row_number() OVER (ORDER BY p.id), p.tenant_id,
       'CF' || to_char(p.payment_date, 'YYYYMMDD') || '-PP' || p.id,
       'PRE_PAYMENT', 'OUT', p.id, p.pre_payment_no, 'PrePayment',
       COALESCE(NULLIF(p.pre_payment_amount, 0), p.amount),
       'supplier', p.supplier_id, p.supplier_name, 'pre_payment',
       p.payment_date::timestamp,
       COALESCE(p.bank_account, p.bank_name), COALESCE(p.bank_name, p.bank_account),
       '预付款 - ' || p.pre_payment_no, NOW(), 0
FROM erp_pre_payment p
CROSS JOIN (SELECT COALESCE(MAX(id), 9000000000000000000) AS max_id FROM erp_capital_flow) base
WHERE p.tenant_id = %(tid)s AND p.deleted = 0 AND p.status = 'confirmed'
  AND COALESCE(NULLIF(p.pre_payment_amount, 0), p.amount, 0) > 0
  AND NOT EXISTS (
      SELECT 1 FROM erp_capital_flow f
       WHERE f.flow_no = 'CF' || to_char(p.payment_date, 'YYYYMMDD') || '-PP' || p.id
  )
"""

EXPENSE_SQL = """
INSERT INTO erp_capital_flow
    (id, tenant_id, flow_no, flow_type, direction, ref_id, ref_no, ref_type, amount,
     business_type, occur_date, bank_account, bank_name, remark, create_time, reconcile_flag)
SELECT base.max_id + row_number() OVER (ORDER BY d.id, s.idx), d.tenant_id,
       'CF' || to_char(d.doc_date, 'YYYYMMDD') || '-E' || d.id || '-' || s.idx,
       'EXPENSE_DOC', 'OUT', d.id, d.doc_no, 'ExpenseDoc', s.amt,
       'expense_doc_pay', d.doc_date::timestamp, s.acct, s.acct,
       '费用支付' || s.idx || '(' || COALESCE(s.acct, '') || ') - ' || d.doc_no, NOW(), 0
FROM erp_expense_doc d
CROSS JOIN (SELECT COALESCE(MAX(id), 9000000000000000000) AS max_id FROM erp_capital_flow) base
CROSS JOIN LATERAL (
    SELECT 1 AS idx, d.pay_account_name AS acct, d.pay_amount AS amt
     WHERE d.pay_account_id IS NOT NULL AND COALESCE(d.pay_amount, 0) > 0
    UNION ALL
    SELECT 2, d.pay_account2_name, d.pay_amount2
     WHERE d.pay_account2_id IS NOT NULL AND COALESCE(d.pay_amount2, 0) > 0
    UNION ALL
    SELECT 3, d.pay_account3_name, d.pay_amount3
     WHERE d.pay_account3_id IS NOT NULL AND COALESCE(d.pay_amount3, 0) > 0
    UNION ALL
    SELECT 4, d.pay_account4_name, d.pay_amount4
     WHERE d.pay_account4_id IS NOT NULL AND COALESCE(d.pay_amount4, 0) > 0
) s
WHERE d.tenant_id = %(tid)s AND d.deleted = 0 AND d.status = 1
  AND COALESCE(d.is_reversed, 0) = 0
  AND NOT EXISTS (
      SELECT 1 FROM erp_capital_flow f
       WHERE f.flow_no = 'CF' || to_char(d.doc_date, 'YYYYMMDD')
                        || '-E' || d.id || '-' || s.idx
  )
"""

STATEMENTS = [
    ("收款", RECEIPT_SQL),
    ("付款", PAYMENT_SQL),
    ("预收款", PRE_RECEIPT_SQL),
    ("预付款", PRE_PAYMENT_SQL),
    ("费用单", EXPENSE_SQL),
]


def main() -> None:
    tenant_id = int(sys.argv[1]) if len(sys.argv) > 1 else 2104228493089542145
    conn = psycopg2.connect(DSN)
    try:
        with conn.cursor() as cur:
            cur.execute("SELECT count(*) FROM erp_capital_flow WHERE tenant_id = %s", (tenant_id,))
            before = cur.fetchone()[0]
            print(f"回填前 erp_capital_flow: {before} 行")
            for label, sql in STATEMENTS:
                cur.execute(sql, {"tid": tenant_id})
                print(f"  {label:6} 新增 {cur.rowcount} 行")
            conn.commit()
            cur.execute("SELECT flow_type, count(*), COALESCE(SUM(amount), 0) "
                        "FROM erp_capital_flow WHERE tenant_id = %s GROUP BY flow_type ORDER BY flow_type",
                        (tenant_id,))
            print("回填后按类型:")
            for row in cur.fetchall():
                print("  ", row)
    except Exception:
        conn.rollback()
        raise
    finally:
        conn.close()


if __name__ == "__main__":
    main()
