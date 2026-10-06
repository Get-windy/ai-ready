#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成 tools/ 目录清单（tools/MANIFEST.md）。

为什么要它：tools/ 长期是"什么脚本都往里放"，一次性脚本、抓取工具、E2E 验收、
快照产物混在一起，没人知道哪些是常驻门禁、哪些可以清。本脚本给出**可复现的**事实：

  1. 按用途分类统计（e2e / audit / verify / ql361 / probe / 快照 ...）；
  2. **被谁引用** —— 扫全仓文本，找出零引用的"孤儿"（一次性脚本/快照的强候选）；
  3. 快照类产物（*.json）体积与入库情况。

注意：零引用 ≠ 可删。验收脚本常常只人工运行、不被任何文件引用（见 tools/acceptance）。
所以本清单只提供事实与候选，删除仍需逐个判定（尤其是 CLI 入口脚本）。

用法：
  python tools/gen-tools-manifest.py            # 生成 tools/MANIFEST.md
  python tools/gen-tools-manifest.py --check    # 只打印概览，不写文件
"""
import argparse
import io
import subprocess
import sys
from collections import Counter, defaultdict
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

REPO = Path(__file__).resolve().parent.parent
TOOLS = REPO / "tools"
OUT = TOOLS / "MANIFEST.md"

SCAN_EXT = {".md", ".sh", ".yml", ".yaml", ".py", ".cjs", ".mjs", ".js", ".ts", ".json", ".xml"}
SKIP_DIRS = {"node_modules", "target", "dist", "build", ".git", "__pycache__", "backups", "logs", ".idea"}
MAX_BYTES = 800_000

CATEGORY_RULES = [
    ("门禁/入口", ("run-", "build-", "check-", "gate-")),
    ("审计", ("audit-",)),
    ("验收/回归", ("verify-", "e2e-", "acceptance-")),
    ("对标抓取(ql361)", ("ql361-",)),
    ("探针/诊断", ("probe-", "diag-", "inspect-")),
    ("生成器", ("gen-", "make-", "docgen", "classify-")),
    ("数据/迁移一次性", ("seed-", "grant-", "migrate-", "fix-", "patch-", "reconcile-", "recalc-")),
    ("其它工具", ()),
]


def tracked_files() -> list:
    out = subprocess.run(
        ["git", "ls-files", "tools"], cwd=REPO, capture_output=True, text=True
    ).stdout.splitlines()
    return [Path(REPO) / p for p in out if p.strip()]


def categorize(name: str) -> str:
    if name.endswith(".json"):
        return "快照/产物(json)"
    if name.endswith(".sql"):
        return "运维SQL"
    if name.endswith(".md"):
        return "说明文档"
    for label, prefixes in CATEGORY_RULES:
        if any(name.startswith(p) for p in prefixes):
            return label
    return "其它工具"


def reference_counts(basenames: set) -> dict:
    """一次扫描全仓，统计每个目标 basename 的出现次数。"""
    counts = Counter()
    for path in REPO.rglob("*"):
        if not path.is_file() or path.suffix not in SCAN_EXT:
            continue
        if any(part in SKIP_DIRS for part in path.parts):
            continue
        try:
            if path.stat().st_size > MAX_BYTES:
                continue
            text = path.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        for base in basenames:
            n = text.count(base)
            if n:
                counts[base] += n
    return counts


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="只打印概览，不写文件")
    args = ap.parse_args()

    files = tracked_files()
    if not files:
        print("没有从 git 找到 tools/ 下被跟踪的文件")
        return 1

    by_cat = defaultdict(list)
    for f in files:
        by_cat[categorize(f.name)].append(f)

    # 引用统计：同名文件（如多个 index.vue）会互相干扰，但 tools 下文件名基本唯一
    basenames = {f.name for f in files}
    raw_counts = reference_counts(basenames)

    # 自身文件里出现的文件名不算引用（例如脚本自己的 docstring 里写了名字）
    self_mention = Counter()
    for f in files:
        try:
            text = f.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        self_mention[f.name] += text.count(f.name)

    orphan = []
    for f in sorted(files, key=lambda p: p.name):
        rel = f.relative_to(REPO).as_posix()
        refs = raw_counts.get(f.name, 0) - self_mention.get(f.name, 0)
        if refs <= 0:
            orphan.append((rel, f.name))

    print(f"tools/ 被跟踪文件：{len(files)}")
    for cat, items in sorted(by_cat.items(), key=lambda kv: -len(kv[1])):
        print(f"  {cat:<20} {len(items)}")
    print(f"零引用（孤儿候选）：{len(orphan)}")

    if args.check:
        return 0

    total_size = sum(f.stat().st_size for f in files if f.exists())
    snapshots = sorted(
        (f for f in files if f.suffix == ".json"), key=lambda p: -(p.stat().st_size if p.exists() else 0)
    )

    lines = []
    lines.append("# tools/ 目录清单（自动生成，勿手改）")
    lines.append("")
    lines.append(f"> 生成器：`tools/gen-tools-manifest.py`；被跟踪文件 **{len(files)}** 个，合计约 {total_size/1024/1024:.1f} MB。")
    lines.append("")
    lines.append("清单给的是**事实**：分类、引用情况、快照体积。`零引用` 只是「一次性脚本/快照」的**候选**，")
    lines.append("不等于可删 —— 验收脚本常常只人工运行、不被任何文件引用。删除前逐个判定。")
    lines.append("")
    lines.append("## 一、按用途分类")
    lines.append("")
    lines.append("| 分类 | 文件数 | 例子 |")
    lines.append("|---|---|---|")
    for cat, items in sorted(by_cat.items(), key=lambda kv: -len(kv[1])):
        examples = ", ".join(f"`{p.name}`" for p in sorted(items, key=lambda x: x.name)[:3])
        lines.append(f"| {cat} | {len(items)} | {examples} |")
    lines.append("")
    lines.append("## 二、快照/产物（*.json）")
    lines.append("")
    lines.append("| 文件 | 大小 |")
    lines.append("|---|---|")
    for f in snapshots:
        size = f.stat().st_size if f.exists() else 0
        lines.append(f"| `{f.relative_to(REPO).as_posix()}` | {size/1024:.0f} KB |")
    lines.append("")
    lines.append("## 三、零引用清单（一次性脚本/快照候选）")
    lines.append("")
    lines.append(f"共 {len(orphan)} 个；按分类归并：")
    lines.append("")
    orphan_by_cat = defaultdict(list)
    for rel, name in orphan:
        orphan_by_cat[categorize(name)].append(rel)
    for cat, items in sorted(orphan_by_cat.items(), key=lambda kv: -len(kv[1])):
        lines.append(f"### {cat}（{len(items)}）")
        lines.append("")
        for rel in items:
            lines.append(f"- `{rel}`")
        lines.append("")

    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"已写入 {OUT.relative_to(REPO)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
