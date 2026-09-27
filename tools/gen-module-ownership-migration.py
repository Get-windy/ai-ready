# -*- coding: utf-8 -*-
"""生成 `V11.529.0__Backfill_Module_Ownership.sql`（模块归属声明式落库）。

## 为什么需要它

对标 Odoo 的 `ir_model_data.module`：**「这条记录属于哪个模块」应当是数据自带的列**，
而不是事后用一张「模块 → 权限码前缀」映射表做最长前缀匹配去猜。
本脚本把那最后一轮推导**固化成可复现的迁移**，并让人工判定的部分留在代码里可审计。

推导口径**复用** `tools/derive-module-ownership.py`（同一份实现，避免两处漂移）；
该脚本「推不出来」的那几条由本脚本的 `MANUAL_PERMISSION_OVERRIDES` 显式判定，每条写明依据。

## 回填键为什么不一样

- **权限码按 `permission_code`**：`sys_permission.id` 里有一部分来自
  `PermissionInitializationConfig` 的自增插入，**不同库的 id 可能不同**，按 id 回填会错位。
- **菜单按 `id`**：`sys_menu.id` 全部是迁移里的显式编号（60001 / 6130701 …），跨库稳定；
  且部分菜单 `menu_code` 为 NULL，无法按 code 定位。

## 用法

    python tools/gen-module-ownership-migration.py            # 写出迁移文件
    python tools/gen-module-ownership-migration.py --dry-run  # 只打统计，不写文件
"""
import argparse
import importlib.util
from collections import defaultdict
from pathlib import Path

import psycopg2

HERE = Path(__file__).resolve().parent
DERIVE_PATH = HERE / "derive-module-ownership.py"
MIGRATION_PATH = (HERE.parent / "backend" / "core" / "api" / "core-api"
                  / "src" / "main" / "resources" / "db" / "migration"
                  / "V11.529.0__Backfill_Module_Ownership.sql")

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

# ── 人工判定：推导脚本列在「待人工判定」里的那几条 ──
# 依据都指向前缀表里**已存在**的同源前缀，只是这些码多带了一层命名空间或用了旧写法。
MANUAL_PERMISSION_OVERRIDES = {
    # 前缀表 V11.454.0:111 是 fixed-asset: → finance；这 4 条多带了一层 erp: 前缀
    "erp:fixed-asset:asset:depreciate": "finance",
    "erp:fixed-asset:depreciation:calculate": "finance",
    "erp:fixed-asset:purchase:accept": "finance",
    "erp:fixed-asset:report:query": "finance",
    # party: → master-data（V11.454.0:43）；同样是多带 erp:
    "erp:partner:toggle-status": "master-data",
    # 订单中心属销售（mega:sale:order-center → sale）
    "order:center:batchexport": "sale",
    # 系统管理菜单的分组节点，与 system:manage 同级，由
    # PermissionInitializationConfig#initSystemPermissions 创建（type=1，用来挂子树）
    "user:manage": "system",
    "role:manage": "system",
    "permission:manage": "system",
}

# 「平台通用」标记：不参与模块门。sys_module 里没有 base 这个模块，
# 故自检断言与运行时判定都要把它排除在外。
BASE = "base"


def load_derive():
    """按路径加载带连字符文件名的推导脚本（无法用普通 import）。"""
    spec = importlib.util.spec_from_file_location("derive_module_ownership", DERIVE_PATH)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def build_assignments(cur):
    derive = load_derive()
    rules = derive.load_prefix_rules(cur)
    permissions = derive.load_permissions(cur)
    menus = derive.load_menus(cur)

    perm_assign = {}
    unresolved = []
    for p in permissions:
        code = p["permission_code"]
        hit = derive.by_prefix(code, rules)
        if hit:
            perm_assign[code] = hit
        elif code in MANUAL_PERMISSION_OVERRIDES:
            perm_assign[code] = MANUAL_PERMISSION_OVERRIDES[code]
        else:
            unresolved.append(code)

    if unresolved:
        raise SystemExit(
            "仍有推不出的权限码，请补 MANUAL_PERMISSION_OVERRIDES 后再生成：\n  "
            + "\n  ".join(unresolved))

    menu_assign, _reason = derive.derive_menus(menus, rules)

    missing_menus = [m["id"] for m in menus if m["id"] not in menu_assign]
    if missing_menus:
        raise SystemExit("仍有推不出的菜单 id：%s" % missing_menus)

    return perm_assign, menu_assign, len(permissions), len(menus)


