# -*- coding: utf-8 -*-
"""推导 `sys_permission` / `sys_menu` 的 module_code 回填值（只读，不改库）。

## 为什么需要它

对标 Odoo 的 `ir_model_data.module`：**"这条记录属于哪个模块"应当是数据自带的列**，
而不是事后用一张「模块 → 权限码前缀」映射表做最长前缀匹配去猜。
本脚本负责把这最后一轮"猜"做完，并**把猜不出来的部分显式交给人判定**——
猜错会被固化进迁移，比推不出来更危险。

## 推导优先级

1. **权限码前缀**：`sys_module_permission` 最长前缀优先 / 同长取 sort 小（与 Java 侧
   `ModuleEntitlementResolver` 同口径）。
2. **菜单码前缀**：同上（`agreement:`、`finance:`、`tenant-admin:` 这类能直接命中）。
3. **顶层 mega 分组**：`mega:<module>` → 该模块（`mega:delivery` 是唯一例外，→ dms）。
4. **二级 mega 分组命名空间**：`mega:ana:*` → analytics 之类，映射表见 `NAMESPACE_MAP`
   （**这是业务判定，不是算法**；脚本会把用到的每条映射连依据一起打印出来供复核）。
5. **父链继承**：父节点已确定归属的叶子菜单继承父模块（自顶向下传播到不动点）。

推不出来的进 `待人工判定` 清单，**不猜**。

## 用法

    python tools/derive-module-ownership.py                    # 报告打到 stdout
    python tools/derive-module-ownership.py --out docs/X.md    # 写文件
    python tools/derive-module-ownership.py --sql              # 额外输出回填 SQL
"""
import argparse
import sys
from collections import Counter, defaultdict

import psycopg2

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

# ── 业务判定表（不是算法）：二级 mega 分组的命名空间 → 模块 ──
# key 是 menu_code 的第二段（`mega:<key>:...` 里的 <key>），value 是模块编码。
# 依据：该分组的中文名 + 它子树里叶子的权限码前缀（脚本会打印核验列）。
NAMESPACE_MAP = {
    # 顶层分组自身的编码片段（`mega:<key>`）
    "sale": "sale",
    "purchase": "purchase",
    "warehouse": "warehouse",
    "delivery": "dms",           # 唯一特例：编码是 delivery，模块是 dms
    "finance": "finance",
    "crm": "crm",
    "marketing": "marketing",
    "analytics": "analytics",
    "master-data": "master-data",
    "settings": "settings",
    "hr": "hr",
    "trade": "trade",
    "system": "system",
    # 二级分组（缩写命名空间）
    "ana": "analytics",
    "mkt": "marketing",
    "wh": "warehouse",
    # 2026-10-02 模块拆分：`mega:wh:lend`（借进借出）与 `mega:wh:inventory-work`（库内作业）
    # 整组都是 WMS 库内作业页面（子菜单码 `wh:borrow-*` / `wh:receiving-order` / …），
    # 归新的 `wms` 模块；仓储下其余 `mega:wh:*` 分组仍是 ERP 库存（warehouse）。
    # 键更长者先命中（mega_namespace 从最具体开始试），故这两条要能压过上面的 "wh"。
    "wh:lend": "wms",
    "wh:inventory-work": "wms",
    "fin": "finance",
    "md": "master-data",
    "set": "settings",
    "dr": "dms",
    "dms": "dms",
    "sys": "system",
    "mall": "trade",
    "sale:order": "sale",        # 形如 mega:sale:order
    "sale:transact": "sale",
    "sale:query": "sale",
    "purchase:prepare": "purchase",
    "purchase:biz": "purchase",
    "purchase:query": "purchase",
}

# 需要**显式覆盖**的二级分组（命名空间映射不够、或会被父级误继承）。
# key 是完整 menu_code，value 是 (模块, 依据)。
EXPLICIT_MENU_OVERRIDES = {
    # 「设置 → 协议契约」下的菜单归 agreement 模块，而不是继承父级 settings
    "mega:set:agreement": ("agreement", "分组名即 agreement 模块（协议），不应继承 settings"),
    # 「系统 → 协议契约」下的条款字典归 system
    "mega:sys:agreement": ("system", "平台侧协议条款维护，属平台模块"),
}

# 平台通用（不属于任何可售模块）：工作台等。用 base 表示"人人都有、不参与模块门"。
BASE = "base"
BASE_CODES = {"dashboard", "dashboard:index", "dashboard:erp"}


def fetch(cur, sql, params=None):
    cur.execute(sql, params or ())
    cols = [d[0] for d in cur.description]
    return [dict(zip(cols, r)) for r in cur.fetchall()]


