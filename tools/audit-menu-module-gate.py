# -*- coding: utf-8 -*-
"""菜单层模块门盘点（2026-09-27）。

背景
----
接口层的「模块门」由 `ModuleEntitlementInterceptor`（core-api）承担：
权限码 →（`sys_module_permission` 最长前缀、同长取 sort 小）→ 模块 → 该租户是否开通 → 未开通 403。
菜单层此前没有这道门，于是出现「导航里看得见、点进去 403」的口径不一致。

本脚本不改任何代码，只回答加门**之前**必须先知道的三件事：

1. **归属覆盖率**：菜单 `menu_code` 有多少条能按同一口径派生出模块？
   派生不出的（本脚本称 fail-open）会穿过模块门 —— 这是「模块关了但菜单还在」的残留面。
2. **fail-open 清单长什么样**：按 client_type / menu_type / menu_code 首段分组，
   便于判断是「命名空间与权限前缀不一致」（可修映射表）还是「本来就不是业务模块」（如 dashboard、mega:* 分组）。
3. **加门后的影响面**：对每个租户，模拟「过滤④ + 空目录剪枝」后哪些导航节点会消失。

口径（与 Java 侧严格一致）
------------------------
* 前缀匹配：`menu_code` 以 `permission_prefix` 开头，**忽略大小写**（Java 用 `regionMatches(true, ...)`）。
* 优先级：前缀越长越优先；同长取 `sort` 小；再同则前缀字典序。
* 开通判定：`sys_tenant_module.status = 0 AND deleted = 0`，且 `expire_time IS NULL OR expire_time > now()`。
* 派生不出模块 ⇒ 放行（fail-open，与接口层「码无归属前缀不拦」同一取向）。
* 剪枝：仅对 `menu_type = 0`（目录）且 children 为空的节点生效 —— 叶子页面（menu_type=1）不参与。

用法
----
    python tools/audit-menu-module-gate.py                    # 报告打到 stdout
    python tools/audit-menu-module-gate.py --out docs/MENU_MODULE_GATE_AUDIT.md
    python tools/audit-menu-module-gate.py --json             # 机器可读
"""
import argparse
import json
import sys
from collections import Counter, defaultdict

import psycopg2

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"

MENU_SQL = """
SELECT id, parent_id, menu_code, menu_name, menu_type, client_type, menu_level, sort
FROM sys_menu
WHERE deleted = 0 AND status = 1 AND visible = 1
"""

RULE_SQL = """
SELECT module_code, permission_prefix, sort
FROM sys_module_permission
WHERE deleted = 0
"""

TENANT_MODULE_SQL = """
SELECT tenant_id, module_code, expire_time
FROM sys_tenant_module
WHERE deleted = 0 AND status = 0
  AND (expire_time IS NULL OR expire_time > now())
"""


def fetch(cur, sql):
    cur.execute(sql)
    cols = [d[0] for d in cur.description]
    return [dict(zip(cols, row)) for row in cur.fetchall()]


def load_rules(cur):
    """前缀规则，按匹配优先级排序。"""
    rows = fetch(cur, RULE_SQL)
    rules = [
        (r["permission_prefix"].strip(), r["module_code"].strip())
        for r in rows
        if r["permission_prefix"] and r["permission_prefix"].strip() and r["module_code"]
    ]
    rules.sort(key=lambda kv: (-len(kv[0]), kv[1], kv[0]))
    return rules


def resolve_module(menu_code, rules):
    """菜单码 → 模块；无命中返回 None（fail-open）。"""
    if not menu_code or not menu_code.strip():
        return None
    code = menu_code.strip().upper()
    for prefix, module in rules:
        if code.startswith(prefix.upper()):
            return module
    return None


def load_menus(cur):
    rows = fetch(cur, MENU_SQL)
    for r in rows:
        r["id"] = int(r["id"])
        r["parent_id"] = int(r["parent_id"])
        r["menu_type"] = int(r["menu_type"])
        r["menu_level"] = int(r["menu_level"])
    return rows


def load_tenant_modules(cur):
    result = defaultdict(set)
    for r in fetch(cur, TENANT_MODULE_SQL):
        result[int(r["tenant_id"])].add(r["module_code"])
    return result


