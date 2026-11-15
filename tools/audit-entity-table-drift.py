# -*- coding: utf-8 -*-
"""
通用「MyBatis-Plus 实体 ↔ 真表列」漂移检测（只读 / 可离线复跑）。

【为什么需要它】
本仓已经因为"实体声明了表里没有的列"踩过一整类坑，且每次都等到真机才炸：
  · `mall_address` 映射了 6 个不存在的列（customer_id/province/...）；
  · BaseEntity 带来的 `create_by` 在某张表上不存在；
  · `erp_sale_outbound_item.expiry_date` 类型不符直接整页 500；
  · `@TableName` 指到一张从未建过的表 → 第一次访问该接口 500。
这类不一致**编译期发现不了、静态看代码也看不出来**，所以只能拿"实体推出的列清单"去对
"真库 information_schema"。`tools/audit-mall-entity-columns.py` 只覆盖 erp-mall 一个模块，
本脚本把它通用化：扫全部模块（排除 target / src/test）、沿继承链合并父类字段。

【判据（三类致命漂移）】
  1) TABLE_MISSING      —— @TableName 指的表在库里不存在（接口一调就 500）。
  2) COLUMN_MISSING     —— 实体声明了列、表里没有（MP 把列名拼进 SQL ⇒ 500）。
  3) NOT_NULL_BLOCKER   —— 表里 NOT NULL 且无默认值、又不是自增/identity 的列，
                           实体完全没写它 ⇒ INSERT 缺列，写必失败。
                           （判断依据：MP 只会把实体映射到的字段写进 INSERT。）

【继承怎么处理】
不是硬编码一份 BaseEntity 字段表，而是**先给全仓 Java 类建索引**（类名 → 字段/父类），
再对有 @TableName 的类沿 `extends` 链向上把所有非静态、非 exist=false 的字段并进来。
这样 core-base / erp-budget / erp-mall … 各自那份 BaseEntity 都能正确展开；
同名 BaseEntity 冲突时按"文件路径共同前缀最长"选最近的父类（见 resolve_parent 注释）。

【字段名 → 列名】
  @TableId("c") / @TableId(value="c") / @TableField("c") / @TableField(value="c") 优先；
  否则驼峰转下划线；@TableField(exist = false) 跳过；static / transient / serialVersionUID 跳过。

【用法】
  # 体检报告（连库，默认模式，退出码 0）
  python tools/audit-entity-table-drift.py
  python tools/audit-entity-table-drift.py --only erp/erp-stock

  # 门禁：有任何漂移则 exit 1（连库）
  python tools/audit-entity-table-drift.py --check

  # 从库导出 schema 快照（提交进仓库，供 CI 无库时比对）
  python tools/audit-entity-table-drift.py --write-snapshot tools/schema-snapshot.json

  # 门禁：拿**已提交的快照**当"真库"（CI 无库可用，见 .github/workflows/ci-optimized.yml）
  python tools/audit-entity-table-drift.py --check --snapshot tools/schema-snapshot.json

【棘轮】存量漂移登记在 tools/schema-drift-baseline.txt（`kind|table|column|理由`，只减不增）：
  --check 只对**基线之外**的漂移返回 1；基线内的会照常打印（提示待逐条清理），
  修好一条就删一行，删干净后门禁自然收紧。首轮登记的 96 条见该文件头部的归类说明。

【CI 无库怎么办 —— 取舍说明】
本仓 devdb 有 507 张表、Flyway 迁移 562 个且带 out-of-order/baseline-on-migrate=5，
**没有任何证据表明"从空库跑迁移能复现 devdb"**：大量表是历史上手工 DDL/脚本建的
（tools/apply_sql_migration.py、backend/sql/init_database.ps1 等）。若 CI 里现起一个
PG 只跑 Flyway，跟 entities 比出来的会是"迁移没建的表全都不存在"这种成百上千条的假阳性，
门禁会立刻失去意义（这正是本仓反复强调的"恒红等于失效"）。
所以这里的取舍是：**CI 用提交进仓库的 schema 快照当基准**（--snapshot），
只抓"实体改了但没人同步建表/改迁移"这种**新增漂移**；快照本身由本地连 devdb 重新导出
（--write-snapshot）并随库结构变更一起提交。CI 里不需要任何数据库。
"""
import argparse
import io
import json
import os
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BACKEND = os.path.join(ROOT, 'backend')
SNAPSHOT_DEFAULT = os.path.join(ROOT, 'tools', 'schema-snapshot.json')
# 与 tools/dbq.py 一致：本地 devdb。CI/其它环境用环境变量覆盖。
DSN_DEFAULT = os.environ.get(
    'SCHEMA_DRIFT_DSN',
    'host=localhost port=5432 dbname=devdb user=devuser password=devuser123')

