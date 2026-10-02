# -*- coding: utf-8 -*-
"""
「动词端点有校验、CRUD 端点直通」体检（只读静态扫描）

## 为什么要有这条规则

`docs/audit-20260930/00-总览与索引.md` §3.5 把这一条列为**全仓最普遍**的缺陷形态
（营销、CRM、HR、财务、销售、采购、仓储、质量 八份分域报告独立得出同一结论）：

  `publish / approve / cancel / 作废 / 完成` 这些**动词端点**普遍写了状态前置；
  而同一个 Controller 里的 `PUT /{id}`（update）、`DELETE /{id}`、`DELETE /batch`
  几乎一律是 `updateById` / `removeById` / `removeBatchByIds` 直通，从未跟业务规则对齐。

根因判断：动词接口是"想清楚业务后写的"，CRUD 端点是**模板代码复制来的**。
所以逐页补 `v-if` 治不了本 —— 要有一条能**持续检出**这类端点的规则，
新写的 Controller 一提交就能被发现。

## 它怎么判

按 Controller 文件聚合，先认出两类方法：

* **动词方法**：带状态前置的写操作（方法体里出现 `getStatus()` / `Status` 常量比较并抛异常）。
  识别标志：出现 `throw` 且同行/邻近出现 `status` 相关判断。
* **直通 CRUD 方法**：`@PutMapping` / `@DeleteMapping` 且方法体里出现
  `updateById(` / `removeById(` / `removeBatchByIds(` / `deleteById(` / `deleteBatchIds(`
  而**没有任何状态判断**。

然后给每个 Controller 算一个"该文件里动词方法的占比"：
* 文件里**有**动词端点（说明作者知道要校验状态），却**同时**存在直通 CRUD ⇒ 报 **⚠ 疑似**（这就是那个形态）；
* 文件里完全没有动词端点 ⇒ 只报 **· 提示**（可能是纯档案页，按总览 §2.4 属正常，不必改）。

用法::

    python tools/audit-crud-endpoint-state-guard.py            # 汇总
    python tools/audit-crud-endpoint-state-guard.py --detail   # 逐条列出方法
    python tools/audit-crud-endpoint-state-guard.py --json > out.json
"""
from __future__ import annotations

import argparse
import io
import json
import re
import sys
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
BACKEND = ROOT / "backend"

# 动词端点的方法名（这些动作在本仓普遍带状态前置）
VERB_NAMES = re.compile(
    r"\b(approve|reject|submit|publish|unpublish|cancel|complete|finish|void|revoke|"
    r"confirm|verify|close|archive|activate|disable|enable|start|stop|post|settle|"
    r"sign|makeEffective|terminate|renew|ship|receive|execute|handle|win|lose|convert)\w*\s*\(",
    re.I,
)

# 直通式持久化调用（模板代码的指纹）
PASSTHROUGH = re.compile(
    r"\b(updateById|removeById|removeByIds|removeBatchByIds|deleteById|deleteBatchIds|"
    r"saveOrUpdate|update\s*\(\s*null)\s*\(",
)

# 状态判断的指纹：getStatus()/setStatus 之外，还要有比较或抛异常
STATUS_READ = re.compile(r"getStatus\s*\(|\.status\b|Status\.", re.I)
THROWS = re.compile(r"\bthrow\s+(new\s+)?\w*", re.I)

# 本类的「守卫方法」命名约定。
#
# 本仓常见的写法是**把守卫抽成私有方法**（assertDeletable / requireUnconverted / requireDraft /
# getAndCheck / assertNotTerminal / requireShopLink…），调用方方法体里既没有 getStatus 也没有 throw。
# 这类**不是**"裸奔"，但也不该被静默排除（那会漏掉真缺口）⇒ 单独归为一档，让人先看"裸奔"那一档。
# ⚠️ `getAndCheck` / `holdsXxxRole` / `validateXxx` 是本仓实际在用的守卫命名（2026-10-01 复核得出）：
#    `getAndCheck(id, status, msg)` 是 stock 域七个 ServiceImpl 的统一守卫（取数+校验一体），
#    `holdsSuperAdminRole/holdsTenantAdminRole` 是权限守卫，`validateDemandUpdate` 是需求单守卫。
#    补进来后仍只是"归到有守卫档"，**不排除**（validate 也可能是纯参数校验，故不能当免检）。
GUARD_CALL = re.compile(
    r"\b(assert|require|check|ensure|guard|verify|validate|holds|getAndCheck)\w*\s*\(",
    re.I,
)

