#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""分页请求参数口径门禁（棘轮）。

规范：分页**请求参数**一律 `pageNum` / `pageSize`（详见 AI_DEVELOPER_RULES.md §10.1）。
本脚本扫后端 Java，找出仍在使用 `current` / `page` / `size` / `limit` 形态的分页入参。

为什么需要：前端按某套字段名发、后端按另一套字段名收时，参数会**静默落到默认值** ——
翻页请求永远返回第 1 页，而 `total` 是对的（`/erp/party/page` 曾实际踩中）。
所以口径必须收敛到一处，并禁止新代码再引入第二套。

判定范围（只认「分页请求参数」，避免误报无关的同名参数）：
  - Controller 的 `@RequestParam` 参数名；
  - 类名含 Query / DTO / Request / Param 的类里的字段名；
  - `size` / `limit` 仅在该文件同时出现 `current` 或 `page` 时才算分页参数
    （否则可能只是与分页无关的尺寸/数量参数）。

用法：
  python tools/audit-pagination-params.py                  # 只报表，exit 0
  python tools/audit-pagination-params.py --check          # 任一「不在基线」的条目 → exit 1
  python tools/audit-pagination-params.py --update-baseline # 用当前结果重写基线

棘轮：基线 tools/pagination-params-baseline.txt 只许缩不许涨。
"""
import argparse
import io
import re
import sys
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

REPO = Path(__file__).resolve().parent.parent
BACKEND = REPO / "backend"
BASELINE = REPO / "tools" / "pagination-params-baseline.txt"

CANONICAL = {"pageNum", "pageSize"}
NON_CANONICAL = {"current", "page", "size", "limit"}

# @RequestParam(...)  可带任意注解、final、泛型类型
RE_REQUEST_PARAM = re.compile(
    r"@RequestParam(?:\s*\([^)]*\))?\s+"
    r"(?:final\s+)?"
    r"[A-Za-z_][\w\.]*(?:\s*<[^>]*>)?(?:\s*\[\])?\s+"
    r"([A-Za-z_]\w*)"
)
# private Integer current; / private Long size = 10;
RE_FIELD = re.compile(
    r"^\s*private\s+(?:final\s+)?[A-Za-z_][\w\.]*(?:\s*<[^>]*>)?\s+([A-Za-z_]\w*)\s*(?:=[^;]*)?;",
    re.MULTILINE,
)


def is_query_like(path: Path) -> bool:
    stem = path.stem
    return any(k in stem for k in ("Query", "DTO", "Request", "Param"))


def scan() -> dict:
    """返回 {相对路径: {参数名: 行号}}。"""
    found = {}
    for path in sorted(BACKEND.rglob("*.java")):
        if "target" in path.parts:
            continue
        try:
            text = path.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue

        hits = {}

        for m in RE_REQUEST_PARAM.finditer(text):
            name = m.group(1)
            if name in NON_CANONICAL:
                line = text.count("\n", 0, m.start()) + 1
                hits.setdefault(name, line)

        if is_query_like(path):
            for m in RE_FIELD.finditer(text):
                name = m.group(1)
                if name in NON_CANONICAL:
                    line = text.count("\n", 0, m.start()) + 1
                    hits.setdefault(name, line)

        # size/limit 必须与 current/page 同文件出现才算分页参数，降低误报
        if "current" not in hits and "page" not in hits:
            hits.pop("size", None)
            hits.pop("limit", None)

        if hits:
            found[str(path.relative_to(REPO)).replace("\\", "/")] = hits
    return found


def to_lines(found: dict) -> list:
    lines = []
    for rel in sorted(found):
        for name in sorted(found[rel]):
            lines.append(f"{rel}|{name}")
    return lines


def load_baseline() -> set:
    if not BASELINE.exists():
        return set()
    out = set()
    for raw in BASELINE.read_text(encoding="utf-8").splitlines():
        raw = raw.strip()
        if raw and not raw.startswith("#"):
            out.add(raw)
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="与基线比对，出现新增即失败")
    ap.add_argument("--update-baseline", action="store_true", help="用当前结果重写基线")
    args = ap.parse_args()

    found = scan()
    lines = to_lines(found)

    if args.update_baseline:
        header = (
            "# 分页请求参数口径门禁基线（棘轮）：只许缩不许涨。\n"
            "# 每行 `后端Java相对路径|非规范参数名`；规范为 pageNum/pageSize，详见 AI_DEVELOPER_RULES.md §10.1。\n"
            "# 改动存量时同步删行；新增行会被 --check 判违规。\n"
        )
        BASELINE.write_text(header + "\n".join(lines) + "\n", encoding="utf-8")
        print(f"已写入基线：{BASELINE.relative_to(REPO)}（{len(lines)} 条）")
        return 0

    by_name = {}
    for rel, hits in found.items():
        for name in hits:
            by_name[name] = by_name.get(name, 0) + 1
    print(f"扫描 backend/**/*.java：非规范分页入参 {len(lines)} 条，涉及 {len(found)} 个文件")
    for name in sorted(by_name):
        print(f"  {name:<10} {by_name[name]}")

    if not args.check:
        return 0

    baseline = load_baseline()
    current = set(lines)
    added = sorted(current - baseline)
    removed = sorted(baseline - current)

    if removed:
        print(f"\nℹ️ 相比基线减少 {len(removed)} 条（可以 --update-baseline 收窄）：")
        for line in removed[:20]:
            print(f"  - {line}")

    if added:
        print(f"\n❌ 新增非规范分页入参 {len(added)} 条（规范见 AI_DEVELOPER_RULES.md §10.1）：")
        for line in added:
            rel, name = line.rsplit("|", 1)
            line_no = found.get(rel, {}).get(name, "?")
            print(f"  {rel}:{line_no}  ← {name}")
        return 1

    if not removed and not baseline:
        print("\n⚠️ 基线文件不存在或为空，未能启用棘轮（先跑 --update-baseline 生成）")
        return 0

    print("\n✅ 未新增非规范分页入参。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