# 一整个类声明的解析：类名 + 父类
CLASS_RE = re.compile(
    r'(?:^|\n)\s*(?:public\s+|final\s+|abstract\s+)*(?:class|enum|record)\s+(\w+)\b([^{]*)\{')
EXTENDS_RE = re.compile(r'\bextends\s+([\w.]+)')
TABLE_NAME_RE = re.compile(r'@TableName\(\s*(?:value\s*=\s*)?"([^"]+)"')
PACKAGE_RE = re.compile(r'^\s*package\s+([\w.]+)\s*;', re.M)
IMPORT_RE = re.compile(r'^\s*import\s+(?!static\s)([\w.]+)\s*;', re.M)

# 字段声明：一串注解 + private/protected/public [static] [final] 类型 名字 [= ...];
#   类型里可能有泛型 <>、数组 []、通配 ?、逗号（Map<String,Object>）
FIELD_RE = re.compile(
    r'((?:@\w+(?:\([^)]*\))?\s*)*)'
    r'(?:private|protected|public)\s+([\w<>\[\].,? \t]+?)\s+(\w+)\s*(?:=[^;]*)?;')
EXIST_FALSE_RE = re.compile(r'@TableField\([^)]*exist\s*=\s*false')
COL_ANNO_RE = re.compile(r'@(?:TableField|TableId)\(\s*(?:value\s*=\s*)?"([^"]+)"')


def rel(path):
    """相对仓库根的展示路径；跨盘符（--baseline 传了别处的文件）时退回原路径。"""
    try:
        return os.path.relpath(path, ROOT).replace('\\', '/')
    except ValueError:
        return str(path).replace('\\', '/')


def snake(name):
    return re.sub(r'(?<!^)(?=[A-Z])', '_', name).lower()


def strip_comments(src):
    """剥掉注释（等长空白替换，保持行号）。先在**逐行**层面剥 // 再剥块注释，
    否则实体 javadoc 里举例的 @TableField 会被当成真注解。"""
    out, in_block = [], False
    for line in src.split('\n'):
        if in_block:
            end = line.find('*/')
            if end < 0:
                out.append('')
                continue
            line = ' ' * (end + 2) + line[end + 2:]
            in_block = False
        while True:
            start = line.find('/*')
            if start < 0:
                break
            end = line.find('*/', start + 2)
            if end < 0:
                line = line[:start]
                in_block = True
                break
            line = line[:start] + ' ' * (end + 2 - start) + line[end + 2:]
        slash = line.find('//')
        if slash >= 0:
            line = line[:slash]
        out.append(line)
    return '\n'.join(out)


def extract_class_body(src, start):
    """从类声明后的第一个 `{` 起，返回顶层类体（花括号配对，跳过字符串/字符字面量）。"""
    i = src.find('{', start)
    if i < 0:
        return ''
    depth, j = 0, i
    while j < len(src):
        ch = src[j]
        if ch in '"\'':
            quote = ch
            j += 1
            while j < len(src):
                if src[j] == '\\':
                    j += 2
                    continue
                if src[j] == quote:
                    break
                j += 1
        elif ch == '{':
            depth += 1
        elif ch == '}':
            depth -= 1
            if depth == 0:
                return src[i + 1:j]
        j += 1
    return src[i + 1:]


def brace_depths(text):
    """每个字符位置所处的花括号深度（顶层类体内为 0）。用于把**嵌套内部类**的字段排除掉。"""
    depths, depth = [0] * len(text), 0
    j = 0
    while j < len(text):
        ch = text[j]
        if ch in '"\'':
            quote = ch
            depths[j] = depth
            j += 1
            while j < len(text):
                depths[j] = depth
                if text[j] == '\\':
                    j += 2
                    continue
                if text[j] == quote:
                    break
                j += 1
        elif ch == '{':
            depths[j] = depth
            depth += 1
        elif ch == '}':
            depth -= 1
            depths[j] = depth
        else:
            depths[j] = depth
        j += 1
    return depths