# 「名字就不是 CRUD 端点」的一类：重算/汇总、批作业、打印计数、导出导入、内部回写。
# 它们里有 updateById 属正常（内部状态维护），**不是**"用户能绕过的 CRUD 入口"，
# 单独归为一档以免淹没真正要复核的"裸奔"。刻意保守：只认明确的前缀/命名模式。
NON_CRUD = re.compile(
    r"^(calculate|calc|sum|recalc|refresh|derive|build|mark|increment|export|import|"
    r"writeback|sync|auto)\w*$"
    r"|^\w*print\w*$",
    re.I,
)

MAPPING = re.compile(r"@(Get|Post|Put|Delete|Patch)Mapping\s*\(([^)]*)\)")
MAPPING_BARE = re.compile(r"@(Get|Post|Put|Delete|Patch)Mapping\b(?!\s*\()")
SIGNATURE = re.compile(
    r"public\s+[\w<>\[\],.\s?]+\s+(\w+)\s*\(", re.S
)

# 方法体的粗略切分。
# Controller：方法前是 `    @XxxMapping`；
# ServiceImpl：方法前是 `    @Override` 或直接 `    public ...`（带 4 空格缩进）。
# 两者都用同一个切分点，够用且不引入 Java 解析器。
METHOD_SPLIT = re.compile(r"\n(?=\s{4}(?:@(?:Get|Post|Put|Delete|Patch)Mapping|@Override|public\s))")


def method_chunks(text: str):
    """按注解/修饰符切成若干方法块，产出 (HTTP 方法或空, 路径参数, 方法名, 方法文本)。"""
    for part in METHOD_SPLIT.split(text):
        http, args = "", ""
        m = MAPPING.search(part)
        if m:
            http, args = m.group(1).upper(), m.group(2)
        else:
            mb = MAPPING_BARE.search(part)
            if mb:
                http = mb.group(1).upper()
        names = SIGNATURE.findall(part)
        if not names:
            continue
        yield (http, args, names[-1], part)


