# -*- coding: utf-8 -*-
"""
租户索引审计：Flyway 迁移里的「复合索引首列不是 tenant_id」与「有 tenant_id 列却没有索引的表」。

【为什么需要它】
本仓是多租户系统，几乎所有业务表都带 tenant_id，绝大多数查询都会拼 `WHERE tenant_id = ?`。
- 复合索引若不以 tenant_id 打头，PostgreSQL 就没法用它来做租户过滤（B-tree 最左前缀原则），
  单个租户数据量一大，查询退化成全表扫；
- 表里有 tenant_id 却完全没索引，则每一次租户过滤都是 seq scan。
两类问题都不会让功能出错，只会在数据量上来后变慢，所以平时没人发现 —— 需要静态清单。

【纯静态、不连库、不改 SQL】
直接解析迁移脚本里的 `CREATE TABLE` 列定义与 `CREATE [UNIQUE] INDEX ... ON ... (cols)` 语句：
  · 建表：只认被显式声明成列定义的那一行（约束名如 `CONSTRAINT`/`PRIMARY KEY`/`UNIQUE` 跳过）；
  · 索引：表名 + 括号内列清单，`CREATE INDEX ... ON t (col)` 与 `ON t (a, b)` 都解析；
  · 同一张表可能被多个迁移 patch（`ALTER TABLE ... ADD COLUMN tenant_id`），也一并认。

【口径说明】
  · 只统计**本仓迁移脚本里出现过的表**（历史上有大量手工 DDL 建的表不在迁移里，不能凭空断言）；
  · "首列不是 tenant_id"仅针对**多列**索引；单列索引（无论首列是什么）不在此列报；
  · 输出是**清单**，不是门禁：存量不止一两处，硬门禁会恒红。需要门禁时再加基线棘轮。

用法:
    python tools/audit-tenant-index.py                 # 打印两类清单
    python tools/audit-tenant-index.py --limit 50      # 每类最多列 50 条（默认 100）
    python tools/audit-tenant-index.py --json out.json # 附带输出结构化结果
    python tools/audit-tenant-index.py --dir PATH      # 指定迁移目录
退出码：0 = 正常（有清单也是 0，本脚本只审计）；2 = 脚本自身错误（目录不存在 / 没有迁移文件）。
"""
import argparse
import collections
import glob
import io
import json
import os
import re
import sys

if hasattr(sys.stdout, 'buffer'):
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')
if hasattr(sys.stderr, 'buffer'):
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_DIR = os.path.join(ROOT, 'backend', 'core', 'api', 'core-api',
                           'src', 'main', 'resources', 'db', 'migration')
NL = '\n'

# 建表：CREATE TABLE [IF NOT EXISTS] t ( ... );
# ⚠️ 不能用 `\)\s*;` 收尾：本仓建表语句大量以 `) ;` + 分号前的 COMMENT ON COLUMN /
#    COMMENT ON TABLE 结束，用非贪婪 `(.*?)` 配 `\)\s*;` 会在**第一个** `) ;` 处截断，
#    于是后面一半列（常常正是 tenant_id）根本没被解析到。这里靠 split_defs 的层级计数
#    自己找配对的右括号，正则只负责定位语句开头。
CREATE_TABLE_RE = re.compile(
    r'CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(?:[\w".]+\.)?([\w"]+)\s*\(', re.I)
# 加列：ALTER TABLE t ADD COLUMN [IF NOT EXISTS] tenant_id ...
ADD_COLUMN_RE = re.compile(
    r'ALTER\s+TABLE\s+(?:ONLY\s+)?(?:[\w".]+\.)?([\w"]+)\s+ADD\s+(?:COLUMN\s+)?(?:IF\s+NOT\s+EXISTS\s+)?'
    r'([\w"]+)\s+', re.I)
# 建索引：CREATE [UNIQUE] INDEX [CONCURRENTLY] [IF NOT EXISTS] name ON [ONLY] t [USING m] (cols) ...
CREATE_INDEX_RE = re.compile(
    r'CREATE\s+(?:UNIQUE\s+)?INDEX\s+(?:CONCURRENTLY\s+)?(?:IF\s+NOT\s+EXISTS\s+)?'
    r'(?:[\w".]+\.)?([\w"]*)\s+ON\s+(?:ONLY\s+)?(?:[\w".]+\.)?([\w"]+)\s*'
    r'(?:USING\s+\w+\s*)?\(([^;]*?)\)\s*(?:WHERE|TABLESPACE|INCLUDE|WITH|;|$)', re.S | re.I)
