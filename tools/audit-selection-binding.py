# -*- coding: utf-8 -*-
"""
列表页「选中态回填」体检（只读）

背景：2026-09-30 全模块审计发现一类「死按钮」——页面顶部「批量删除/批量导出」
依赖 `selectedRowKeys`，但 `@selection-change` 的处理器没把选中项写回 ref
（写成 `selectedRowKeys = ids` 或 `(selectedRowKeys as any) = keys`，漏了 `.value`），
导致勾选永远不生效、按钮点了只提示"请先选择"。

检查项：
  ① 内联处理器（`@selection-change="(...) => {...}"`）里是否含 `.value`
  ② 命名处理器（function/箭头函数）体内是否含 `.value` 赋值
  ③ 声明了 selected* ref 但全文件**没有任何** `@selection-change` 绑定

用法: python tools/audit-selection-binding.py
"""
from __future__ import annotations

import re
import sys
import json
from pathlib import Path

try:
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:
    pass

ROOT = Path(__file__).resolve().parent.parent
VIEWS = ROOT / "frontend" / "apps" / "pc-admin" / "src" / "views"
BS = chr(92)

# 名字看着像表格勾选、但已人工确认**与表格无关**的 ref（不进 ③ 号清单）。
# 目前只有一条：工作台「自定义指标」的勾选列表 —— 它是个 checkbox-group，
# 与 el-table 的 @selection-change 无关，且 `.value` 用得是对的。
# 来源：00-总览与索引 §3.4 的「❓ 1 处待人工确认：views/dashboard/index.vue（customSelectedIds）」。
NON_TABLE_SELECTION_REFS = {"customSelectedIds"}


def body_of(text: str, start: int) -> str:
    i = text.find("{", start)
    if i < 0:
        return ""
    depth = 0
    for j in range(i, min(len(text), i + 12000)):
        if text[j] == "{":
            depth += 1
        elif text[j] == "}":
            depth -= 1
            if depth == 0:
                return text[i:j + 1]
    return text[i:]


def main():
    inline_bad, fn_bad, fn_ok, orphan = [], [], 0, []
    for f in sorted(VIEWS.rglob("*.vue")):
        t = f.read_text(encoding="utf-8", errors="replace")
        rel = str(f.relative_to(ROOT)).replace(BS, "/")

        handlers = list(re.finditer(r'@selection-change\s*=\s*"([^"]+)"', t))
        if not handlers:
            # ③ 声明了「表格勾选」类 ref（selectedRowKeys/selectedIds…）却没有任何绑定。
            #    两个必须排除的误报源：
            #      a) 用对象式选中 `:row-selection="rowSelection"`（回调写在对象里，含 .value）
            #      b) 变量与表格勾选无关（selectedCategoryId / expandedRowKeys…）
            if ":row-selection" in t or "rowSelection" in t:
                continue
            # 口径收紧为「名字**以 selected 开头**」或「表格勾选惯用名」（SelectedRowKeys / SelectedKeys）。
            # 原先写的是 `\w*SelectedIds` —— 尾部匹配会把与表格勾选无关的变量也算进来，
            # 实测误报：`dashboard/index.vue` 的 `customSelectedIds` 是工作台**自定义指标勾选**
            # （checkbox-group，`.value` 用得是对的），与被审计的「表格选中态」毫无关系
            # （见 00-总览 §3.4 的「❓ 1 处待人工确认」，本次确认即此条）。
            # 名字仍保持原口径（camelCase 的 *SelectedRowKeys / *SelectedIds / *SelectedKeys，
            # 正是不写 `.value` 那批代码的命名习惯），只额外排除**已人工确认与表格勾选无关**的同名变量：
            #   · `customSelectedIds`（dashboard/index.vue）是工作台「自定义指标」的勾选列表
            #     （checkbox-group，`.value` 用得是对的）—— 即 00-总览 §3.4 里那行
            #     「❓ 1 处待人工确认：views/dashboard/index.vue（customSelectedIds）」，本次确认即此条。
            names = [n for n in re.findall(
                r"const\s+(\w*SelectedRowKeys|\w*SelectedIds|\w*SelectedKeys)\s*=\s*ref[<(]", t)
                if n not in NON_TABLE_SELECTION_REFS]
            if names:
                orphan.append((rel, names))
            continue

        for m in handlers:
            h = m.group(1).strip()
            line = t[: m.start()].count("\n") + 1
            if "(" in h or "=>" in h:
                if ".value" in h:
                    continue
                inline_bad.append((rel, line, h[:100]))
            else:
                # 定义可能是 function 声明或箭头函数，且签名里可能带嵌套括号
                # （如 `(rows: DmsChannel[], keys: (string | number)[])`），
                # 所以不解析签名，直接找 `名字` 之后第一个 `{` / `=>` 作为函数体起点。
                mm = re.search(
                    rf"(?:function\s+{re.escape(h)}\s*\(|const\s+{re.escape(h)}\s*=\s*(?:async\s*)?\()",
                    t,
                )
                if not mm:
                    inline_bad.append((rel, line, f"{h}(未找到定义，需人工确认)"))
                    continue
                b = body_of(t, mm.start())
                if ".value" in b:
                    fn_ok += 1
                else:
                    fn_bad.append((rel, line, h, b.replace("\n", " ").strip()[:100]))

    print("=" * 90)
    print("列表页「选中态回填」体检")
    print("=" * 90)
    print(f"✅ 命名处理器写回正确: {fn_ok} 处\n")

    print(f"❌ 内联处理器未写回 .value（勾选不生效 / 可能运行时抛错）: {len(inline_bad)} 处")
    for rel, line, h in inline_bad:
        print(f"   {rel}:{line}\n      {h}")

    print(f"\n❌ 命名处理器函数体内无 .value 赋值: {len(fn_bad)} 处")
    for rel, line, h, b in fn_bad:
        print(f"   {rel}:{line}  {h}()\n      {b}")

    print(f"\n❌ 声明了 selected* 却没有任何 @selection-change 绑定: {len(orphan)} 处")
    for rel, names in orphan:
        print(f"   {rel}  refs={names}")

    out = ROOT / "tools" / "audit-selection-binding.json"
    out.write_text(json.dumps({
        "inline_bad": [{"file": a, "line": b, "handler": c} for a, b, c in inline_bad],
        "fn_bad": [{"file": a, "line": b, "handler": c} for a, b, c, _ in fn_bad],
        "orphan": [{"file": a, "refs": b} for a, b in orphan],
    }, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"\n已写出 {out.relative_to(ROOT)}")
    print("\n⚠ 命名处理器为「空实现/预留」的（注释里写「预留批量操作」）通常无害；")
    print("   请人工确认该页是否真的有依赖选中态的批量按钮。")


if __name__ == "__main__":
    main()
