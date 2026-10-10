# -*- coding: utf-8 -*-
"""审计：`sys_permission` 的权限码前缀 / 归属列 vs `sys_module_permission` 的前缀映射。

## 为什么需要它

模块门（`ModuleEntitlementResolver`）的口径是「`sys_permission.module_code` 列优先、
`sys_module_permission.permission_prefix` 前缀兜底」。两处都可能漂移：
  · 缺列 ⇒ 只靠前缀兜底，`tools/audit-module-ownership.py --check` 会判红；
  · 缺前缀 ⇒ 兜底路径解析不出模块，`verify-module-mapping.cjs` 第③节会红。

`verify-module-mapping.cjs` / `audit-module-ownership.py` 都要连真库；本脚本两种模式都支持：
  · **db**（默认，能连上 devdb 时）：直接查真库，结果权威；
  · **static**（连不上库时的兜底）：只读迁移 SQL（表结构的唯一真源）。
    注意静态模式会把**后来被改名/删除**的历史码也算进来（如 partner: → party:），
    故它的"零覆盖"清单偏保守，需人工甄别。

## 口径

1. 权限码：db 模式取 `sys_permission.deleted=0 AND permission_type<>1`；static 模式从
   `sys_permission` 语句窗口里取形如 `a:b:c` 的字面量；
2. 前缀：`sys_module_permission.deleted=0` 的 `permission_prefix`（以 `:` 结尾）；
3. 覆盖：`permission_code LIKE prefix || '%'`（与 Java 侧一致）；
4. 归并：按「冒号前 1~2 段」分组，列出整组零覆盖 / 整组缺列的二级前缀。

## 用法

    python tools/audit-permission-prefix-gaps.py           # 自动（优先库，退回静态）
    python tools/audit-permission-prefix-gaps.py --static  # 强制静态
    python tools/audit-permission-prefix-gaps.py --check   # 有缺口则 exit 1
"""
import argparse
import collections
import io
import os
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MIGRATION_DIR = os.path.join(
    ROOT, 'backend', 'core', 'api', 'core-api', 'src', 'main', 'resources', 'db', 'migration')
DSN = dict(host='localhost', port=5432, dbname='devdb', user='devuser', password='devuser123')

CODE_RE = re.compile(r"'([a-z][a-z0-9]*(?:[-_][a-z0-9]+)*(?::[a-z0-9]+(?:[-_][a-z0-9]+)*)+)'")
PREFIX_RE = re.compile(r"'([a-z][a-z0-9_:-]*:)'")


def strip_line_comments(src):
    return re.sub(r'--[^\n]*', '', src)


def version_key(name):
    m = re.match(r'V(\d+(?:\.\d+)*)__', name)
    return tuple(int(x) for x in m.group(1).split('.')) if m else (0,)


def statement_window(text, idx):
    """取 idx 所在语句的窗口（迁移 SQL 的字符串里不出现分号）。"""
    start = text.rfind(';', 0, idx) + 1
    end = text.find(';', idx)
    return text[start:(end if end != -1 else len(text))]


def static_collect():
    codes, prefixes = {}, set()
    files = sorted((f for f in os.listdir(MIGRATION_DIR) if f.endswith('.sql')), key=version_key)
    for fn in files:
        raw = io.open(os.path.join(MIGRATION_DIR, fn), encoding='utf-8', errors='replace').read()
        text = strip_line_comments(raw)
        for m in re.finditer(r'sys_permission\b', text):
            for c in CODE_RE.findall(statement_window(text, m.start())):
                codes.setdefault(c, None)   # 静态模式读不到列值
        for m in re.finditer(r'sys_module_permission\b', text):
            win = statement_window(text, m.start())
            found = set(PREFIX_RE.findall(win))
            if win.lstrip().upper().startswith('DELETE'):
                prefixes -= found
            else:
                prefixes |= found
    return codes, prefixes


def db_collect():
    import psycopg2
    with psycopg2.connect(**DSN) as conn, conn.cursor() as cur:
        cur.execute("SELECT permission_code, module_code FROM sys_permission "
                    "WHERE deleted = 0 AND permission_type <> 1")
        codes = {c: m for c, m in cur.fetchall()}
        cur.execute("SELECT permission_prefix FROM sys_module_permission WHERE deleted = 0")
        prefixes = {(p or '').strip() for (p,) in cur.fetchall() if p and p.strip()}
    return codes, prefixes


def covered(code, prefixes):
    return any(code.startswith(p) for p in prefixes)


def main():
    ap = argparse.ArgumentParser(description='权限码前缀 / 归属列 vs 模块映射 审计')
    ap.add_argument('--static', action='store_true', help='强制静态模式（只读迁移 SQL）')
    ap.add_argument('--check', action='store_true', help='有缺口则非 0 退出')
    args = ap.parse_args()

    mode = 'static'
    if not args.static:
        try:
            codes, prefixes = db_collect()
            mode = 'db'
        except Exception as e:
            print('（连不上库，退回静态模式：%s）' % str(e)[:80])
            codes, prefixes = static_collect()
    else:
        codes, prefixes = static_collect()

    g2 = collections.defaultdict(set)
    for c in codes:
        segs = c.split(':')
        if len(segs) >= 3:
            g2[':'.join(segs[:2]) + ':'].add(c)

    print('模式=%s  权限码=%d  前缀映射=%d 条' % (mode, len(codes), len(prefixes)))
    print('前缀映射清单：%s' % ', '.join(sorted(prefixes)))

    no_prefix = sorted(c for c in codes if not covered(c, prefixes))
    # 有效缺口 = 既无前缀可归属、又无 module_code 列值（列优先口径下才真的「无门」）。
    # db 模式下靠列兜底的码（如 erp:partner:toggle-status）不算缺口，只作提示。
    no_prefix_and_col = sorted(c for c in no_prefix if not codes.get(c))
    zero2 = sorted(k for k, v in g2.items() if all(c in no_prefix_and_col for c in v))
    print('\n=== 既无前缀、又无归属列的码（真缺口）：%d 条 ===' % len(no_prefix_and_col))
    for k in zero2:
        print('  [二级前缀零覆盖] %-28s %d 条，例：%s' % (k, len(g2[k]), sorted(g2[k])[0]))
    only = [c for c in no_prefix_and_col if not any(c in g2[k] for k in zero2)]
    for c in only[:40]:
        print('  [散码] %s' % c)
    if mode == 'db':
        by_col_only = sorted(c for c in no_prefix if codes.get(c))
        print('\n（提示）无前缀、但有 module_code 列值（运行时列优先，不受影响）：%d 条' % len(by_col_only))
        for c in by_col_only[:10]:
            print('  %s -> %s' % (c, codes[c]))

    if mode == 'db':
        no_col = sorted(c for c, m in codes.items() if not m)
        print('\n=== 缺 module_code 列的码：%d 条 ===' % len(no_col))
        for c in no_col[:40]:
            print('  %s' % c)

    bad = bool(no_prefix_and_col) or (mode == 'db' and bool(no_col))
    if args.check and bad:
        print('\n❌ 存在缺口')
        return 1
    print('\n✅ 无缺口')
    return 0


if __name__ == '__main__':
    sys.exit(main())