# SQL 注释：-- 行注释与 /* */ 块注释，替换成等宽空白保住偏移
SQL_COMMENT_RE = re.compile(r'--[^' + NL + r']*|/\*.*?\*/', re.S)
# 不是列定义的行首关键字（表级约束等）
NON_COLUMN_RE = re.compile(
    r'^(?:CONSTRAINT|PRIMARY\s+KEY|UNIQUE|FOREIGN\s+KEY|CHECK|EXCLUDE|LIKE|INDEX|KEY)\b', re.I)

TENANT_COL = 'tenant_id'


def blank_out(m):
    t = m.group(0)
    return NL * t.count(NL) if NL in t else ' ' * len(t)


def read(path):
    with io.open(path, encoding='utf-8', errors='replace') as f:
        return f.read()


def take_paren_body(src, start):
    """从 src[start] 之后的第一个 '(' 起，按层级计数取到配对的 ')'，返回括号内内容。

    比正则可靠：列定义里本身有括号（`numeric(10,2)`、`DEFAULT now()`），
    而建表语句后面常常跟着 `) ;` 注释语句，用 `\\)\\s*;` 去收尾会提前截断。
    """
    i = src.find('(', start)
    if i < 0:
        return ''
    depth, j = 0, i
    while j < len(src):
        ch = src[j]
        if ch == '(':
            depth += 1
        elif ch == ')':
            depth -= 1
            if depth == 0:
                return src[i + 1:j]
        j += 1
    return src[i + 1:]


def norm_ident(name):
    return name.strip().strip('"').lower()


def split_defs(body):
    """按顶层逗号切 create table 的列定义（括号类型 `numeric(10,2)` 不切）。"""
    out, buf, depth = [], [], 0
    for ch in body:
        if ch == '(':
            depth += 1
            buf.append(ch)
        elif ch == ')':
            depth -= 1
            buf.append(ch)
        elif ch == ',' and depth == 0:
            out.append(''.join(buf))
            buf = []
        else:
            buf.append(ch)
    if buf:
        out.append(''.join(buf))
    return out


def first_column(defn):
    """列定义 → 列名（`tenant_id BIGINT NOT NULL` ⇒ tenant_id）；约束行返回 None。"""
    d = defn.strip()
    if not d or NON_COLUMN_RE.match(d):
        return None
    m = re.match(r'^([\w"]+)\s+', d)
    if not m:
        return None
    name = norm_ident(m.group(1))
    # 少数写法是 `"tenant_id" bigint`：归一到 tenant_id 便于比较
    return name


def index_columns(raw):
    """索引括号内的列清单 → 列名列表（去掉 DESC/ASC/COLLATE/opclass 等修饰）。"""
    cols = []
    for part in split_defs(raw):
        p = part.strip()
        if not p:
            continue
        # 表达式索引（如 lower(name)）保留原样，标记成表达式
        if p.startswith('(') or '(' in p.split()[0]:
            cols.append(p)
            continue
        name = p.split()[0]
        # `tenant_id DESC` / `tenant_id text_pattern_ops` 之类：第一段是列名
        cols.append(norm_ident(name))
    return cols


def audit(migration_dir):
    """返回 (文件列表, 表→列集合, 含 tenant_id 的表, 索引信息, 首列异常清单, 表→首个定义文件)。"""
    files = sorted(glob.glob(os.path.join(migration_dir, '*.sql')))
    tables = collections.defaultdict(set)          # 表 -> 列集合
    table_source = {}                              # 表 -> 首个定义所在迁移文件
    indexes = []                                   # (表, 列清单, 索引名, 文件)
    for p in files:
        fname = os.path.basename(p)
        src = SQL_COMMENT_RE.sub(blank_out, read(p))
        for m in CREATE_TABLE_RE.finditer(src):
            t = norm_ident(m.group(1))
            table_source.setdefault(t, fname)
            body = take_paren_body(src, m.end() - 1)
            for defn in split_defs(body):
                col = first_column(defn)
                if col:
                    tables[t].add(col)
            # CREATE TABLE 语句里的内联 `INDEX (...)` / `KEY (...)` 也当索引看
            for im in re.finditer(r'\b(?:INDEX|KEY)\s+(?:[\w"]+\s*)?\(([^)]*)\)', body, re.I):
                indexes.append((t, index_columns(im.group(1)), '(内联)', fname))
        for m in ADD_COLUMN_RE.finditer(src):
            tables[norm_ident(m.group(1))].add(norm_ident(m.group(2)))
        for m in CREATE_INDEX_RE.finditer(src):
            indexes.append((norm_ident(m.group(2)), index_columns(m.group(3)),
                            m.group(1) or '(未命名)', fname))

    tenant_tables = sorted(t for t, cols in tables.items() if TENANT_COL in cols)
    indexed_tenant = set()      # 任何以 tenant_id 起头的索引覆盖的表
    indexed_any = set()         # 任何索引覆盖的表（用于说明"有索引但不含 tenant_id"）
    bad_lead = []               # 复合索引首列不是 tenant_id
    for t, cols, iname, fname in indexes:
        if not cols:
            continue
        indexed_any.add(t)
        if cols[0] == TENANT_COL:
            indexed_tenant.add(t)
        if len(cols) > 1 and cols[0] != TENANT_COL and TENANT_COL in tables.get(t, set()):
            bad_lead.append((t, ', '.join(cols), iname, fname))
    stats = {'indexed_tenant': indexed_tenant, 'indexed_any': indexed_any}
    return files, tables, tenant_tables, stats, bad_lead, table_source