def render_sql(perm_assign, menu_assign, perm_total, menu_total):
    lines = []
    add = lines.append

    add("-- 模块归属声明式落库（缺陷 3：归属靠命名推断 → 变成数据自带的列）")
    add("--")
    add("-- 由 tools/gen-module-ownership-migration.py 生成，口径复用 tools/derive-module-ownership.py。")
    add("-- 对标 Odoo 的 ir_model_data.module：卸载模块时按列级联，而不是靠猜码前缀。")
    add("--")
    add("-- 生成结果：权限码 %d/%d 有归属，菜单 %d/%d 有归属。" %
        (len(perm_assign), perm_total, len(menu_assign), menu_total))
    add("-- 权限按 permission_code 回填（id 在部分行上不稳定），菜单按 id 回填（部分 menu_code 为 NULL）。")
    add("")
    add("-- ── 1. 加列 ──")
    add("ALTER TABLE sys_permission ADD COLUMN IF NOT EXISTS module_code VARCHAR(64);")
    add("ALTER TABLE sys_menu       ADD COLUMN IF NOT EXISTS module_code VARCHAR(64);")
    add("")
    add("COMMENT ON COLUMN sys_permission.module_code IS")
    add("    '所属模块（对标 Odoo ir_model_data.module）：租户未开通该模块则此权限码恒被拒';")
    add("COMMENT ON COLUMN sys_menu.module_code IS")
    add("    '所属模块：租户未开通则该菜单不出现（base=平台通用，不参与模块门）';")
    add("")

    add("-- ── 2. 权限码回填（按 permission_code）──")
    add("UPDATE sys_permission SET module_code = NULL WHERE module_code IS NOT NULL;")
    for module in sorted(set(perm_assign.values())):
        codes = sorted(c for c, m in perm_assign.items() if m == module)
        add("")
        add("-- %s：%d 条" % (module, len(codes)))
        add(_render_in_update("sys_permission", "permission_code", module, codes))
    add("")

    add("-- ── 3. 菜单回填（按 id）──")
    add("UPDATE sys_menu SET module_code = NULL WHERE module_code IS NOT NULL;")
    by_module = defaultdict(list)
    for menu_id, module in menu_assign.items():
        by_module[module].append(menu_id)
    for module in sorted(by_module):
        ids = sorted(by_module[module])
        add("")
        add("-- %s：%d 条" % (module, len(ids)))
        add(_render_in_update("sys_menu", "id", module, ids, quote=False))
    add("")

    add("-- ── 4. 索引：解析「码 → 模块」要按编码精确命中 ──")
    add("CREATE INDEX IF NOT EXISTS idx_sys_permission_module_code "
        "ON sys_permission (module_code);")
    add("CREATE INDEX IF NOT EXISTS idx_sys_menu_module_code ON sys_menu (module_code);")
    add("")

    add("-- ── 5. 自检：回填必须无遗漏，且不得指向未注册的模块 ──")
    add("DO $$")
    add("DECLARE n BIGINT;")
    add("BEGIN")
    add("    SELECT COUNT(*) INTO n FROM sys_permission WHERE deleted = 0 AND module_code IS NULL;")
    add("    IF n > 0 THEN")
    add("        RAISE EXCEPTION '模块归属回填不完整：% 条权限码仍无 module_code', n;")
    add("    END IF;")
    add("")
    add("    SELECT COUNT(*) INTO n FROM sys_menu WHERE deleted = 0 AND module_code IS NULL;")
    add("    IF n > 0 THEN")
    add("        RAISE EXCEPTION '模块归属回填不完整：% 条菜单仍无 module_code', n;")
    add("    END IF;")
    add("")
    add("    -- base 是「平台通用、不参与模块门」的显式标记，sys_module 里没有它，需排除")
    add("    SELECT COUNT(*) INTO n")
    add("      FROM sys_permission p")
    add("     WHERE p.deleted = 0 AND p.module_code IS NOT NULL AND p.module_code <> '%s'" % BASE)
    add("       AND NOT EXISTS (SELECT 1 FROM sys_module m")
    add("                        WHERE m.module_code = p.module_code AND m.deleted = 0);")
    add("    IF n > 0 THEN")
    add("        RAISE EXCEPTION '有 % 条权限码指向了未注册的模块', n;")
    add("    END IF;")
    add("")
    add("    SELECT COUNT(*) INTO n")
    add("      FROM sys_menu m")
    add("     WHERE m.deleted = 0 AND m.module_code IS NOT NULL AND m.module_code <> '%s'" % BASE)
    add("       AND NOT EXISTS (SELECT 1 FROM sys_module sm")
    add("                        WHERE sm.module_code = m.module_code AND sm.deleted = 0);")
    add("    IF n > 0 THEN")
    add("        RAISE EXCEPTION '有 % 条菜单指向了未注册的模块', n;")
    add("    END IF;")
    add("END $$;")

    return "\n".join(lines) + "\n"


def _render_in_update(table, key_column, module, keys, quote=True):
    """一条 UPDATE：同一模块的键合并成 IN 列表（1850 条逐行 UPDATE 会撑爆迁移文件）。"""
    rendered = ", ".join(("'%s'" % k) if quote else str(k) for k in keys)
    return "UPDATE %s SET module_code = '%s' WHERE %s IN (%s);" % (
        table, module, key_column, rendered)


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--dry-run", action="store_true", help="只打统计，不写文件")
    parser.add_argument("--out", default=str(MIGRATION_PATH), help="输出路径")
    args = parser.parse_args()

    conn = psycopg2.connect(DSN)
    try:
        cur = conn.cursor()
        perm_assign, menu_assign, perm_total, menu_total = build_assignments(cur)
        cur.close()
    finally:
        conn.close()

    perm_dist = defaultdict(int)
    for module in perm_assign.values():
        perm_dist[module] += 1
    menu_dist = defaultdict(int)
    for module in menu_assign.values():
        menu_dist[module] += 1

    print("权限码：%d/%d 有归属；人工判定 %d 条" %
          (len(perm_assign), perm_total,
           sum(1 for c in perm_assign if c in MANUAL_PERMISSION_OVERRIDES)))
    print("菜单：%d/%d 有归属" % (len(menu_assign), menu_total))
    print("权限归属分布：" + ", ".join("%s=%d" % kv for kv in sorted(perm_dist.items())))
    print("菜单归属分布：" + ", ".join("%s=%d" % kv for kv in sorted(menu_dist.items())))

    if args.dry_run:
        return

    sql = render_sql(perm_assign, menu_assign, perm_total, menu_total)
    with open(args.out, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(sql)
    print("written: %s (%d 行)" % (args.out, sql.count("\n")))


if __name__ == "__main__":
    main()
