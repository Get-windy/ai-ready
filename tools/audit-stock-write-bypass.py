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

# 第二类判据：Java 侧绕过写入口、直接拿 StockMapper 写 erp_stock（MyBatis-Plus）。
# 上面那三条**裸 SQL** 判据抓不到这类写法 —— 审计 A2 里的组装/拆分/调拨就是这么漏过去的：
# 源码里没有 "UPDATE erp_stock SET"，只有 stockMapper.updateById(...)。
MAPPER_WRITE_RE = re.compile(
    r"\bstockMapper\s*\.\s*(insert|insertOrUpdate|update|updateById|save|saveOrUpdate|"
    r"removeById|remove|deleteById|delete)\s*\(")

# 允许直接用 StockMapper 写 erp_stock 的文件（必须写明理由）。清单外的 Java 文件一旦出现
# 上述写法即报错 —— 这是"erp_stock 只能从 StockServiceImpl / WMS InventoryServiceImpl 写"的机械约束。
MAPPER_ALLOWLIST = {
    "backend/erp/erp-stock/src/main/java/cn/aiedge/erp/stock/service/impl/StockCostAdjustServiceImpl.java":
        "成本调价：只回写 unit_price（不增减数量），尚未收口到 StockService —— 已知例外，待收口",
}


def main() -> int:
    check = "--check" in sys.argv
    sql_hits = []
    mapper_hits = []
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
                matched_sql = False
                for pat in PATTERNS:
                    if pat.search(line):
                        sql_hits.append((rel_u, i, line.strip()[:120]))
                        matched_sql = True
                        break
                if not matched_sql and fn.endswith(".java") and rel_u not in MAPPER_ALLOWLIST:
                    if MAPPER_WRITE_RE.search(line):
                        mapper_hits.append((rel_u, i, line.strip()[:120]))

    if sql_hits or mapper_hits:
        print("❌ 发现绕过唯一写入口直写 erp_stock 的位置（应改为调用 StockService）：")
        if sql_hits:
            print("  ── 裸 SQL 直写 ──")
            for rel, ln, text in sql_hits:
                print(f"  {rel}:{ln}  {text}")
        if mapper_hits:
            print("  ── Java 侧 StockMapper 直写（绕过行锁/乐观锁/流水/事件通知）──")
            for rel, ln, text in mapper_hits:
                print(f"  {rel}:{ln}  {text}")
        print(f"\n共 {len(sql_hits) + len(mapper_hits)} 处。裸 SQL 允许清单在 "
              f"{os.path.relpath(__file__, ROOT)} 的 ALLOWLIST；StockMapper 允许清单在 MAPPER_ALLOWLIST。")
        return 1 if check else 0

    print("✅ 未发现旁路直写 erp_stock（写入口唯一：StockServiceImpl / WMS InventoryServiceImpl）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
