#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""扫「图片列不渲染真图」的页面（只读，出清单）。

现象：页面上的「图片」列显示 `/api/erp/md/image/view/xxx` 这串**路径文本**而不是图片。
根因在前端列配置的渲染方式（同步侧数据本身是对的）：
  A. `type: 'input'`  —— 被当文本框渲染
  B. `type: 'slot'` 但插槽里只写 `<span>{{ record.image }}</span>` —— 看着对，其实还是文本
  C. 声明了 `slotName`，却全文（含同目录）找不到同名插槽 —— 列恒空
正确写法见 `views/erp/product/index.vue`：`<a-image :src="record.imageUrl">`。

注意：纯列定义文件（如 `views/erp/product/columns.ts`）自己没有 <template>，插槽写在同一目录的
视图里，只要同目录能解析到同名插槽就不算错。

用法: python tools/audit-image-columns.py
"""
import io
import os
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "frontend", "apps", "pc-admin", "src")

bad_a, bad_b, bad_c, ok = [], [], [], []
_slot_cache = {}


def slots_in_dir(dirname: str) -> set:
    """同目录所有 .vue/.ts 里声明的插槽名（列定义文件与视图分离时靠它兜底）。"""
    if dirname not in _slot_cache:
        names = set()
        for f in os.listdir(dirname):
            if not f.endswith((".vue", ".ts")):
                continue
            try:
                text = io.open(os.path.join(dirname, f), encoding="utf-8", errors="ignore").read()
            except OSError:
                continue
            names |= set(re.findall(r"<template\s+#([\w-]+)", text))
        _slot_cache[dirname] = names
    return _slot_cache[dirname]


for root, _dirs, files in os.walk(ROOT):
    if "node_modules" in root:
        continue
    for f in files:
        if not f.endswith((".vue", ".ts")):
            continue
        path = os.path.join(root, f)
        rel = os.path.relpath(path, ROOT).replace(os.sep, "/")
        src = io.open(path, encoding="utf-8", errors="ignore").read()
        if "title: '图片'" not in src:
            continue
        lines = src.split("\n")
        # a-avatar / el-image 同样能真渲染图片（purchase/shortage-replenish 等就用 a-avatar）
        has_real_img = any(t in src for t in ("<a-image", "<img", "<a-avatar", "<el-image"))
        inputs = [(i + 1, l.strip()) for i, l in enumerate(lines)
                  if re.search(r"title: '图片'.*type: 'input'", l)]
        slot_cols = [(i + 1, re.search(r"slotName:\s*'([\w-]+)'", l).group(1))
                     for i, l in enumerate(lines)
                     if re.search(r"title: '图片'.*type: 'slot'", l) and "slotName:" in l]
        txt_slots = [i + 1 for i, l in enumerate(lines)
                     if re.search(r"\{\{\s*record\.image", l)]

        if inputs:
            bad_a.append((rel, inputs))
            continue
        if not slot_cols:
            if has_real_img:
                ok.append(rel)
            continue
        # 插槽要么在本文件里，要么在同一目录的兄弟文件里（列定义 / 视图分离的写法）
        missing = [sn for _ln, sn in slot_cols
                   if f"#{sn}" not in src and sn not in slots_in_dir(root)]
        if missing:
            bad_c.append((rel, slot_cols, missing))
        elif txt_slots and not has_real_img:
            bad_b.append((rel, slot_cols, txt_slots))
        else:
            ok.append(rel)

print(f"【A 类】type:'input' —— 当文本框渲染（直接显示路径文本）：{sum(len(x[1]) for x in bad_a)} 处 / {len(bad_a)} 个文件")
for rel, items in sorted(bad_a):
    for ln, txt in items:
        print(f"  {rel}:{ln}")
        print(f"      {txt[:100]}")

print(f"\n【B 类】slot 列，但插槽只把值当文本打印：{len(bad_b)} 个文件")
for rel, cols, txt in sorted(bad_b):
    print(f"  {rel}   slot列行={[l for l, _ in cols]}  文本插槽行={txt[:4]}")

print(f"\n【C 类】声明了 slotName 却没有同名插槽：{len(bad_c)} 个文件")
for rel, cols, missing in sorted(bad_c):
    print(f"  {rel}   slot列行={[l for l, _ in cols]}  缺插槽={missing}")

print(f"\n【正常】已用 <a-image>/<img> 渲染：{len(ok)} 个文件")
for rel in sorted(ok):
    print(f"  {rel}")