def is_module_open(valid_codes, module_code):
    """与 Java 侧 isModuleOpen 同口径：精确命中，或开通记录里写了更细的码（sale:order → sale）。"""
    if module_code in valid_codes:
        return True
    prefix = module_code + ":"
    return any(v and v.startswith(prefix) for v in valid_codes)


def build_children(menus):
    children = defaultdict(list)
    for m in menus:
        children[m["parent_id"]].append(m)
    for kids in children.values():
        kids.sort(key=lambda x: (x["sort"] is None, x["sort"] or 0, x["id"]))
    return children


def prune_empty_dirs(nodes, children):
    """模拟 MenuServiceImpl 的剪枝：menu_type=0 且 children 为空的目录节点剔除（递归）。"""
    kept = []
    for node in nodes:
        kids = prune_empty_dirs(children.get(node["id"], []), children)
        if node["menu_type"] == 0 and not kids:
            continue
        node = dict(node)
        node["children"] = kids
        kept.append(node)
    return kept


def flatten(tree, depth=0, acc=None):
    if acc is None:
        acc = []
    for node in tree:
        acc.append((depth, node))
        flatten(node.get("children", []), depth + 1, acc)
    return acc


def subtree_size(node):
    return 1 + sum(subtree_size(k) for k in node.get("children", []))


def analyze(menus, rules):
    for m in menus:
        m["module"] = resolve_module(m["menu_code"], rules)
    return menus


