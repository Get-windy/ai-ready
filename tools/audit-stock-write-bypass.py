#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""库存写入口审计：禁止绕过唯一写入口直写 `erp_stock`（第三批 T2 / 拍板 D2）。

## 为什么需要它

`erp_stock` 是库存台账。绝对量/增减量都必须走 Java 侧的写入口
（`StockServiceImpl` 的事件式入口与 `adjustToAbsolute` 绝对量入口），
因为它们带着**行锁（SELECT ... FOR UPDATE）+ 乐观锁（version）+ 字段级留痕**。

历史上 `sync-engine/core/master_sync.py` 直接 `UPDATE erp_stock`，
后果就是 2026-10-01 审计 R2/R4 的两条：
  · 命中被逻辑删除的旧行并把 deleted 改回 0（复活删行 → 撞唯一索引）；
  · 不自增 version，让乐观锁对该路径完全失效。
T2 之后同步引擎改为写「库存调整单」草稿，由 Java 过账。

## 用法

    python tools/audit-stock-write-bypass.py            # 只报告
    python tools/audit-stock-write-bypass.py --check    # 有违规退出 1（可挂 CI）
"""
import io
import os
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# 允许出现"写 erp_stock"的文件：绝对的唯一写入口 + 迁移脚本（DDL/修数）+ 文档
ALLOWLIST = {
    os.path.join("backend", "erp", "erp-stock", "src", "main", "java",
                 "cn", "aiedge", "erp", "stock", "service", "impl", "StockServiceImpl.java"),
    os.path.join("backend", "wms", "src", "main", "java",
                 "cn", "aiedge", "wms", "inventory", "service", "impl", "InventoryServiceImpl.java"),
}

SCAN_EXT = (".py", ".java", ".js", ".cjs", ".ts")
SKIP_DIRS = {"node_modules", "target", ".git", "dist", "build", "__pycache__", "logs"}
PATTERNS = [
    re.compile(r"UPDATE\s+erp_stock\s+SET", re.I),
    re.compile(r"INSERT\s+INTO\s+erp_stock\s*\(", re.I),
    re.compile(r"DELETE\s+FROM\s+erp_stock\b", re.I),
]


def main() -> int:
    check = "--check" in sys.argv
    hits = []
    for dirpath, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for fn in filenames:
            if not fn.endswith(SCAN_EXT):
                continue
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, ROOT)
            rel_u = rel.replace(os.sep, "/")
            # 迁移脚本是 DDL/一次性修数的正当出处，不在此审计范围
            if rel_u.startswith("backend/core/api/core-api/src/main/resources/db/migration/"):
                continue
            # tools/=验证与审计夹具（会故意造/清测试行）；测试代码同理。
            # 本审计要守的是**生产写路径**（app 源码 + 同步引擎），不是夹具。
            if rel_u.startswith("tools/") or rel_u.startswith("scripts/") or "/src/test/" in rel_u:
                continue
            if rel in ALLOWLIST:
                continue
            try:
                text = io.open(full, encoding="utf-8", errors="replace").read()
            except OSError:
                continue
            for i, line in enumerate(text.splitlines(), 1):
                for pat in PATTERNS:
                    if pat.search(line):
                        hits.append((rel, i, line.strip()[:120]))
                        break

    if hits:
        print("❌ 发现绕过唯一写入口直写 erp_stock 的位置（应改为调用 StockService）：")
        for rel, ln, text in hits:
            print(f"  {rel}:{ln}  {text}")
        print(f"\n共 {len(hits)} 处。允许清单在 {os.path.relpath(__file__, ROOT)} 的 ALLOWLIST。")
        return 1 if check else 0

    print("✅ 未发现旁路直写 erp_stock（写入口唯一：StockServiceImpl / WMS InventoryServiceImpl）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