def analyse(path: Path):
    text = path.read_text(encoding="utf-8", errors="replace")
    verbs, passthrough = [], []
    for http, args, name, body in method_chunks(text):
        has_status = bool(STATUS_READ.search(body)) and bool(THROWS.search(body))
        is_passthrough = bool(PASSTHROUGH.search(body))
        if is_passthrough and not has_status:
            passthrough.append({"http": http or "-", "name": name,
                                "guarded": bool(GUARD_CALL.search(body)),
                                "noncrud": bool(NON_CRUD.match(name)),
                                "line": text[:text.find(body)].count("\n") + 1})
        elif VERB_NAMES.search(name + "(") and has_status:
            verbs.append({"http": http or "-", "name": name})
    return verbs, passthrough


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--detail", action="store_true", help="逐条列出方法")
    ap.add_argument("--json", action="store_true", help="输出 JSON")
    args = ap.parse_args()

    flagged, noted, clean = [], [], 0
    # ⚠️ 必须把 **ServiceImpl 一起扫**：本仓的写操作是 Controller → Service，
    #    状态前置写在 Service 里（Controller 只是转调）。只扫 Controller 会得到
    #    "0 个疑似"的假清白 —— 首次实现就踩了这个坑（335 clean / 0 suspect）。
    targets = sorted(list(BACKEND.rglob("*Controller.java")) + list(BACKEND.rglob("*ServiceImpl.java")))
    for path in targets:
        if "/target/" in str(path).replace("\\", "/"):
            continue
        verbs, passthrough = analyse(path)
        if not passthrough:
            clean += 1
            continue
        rel = str(path.relative_to(ROOT)).replace("\\", "/")
        if verbs:
            flagged.append((rel, verbs, passthrough))
        else:
            noted.append((rel, passthrough))

    if args.json:
        print(json.dumps(
            {"suspect": [{"file": f, "verbs": v, "passthrough": p} for f, v, p in flagged],
             "note": [{"file": f, "passthrough": p} for f, p in noted],
             "cleanFiles": clean},
            ensure_ascii=False, indent=2))
        return

    print("=" * 100)
    print("「动词端点有校验、CRUD 端点直通」体检")
    print("=" * 100)
    print(f"干净（无直通 CRUD）的 Controller: {clean} 个")
    print()
    n_methods = sum(len(p) for _, _, p in flagged)
    n_naked = sum(1 for _, _, ps in flagged for p in ps
                  if not p.get("guarded") and not p.get("noncrud"))
    n_guarded = sum(1 for _, _, ps in flagged for p in ps if p.get("guarded"))
    n_noncrud = n_methods - n_naked - n_guarded
    print(f"⚠ 疑似（同文件里既有带状态校验的动词端点、又有直通 CRUD）: {len(flagged)} 个文件 / {n_methods} 个方法")
    print(f"    ├─ **裸奔**（既无状态判断、也无守卫调用）—— 优先复核这一档 : {n_naked} 个")
    print(f"    ├─ 有守卫（调用了本类 assert/require/check 方法，守卫写在别处）: {n_guarded} 个")
    print(f"    └─ 非 CRUD 端点（重算/批作业/打印/导出/内部回写，名字即可判定）: {n_noncrud} 个")
    for rel, verbs, passthrough in flagged:
        print(f"   {rel}")
        print(f"      已有状态校验的动词端点 {len(verbs)} 个：{', '.join(v['name'] for v in verbs[:8])}")
        for p in passthrough[:8]:
            if p.get("guarded"):
                mark = "·有守卫"
            elif p.get("noncrud"):
                mark = "·非CRUD"
            else:
                mark = "·**裸奔**"
            print(f"      ↳ {p['http']} {p['name']}(){mark}")
        if len(passthrough) > 8:
            print(f"      ↳ ... 另有 {len(passthrough) - 8} 个")
    print()
    print(f"· 提示（文件里没有任何动词端点，可能本就是档案/配置页，按总览 §2.4 无需门控）: "
          f"{len(noted)} 个文件 / {sum(len(p) for _, p in noted)} 个方法")
    if args.detail:
        for rel, passthrough in noted:
            print(f"   {rel}: " + ", ".join(f"{p['http']} {p['name']}()" for p in passthrough[:6]))
    print()
    print("=" * 100)
    print("判定口径：动词端点（approve/cancel/…）存在 ⇒ 作者知道要校验状态；")
    print("          同一 Controller/ServiceImpl 里还有直通 CRUD ⇒ 就是总览 §3.5 认定的那个形态，应补同口径前置。")
    print("⚠ 需人工判定：**子表/附属记录**的增删改（明细行、条款、附件、收款计划…）本身没有独立状态机，")
    print("  它们被主单的状态前置间接约束（主单不可改时页面进不来）。这类命中属误报，复核时按此排除。")
    print("⚠ 三档的区别（总数口径不变，只是把复核顺序排出来）：")
    print("  `·**裸奔**` = 本方法体里既无状态判断、也无守卫调用 —— **先复核这一档**；")
    print("  `·有守卫` = 调用了本类 assert/require/check 私有方法（守卫写在别处），多数无需补；")
    print("  `·非CRUD` = 方法名即判定为重算/批作业/打印/导出/内部回写，不是用户可触发的 CRUD 入口。")
    print("  ⚠ 后两档是**启发式**，不排除任何命中（宁可多列）：复核时若发现其中混着真缺口，仍应补。")
    print("=" * 100)


if __name__ == "__main__":
    main()