def parse_fields(src, depths=None):
    """返回字段列表 [(列名 or None, 字段名)]。depths 非空时只取顶层类体内的字段。"""
    fields = []
    for m in FIELD_RE.finditer(src):
        anns, ftype, fname = m.group(1) or '', m.group(2), m.group(3)
        decl = m.group(0)
        if depths is not None and depths[m.start()] != 0:
            continue  # 嵌套内部类（DTO/VO）的字段不是本实体的列
        if fname == 'serialVersionUID':
            continue
        # static / final / transient 都不是列：
        #   · static：serialVersionUID、常量；
        #   · final：**实测踩过的坑** —— 实体文件里常有嵌套的响应/内部类
        #     （`private final String code;`），不过滤会把内部类字段当成本实体的列，
        #     凭空报出 `sys_audit_log 缺 code/desc` 这种假漂移（本脚本第一版就这么骗了自己）。
        if re.search(r'\b(static|final|transient)\b', decl):
            continue
        if EXIST_FALSE_RE.search(anns):
            continue
        cm = COL_ANNO_RE.search(anns)
        fields.append((cm.group(1) if cm else None, fname))
    return fields


def parse_java(path):
    src = strip_comments(io.open(path, encoding='utf-8', errors='replace').read())
    cm = CLASS_RE.search(src)
    cls = cm.group(1) if cm else os.path.basename(path)[:-5]
    parent = None
    body = ''
    if cm:
        em = EXTENDS_RE.search(cm.group(2) or '')
        if em:
            parent = em.group(1).split('.')[-1]
        body = extract_class_body(src, cm.end() - 1)
    table = TABLE_NAME_RE.search(src)
    pkg = PACKAGE_RE.search(src)
    imports = {}
    for m in IMPORT_RE.finditer(src):
        fqn = m.group(1)
        imports[fqn.split('.')[-1]] = fqn
    return {
        'path': path,
        'class': cls,
        'parent': parent,
        'package': pkg.group(1) if pkg else '',
        'imports': imports,
        'table': table.group(1) if table else None,
        'fields': parse_fields(body, brace_depths(body)),
    }


def walk_java(base):
    for dp, dn, fn in os.walk(base):
        dn[:] = [d for d in dn if d not in ('target', 'node_modules', '.git')]
        parts = dp.replace('\\', '/').split('/')
        if 'src/test' in '/'.join(parts) or 'src\\test' in dp:
            continue
        for f in fn:
            if f.endswith('.java'):
                yield os.path.join(dp, f)


def build_index(base):
    """全仓类索引：简单类名 → [解析结果...]（同名类的冲突留给 resolve_parent 处理）。"""
    index = {}
    for p in walk_java(base):
        try:
            info = parse_java(p)
        except Exception as e:  # 单个文件解析失败不应拖垮整轮扫描
            print(f'  (跳过无法解析的文件 {p}: {e})', file=sys.stderr)
            continue
        index.setdefault(info['class'], []).append(info)
    return index


def common_prefix_len(a, b):
    a, b = a.replace('\\', '/').split('/'), b.replace('\\', '/').split('/')
    n = 0
    for x, y in zip(a, b):
        if x != y:
            break
        n += 1
    return n


def resolve_parent(child_path, name, index, child_info=None):
    """同名 BaseEntity 在本仓有 7 份（core-base / erp-budget / erp-mall …），字段各不相同。

    解析顺序（2026-11-15 收紧）：
      1. **子类文件里的显式 import**（`import cn.aiedge.base.entity.BaseEntity;`）——
         这是 Java 编译器认可的权威来源，优先按全限定名精确匹配；
      2. 同包内父类（`package` 相同）；
      3. 兜底：与子类文件路径共同前缀最长（旧行为）。

    第 1 步修掉了一类假漂移：erp-printing 的实体 `import cn.aiedge.base.entity.BaseEntity`
    （create_time/create_by），旧启发式却可能选到 erp-finance 的 BaseEntity
    （createdAt/createdBy），于是凭空报 `set_print_config` 缺 created_at 等 4 列。
    """
    cands = index.get(name) or []
    if not cands:
        return None
    if len(cands) == 1:
        return cands[0]
    if child_info:
        wanted = (child_info.get('imports') or {}).get(name)
        if wanted:
            for c in cands:
                fqn = (c.get('package') + '.' if c.get('package') else '') + c['class']
                if fqn == wanted:
                    return c
        child_pkg = child_info.get('package')
        for c in cands:
            if child_pkg and c.get('package') == child_pkg:
                return c
    return max(cands, key=lambda c: common_prefix_len(child_path, c['path']))