def load_prefix_rules(cur):
    rows = fetch(cur, """SELECT module_code, permission_prefix, sort FROM sys_module_permission
                         WHERE deleted = 0""")
    rules = [(r["permission_prefix"].strip(), r["module_code"].strip()) for r in rows
             if r["permission_prefix"] and r["permission_prefix"].strip() and r["module_code"]]
    rules.sort(key=lambda kv: (-len(kv[0]), kv[1], kv[0]))
    return rules


def by_prefix(code, rules):
    if not code:
        return None
    up = code.strip().upper()
    for prefix, module in rules:
        if up.startswith(prefix.upper()):
            return module
    return None


def load_menus(cur):
    return fetch(cur, """SELECT id, parent_id, menu_code, menu_name, menu_type, client_type, menu_level
                         FROM sys_menu WHERE deleted = 0 ORDER BY id""")


def load_permissions(cur):
    return fetch(cur, """SELECT id, permission_code FROM sys_permission WHERE deleted = 0 ORDER BY id""")


def mega_namespace(menu_code):
    """取 `mega:<a>` 或 `mega:<a>:<b>` 的判定键，从最具体的开始。"""
    if not menu_code or not menu_code.startswith("mega:"):
        return None
    rest = menu_code[len("mega:"):]
    parts = rest.split(":")
    keys = []
    if len(parts) >= 2:
        keys.append(parts[0] + ":" + parts[1])
    keys.append(parts[0])
    return keys


def derive_menus(menus, rules):
    """返回 (id → module, id → 依据)。"""
    assign = {}
    reason = {}

    # ① 前缀
    for m in menus:
        hit = by_prefix(m["menu_code"], rules)
        if hit:
            assign[m["id"]] = hit
            reason[m["id"]] = "前缀命中 `%s`" % m["menu_code"]

    # ② base 显式
    for m in menus:
        if m["id"] in assign:
            continue
        if (m["menu_code"] or "") in BASE_CODES:
            assign[m["id"]] = BASE
            reason[m["id"]] = "平台通用（工作台），不参与模块门"

    # ③ mega 分组
    for m in menus:
        if m["id"] in assign:
            continue
        code = m["menu_code"] or ""
        if code in EXPLICIT_MENU_OVERRIDES:
            mod, why = EXPLICIT_MENU_OVERRIDES[code]
            assign[m["id"]] = mod
            reason[m["id"]] = why
            continue
        keys = mega_namespace(code)
        if not keys:
            continue
        for k in keys:
            if k in EXPLICIT_MENU_OVERRIDES:
                mod, why = EXPLICIT_MENU_OVERRIDES[k]
                assign[m["id"]] = mod
                reason[m["id"]] = why
                break
            if k in NAMESPACE_MAP:
                assign[m["id"]] = NAMESPACE_MAP[k]
                reason[m["id"]] = "mega 分组 `mega:%s` → %s" % (k, NAMESPACE_MAP[k])
                break

    # ④ 父链继承（迭代到不动点）
    by_id = {m["id"]: m for m in menus}
    changed = True
    rounds = 0
    while changed and rounds < 20:
        changed = False
        rounds += 1
        for m in menus:
            if m["id"] in assign:
                continue
            parent = by_id.get(m["parent_id"])
            hop = 0
            while parent and hop < 30:
                if parent["id"] in assign:
                    assign[m["id"]] = assign[parent["id"]]
                    reason[m["id"]] = "继承父级 `%s`(%s)" % (parent["menu_code"], parent["id"])
                    changed = True
                    break
                parent = by_id.get(parent["parent_id"])
                hop += 1
    return assign, reason


