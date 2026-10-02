#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""L2 验收：模块门**真的在拦**（不是装饰），且只拦「没买的那一层」。

## 为什么需要这道验收

历史结论里出现过「模块门是装饰」（49.2% 菜单派生不出模块）的说法，2026-10-02 复验推翻：
*列优先*归属在 V11.529.0 之后已清零（live NULL = 0），该 49.2% 是只模拟"前缀兜底"的脚本口径过时。
但**推翻一个错误结论不等于证明了门有效** —— 必须用真实请求问一次：

    tenant 2104228493089542145（有 warehouse、**没有** wms）
      · `GET /api/wms/inventory/page`（wms:inventory:list）→ 期望 403「模块未开通：仓储作业（wms）」
      · `GET /api/erp/warehouse/page` （wms:list，**ERP 主数据**）→ 期望 200
      · `GET /api/erp/stock/page`     （stock:list）→ 期望 200

第二条是本次模块拆分的核心断言：那 6 个裸码 `wms:list/...` 顶着 `wms:` 前缀却是 ERP 主数据，
拆分的判据就是「按实际调用方归属」，若它被一起划进 wms，未买 WMS 的租户连仓库列表都打不开
—— 那是**回归**，不是收紧。

## 用法

    python tools/verify-l2-module-gate.py --base http://localhost:5694/api --db devdb

证据落 `tools/logs/l2-module-gate-<时间戳>.json`。
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from erp_driver import Driver, write_evidence  # noqa: E402

TENANT = 2104228493089542145

# (路径, 期望状态, 说明)
PROBES = [
    ("/wms/inventory/page", 403, "WMS 库位账（wms:inventory:list → 模块 wms）应被拦"),
    ("/wms/receipt/page",   403, "WMS 收货单（wms:receipt:list → 模块 wms）应被拦"),
    ("/erp/warehouse/page", 200, "ERP 仓库档案（wms:list → 模块 warehouse）**不能**被拦"),
    ("/erp/stock/page",     200, "ERP 库存账（stock:list → 模块 warehouse）**不能**被拦"),
]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:5694/api")
    ap.add_argument("--db", default="devdb")
    ap.add_argument("--jar-sha", default="")
    args = ap.parse_args()

    d = Driver(args.base, args.db, TENANT)
    print(f"== L2 模块门验收 :: 库={args.db} 实例={args.base} tenant={TENANT} ==")
    d.login()

    mods = sorted(r[0] for r in d.sql("SELECT module_code FROM sys_tenant_module WHERE tenant_id=%s "
                                      "AND deleted=0 AND status=0", (TENANT,)))
    print(f"  该租户已开通：{mods}")
    d.step("前置：租户有 warehouse、无 wms", "warehouse" in mods and "wms" not in mods, f"{mods}")

    for path, expect, why in PROBES:
        st, _ = d.call("GET", path, params={"pageNum": 1, "pageSize": 1})
        msg = d.err_text()
        d.step(f"{path} → {expect}", st == expect, f"HTTP {st}｜{why}｜响应={msg[:160]}")

    # 403 的**文案层次**说明（不是断言失败点，是口径记录）：
    # 该租户管理员是 `is_tenant_admin`，其权限集**按已开通模块动态计算**
    # ⇒ `wms:inventory:list` 根本不在他的权限集里，于是 Sa-Token 的
    # 「无权限访问: <code>」先于模块门的「模块未开通」说话（拦截器 order 3 落在注解鉴权之后）。
    # 也就是说：**对租户管理员，权限层已隐含表达了模块边界；模块门是第二道**，
    # 真正决定它的是「角色直接持有某码、而该模块没开通」的场景（如模板带过来的角色）。
    blocked = d.call("GET", "/wms/inventory/page", params={"pageNum": 1, "pageSize": 1})
    d.step("未开通 WMS 的租户确实拿不到 WMS 接口（两层里至少有一层拦下）",
           blocked[0] == 403, f"message={d.err_text()[:160]}")

    # ── 关键对照：**码在、模块不在** ──
    # 只测「403」是拿不到结论的：本仓的经典误判就是拿未鉴权/无权限的 403 当成「接口存在但被拦」。
    # 真正要证明的是「拒绝是**按模块**发生的」：该租户的角色**确实持有** wms 权限码
    # （sys_role_permission 有行），而 wms 模块**没开通** —— 两者同时成立才说明模块边界在起作用。
    print("\n【对照】角色持有 wms 码 vs 模块未开通（两者同时成立才算模块边界生效）")
    held = d.sql("""
        SELECT r.role_code, COUNT(*) AS n
          FROM sys_role_permission rp
          JOIN sys_role r     ON r.id = rp.role_id AND r.deleted = 0
          JOIN sys_permission p ON p.id = rp.permission_id
         WHERE r.tenant_id = %s AND p.permission_code LIKE 'wms:%%'
         GROUP BY r.role_code ORDER BY r.role_code
    """, (TENANT,))
    d.step("该租户的角色确实持有 wms: 权限码（不是「压根没授过」）", len(held) > 0,
           f"角色×码数={[(r[0], r[1]) for r in held]}")
    # 其中属于 WMS 模块（能被 V11.600.0 拦下的那批）的行数
    wms_only = d.scalar("""
        SELECT COUNT(*) FROM sys_role_permission rp
          JOIN sys_role r ON r.id = rp.role_id AND r.deleted = 0
          JOIN sys_permission p ON p.id = rp.permission_id
         WHERE r.tenant_id = %s AND p.module_code = 'wms'
    """, (TENANT,)) or 0
    d.step("其中所属模块为 wms 的授权行 > 0（模块边界有实际影响面）", int(wms_only) > 0,
           f"module_code='wms' 的授权行={wms_only}")
    # 相反方向：ERP 仓库主数据码（V11.600.0 特意留在 warehouse）在这两个租户都必须能过
    erp_codes = d.scalar("SELECT COUNT(*) FROM sys_permission WHERE deleted=0 AND module_code='warehouse' "
                         "AND permission_code LIKE 'wms:%%'") or 0
    d.step("ERP 仓库主数据码仍归 warehouse（V11.600.0 未把它们一起关掉）", int(erp_codes) == 11,
           f"module_code='warehouse' 且 code LIKE 'wms:%' 的码 = {erp_codes}（期望 11）")

    return write_evidence(d, "l2-module-gate", {"jar_sha256": args.jar_sha})


if __name__ == "__main__":
    sys.exit(main())