def collect_columns(info, index, seen=None):
    """沿继承链收集列名。seen 防环。"""
    seen = seen or set()
    if info['class'] in seen:
        return set()
    seen.add(info['class'])
    cols = set()
    for col, fname in info['fields']:
        cols.add(col or snake(fname))
    if info['parent']:
        parent = resolve_parent(info['path'], info['parent'], index, info)
        if parent:
            cols |= collect_columns(parent, index, seen)
    return cols


def scan_entities(base, only=None):
    index = build_index(base)
    out = []
    for name, infos in index.items():
        for info in infos:
            if not info['table']:
                continue
            if only and only not in info['path'].replace('\\', '/'):
                continue
            info = dict(info)
            info['columns'] = collect_columns(info, index)
            out.append(info)
    out.sort(key=lambda i: i['path'])
    return out


def load_schema_from_db(dsn):
    import psycopg2
    conn = psycopg2.connect(dsn)
    cur = conn.cursor()
    # 视图也要收：本仓有实体直接映射视图（如 erp-mall 的 ErpProductMall → v_mall_product），
    # 只查 BASE TABLE 会把视图表全报成"表不存在"（实测踩到过）。
    cur.execute("""
        SELECT c.table_name, c.column_name, c.is_nullable, c.column_default, c.is_identity
        FROM information_schema.columns c
        JOIN information_schema.tables t
          ON t.table_schema = c.table_schema AND t.table_name = c.table_name
        WHERE c.table_schema = 'public' AND t.table_type IN ('BASE TABLE', 'VIEW')
    """)
    tables = {}
    for t, col, nullable, default, identity in cur.fetchall():
        tables.setdefault(t, {})[col] = {
            # 紧凑存储：[可空?, 有默认值?, 自增/identity?]，视图的 NOT NULL 不可信（见 analyze）
            'n': 1 if nullable == 'YES' else 0,
            'd': 1 if default is not None else 0,
            'i': 1 if identity == 'YES' else 0,
        }
    cur.execute("""SELECT table_name FROM information_schema.views
                   WHERE table_schema = 'public'""")
    views = sorted(r[0] for r in cur.fetchall())
    cur.close()
    conn.close()
    return {'tables': tables, 'views': views}


def load_schema_from_snapshot(path):
    with io.open(path, encoding='utf-8') as f:
        data = json.load(f)
    if 'tables' in data:
        return {'tables': data['tables'], 'views': data.get('views', [])}
    # 兼容旧格式：直接就是 {表名: {...}}
    return {'tables': data, 'views': []}


def load_baseline(path):
    """棘轮基线：`kind|table|column|reason`。返回 {(kind, table, column): reason}。
    列名用 `*` 表示"这张表的该类问题整表豁免"。缺理由的条目直接报错（不接受静默豁免）。"""
    entries = {}
    if not path or not os.path.exists(path):
        return entries
    for lineno, line in enumerate(io.open(path, encoding='utf-8'), 1):
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        parts = [p.strip() for p in line.split('|')]
        if len(parts) < 4 or not parts[3]:
            raise ValueError(f'基线条目格式应为 kind|table|column|reason（缺理由）：'
                             f'{path}:{lineno}: {line}')
        entries[(parts[0], parts[1], parts[2])] = parts[3]
    return entries


