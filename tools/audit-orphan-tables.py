# -*- coding: utf-8 -*-
"""
全仓「孤儿表」审计（只读）：找出**没有任何运行期消费方**的数据库表。

## 什么叫「孤儿表」
真库里存在、但**全仓找不到运行期消费方**的表。判据分三级证据（从强到弱）：

  entity —— `@TableName("tbl")` 或 JPA `@Table(name="tbl")` 实体映射
  sql    —— 表名紧跟在 SQL 关键字后（FROM / JOIN / INTO / UPDATE / DELETE FROM /
            TRUNCATE / ALTER TABLE / REFERENCES / DELETE FROM / INSERT INTO），
            含 Java 字符串、mapper XML 的裸 SQL、以及 sync-engine 的 Python SQL
  word   —— 表名作为独立词出现（注释、文档、变量名都可能命中，**弱证据**）

**孤儿 = 既无 entity 证据、也无 sql 证据**（只有 word 证据的单独列成「疑似」）。

## 为什么必须这么写（仓库已踩过的三类误判）
1. **`@TableName` 与 JPA `@Table` 两套并存**（erp-budget / erp-fixed-asset 用 JPA）——
   只扫 `@TableName` 会把 JPA 实体的表全判成孤儿。
2. **点号词边界**：表名 `party` 不能匹配到 `party_id` / `PartyService`。
   这里用 `(?<![A-Za-z0-9_])名字(?![A-Za-z0-9_])`；同时也**不能**把 `.` 当边界
   （`db.party` 要能命中，但 `x.party_id` 不能）——由前后否定断言同时管住。
3. **JPA 派生表名**：`@Entity class Foo` 无 `@Table` 时，表名由命名策略派生
   （Spring Boot 默认 CamelCaseToUnderscores ⇒ `foo`）。这里按蛇形派生补上。
   另外 `@Entity` + `@Table(name=...)` 两处都要收。

## 输出
- 控制台：孤儿/疑似清单 + 行数 + 是否被 `DatabaseInitializer.safeCreateTable` 重建
- `tool-results/orphan-tables.json`

用法：python tools/audit-orphan-tables.py [--json 路径]
前置：本地 devdb 可连。
"""

import os
import re
import io
import sys
import json

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BACKEND = os.path.join(ROOT, 'backend')
CONN = dict(host='localhost', port=5432, dbname='devdb', user='devuser', password='devuser123')

# 数据库自带的、不参与业务审计的表
IGNORE = {
    'flyway_schema_history', 'spatial_ref_sys', 'geography_columns', 'geometry_columns',
    'sys_menu_backup_20260919',  # 手工备份表，不是业务表
}

SQL_KEYWORDS = r'(?:FROM|JOIN|INTO|UPDATE|TRUNCATE|REFERENCES|TABLE)'


def snake(name):
    """FooBar / FooBAR2 -> foo_bar2（Spring Boot 默认命名策略的近似）"""
    s = re.sub(r'([a-z0-9])([A-Z])', r'\1_\2', name)
    s = re.sub(r'([A-Z]+)([A-Z][a-z])', r'\1_\2', s)
    return s.lower()


def scan_files():
    """收集参与运行期的源码（排除 target / node_modules / db 迁移）。

    ⚠️ 必须**连前端一起扫**：本仓确有把 SQL 串写在 `.ts/.vue` 里的地方
    （见 `audit-md-deadcode.py` 记的「前端 SQL 误报」），只扫 backend 会把它们判成孤儿。

    迁移脚本单独收集：它只代表「定义」，不代表「消费」。
    """
    runtime, migrations = [], []
    scan_roots = [BACKEND, os.path.join(ROOT, 'frontend', 'apps')]
    for root in scan_roots:
        for r, dirs, fs in os.walk(root):
            dirs[:] = [d for d in dirs if d not in ('target', 'node_modules', '.git', 'dist')]
            for f in fs:
                p = os.path.join(r, f)
                rel = os.path.relpath(p, ROOT).replace('\\', '/')
                if not f.endswith(('.java', '.xml', '.py', '.sql', '.ts', '.vue', '.js', '.cjs')):
                    continue
                try:
                    txt = io.open(p, encoding='utf-8', errors='replace').read()
                except Exception:
                    continue
                if '/db/migration/' in rel or rel.endswith('schema.sql') or rel.endswith('data.sql'):
                    migrations.append((rel, txt))
                else:
                    runtime.append((rel, txt))
    return runtime, migrations


def collect_sql_refs(files):
    """一次遍历收集「跟在 SQL 关键字后的表名」→ {表名: [文件]}。

    ⚠️ 必须**单遍**做。若改成「对每张表遍历一遍全部文件」，
    572 张表 × 数万文件 × 2 个正则 = 上千万次匹配，实测 8 分钟都跑不完。
    """
    pat = re.compile(SQL_KEYWORDS + r'\s+([A-Za-z_][A-Za-z0-9_]*)(?![A-Za-z0-9_])', re.I)
    refs = {}
    for rel, txt in files:
        for m in pat.finditer(txt):
            refs.setdefault(m.group(1).lower(), []).append(rel)
    return refs


def collect_word_refs(names, files):
    """弱证据：表名作为独立词出现。只对候选集做，先用子串粗筛再上正则。"""
    pats = {n: re.compile(r'(?<![A-Za-z0-9_.])' + re.escape(n) + r'(?![A-Za-z0-9_])', re.I)
            for n in names}
    out = {n: [] for n in names}
    for rel, txt in files:
        low = txt.lower()
        for n, pat in pats.items():
            if n in low and pat.search(txt):
                out[n].append(rel)
    return out


