#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""erp_stock 写入口结构性审计（2026-10-04）。

## 为什么需要它

本轮（库存扣减点归一）连续被**同一类缺陷**咬了四次：

  1. 拣货完成与 WMS 发货确认各扣一次 → 同一单双扣；
  2. `adjustToAbsolute`（盘点/外部镜像）改 erp_stock 却不通知 wms 库位账 → Σ 漂移；
  3. `saveInitialStock`（期初）直接 `this.save()` 写 erp_stock、连单据都没有 → 实测 Σ 差 100；
  4. `StockController` 的 /increase、/decrease 裸写端点（已删）。

根因不是某一行写错，而是**"改了 erp_stock 却不告诉另一本账"这件事没有结构性约束**。
本脚本把它变成机械检查：**erp_stock 的写入口必须穷尽在「必经通知」清单里，清单外一律报错。**

## 判据

扫描 `backend/**/*.java`（排除 test/target）里对 StockService 写方法的调用：

    increaseStock / decreaseStock / adjustToAbsolute / checkStock / saveInitialStock

只认"接收者是 stockService"这一类（`stockService.xxx(` 或静态 `StockService.xxx(`），
避免 `mallCartService.checkStock()` 这类同名误报。

每个命中点必须落在下列**必经通知清单**之一，否则计违规：

  · InventoryChangeEventListener —— 事件通知路径本身（erp_stock 的唯一裁决点）
  · InventoryServiceImpl         —— WMS 侧镜像（既定例外：wms 内部作业走镜像；
                                    待"入库走镜像/出库走事件"的不对称统一后收口）
  · StockServiceImpl             —— 写入口实现自身
  · StockAdjustmentServiceImpl   —— 绝对量入口（2026-10-04 起发 StockAbsoluteSetEvent 通知）
  · InitialStockController       —— 期初建档（2026-10-04 起发 StockAbsoluteSetEvent 通知）
  · StockTakeServiceImpl         —— 盘点，委托 checkStock → adjustToAbsolute（同上）

## 用法

    python tools/audit-erp-stock-write-paths.py           # 只报告
    python tools/audit-erp-stock-write-paths.py --check   # 有违规退出 1（可挂 CI）
"""
import os
import re
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BACKEND = os.path.join(REPO, 'backend')

# 必经通知清单：文件路径后缀 → 该文件里允许直写 erp_stock 的理由
ALLOWLIST = {
    'wms/src/main/java/cn/aiedge/wms/inventory/service/InventoryChangeEventListener.java':
        '事件通知路径本身（erp_stock 唯一裁决点）',
    'wms/src/main/java/cn/aiedge/wms/inventory/service/impl/InventoryServiceImpl.java':
        'WMS 侧镜像（既定例外；待"入库走镜像/出库走事件"不对称统一后收口）',
    'erp/erp-stock/src/main/java/cn/aiedge/erp/stock/service/impl/StockServiceImpl.java':
        '写入口实现自身',
    'erp/erp-stock/src/main/java/cn/aiedge/erp/stock/service/impl/StockAdjustmentServiceImpl.java':
        '绝对量入口（经 adjustToAbsolute，已发 StockAbsoluteSetEvent 通知）',
    'erp/erp-stock/src/main/java/cn/aiedge/erp/stock/controller/initial/InitialStockController.java':
        '期初建档（saveInitialStock 已发 StockAbsoluteSetEvent 通知）',
    'erp/erp-stock/src/main/java/cn/aiedge/erp/stock/service/impl/StockTakeServiceImpl.java':
        '盘点（checkStock → adjustToAbsolute，已发 StockAbsoluteSetEvent 通知）',
}

WRITE_METHODS = ('increaseStock', 'decreaseStock', 'adjustToAbsolute', 'checkStock', 'saveInitialStock')
# 接收者必须是 stockService（或静态 StockService.），避免 mallCartService.checkStock() 这类同名误报
CALL_RE = re.compile(r'\b([A-Za-z_]\w*)\s*\.\s*(' + '|'.join(WRITE_METHODS) + r')\s*\(')


def should_scan(path):
    if 'target' in path.replace('\\', '/').split('/'):
        return False
    norm = path.replace('\\', '/')
    if '/src/test/' in norm:
        return False
    return norm.endswith('.java')


def main():
    check = '--check' in sys.argv
    hits, violations = [], []
    for root, dirs, files in os.walk(BACKEND):
        dirs[:] = [d for d in dirs if d not in ('target', 'node_modules')]
        for fn in files:
            if not fn.endswith('.java'):
                continue
            full = os.path.join(root, fn)
            if not should_scan(full):
                continue
            rel = os.path.relpath(full, BACKEND).replace('\\', '/')
            with open(full, encoding='utf-8', errors='ignore') as f:
                for lineno, line in enumerate(f, 1):
                    for m in CALL_RE.finditer(line):
                        recv, method = m.group(1), m.group(2)
                        if recv.lower() != 'stockservice':
                            continue  # 只认 stockService 接收者
                        entry = (rel, lineno, method, line.strip()[:120])
                        hits.append(entry)
                        if rel not in ALLOWLIST:
                            violations.append(entry)

    print('erp_stock 写入口审计（必经通知清单）')
    print('=' * 72)
    print('命中 %d 处；清单内 %d 处；**清单外 %d 处**' % (len(hits), len(hits) - len(violations), len(violations)))
    print()

    if hits:
        print('── 命中明细 ──')
        for rel, lineno, method, snippet in hits:
            mark = 'OK  ' if rel in ALLOWLIST else 'BAD '
            print('  [%s] %s:%d  %s' % (mark, rel, lineno, method))
            if rel in ALLOWLIST:
                print('        理由：%s' % ALLOWLIST[rel])
        print()

    if violations:
        print('── [违规] 清单外写入点（改了 erp_stock 却没有通知下游）──')
        for rel, lineno, method, snippet in violations:
            print('  %s:%d  %s()' % (rel, lineno, method))
            print('      %s' % snippet)
        print()
        print('修法二选一：① 改走事件通知（InventoryChangeEvent / StockAbsoluteSetEvent）；'
              '② 若确属正当例外，把它加进本脚本 ALLOWLIST 并写明理由。')
        if check:
            return 1
    else:
        print('[通过] 所有 erp_stock 写入口都在必经通知清单内。')

    print()
    print('判据：docs/库存扣减点裁决书-20261004.md §六-3 与 #16「结构性检查」。')
    return 0


if __name__ == '__main__':
    sys.exit(main())
