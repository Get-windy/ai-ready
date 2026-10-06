#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成 tools/ 目录清单（tools/MANIFEST.md）。

为什么要它：tools/ 长期是"什么脚本都往里放"，一次性脚本、抓取工具、E2E 验收、
快照产物混在一起，没人知道哪些是常驻门禁、哪些可以清。

本脚本给出**两个相互独立**的指标（单看"零引用"会 100% 误报验收脚本）：

  ① 代码引用 —— 被 `.sh/.py/.cjs/.vue/.yml/...` 提及。
     回答"改了代码会不会漏改脚本"（如 run-gates.sh 点名了某脚本）。
  ② 运行痕迹 —— 存在同名产物（`.json/.log/.csv` 等）、`tools/backups/` 下有产物，
     或被 `docs/**/*.md` 报告点名。回答"还有没有人在用它"。

**只有「零引用 + 零痕迹」才是真候选**。反例：`tools/check-dangling-source-refs.py`
进的是 `run-gates.sh --static`（有代码引用，不算孤儿）；各种 `verify-*.cjs` 是人工跑的
（常常零引用，但可能在报告里被点名、或有产物 ⇒ 有痕迹，不该删）。

注意：真候选也只是候选，删除仍需逐个判定 —— 尤其是一次性 CLI 入口。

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

# ① 代码引用：扫这些扩展名
CODE_EXT = {".sh", ".py", ".cjs", ".mjs", ".js", ".ts", ".tsx", ".vue",
            ".yml", ".yaml", ".java", ".xml", ".sql", ".json"}
# ② 文档点名：报告/说明
DOC_EXT = {".md", ".txt"}
# 运行痕迹：产物文件的扩展名
DATA_EXT = {".json", ".log", ".csv", ".txt", ".md"}

SKIP_DIRS = {"node_modules", "target", "dist", "build", ".git", "__pycache__", "logs", ".idea"}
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


def scan_counts(basenames: set, exts: set) -> Counter:
    """一次扫描全仓，统计每个目标 basename 在指定扩展名文件里的出现次数。"""
    counts = Counter()
    for path in REPO.rglob("*"):
        if not path.is_file() or path.suffix not in exts:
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


def artifact_index() -> dict:
    """tools/ 与 tools/backups/ 下的条目，按文件名索引。"""
    idx = defaultdict(list)
    for d in (TOOLS, TOOLS / "backups"):
        if not d.exists():
            continue
        try:
            for entry in d.iterdir():
                idx[entry.name].append(entry)
        except OSError:
            continue
    return idx


