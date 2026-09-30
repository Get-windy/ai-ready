#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
迁移幂等性检查。

用途：找出 `db/migration` 下「含 INSERT 但没有幂等保护」的语句。

为什么需要它：Flyway 保证每个迁移只执行一次，所以历史迁移的不幂等在正常流程下
不会出问题；但**新写的迁移**如果缺幂等保护，一旦遇到重建库、手工重放或
repair 后重跑就会重复插入（菜单/权限/种子数据重复尤其难清理）。
把检查前置，比事后去改 90+ 个已发布迁移（会改变 checksum、迫使所有环境 repair）划算得多。

判定：语句级。一条 INSERT 语句如果没有 ON CONFLICT / WHERE NOT EXISTS /
DO NOTHING / INSERT IGNORE 之一，即视为缺少幂等保护。

用法：
    python check-migration-idempotency.py            # 报告（总是退出 0）
    python check-migration-idempotency.py --strict   # 有违规则退出 1（可挂 CI）
    python check-migration-idempotency.py --changed  # 只看本次改动过的迁移（配合 git）
"""
from __future__ import annotations

import os
import re
import subprocess
import sys

MIGRATION_DIR = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "..", "core", "api", "core-api", "src", "main", "resources", "db", "migration",
)

HAS_IDEMPOTENCY = re.compile(
    r"on\s+conflict|do\s+nothing|where\s+not\s+exists|insert\s+ignore", re.I
)
IS_INSERT = re.compile(r"^\s*insert\s+into", re.I)


def split_statements(sql: str):
    """按顶层分号切分，正确处理引号字符串与注释。"""
    spans = []
    i, n = 0, len(sql)
    start = 0
    in_sq = in_dq = in_line = in_block = False
    while i < n:
        ch = sql[i]
        nxt = sql[i + 1] if i + 1 < n else ""
        if in_line:
            if ch == "\n":
                in_line = False
            i += 1
            continue
        if in_block:
            if ch == "*" and nxt == "/":
                in_block = False
                i += 2
                continue
            i += 1
            continue
        if in_sq:
            if ch == "'" and nxt == "'":
                i += 2
                continue
            if ch == "'":
                in_sq = False
            i += 1
            continue
        if in_dq:
            if ch == '"':
                in_dq = False
            i += 1
            continue
        if ch == "-" and nxt == "-":
            in_line = True
            i += 2
            continue
        if ch == "/" and nxt == "*":
            in_block = True
            i += 2
            continue
        if ch == "'":
            in_sq = True
            i += 1
            continue
        if ch == '"':
            in_dq = True
            i += 1
            continue
        if ch == ";":
            spans.append((start, i + 1))
            start = i + 1
            i += 1
            continue
        i += 1
    if start < n and sql[start:].strip():
        spans.append((start, n))
    return spans


def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
    text = re.sub(r"--[^\n]*", " ", text)
    return text


def changed_migrations() -> set:
    """本次相对 HEAD 有改动的迁移文件名（含未跟踪）。"""
    try:
        out = subprocess.run(
            ["git", "status", "--porcelain", "--", MIGRATION_DIR],
            capture_output=True, text=True, check=True,
        ).stdout
    except Exception:
        return set()
    names = set()
    for line in out.splitlines():
        path = line[3:].strip().strip('"')
        names.add(os.path.basename(path))
    return names


def main() -> int:
    strict = "--strict" in sys.argv
    only_changed = "--changed" in sys.argv
    targets = changed_migrations() if only_changed else None

    files = sorted(f for f in os.listdir(MIGRATION_DIR)
                   if f.endswith(".sql") and f.startswith("V"))
    total_files = total_stmts = 0
    for fn in files:
        if targets is not None and fn not in targets:
            continue
        path = os.path.join(MIGRATION_DIR, fn)
        with open(path, "r", encoding="utf-8") as fh:
            text = fh.read()
        if "insert into" not in text.lower():
            continue
        bad = 0
        for start, end in split_statements(text):
            plain = strip_comments(text[start:end])
            if IS_INSERT.match(plain) and not HAS_IDEMPOTENCY.search(plain):
                bad += 1
        if bad:
            total_files += 1
            total_stmts += bad
            print("  %-72s %d 条无幂等保护" % (fn, bad))

    if total_stmts:
        print("\n合计 %d 个文件 / %d 条 INSERT 缺少 ON CONFLICT 或等价的幂等保护。" % (total_files, total_stmts))
        print("提示：新迁移建议统一写成 `... ON CONFLICT DO NOTHING`（无唯一约束时是 no-op，安全）。")
    else:
        print("未发现缺少幂等保护的 INSERT。")

    return 1 if (strict and total_stmts) else 0


if __name__ == "__main__":
    sys.exit(main())
