# -*- coding: utf-8 -*-
"""
单据「状态 → 操作可用性」静态扫描 v2（只读，不改任何文件）

v1 的问题：只看到按钮自身的 v-if/:disabled，**看不见包裹它的父级 <template v-if>**，
于是 finance/ar-ap-adjust「记账」这类"父级已按 status 门控"的按钮被误报。
v2 改为栈式解析 actionCell 内的标签嵌套，收集每个按钮的**完整条件链**。

用法:
    python tools/audit-bill-button-gating.py            # 汇总
    python tools/audit-bill-button-gating.py --detail   # 逐条明细
"""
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

# 抓 #actionCell 插槽（允许 v-if 等属性在 #actionCell 之前）
SLOT_RE = re.compile(r"<template[^>]*#actionCell[^>]*>(.*?)</template>\s*(?=<template|\n\s*</|$)", re.S)
# 也兼容自闭合到同级的写法
SLOT_RE2 = re.compile(r"<template[^>]*#actionCell[^>]*>(.*)", re.S)

TAG_RE = re.compile(r"<(/?)([A-Za-z][\w.-]*)((?:\"[^\"]*\"|'[^']*'|[^>\"'])*?)(/?)>", re.S)
# 条件类属性
ATTR_RE = re.compile(r"""(?<![\w-])(v-if|v-else-if|v-show|:disabled|disabled)(?:\s*=\s*("([^"]*)"|'([^']*)'|([^\s>]+)))?""")

FLOW_WORDS = ("审核", "过账", "记账", "审批", "复核", "提交", "执行", "反审核", "弃审",
              "作废", "红冲", "红字", "冲销", "结转", "终止", "关闭", "发货", "拣货",
              "打包", "出库", "入库", "收货", "领用", "归还", "核销", "结账", "回滚", "重算")
CRUD_WORDS = ("修改", "编辑", "删除", "新增")


def inner_text(html: str) -> str:
    txt = re.sub(r"<[^>]+>", " ", html)
    txt = re.sub(r"\s+", " ", txt).strip()
    return txt[:40]


def scan_slot(body: str):
    """栈式解析，返回 [{tag,label,conds:[...]}]"""
    stack = []  # [(tag, [cond_str,...])]
    out = []
    pos = 0
    for m in TAG_RE.finditer(body):
        closing, tag, attrs, selfclose = m.group(1), m.group(2).lower(), m.group(3), m.group(4)
        if closing:
            # 弹栈到匹配的 tag
            for i in range(len(stack) - 1, -1, -1):
                if stack[i][0] == tag:
                    del stack[i:]
                    break
            continue

        conds = []
        for a in ATTR_RE.finditer(attrs):
            name = a.group(1)
            val = a.group(3) if a.group(3) is not None else (a.group(4) if a.group(4) is not None else a.group(5))
            if name == "disabled" and val is None:
                conds.append("disabled(静态)")
            elif val:
                conds.append(f"{name}={val}")
            elif name in ("v-if", "v-show"):
                conds.append(f"{name}")

        if tag == "button" or tag.startswith("a-button") or tag == "a-menu-item":
            # 取标签后到下一个 < 之间的文本作为文案
            end = m.end()
            nxt = body.find("<", end)
            raw = body[end: nxt if nxt != -1 else end + 60]
            label = inner_text(raw) or inner_text(body[m.start():m.start() + 200])
            out.append({
                "tag": tag,
                "label": label,
                "conds": [c for _, cs in stack for c in cs] + conds,
            })

        if not selfclose and tag not in ("input", "img", "br", "hr", "a-image", "a-tag", "a-tooltip-holder"):
            stack.append((tag, conds))
    return out


def find_slots(path: Path):
    text = path.read_text(encoding="utf-8", errors="replace")
    slots = []
    for m in SLOT_RE.finditer(text):
        line = text[: m.start()].count("\n") + 1
        slots.append((line, m.group(1)))
    return slots, text


def main():
    detail = "--detail" in sys.argv
    all_rows = []
    files = sorted(VIEWS.rglob("*.vue"))
    for f in files:
        try:
            slots, text = find_slots(f)
        except Exception:
            continue
        for start_line, body in slots:
            for r in scan_slot(body):
                if not r["label"]:
                    continue
                r["file"] = str(f.relative_to(ROOT)).replace("\\", "/")
                r["line"] = start_line
                r["gated"] = bool(r["conds"])
                all_rows.append(r)

    # 去重（文件+标签+文案）
    seen = set()
    rows = []
    for r in all_rows:
        k = (r["file"], r["label"], tuple(r["conds"]))
        if k in seen:
            continue
        seen.add(k)
        rows.append(r)

    ungated = [r for r in rows if not r["gated"]]
    flow = [r for r in ungated if any(w in r["label"] for w in FLOW_WORDS)]
    crud = [r for r in ungated if any(w in r["label"] for w in CRUD_WORDS) and r not in flow]

    print(f"=== 扫描 {len(files)} 个 .vue 文件 ===")
    print(f"actionCell 内按钮总数: {len(rows)}")
    print(f"完整条件链为空（无任何门控）: {len(ungated)}")
    print(f"  ① 流程类无条件: {len(flow)}")
    print(f"  ② CRUD 类无条件: {len(crud)}")
    print()

    def dump(title, rs):
        by_file = {}
        for r in rs:
            by_file.setdefault(r["file"], []).append(r)
        print(f"── {title}：{len(by_file)} 个页面 ──")
        for f, items in sorted(by_file.items()):
            labels = "、".join(sorted({i["label"] for i in items}))
            print(f"  {f}  [{len(items)}] {labels}")
        print()

    dump("① 流程类无条件按钮", flow)
    dump("② CRUD 类无条件按钮", crud)

    if detail:
        print("=== 明细（流程类）===")
        for r in flow:
            print(f'{r["file"]}  [{r["label"]}]')
        print()
        print("=== 明细（CRUD 类）===")
        for r in crud:
            print(f'{r["file"]}  [{r["label"]}]')

    out = ROOT / "tools" / "audit-bill-button-gating.json"
    out.write_text(json.dumps({"total": len(rows), "ungated": len(ungated),
                               "flow": flow, "crud": crud, "all": rows},
                              ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"已写出 {out.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