def find_traces(name: str, idx: dict) -> list:
    """产物痕迹：同名 <stem>.<data ext>、或名字里含 stem 的条目。"""
    stem = Path(name).stem
    hits = []
    for entry_name, entries in idx.items():
        if entry_name == name:
            continue
        if entry_name == stem:
            hits.append(entry_name)
            continue
        if entry_name.startswith(stem + ".") and Path(entry_name).suffix in DATA_EXT:
            hits.append(entry_name)
        elif stem and stem in entry_name:
            hits.append(entry_name)
    return sorted(set(hits))[:4]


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

    basenames = {f.name for f in files}
    code_raw = scan_counts(basenames, CODE_EXT)
    doc_raw = scan_counts(basenames, DOC_EXT)

    # 自身文件里写到自己名字的不算引用，从两个计数里都扣掉
    self_mention = Counter()
    for f in files:
        try:
            text = f.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        self_mention[f.name] += text.count(f.name)

    idx = artifact_index()

    rows = []
    for f in sorted(files, key=lambda p: p.name):
        rel = f.relative_to(REPO).as_posix()
        code_refs = max(0, code_raw.get(f.name, 0) - self_mention.get(f.name, 0))
        doc_refs = max(0, doc_raw.get(f.name, 0) - self_mention.get(f.name, 0))
        traces = find_traces(f.name, idx)
        # 文档被点名也算"运行痕迹"（说明有人在报告里引用过它）
        trace_display = list(traces)
        if doc_refs:
            trace_display.append(f"docs×{doc_refs}")
        candidate = code_refs == 0 and not trace_display
        rows.append({
            "rel": rel, "name": f.name, "code": code_refs, "doc": doc_refs,
            "traces": traces, "trace_display": trace_display, "candidate": candidate,
        })

    cands = [r for r in rows if r["candidate"]]
    zero_code = [r for r in rows if r["code"] == 0]
    zero_code_with_trace = [r for r in zero_code if r["trace_display"]]

    print(f"tools/ 被跟踪文件：{len(files)}")
    for cat, items in sorted(by_cat.items(), key=lambda kv: -len(kv[1])):
        print(f"  {cat:<20} {len(items)}")
    print(f"零代码引用：{len(zero_code)}")
    print(f"  ├ 有痕迹（产物/文档点名，不该删）：{len(zero_code_with_trace)}")
    print(f"  └ 真候选（零引用+零痕迹）：{len(cands)}")

    if args.check:
        return 0

    total_size = sum(f.stat().st_size for f in files if f.exists())
    snapshots = sorted(
        (f for f in files if f.suffix == ".json"),
        key=lambda p: -(p.stat().st_size if p.exists() else 0),
    )

    L = []
    L.append("# tools/ 目录清单（自动生成，勿手改）")
    L.append("")
    L.append(f"> 生成器：`tools/gen-tools-manifest.py`；被跟踪文件 **{len(files)}** 个，"
             f"合计约 {total_size/1024/1024:.1f} MB。")
    L.append("")
    L.append("判定用**两个独立指标**（单看「零引用」会把验收脚本 100% 误判为可删）：")
    L.append("")
    L.append("- **代码引用**：被 `.sh/.py/.cjs/.vue/.yml/...` 提及 —— 改了代码会不会漏改脚本；")
    L.append("- **运行痕迹**：有同名产物 / `tools/backups/` 有产物 / 被 `docs/**/*.md` 点名 —— 还有没有人在用。")
    L.append("")
    L.append("**只有「零引用 + 零痕迹」才是真候选**；即便入列，也只是候选，删除仍需逐个判定。")
    L.append("")
    L.append("## 一、按用途分类")
    L.append("")
    L.append("| 分类 | 文件数 | 例子 |")
    L.append("|---|---|---|")
    for cat, items in sorted(by_cat.items(), key=lambda kv: -len(kv[1])):
        examples = ", ".join(f"`{p.name}`" for p in sorted(items, key=lambda x: x.name)[:3])
        L.append(f"| {cat} | {len(items)} | {examples} |")
    L.append("")
    L.append("## 二、快照/产物（*.json）")
    L.append("")
    L.append("| 文件 | 大小 |")
    L.append("|---|---|")
    for f in snapshots:
        size = f.stat().st_size if f.exists() else 0
        L.append(f"| `{f.relative_to(REPO).as_posix()}` | {size/1024:.0f} KB |")
    L.append("")
    L.append("## 三、真候选（零引用 + 零痕迹）")
    L.append("")
    L.append(f"共 **{len(cands)}** 个。按分类归并：")
    L.append("")
    cand_by_cat = defaultdict(list)
    for r in cands:
        cand_by_cat[categorize(r["name"])].append(r["rel"])
    for cat, items in sorted(cand_by_cat.items(), key=lambda kv: -len(kv[1])):
        L.append(f"### {cat}（{len(items)}）")
        L.append("")
        for rel in items:
            L.append(f"- `{rel}`")
        L.append("")
    L.append("## 四、零代码引用但**有运行痕迹**（不是候选，别删）")
    L.append("")
    L.append(f"共 **{len(zero_code_with_trace)}** 个 —— 没有代码引用，但有产物或被报告点名，")
    L.append("说明仍有人人工在跑：")
    L.append("")
    L.append("| 文件 | 痕迹 |")
    L.append("|---|---|")
    for r in zero_code_with_trace:
        L.append(f"| `{r['rel']}` | {', '.join('`' + t + '`' for t in r['trace_display'])} |")
    L.append("")

    OUT.write_text("\n".join(L) + "\n", encoding="utf-8")
    print(f"已写入 {OUT.relative_to(REPO)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
