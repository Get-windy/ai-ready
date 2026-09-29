#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""按 docs/图片列渲染修复清单-20260929.md 批量修「图片列当文本框渲染」（幂等，可重复跑）。

做两件事：
  1. 把 `title: '图片'` 且 `type: 'input'` 的列定义改成
     `type: 'slot', slotName: 'imageCell'`，并在 width 后补 `align: 'center'`。
  2. 在对应 `BillDetailTable` 的 `#actionCell` 前插入 `#imageCell` 插槽（`<a-image>` 真渲染）。

字段名以列定义 key 为准（`image` / `imageUrl`）——同一个文件里两者不会混用。
插槽数按「用到了这份列定义的表格个数」给：stock-split / purchase-exchange 是同一个列配置
被两个表格共用，两处都要补；sales-exchange 只有换入表有图片列，只补第一处。

用法:
    python tools/fix-image-columns.py            # 实际写入
    python tools/fix-image-columns.py --dry      # 只看会改哪些行
"""
import io
import os
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "..", "frontend", "apps", "pc-admin", "src")

# (相对路径, 要补几个 #imageCell 插槽)
TARGETS = [
    ("views/erp/stock-cost-adjust/form.vue", 1),
    ("views/erp/stock-damage/form.vue", 1),
    ("views/erp/stock-in/form.vue", 1),
    ("views/erp/stock-out/form.vue", 1),
    ("views/erp/stock-overflow/form.vue", 1),
    ("views/erp/stock-split/form.vue", 2),
    ("views/erp/stock-transfer/form.vue", 1),
    ("views/erp/stocktake/form.vue", 1),
    ("views/purchase/exchange/form.vue", 2),
    ("views/purchase/inbound/form.vue", 1),
    ("views/purchase/return/form.vue", 1),
    ("views/sales/exchange/form.vue", 1),
    ("views/sales/outbound/form.vue", 1),
    ("views/sales/return-apply/form.vue", 1),
    ("views/sales/return-doc/form.vue", 1),
    ("views/wh/borrow-in/form/index.vue", 1),
    ("views/wh/borrow-out/form/index.vue", 1),
    # C 类：声明了 slotName:'imageUrlCell' 但全文没有这个插槽 ⇒ 顺手统一成 imageCell
    ("views/sales/retail/form.vue", 1),
]

COLUMN_RE = re.compile(r"^(\s*)\{ key: '(image|imageUrl)', title: '图片', (.*)\},\s*$")


def canonical_props(props: str) -> str:
    """统一属性写法：width 之后紧跟 align: 'center'，其余原序保留。"""
    parts = [p.strip() for p in props.strip().rstrip(",").split(",") if p.strip()]
    parts = [p for p in parts if not p.startswith("align:")]
    out = []
    for p in parts:
        out.append(p)
        if p.startswith("width:"):
            out.append("align: 'center'")
    if not out:
        out = ["align: 'center'"]
    elif not any(p.startswith("width:") for p in parts):
        out.insert(0, "align: 'center'")
    return ", ".join(out)

dry = "--dry" in sys.argv
changed_files = 0

for rel, slot_count in TARGETS:
    path = os.path.join(ROOT, rel)
    if not os.path.exists(path):
        print(f"!! 文件不存在：{rel}")
        continue
    lines = io.open(path, encoding="utf-8").read().split("\n")
    changed = []

    # ── 1. 列定义：type:'input' → type:'slot' + slotName:'imageCell'（已改过的重排为统一写法）──
    field = None
    for i, line in enumerate(lines):
        m = COLUMN_RE.match(line)
        if not m:
            continue
        indent, key, inner = m.groups()
        if "type: 'input'" in inner:
            inner = inner.replace("type: 'input', ", "")
        elif "type: 'slot', slotName: 'imageCell'" in inner:
            inner = inner.replace("type: 'slot', slotName: 'imageCell', ", "")
        elif "type: 'slot', slotName: 'imageUrlCell'" in inner:
            # C 类：插槽压根没写，统一回 imageCell 与其它页面一致
            inner = inner.replace("type: 'slot', slotName: 'imageUrlCell', ", "")
        else:
            continue
        field = key
        props = canonical_props(inner)
        new_line = f"{indent}{{ key: '{key}', title: '图片', type: 'slot', slotName: 'imageCell', {props} }},"
        if new_line != line:
            lines[i] = new_line
            changed.append(i + 1)

    if field is None:
        already = any("slotName: 'imageCell'" in l and "title: '图片'" in l for l in lines)
        print(f"-- {rel}：{'已是 slot（跳过）' if already else '未找到待改列定义（跳过）'}")
        if already:
            changed_files += 1
        continue

    # ── 2. 插槽：在 #actionCell 前插入 #imageCell（新加）──
    if "#imageCell" not in "\n".join(lines):
        slot = (
            "<!-- 图片真渲染（对照 erp/product/index.vue）：值是内链 "
            "/api/erp/md/image/view/{id}，浏览器按当前站点解析 -->\n"
            '<template #imageCell="{ record }">\n'
            "  <a-image\n"
            f'    v-if="record.{field}"\n'
            f'    :src="record.{field}"\n'
            '    :width="40"\n'
            '    :height="40"\n'
            f'    :preview="{{ src: record.{field} }}"\n'
            "  />\n"
            "  <span v-else>-</span>\n"
            "</template>"
        )
        done = 0
        out = []
        for i, line in enumerate(lines):
            if done < slot_count and re.match(r"^\s*<template #actionCell=", line):
                indent = re.match(r"^(\s*)", line).group(1)
                out.append("\n".join(indent + s for s in slot.split("\n")))
                done += 1
            out.append(line)
        lines = out
        changed.append(f"插槽×{done}")
        if done < slot_count:
            print(f"!! {rel}：要补 {slot_count} 处插槽，只找到 {done} 处 #actionCell")

    if not dry:
        io.open(path, "w", encoding="utf-8", newline="").write("\n".join(lines))
    changed_files += 1
    print(f"OK {rel}  字段={field}  改动={changed}")


# ── B 类：列定义本来就对，只是插槽里把值当文本打印 ⇒ 只换插槽内容 ──
# 这几个都是 analytics 列表页，缩略图比表单页小一号（对齐 mall/product-shelf 的 36px 写法）。
B_TARGETS = [
    "views/analytics/check-batch/index.vue",
    "views/analytics/check-stock/index.vue",
    "views/analytics/pre-order-query/index.vue",
    "views/analytics/purchase-analysis/index.vue",
    "views/analytics/purchase-prep/index.vue",
]

TEXT_SLOT_RE = re.compile(
    r'^(\s*)<span v-if="record\.(image|imageUrl)" class="cell-image">\{\{ record\.\2 \}\}</span>\s*$'
)

print()
for rel in B_TARGETS:
    path = os.path.join(ROOT, rel)
    if not os.path.exists(path):
        print(f"!! 文件不存在：{rel}")
        continue
    lines = io.open(path, encoding="utf-8").read().split("\n")
    hits = []
    for i, line in enumerate(lines):
        m = TEXT_SLOT_RE.match(line)
        if not m:
            continue
        indent, field = m.groups()
        lines[i] = "\n".join(
            indent + s
            for s in (
                "<a-image",
                f'  v-if="record.{field}"',
                f'  :src="record.{field}"',
                '  :width="36"',
                '  :height="36"',
                '  style="object-fit: cover; border-radius: 4px"',
                f'  :preview="{{ src: record.{field} }}"',
                "/>",
            )
        )
        hits.append(i + 1)
    if hits and not dry:
        io.open(path, "w", encoding="utf-8", newline="").write("\n".join(lines))
    print(f"{'OK' if hits else '--'} {rel}  文本插槽改动={hits or '无（已是 a-image）'}")
