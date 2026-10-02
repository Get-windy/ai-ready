# -*- coding: utf-8 -*-
"""
「已过账但没有分录」的空头凭证处置（默认 dry-run，只报不改）

背景（docs/audit-20260930 总览 §3.1 P0-9）：
    2026-09-10 由「销售退货单冲销 / 取消冲回」生成的 6 张凭证只有单头（total_debit=total_credit=540），
    一条分录都没有。它们的生成路径（早于 2026-09-20 的「摘要/来源单号落库」修复）如今已被堵死：
      · VoucherServiceImpl.create       —— 分录为空直接 400
      · BusinessAccountingServiceImpl   —— 记账失败整体回滚并抛业务异常（不再落草稿）
      · VoucherServiceImpl.reverse      —— 原凭证无分录时拒绝红冲
    由于分录为 0，这 6 张**没有向总账过任何金额**，危害限于「凭证列表与合计虚增 540×6」以及
    「凭证无法反查到业务单据」。

处置口径（用户 2026-09-30 拍板）：**作废** —— 置 status='reversed' 并把原因写进 remark。
    选它而不是删除，是为了保留凭证号的痕迹；账表口径本就排除 reversed（VoucherServiceImpl 的
    `ne(status,'reversed')`），所以作废后合计即恢复正常。

安全边界（脚本内置，避免误伤）：
    1. 只处理 status='posted' 且**一条分录都没有**的凭证；
    2. 已是 reversed 的跳过；有分录的一律不动；
    3. 只改 status / remark / updated_by / updated_at 四列，不做物理删除。

用法::

    python tools/fix-header-only-vouchers.py            # dry-run：列出将处置哪些凭证
    python tools/fix-header-only-vouchers.py --apply    # 执行作废
    # 需要回滚时（把作废撤回成已过账，并把 remark 清回原值）：
    python tools/fix-header-only-vouchers.py --rollback --apply
"""
from __future__ import annotations

import argparse
import sys

import psycopg2

try:
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:
    pass

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

# 作废原因（写进 remark，便于日后反查为什么这几张没有分录）
REASON = "已作废：历史空头凭证（单头有借贷合计但无任何分录，未过总账）。见 docs/audit-20260930 总则 P0-9，2026-09-30 处置"

TARGET_SQL = """
SELECT v.id, v.tenant_id, v.voucher_no, v.voucher_date, v.status,
       v.total_debit, v.total_credit, v.summary, v.remark
FROM finance_voucher v
WHERE v.deleted_flag = 0
  AND v.status = 'posted'
  AND NOT EXISTS (SELECT 1 FROM finance_voucher_item i WHERE i.voucher_id = v.id)
  AND v.remark IS DISTINCT FROM %s
ORDER BY v.voucher_date, v.id
"""

ROLLBACK_SQL = """
SELECT v.id, v.tenant_id, v.voucher_no, v.voucher_date, v.status,
       v.total_debit, v.total_credit, v.summary, v.remark
FROM finance_voucher v
WHERE v.deleted_flag = 0
  AND v.status = 'reversed'
  AND v.remark = %s
ORDER BY v.voucher_date, v.id
"""


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apply", action="store_true", help="真正执行（默认只报告）")
    ap.add_argument("--rollback", action="store_true", help="撤回作废：reversed → posted，并清掉本脚本写的 remark")
    args = ap.parse_args()

    conn = psycopg2.connect(DSN)
    cur = conn.cursor()

    mode = "ROLLBACK" if args.rollback else "作废"
    print("=" * 92)
    print(f"空头凭证处置：{mode}" + ("（APPLY：将写库）" if args.apply else "（dry-run：只报告）"))
    print("=" * 92)

    cur.execute(ROLLBACK_SQL if args.rollback else TARGET_SQL, (REASON,))
    rows = cur.fetchall()
    if not rows:
        print("没有符合条件的凭证。")
    for r in rows:
        vid, tid, no, vdate, status, debit, credit, summary, remark = r
        print(f"id={vid} tenant={tid} {no} {vdate} status={status} 借={debit} 贷={credit} {summary or ''}")

    if args.apply and rows:
        ids = [r[0] for r in rows]
        if args.rollback:
            cur.execute(
                "UPDATE finance_voucher SET status='posted', remark=NULL, updated_at=now() "
                "WHERE id = ANY(%s)",
                (ids,),
            )
        else:
            cur.execute(
                "UPDATE finance_voucher SET status='reversed', remark=%s, updated_by='system', updated_at=now() "
                "WHERE id = ANY(%s)",
                (REASON, ids),
            )
        print(f"\n已更新 {cur.rowcount} 行。")
        conn.commit()

    print()
    print("=" * 92)
    print(f"符合条件 {len(rows)} 张" + (f"，本次已处置 {len(rows)} 张" if args.apply else "（未写库）"))
    print("=" * 92)

    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