def report(cur, out_sql=False):
    rules = load_prefix_rules(cur)
    perms = load_permissions(cur)
    menus = load_menus(cur)
    modules = {r["module_code"]: r for r in
               fetch(cur, "SELECT module_code, module_name, status FROM sys_module WHERE deleted = 0")}

    lines = []
    add = lines.append
    add("# 模块归属回填推导（只读产物，供复核）")
    add("")
    add("口径见脚本 docstring。**推不出来的不猜**，一律进待人工判定。")
    add("")

    # ── 0. 模块清单 ──
    add("## 0. 模块注册表")
    add("")
    add("| module_code | 名称 | status |")
    add("| --- | --- | --- |")
    for code in sorted(modules):
        r = modules[code]
        add("| `%s` | %s | %s |" % (code, r["module_name"] or "", r["status"]))
    add("")

    # ── 1. 权限码 ──
    add("## 1. 权限码（sys_permission，共 %d 条）" % len(perms))
    add("")
    pa, pr = {}, {}
    for p in perms:
        hit = by_prefix(p["permission_code"], rules)
        if hit:
            pa[p["id"]] = hit
            pr[p["id"]] = "前缀命中"
    dist = Counter(pa.values())
    add("### 1.1 推导分布")
    add("")
    add("| module_code | 条数 |")
    add("| --- | --- |")
    for code, cnt in dist.most_common():
        add("| `%s` | %d |" % (code, cnt))
    add("| **（推不出）** | **%d** |" % (len(perms) - len(pa)))
    add("")
    miss = [p for p in perms if p["id"] not in pa]
    if miss:
        add("### 1.2 待人工判定（%d 条）" % len(miss))
        add("")
        add("| permission_code | 建议归属 | 依据（需人工补） |")
        add("| --- | --- | --- |")
        for p in miss:
            add("| `%s` |  |  |" % p["permission_code"])
        add("")

    # ── 2. 菜单 ──
    ma, mr = derive_menus(menus, rules)
    add("## 2. 菜单（sys_menu，共 %d 条）" % len(menus))
    add("")
    dist = Counter(ma.values())
    add("### 2.1 推导分布")
    add("")
    add("| module_code | 条数 |")
    add("| --- | --- |")
    for code, cnt in dist.most_common():
        add("| `%s` | %d |" % (code, cnt))
    add("| **（推不出）** | **%d** |" % (len(menus) - len(ma)))
    add("")

    add("### 2.2 依据来源分布（可核验推导是否健康）")
    add("")
    src = Counter()
    for mid, why in mr.items():
        if why.startswith("前缀命中"):
            src["① 前缀命中"] += 1
        elif why.startswith("平台通用"):
            src["② 平台通用（base）"] += 1
        elif why.startswith("mega 分组") or why.startswith("分组名"):
            src["③ mega 分组语义"] += 1
        elif why.startswith("继承父级"):
            src["④ 父链继承"] += 1
        else:
            src["其它"] += 1
    for k, v in src.most_common():
        add("- %s：%d 条" % (k, v))
    add("")

    # mega 节点核验表
    add("### 2.3 mega 分组节点核验（人工复核这张表即可覆盖大半判定）")
    add("")
    add("| id | menu_code | 名称 | client | parent | type | 判定模块 | 依据 |")
    add("| --- | --- | --- | --- | --- | --- | --- | --- |")
    for m in menus:
        if (m["menu_code"] or "").startswith("mega:"):
            add("| %d | `%s` | %s | %s | %d | %d | %s | %s |" % (
                m["id"], m["menu_code"], m["menu_name"] or "", m["client_type"],
                m["parent_id"], m["menu_type"], ma.get(m["id"], "**待判**"), mr.get(m["id"], "-")))
    add("")

    miss_m = [m for m in menus if m["id"] not in ma]
    if miss_m:
        add("### 2.4 待人工判定（%d 条）" % len(miss_m))
        add("")
        add("| id | menu_code | 名称 | client | type | level | parent |")
        add("| --- | --- | --- | --- | --- | --- | --- |")
        for m in sorted(miss_m, key=lambda x: (x["parent_id"], x["id"])):
            add("| %d | `%s` | %s | %s | %d | %d | %d |" % (
                m["id"], m["menu_code"] or "", m["menu_name"] or "", m["client_type"],
                m["menu_type"], m["menu_level"], m["parent_id"]))
        add("")

    # ── 3. 模块门影响（回填后仍然"不受约束"的）──
    add("## 3. 回填后的模块门覆盖面")
    add("")
    add("- 权限码：%d/%d 有归属" % (len(pa), len(perms)))
    add("- 菜单码：%d/%d 有归属" % (len(ma), len(menus)))
    add("- 归属 `base`（不参与模块门）：%d 条" % sum(1 for v in ma.values() if v == BASE))
    add("")

    text = "\n".join(lines)
    if out_sql:
        text += sql_section(pa, ma, menus, perms)
    return text


def sql_section(pa, ma, menus, perms):
    lines = ["", "## 附：回填 SQL（待人工判定补完后执行）", "", "```sql"]
    for pid, mod in sorted(pa.items()):
        lines.append("UPDATE sys_permission SET module_code = '%s' WHERE id = %d;" % (mod, pid))
    for m in menus:
        mod = ma.get(m["id"])
        if mod:
            lines.append("UPDATE sys_menu SET module_code = '%s' WHERE id = %d;" % (mod, m["id"]))
    lines.append("```")
    return "\n".join(lines)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out")
    ap.add_argument("--sql", action="store_true")
    args = ap.parse_args()

    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    text = report(cur, out_sql=args.sql)
    cur.close()
    conn.close()

    if args.out:
        with open(args.out, "w", encoding="utf-8") as fh:
            fh.write(text)
        print("written: %s" % args.out)
    else:
        if hasattr(sys.stdout, "reconfigure"):
            sys.stdout.reconfigure(encoding="utf-8")
        print(text)


if __name__ == "__main__":
    main()