def analyze(entities, schema):
    """返回 (逐实体问题, 统计)。问题分三类，见文件头。
    视图不参与 ③ 类判断：视图没有真正的 NOT NULL 约束（information_schema 里标 NO
    往往只是推导结果，通过视图写入也不必然失败），拿它当门禁会产生噪声。"""
    views = set(schema.get('views') or [])
    tables = schema['tables']
    problems = []
    stat = {'entities': 0, 'tables': 0, 'cols': 0}
    for e in entities:
        stat['entities'] += 1
        stat['cols'] += len(e['columns'])
        rel = os.path.relpath(e['path'], ROOT).replace('\\', '/')
        table = e['table']
        if table not in tables:
            problems.append({'kind': 'TABLE_MISSING', 'entity': rel,
                             'cls': e['class'], 'table': table,
                             'detail': '@TableName 指的表在库中不存在',
                             'columns': ['*']})
            continue
        stat['tables'] += 1
        tcols = tables[table]
        missing = sorted(c for c in e['columns'] if c not in tcols)
        if missing:
            problems.append({'kind': 'COLUMN_MISSING', 'entity': rel,
                             'cls': e['class'], 'table': table,
                             'detail': '实体声明了表中不存在的列', 'columns': missing})
        if table in views:
            continue
        blockers = sorted(
            c for c, f in tcols.items()
            if not f['n'] and not f['d'] and not f['i'] and c not in e['columns'])
        if blockers:
            problems.append({'kind': 'NOT_NULL_BLOCKER', 'entity': rel,
                             'cls': e['class'], 'table': table,
                             'detail': '表中 NOT NULL 且无默认值、实体未映射的列（INSERT 必失败）',
                             'columns': blockers})
    return problems, stat


def split_by_baseline(problems, baseline):
    """按棘轮基线拆分：new（基线之外 ⇒ 门禁要拦）/ known（基线内 ⇒ 记录待办）
    基线本身是"逐列"的，所以一个实体上只有部分列被豁免时，剩下的列仍算新增。"""
    new, known = [], []
    for p in problems:
        rest = [c for c in p['columns'] if (p['kind'], p['table'], c) not in baseline
                and (p['kind'], p['table'], '*') not in baseline]
        if rest:
            q = dict(p)
            q['columns'] = rest
            new.append(q)
        if len(rest) != len(p['columns']):
            known.append(p)
    hit = {(p['kind'], p['table'], c)
           for p in problems for c in p['columns']}
    stale = [(k, v) for k, v in sorted(baseline.items()) if k not in hit]
    return new, known, stale


def print_report(problems, new, known, stale, stat, source_desc):
    print(f'实体来源：{rel(BACKEND)}（排除 target / src-test）')
    print(f'库结构来源：{source_desc}')
    print(f'扫描：{stat["entities"]} 个 @TableName 实体，命中 {stat["tables"]} 张表/视图，'
          f'共 {stat["cols"]} 个实体列')
    print(f'漂移：新增 {sum(len(p["columns"]) for p in new)} 项，'
          f'基线内已知 {sum(len(p["columns"]) for p in known)} 项\n')
    order = {'TABLE_MISSING': '① 表不存在（接口一调就 500）',
             'COLUMN_MISSING': '② 实体有列、表里没有（SQL 拼进去就 500）',
             'NOT_NULL_BLOCKER': '③ 表有 NOT NULL 无默认列、实体不写（写入必失败）'}

    def dump(items, mark):
        by_kind = {}
        for p in items:
            by_kind.setdefault(p['kind'], []).append(p)
        for kind in ('TABLE_MISSING', 'COLUMN_MISSING', 'NOT_NULL_BLOCKER'):
            group = by_kind.get(kind) or []
            if not group:
                continue
            print(f'── {mark} {order[kind]}：{len(group)} 个实体 ──')
            for p in group:
                print(f'  {mark} {p["entity"]}')
                print(f'      {p["cls"]} → {p["table"]}：{p["detail"]}'
                      f' → {",".join(p["columns"])}')
            print()

    if new:
        dump(new, '✘')
        print(f'❌ 新增漂移 {len(new)} 个实体 —— 这类不一致会让相关接口 500 或写入失败。')
        print('   处置：① 表不存在 ⇒ 补建表迁移；② 列不存在 ⇒ 补列迁移，或把派生字段标 '
              '@TableField(exist=false)；③ ③类 ⇒ 补默认值/允许 NULL，或确认实体漏映射。')
    else:
        print('✅ 无**新增**实体↔表列漂移')
    if known:
        dump(known, '·')
        print('· 上面是**基线内已知漂移**（tools/schema-drift-baseline.txt），'
              '不拦 CI，但要按条目里的待办逐条清掉；清掉后记得删基线行（棘轮只减不增）。')
    if stale:
        print('\n🧹 基线里有 %d 条**已经不再命中**（修好了，删掉这些行）:' % len(stale))
        for (kind, table, col), reason in stale:
            print(f'   - {kind}|{table}|{col}   # {reason}')
    if not new and not known:
        print('✅ 全部实体与库结构一致')