def report(menus, rules, tenant_modules):
    lines = []
    add = lines.append

    add("# 菜单层模块门盘点")
    add("")
    add("口径：`menu_code` 以 `permission_prefix` 开头（忽略大小写、最长优先、同长取 sort 小）→ 模块 → 该租户已开通。")
    add("派生不出模块的菜单记为 **fail-open**，会被模块门放行。")
    add("")

    # ── 1. 前缀规则体检 ──
    add("## 1. 前缀规则（sys_module_permission）")
    add("")
    add("| 模块 | 前缀 |")
    add("| --- | --- |")
    by_module = defaultdict(list)
    for prefix, module in rules:
        by_module[module].append(prefix)
    for module in sorted(by_module):
        add("| `%s` | %s |" % (module, ", ".join("`%s`" % p for p in by_module[module])))
    add("")

    # 同长前缀歧义（与 tools/verify-module-mapping.cjs 同断言口径）
    same_len = defaultdict(list)
    for prefix, module in rules:
        same_len[len(prefix)].append((prefix, module))
    ambiguous = []
    for length, items in same_len.items():
        if len(items) > 1:
            prefixes = [p for p, _ in items]
            for i, (p1, _) in enumerate(items):
                for p2, _ in items[i + 1:]:
                    if p1.upper().startswith(p2.upper()):
                        ambiguous.append((p1, p2))
    add("- 同长前缀互为前缀的歧义：%s" % ("无" if not ambiguous else ambiguous))
    add("")

    # ── 2. 全局归属覆盖 ──
    add("## 2. 全局归属覆盖（所有 client_type）")
    add("")
    total = len(menus)
    open_count = sum(1 for m in menus if m["module"] is None)
    add("- 菜单总数：%d（deleted=0 / status=1 / visible=1）" % total)
    add("- 能派生出模块：%d" % (total - open_count))
    add("- fail-open（派生不出）：%d（占 %.1f%%）" % (open_count, 100.0 * open_count / max(total, 1)))
    add("")

    # ── 3. 按 client_type 的覆盖与 fail-open 首段 ──
    add("## 3. 各 client_type 的覆盖情况")
    add("")
    add("| clientType | 菜单数 | 派生成功 | fail-open | fail-open 首段分布 |")
    add("| --- | --- | --- | --- | --- |")
    for ct in sorted({m["client_type"] for m in menus}):
        rows = [m for m in menus if m["client_type"] == ct]
        ok = [m for m in rows if m["module"]]
        bad = [m for m in rows if not m["module"]]
        segs = Counter((m["menu_code"] or "").split(":")[0] for m in bad)
        seg_txt = ", ".join("`%s`×%d" % (s, c) for s, c in segs.most_common(8)) or "-"
        add("| `%s` | %d | %d | %d | %s |" % (ct, len(rows), len(ok), len(bad), seg_txt))
    add("")

    # ── 4. fail-open 明细（只列导航节点：menu_type 0/1）──
    add("## 4. fail-open 明细（导航节点 menu_type ∈ {0,1}）")
    add("")
    for ct in sorted({m["client_type"] for m in menus}):
        bad = [m for m in menus if m["client_type"] == ct and not m["module"] and m["menu_type"] in (0, 1)]
        if not bad:
            continue
        add("### `%s`（%d 条）" % (ct, len(bad)))
        add("")
        add("| id | menu_code | 名称 | type | level | parent |")
        add("| --- | --- | --- | --- | --- | --- |")
        for m in sorted(bad, key=lambda x: (x["parent_id"], x["id"])):
            add("| %d | `%s` | %s | %d | %d | %d |" % (
                m["id"], m["menu_code"] or "", m["menu_name"] or "", m["menu_type"], m["menu_level"], m["parent_id"]))
        add("")

    # ── 5. 各租户加门后的影响 ──
    add("## 5. 各租户加门后的影响预测（过滤④ + 空目录剪枝）")
    add("")
    for tenant_id in sorted(tenant_modules):
        valid = tenant_modules[tenant_id]
        add("### 租户 %d（已开通 %d 个模块：%s）" % (
            tenant_id, len(valid), ", ".join("`%s`" % c for c in sorted(valid))))
        add("")
        for ct in ("tenant-admin", "system-admin"):
            all_rows = [m for m in menus if m["client_type"] == ct]
            if not all_rows:
                continue
            # 模拟：只保留「模块已开通」或 fail-open 的节点
            kept = [m for m in all_rows if m["module"] is None or is_module_open(valid, m["module"])]
            blocked = [m for m in all_rows if m not in kept]
            children_all = build_children(all_rows)
            children_kept = build_children(kept)
            tree_all = prune_empty_dirs(children_all.get(0, []), children_all)
            tree_kept = prune_empty_dirs(children_kept.get(0, []), children_kept)
            removed_nodes = flatten(tree_all)
            kept_ids = {n["id"] for _, n in flatten(tree_kept)}
            vanished = [(d, n) for d, n in removed_nodes if n["id"] not in kept_ids]
            add("**clientType=%s**：树节点 %d → %d，其中因模块门/剪枝消失 %d 条" % (
                ct, len(removed_nodes), len(kept_ids), len(vanished)))
            add("")
            if vanished:
                add("| id | menu_code | 名称 | type | 消失原因 |")
                add("| --- | --- | --- | --- | --- |")
                for _, n in vanished:
                    if n["module"] and not is_module_open(valid, n["module"]):
                        reason = "模块未开通（%s）" % n["module"]
                    else:
                        reason = "父目录被剪枝（自身本可通过）"
                    add("| %d | `%s` | %s | %d | %s |" % (
                        n["id"], n["menu_code"] or "", n["menu_name"] or "", n["menu_type"], reason))
                add("")
            else:
                add("（无变化）")
                add("")
    return "\n".join(lines)


def main():
    ap = argparse.ArgumentParser(description="菜单层模块门盘点")
    ap.add_argument("--out", help="把 Markdown 报告写到指定文件")
    ap.add_argument("--json", action="store_true", help="输出机器可读 JSON")
    args = ap.parse_args()

    conn = psycopg2.connect(DSN)
    cur = conn.cursor()
    rules = load_rules(cur)
    menus = analyze(load_menus(cur), rules)
    tenant_modules = load_tenant_modules(cur)
    cur.close()
    conn.close()

    if args.json:
        payload = {
            "rules": [{"moduleCode": m, "prefix": p} for p, m in rules],
            "menus": [
                {
                    "id": m["id"], "parentId": m["parent_id"], "menuCode": m["menu_code"],
                    "menuName": m["menu_name"], "menuType": m["menu_type"],
                    "clientType": m["client_type"], "module": m["module"],
                }
                for m in menus
            ],
            "tenantModules": {str(k): sorted(v) for k, v in tenant_modules.items()},
        }
        text = json.dumps(payload, ensure_ascii=False, indent=2)
    else:
        text = report(menus, rules, tenant_modules)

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