def collect_entities(files):
    """实体映射证据：@TableName("x") / @Table(name="x") / JPA 派生表名"""
    ent = {}
    for rel, txt in files:
        for m in re.finditer(r'@TableName\s*\(\s*(?:value\s*=\s*)?["\']([^"\']+)["\']', txt):
            ent.setdefault(m.group(1).lower(), []).append(rel)
        for m in re.finditer(r'@Table\s*\(\s*(?:name\s*=\s*)?["\']([^"\']+)["\']', txt):
            ent.setdefault(m.group(1).lower(), []).append(rel)
        # @TableName 无值 → 类名派生
        for m in re.finditer(r'@TableName\s*\n\s*(?:public\s+)?class\s+(\w+)', txt):
            ent.setdefault(snake(m.group(1)), []).append(rel + '(派生)')
        # JPA @Entity 无 @Table → 类名派生。
        # ⚠️ 窗口要放宽：@Entity 与 class 之间常夹着整段 javadoc（实测有 >400 字符的），
        #    窗口太窄会把 JPA 实体的表判成孤儿（erp-budget / erp-fixed-asset 用 JPA）。
        for m in re.finditer(r'@Entity\b[\s\S]{0,1500}?class\s+(\w+)', txt):
            cls = m.group(1)
            if re.search(r'@Table\s*\(', m.group(0)):
                continue
            ent.setdefault(snake(cls), []).append(rel + '(JPA派生)')
    return ent


def main():
    import psycopg2
    out_path = os.path.join(ROOT, 'tool-results', 'orphan-tables.json')
    args = sys.argv[1:]
    if '--json' in args:
        out_path = args[args.index('--json') + 1]

    conn = psycopg2.connect(**CONN)
    cur = conn.cursor()
    cur.execute("""SELECT c.relname, c.relkind FROM pg_class c
                   JOIN pg_namespace n ON n.oid = c.relnamespace
                   WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p')
                   ORDER BY c.relname""")
    tables = [(r[0], r[1]) for r in cur.fetchall()]

    runtime, migrations = scan_files()
    entities = collect_entities(runtime)
    sql_refs = collect_sql_refs(runtime)

    # DatabaseInitializer 会在每次启动 safeCreateTable 的表 —— 孤儿表若在其中，
    # 「删了会被重建」，必须先摘种子（erp_partner / erp_supplier 两次实证）
    init_txt = ''
    for rel, txt in runtime:
        if rel.endswith('DatabaseInitializer.java'):
            init_txt = txt
    recreated = set(re.findall(r'safeCreateTable\s*\(\s*"([^"]+)"', init_txt))
    recreated = {t.lower() for t in recreated}

    # 先按「有实体 / 有 SQL 引用」筛掉绝大多数，再对候选集做弱证据（独立词）检查
    candidates = []
    ok = []
    for name, kind in tables:
        low = name.lower()
        if low in IGNORE:
            continue
        if low in entities:
            ok.append((name, 'entity', entities[low][:3]))
            continue
        if low in sql_refs:
            ok.append((name, 'sql', sql_refs[low][:3]))
            continue
        candidates.append((low, kind))

    words = collect_word_refs([c[0] for c in candidates], runtime)

    orphans, suspects = [], []
    for low, kind in candidates:
        word_files = sorted(set(words.get(low, [])))
        mig_files = [rel for rel, txt in migrations
                     if re.search(SQL_KEYWORDS + r'\s+' + re.escape(low) + r'(?![A-Za-z0-9_])', txt, re.I)]
        row = {
            'table': low,
            'kind': 'partitioned' if kind == 'p' else 'table',
            'recreated_by_initializer': low in recreated,
            'created_by_migration': bool(mig_files),
            'migration_files': mig_files[:3],
            'word_only_refs': word_files[:5],
        }
        (suspects if word_files else orphans).append(row)

    # 孤儿表补行数（只对候选集做精确 count，避免对全库 570 张表计数）
    for row in orphans + suspects:
        try:
            cur.execute('SELECT count(*) FROM "%s"' % row['table'])
            row['rows'] = cur.fetchone()[0]
        except Exception as e:
            conn.rollback()
            row['rows'] = None
            row['count_error'] = str(e)[:120]

    result = {
        'summary': {'tables': len(tables), 'referenced': len(ok),
                    'orphans': len(orphans), 'suspects_word_only': len(suspects)},
        'orphans': orphans,
        'suspects_word_only': suspects,
    }
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    io.open(out_path, 'w', encoding='utf-8').write(json.dumps(result, ensure_ascii=False, indent=1))

    print('真库 public 下：基础表 %d 张' % len(tables))
    print('  · 有实体或 SQL 消费方      ：%d' % len(ok))
    print('  · 孤儿（无 entity / 无 SQL）：%d' % len(orphans))
    print('  · 疑似（仅作独立词出现）    ：%d' % len(suspects))
    print()
    print('═══ 孤儿表（无实体映射、无 SQL 引用）═══')
    for r in orphans:
        flags = []
        if r['recreated_by_initializer']:
            flags.append('⚠️DatabaseInitializer会重建')
        if r['created_by_migration']:
            flags.append('由迁移创建')
        print('  %-42s rows=%-8s %s' % (r['table'], r['rows'], ' '.join(flags)))
    print()
    print('═══ 疑似（表名只作为独立词出现过，需人工确认）═══')
    for r in suspects:
        flags = []
        if r['recreated_by_initializer']:
            flags.append('⚠️DatabaseInitializer会重建')
        print('  %-42s rows=%-8s %s  %s' % (r['table'], r['rows'],
              ' '.join(flags), (r['word_only_refs'] or [''])[0]))
    print()
    print('明细已写入：%s' % os.path.relpath(out_path, ROOT).replace('\\', '/'))


if __name__ == '__main__':
    main()