def main():
    ap = argparse.ArgumentParser(description='实体 ↔ 表列漂移检测')
    ap.add_argument('--check', action='store_true',
                    help='门禁模式：发现漂移则 exit 1（默认报告模式恒 exit 0）')
    ap.add_argument('--report', action='store_true', help='报告模式（默认）')
    ap.add_argument('--only', default=None,
                    help='只扫路径包含该子串的实体，例如 erp/erp-stock')
    ap.add_argument('--dsn', default=DSN_DEFAULT, help='PG DSN（默认本地 devdb）')
    ap.add_argument('--snapshot', default=None,
                    help='用已导出的 schema 快照当"真库"（CI 无库时用），'
                         '与连库互斥；见文件头"CI 无库怎么办"')
    ap.add_argument('--write-snapshot', default=None, metavar='PATH',
                    help='连库导出 schema 快照到 PATH（用于提交进仓库）')
    ap.add_argument('--json', default=None, help='把问题清单额外写成 JSON')
    ap.add_argument('--baseline', default=os.path.join(ROOT, 'tools', 'schema-drift-baseline.txt'),
                    help='棘轮基线文件（kind|table|column|reason）；基线内的漂移不拦 CI，'
                         '基线外的新漂移直接 exit 1。传空串可禁用基线')
    args = ap.parse_args()

    if args.snapshot and args.write_snapshot:
        print('--snapshot 与 --write-snapshot 不能同时用', file=sys.stderr)
        return 2

    entities = scan_entities(BACKEND, args.only)
    if not entities:
        print('未扫到任何 @TableName 实体，检查 --only / 路径是否正确', file=sys.stderr)
        return 2

    if args.write_snapshot:
        try:
            schema = load_schema_from_db(args.dsn)
        except Exception as e:
            print(f'连库失败，无法导出快照：{e}', file=sys.stderr)
            return 2
        payload = {
            '_comment': '实体↔表列漂移检测的 schema 快照，由 tools/audit-entity-table-drift.py '
                        '--write-snapshot 从 devdb 导出。列值格式 [可空?, 有默认值?, 自增?]，'
                        '1=是 0=否；views 里的表名不参与 NOT NULL 检查。'
                        '库结构变更后请重新导出并提交，否则 CI 会拿旧基准比对。',
            'views': schema['views'],
            'tables': schema['tables'],
        }
        with io.open(args.write_snapshot, 'w', encoding='utf-8', newline='\n') as f:
            json.dump(payload, f, ensure_ascii=False, sort_keys=True, separators=(',', ':'))
        print(f'已导出 {len(schema["tables"])} 张表（含 {len(schema["views"])} 个视图）'
              f'的快照 → {args.write_snapshot}')
        return 0

    if args.snapshot:
        if not os.path.exists(args.snapshot):
            print(f'快照文件不存在：{args.snapshot}', file=sys.stderr)
            return 2
        schema = load_schema_from_snapshot(args.snapshot)
        source = f'快照 {rel(args.snapshot)}'
    else:
        try:
            schema = load_schema_from_db(args.dsn)
        except Exception as e:
            print(f'连库失败：{e}\n提示：CI 无库时用 --snapshot tools/schema-snapshot.json',
                  file=sys.stderr)
            return 2
        source = f'数据库 {args.dsn.split("dbname=")[-1].split()[0]}'

    try:
        baseline = load_baseline(args.baseline)
    except ValueError as e:
        print(f'基线文件解析失败：{e}', file=sys.stderr)
        return 2
    if baseline:
        print(f'棘轮基线：{rel(args.baseline)}（{len(baseline)} 条已知漂移）')

    problems, stat = analyze(entities, schema)
    new, known, stale = split_by_baseline(problems, baseline)
    print_report(problems, new, known, stale, stat, source)

    if args.json:
        with io.open(args.json, 'w', encoding='utf-8', newline='\n') as f:
            json.dump({'new': new, 'known': known, 'stat': stat}, f,
                      ensure_ascii=False, indent=1)
        print(f'\n问题清单已写入 {args.json}')

    return 1 if (args.check and new) else 0


if __name__ == '__main__':
    sys.exit(main())
