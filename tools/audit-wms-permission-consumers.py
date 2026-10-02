# -*- coding: utf-8 -*-
"""
审计 `wms:` 前缀权限码的**真实消费模块**（2026-10-02，为 L0-1 模块归属改判提供证据）。

背景：`sys_module_permission` 里 `wms:` 前缀整体挂在 `warehouse` 模块下。
用户裁定「销售/采购引发的库存变化归 ERP 库存管理，属基础能力；WMS 库内作业是可选层」，
因此需要把 `wms:` 前缀按**实际消费方**拆开：
  · 被 erp-stock 控制器消费的（仓库档案/分类）→ 仍属 warehouse（基础）
  · 被 wms 模块控制器消费的（收货/上架/拣货/移库/发货/盘点/借还/库位/任务/事件）→ 新 wms 模块

产出：`tools/audit-wms-permission-consumers.json`，并在 stdout 打印分段汇总。
只读，不改任何文件。
"""
import collections
import json
import os
import re
import sys

BACKEND = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'backend')
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'audit-wms-permission-consumers.json')

CODE_RE = re.compile(r'"(wms:[a-zA-Z:._\-]+)"')
SKIP_DIRS = {'target', '.git', 'node_modules', '.idea'}


def module_of(rel_path):
    """从 `erp/erp-stock/src/main/java/.../X.java` 提取 maven 模块路径 `erp/erp-stock`。"""
    parts = rel_path.replace(os.sep, '/').split('/')
    if 'src' in parts:
        return '/'.join(parts[:parts.index('src')])
    return parts[0]


def main():
    usage = collections.defaultdict(lambda: collections.defaultdict(set))
    for dirpath, dirs, files in os.walk(BACKEND):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
        for f in files:
            if not f.endswith('.java'):
                continue
            full = os.path.join(dirpath, f)
            rel = os.path.relpath(full, BACKEND)
            try:
                txt = open(full, encoding='utf-8', errors='ignore').read()
            except OSError:
                continue
            mod = module_of(rel)
            for code in CODE_RE.findall(txt):
                usage[code][mod].add(rel.replace(os.sep, '/'))

    rows = []
    for code in sorted(usage):
        mods = sorted(usage[code])
        rows.append({
            'permission_code': code,
            'segments': code.split(':')[1] if len(code.split(':')) > 2 else '(root)',
            'modules': mods,
            'files': {m: sorted(usage[code][m]) for m in mods},
        })

    with open(OUT, 'w', encoding='utf-8') as fh:
        json.dump(rows, fh, ensure_ascii=False, indent=1)

    # 分段汇总：段 → 模块 → 码数
    seg = collections.defaultdict(lambda: collections.defaultdict(int))
    for r in rows:
        for m in r['modules']:
            seg[r['segments']][m] += 1
    print(f'共 {len(rows)} 个 wms: 权限码被 Java 引用；明细见 {os.path.basename(OUT)}')
    for s in sorted(seg):
        mods = ', '.join(f'{m}({n})' for m, n in sorted(seg[s].items()))
        print(f'  {s:12} -> {mods}')

    # 只被 wms 模块消费的段（= 可安全改判到新 wms 模块）
    only_wms = sorted(s for s in seg if set(seg[s]) == {'wms'})
    mixed = sorted(s for s in seg if 'wms' in seg[s] and len(seg[s]) > 1)
    erp_only = sorted(s for s in seg if 'wms' not in seg[s])
    print('\n只被 wms 模块消费的段:', ', '.join(only_wms) or '(无)')
    print('被多模块消费的段:', ', '.join(mixed) or '(无)')
    print('只被 erp 侧消费的段:', ', '.join(erp_only) or '(无)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
