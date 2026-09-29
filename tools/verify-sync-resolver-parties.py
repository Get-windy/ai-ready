#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
验证同步引擎的名称解析器（NameResolver）把「客户 / 供应商」落到 **biz_party**（ERP 往来单位）。

背景（2026-09-29 实测的线上症状）：
  - 解析器原先写的是 `customer → crm_customer`、`supplier → erp_supplier`，
    而 ERP 前端的客户/供应商下拉一律读 `biz_party`（`/erp/md/customer/list`）。
    两者对不上 ⇒ 单据详情里的「客户」退化成一串雪花数字（选项里找不到该 id）；
    同时 CRM 公海被灌进 1521 条假线索（engine 自动建档的副产品）。
  - `erp_supplier` 已在 V11.544.0 并入 biz_party 并 DROP，解析器指着一张不存在的表。

验证方式：直接调 NameResolver（**不写库**：整段跑在一个事务里，结束一律回滚）。
用法：python tools/verify-sync-resolver-parties.py
"""
import asyncio
import os
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(REPO, "backend", "sync-engine"))

from sqlalchemy import text                      # noqa: E402

from core.db import get_session_factory          # noqa: E402
from adapters.targets.ai_ready.resolver import NameResolver  # noqa: E402

TENANT_ID = 2104228493089542145                  # 肃州区皇朝酒店用品商行（本次同步的租户）

results = []


def check(name: str, ok: bool, detail: str = "") -> None:
    results.append((name, ok, detail))
    print(f"{'PASS' if ok else 'FAIL'}  {name}{('  — ' + detail) if detail else ''}")


async def main() -> int:
    factory = get_session_factory()
    async with factory() as session:
        async with session.begin():
            # ── 取样本：biz_party 里一条客户、一条供应商 ──
            cust = (await session.execute(text(
                "SELECT id, party_name FROM biz_party "
                "WHERE tenant_id=:t AND deleted=0 AND party_type=1 AND roles='CUSTOMER' "
                "AND party_name IS NOT NULL LIMIT 1"), {"t": TENANT_ID})).fetchone()
            sup = (await session.execute(text(
                "SELECT id, party_name FROM biz_party "
                "WHERE tenant_id=:t AND deleted=0 AND party_type=2 AND roles='SUPPLIER' "
                "AND party_name IS NOT NULL LIMIT 1"), {"t": TENANT_ID})).fetchone()
            if cust is None or sup is None:
                check("样本准备", False, "biz_party 里没有该租户的客户/供应商样本")
                await session.rollback()
                return 1

            resolver = NameResolver(session, tenant_id=TENANT_ID)

            # 1) 已存在的客户 → 必须命中 biz_party 的那条（而不是新建 crm_customer）
            got = await resolver.resolve_customer(cust[1])
            check("已有客户按名称命中 biz_party", got == cust[0],
                  f"期望 {cust[0]}，实际 {got}")

            # 2) 已存在的供应商 → 必须命中 biz_party 的那条
            got_s = await resolver.resolve_supplier(sup[1])
            check("已有供应商按名称命中 biz_party", got_s == sup[0],
                  f"期望 {sup[0]}，实际 {got_s}")

            # 3) 身份隔离：拿供应商的名字当客户解析，绝不能返回那家供应商
            got_x = await resolver.resolve_customer(sup[1])
            check("供应商名不会被当成客户命中", got_x != sup[0],
                  f"供应商 {sup[0]}，客户解析结果 {got_x}")

            # 4) 自动建档落 biz_party 且带身份列（客户）
            new_c = await resolver.resolve_customer("验证用客户-同步解析器-勿留")
            row = (await session.execute(text(
                "SELECT party_type, roles, tenant_id FROM biz_party WHERE id=:i"),
                {"i": new_c})).fetchone()
            check("自动建档落到 biz_party(party_type=1/roles=CUSTOMER)",
                  row is not None and int(row[0]) == 1 and row[1] == "CUSTOMER"
                  and int(row[2]) == TENANT_ID,
                  f"id={new_c} row={row}")

            # 5) 自动建档落 biz_party 且带身份列（供应商）
            new_s = await resolver.resolve_supplier("验证用供应商-同步解析器-勿留")
            row_s = (await session.execute(text(
                "SELECT party_type, roles, tenant_id FROM biz_party WHERE id=:i"),
                {"i": new_s})).fetchone()
            check("自动建档落到 biz_party(party_type=2/roles=SUPPLIER)",
                  row_s is not None and int(row_s[0]) == 2 and row_s[1] == "SUPPLIER"
                  and int(row_s[2]) == TENANT_ID,
                  f"id={new_s} row={row_s}")

            # 6) 源编码列名走 code_src（ql361 的 dcode 落成 customer_code）
            hit = await resolver.resolve_customer(cust[1], extra={"customer_code": ""})
            check("无编码时仍按名称命中", hit == cust[0], f"期望 {cust[0]}，实际 {hit}")

            await session.rollback()   # ★ 不留任何数据

    failed = [r for r in results if not r[1]]
    print(f"\n{len(results) - len(failed)}/{len(results)} PASS")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