def main():
    ap = argparse.ArgumentParser(description='租户索引审计（复合索引首列 / tenant_id 无索引表）')
    ap.add_argument('--dir', default=DEFAULT_DIR, help='Flyway 迁移目录')
    ap.add_argument('--limit', type=int, default=100, help='每类清单最多打印条数（默认 100）')
    ap.add_argument('--json', metavar='PATH', help='把结构化结果写入指定文件')
    args = ap.parse_args()

    if not os.path.isdir(args.dir):
        print('脚本异常：迁移目录不存在：%s' % args.dir, file=sys.stderr)
        return 2
    files, tables, tenant_tables, stats, bad_lead, table_source = audit(args.dir)
    if not files:
        print('脚本异常：%s 下没有 *.sql 迁移文件。' % args.dir, file=sys.stderr)
        return 2

    indexed_tenant, indexed_any = stats['indexed_tenant'], stats['indexed_any']
    no_index = [t for t in tenant_tables if t not in indexed_tenant]
    bad_lead.sort()

    print('== 租户索引审计 ==')
    print('  迁移文件:                     %d 个' % len(files))
    print('  迁移中出现的表:               %d 张' % len(tables))
    print('  含 tenant_id 列的表:          %d 张' % len(tenant_tables))
    print('  以 tenant_id 起头的索引覆盖:   %d 张' % len(indexed_tenant))
    print()

    print('== ① 复合索引首列不是 tenant_id: %d 条 ==' % len(bad_lead))
    print('  %-34s %-44s %-32s %s' % ('表', '索引列', '索引名', '迁移文件'))
    for t, cols, iname, fname in bad_lead[:args.limit]:
        print('  %-34s %-44s %-32s %s' % (t, cols, iname, fname))
    if len(bad_lead) > args.limit:
        print('  ... 其余 %d 条（--limit 调整）' % (len(bad_lead) - args.limit))
    if not bad_lead:
        print('  （无）')
    print()

    print('== ② 有 tenant_id 列但没有以 tenant_id 起头索引的表: %d 张 ==' % len(no_index))
    print('  %-40s %-10s %s' % ('表', '有其他索引', '首个定义所在迁移'))
    for t in no_index[:args.limit]:
        other = '是' if t in indexed_any else '否'
        print('  %-40s %-10s %s' % (t, other, table_source.get(t, '?')))
    if len(no_index) > args.limit:
        print('  ... 其余 %d 张（--limit 调整）' % (len(no_index) - args.limit))
    if not no_index:
        print('  （无）')
    print()
    print('ℹ️  本脚本只输出清单，不修改 SQL，也不作为门禁（存量数量大，硬红会失效）。')

    summary = ['### 租户索引审计', '',
               '| 项 | 数量 |', '| --- | --- |',
               '| 含 tenant_id 列的表 | %d |' % len(tenant_tables),
               '| 复合索引首列不是 tenant_id | %d |' % len(bad_lead),
               '| tenant_id 无（以它起头的）索引 | %d |' % len(no_index)]
    gh = os.environ.get('GITHUB_STEP_SUMMARY')
    if gh:
        try:
            with io.open(gh, 'a', encoding='utf-8') as f:
                f.write('\n'.join(summary) + '\n')
        except OSError:
            pass

    if args.json:
        payload = {
            'migration_files': len(files),
            'tables': len(tables),
            'tenant_tables': tenant_tables,
            'bad_leading_column': [
                {'table': t, 'columns': cols, 'index': iname, 'file': fname}
                for t, cols, iname, fname in bad_lead],
            'tenant_id_without_index': no_index,
        }
        with io.open(args.json, 'w', encoding='utf-8') as f:
            json.dump(payload, f, ensure_ascii=False, indent=1)
        print('已写入 %s' % args.json)
    return 0


if __name__ == '__main__':
    sys.exit(main())
