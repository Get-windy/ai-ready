# -*- coding: utf-8 -*-
"""
前端权限码对账：pc-admin 里写死的权限码 vs 后端真源（注解 / Flyway 种子）。

【为什么需要它】
前端 `v-permission="'a:b:c'"`、`export-permission="a:b:c"`、`add-permission` / `delete-permission`
这些属性写的是**字符串常量**，没有任何编译期校验。码写错（或后端从未种过）的后果是静默的：
按钮永远不显示 / 永远置灰，而控制台不报错、页面也不报 403 —— 只有用户点不到功能时才会发现。

后端侧的真源有两处，本脚本把两处并成"合法集合"：
  1. Java 注解：@SaCheckPermission / @RequirePermission / @RequiresPermission 里的字符串字面量
     （包括 `value = {"a","b"}` 多值形式；也解析 `@SaCheckPermission(CONST)` 里引用的
     同类内 `static final String CONST = "a:b:c"` 常量，避免整片漏判）；
  2. Flyway 迁移里 `sys_permission` 的 permission_code 种子
     （`INSERT INTO sys_permission (...) SELECT ... 'a:b:c' ...` 与普通 `VALUES (...)` 两种写法）。

注意：合法集合**只看"是否被声明的过"**，不判断该码是否授权给了某个角色。后者是
`tools/audit-tenant-permission-gap.py` 那条线的事（要连库），这里是纯静态扫描。

【不算差异的情况（脚本会跳过，别当 bug）】
  · 值是常量引用 / 三元表达式 / 模板字符串 ⇒ 无法静态判定，计入"无法静态判定"一栏；
  · 注释掉的代码（`<!-- -->`、`//`、`/* */`）里的码不参与扫描。

用法:
    python tools/check-frontend-permission-codes.py            # 审计：只打印，退出码恒 0
    python tools/check-frontend-permission-codes.py --strict   # 有差异时退出码 1（可进门禁）
    python tools/check-frontend-permission-codes.py --list-valid   # 附带打印后端合法码总数
    python tools/check-frontend-permission-codes.py --app-dir frontend/apps/pc-admin
退出码：0 = 无差异（或非 --strict 下有差异）；1 = --strict 且有差异；2 = 脚本自身错误（路径不存在）。
"""
import argparse
import collections
import glob
import io
import os
import re
import sys

# Windows 控制台默认 GBK，中文与 `:` 混排时容易乱码/抛 UnicodeEncodeError，统一成 UTF-8。
if hasattr(sys.stdout, 'buffer'):
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')
if hasattr(sys.stderr, 'buffer'):
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_APP = os.path.join(ROOT, 'frontend', 'apps', 'pc-admin')
BACKEND_DIR = os.path.join(ROOT, 'backend')
MIGRATION_DIR = os.path.join(ROOT, 'backend', 'core', 'api', 'core-api',
                             'src', 'main', 'resources', 'db', 'migration')

NL = '\n'

# ── 后端：注解里的权限码 ────────────────────────────────────────────────
# 不含 @SaCheckRole / @RequireRole：那几个参数是角色编码，混进来会把角色当权限码。
ANNO_RE = re.compile(
    r'@(?:SaCheckPermission|RequirePermission|RequiresPermission|SaCheckOr)\s*\(([^)]*)\)', re.S)
# 注解里只取字符串字面量（`value = {"a","b"}` 自然被逐条取到）
STR_RE = re.compile(r'"([^"]+)"')
# 同类内常量：private static final String PERM_LIST = "system:dev:scheduler:list";
CONST_DEF_RE = re.compile(
    r'\bstatic\s+final\s+String\s+([A-Z][A-Z0-9_]*)\s*=\s*"([^"]*)"\s*;')
CONST_REF_RE = re.compile(r'\b([A-Z][A-Z0-9_]{2,})\b')
# Java 注释：// 单行、/* */ 块（含 javadoc）。等长空白替换，行号保持不变。
JAVA_COMMENT_RE = re.compile(r'//[^' + NL + r']*|/\*.*?\*/', re.S)

# 扫描时跳过的后端子目录：target/ 是 Maven **编译产物**（里面是同一批 .java 与迁移脚本的副本），
# 一起扫会翻倍耗时且没有任何信息增量。只认 `src/main` 与 modules 源码树即可。
SKIP_DIR_NAMES = {'target', 'node_modules', '.git', 'build', 'out', '.idea'}


def blank_out(m):
    """把匹配到的注释/文本块替换成等量空白（保留换行），保证后续偏移与行号不错位。"""
    t = m.group(0)
    return NL * t.count(NL) if NL in t else ' ' * len(t)


def read(path):
    with io.open(path, encoding='utf-8', errors='replace') as f:
        return f.read()


# ── 后端：Flyway 里的 sys_permission 种子 ──────────────────────────────
# 本仓有三种实际写法，缺任何一种都会产生假差异：
#   a) INSERT ... SELECT <字面量> ... WHERE NOT EXISTS (...)          （最常见，约 100 处）
#   b) INSERT ... SELECT ... FROM (VALUES (...), (...)) v            （CRM 权限种子等批量写法）
#   c) INSERT ... (cols) VALUES (...), (...)                          （普通批量插入）
# 前两种在语句体里都会出现 `( <字面量>, 'code', ... )` 这样的一行，直接按"括号内以逗号分隔的
# 值列表里含有权限码形状的字符串"来抽，比依赖列顺序（SELECT 与 VALUES 的列顺序并不一致）
# 稳得多：只有 `( ... 'a:b:c' ... )` 这种形态才可能是权限行，别的子句（WHERE NOT EXISTS、
# ON CONFLICT）里的括号不含形如 a:b:c 的字符串。
SYS_PERM_INSERT_RE = re.compile(
    r'INSERT\s+INTO\s+(?:\w+\.)?sys_permission\b.*?;', re.S | re.I)
UPDATE_PERM_RE = re.compile(
    r"""\bUPDATE\s+(?:\w+\.)?sys_permission\s+SET\s+permission_code\s*=\s*'([^']+)'""",
    re.S | re.I)
# 权限码形状：至少两段、冒号分隔（finance:reconciliation:view、crm:manage 都算）
CODE_SHAPE_RE = re.compile(r'^[A-Za-z][A-Za-z0-9_\-]*(?::[A-Za-z0-9_\-]+)+$')


def iter_paren_groups(text):
    """顺序产出 text 里每一对**最外层**括号内的内容（嵌套括号一并包含在内容里）。"""
    depth, start = 0, -1
    for i, ch in enumerate(text):
        if ch == '(':
            if depth == 0:
                start = i + 1
            depth += 1
        elif ch == ')':
            depth -= 1
            if depth == 0 and start >= 0:
                yield text[start:i]
                start = -1


def split_top_level(text, sep=','):
    """按顶层分隔符切分（忽略括号内与引号内的分隔符）。"""
    out, buf, depth, quote = [], [], 0, None
    i = 0
    while i < len(text):
        ch = text[i]
        if quote:
            buf.append(ch)
            if ch == quote:
                # 处理 SQL 里的 '' 转义
                if i + 1 < len(text) and text[i + 1] == quote:
                    buf.append(text[i + 1])
                    i += 2
                    continue
                quote = None
        elif ch in ("'", '"'):
            quote = ch
            buf.append(ch)
        elif ch == '(':
            depth += 1
            buf.append(ch)
        elif ch == ')':
            depth -= 1
            buf.append(ch)
        elif ch == sep and depth == 0:
            out.append(''.join(buf))
            buf = []
        else:
            buf.append(ch)
        i += 1
    if buf:
        out.append(''.join(buf))
    return out


def sql_string_literals(cell):
    """从一个 SQL 单元格里取字符串字面量内容（'abc' 或 NULL）。"""
    return [s for s in re.findall(r"'((?:[^']|'')*)'", cell)]


def collect_sql_permission_codes(paths):
    """从 Flyway 脚本里收集 sys_permission.permission_code 的种子值。

    采集两条链路：
      ① INSERT INTO sys_permission ... 语句里所有"某列是 a:b:c 形状字符串"的行；
         包含 FROM (VALUES ...) 与直接 VALUES 两种载体（见上方注释）；
      ② UPDATE sys_permission SET permission_code = 'a:b:c' —— 改名/整改脚本里的码。

    只认**写入值**：`WHERE permission_code IN (...)` 里的码是"被引用"（可能是即将被删除的），
    不代表声明，因此 WHERE / ON CONFLICT 子句整体剔除后再解析，避免把僵尸码当合法。
    """
    codes = {}
    for p in paths:
        src = read(p)
        rel = os.path.relpath(p, ROOT).replace(os.sep, '/')
        for m in UPDATE_PERM_RE.finditer(src):
            codes[m.group(1)] = rel
        for stmt in SYS_PERM_INSERT_RE.finditer(src):
            body = stmt.group(0)
            # 剔掉 SELECT 之前的列清单（`(id, tenant_id, ...)`）：它不是值行，里面也没有码。
            head = re.match(r'INSERT\s+INTO\s+(?:\w+\.)?sys_permission\s*\([^)]*\)', body, re.I)
            if head:
                body = body[head.end():]
            for group in iter_paren_groups(body):
                for cell in split_top_level(group):
                    for s in sql_string_literals(cell):
                        if CODE_SHAPE_RE.match(s):
                            codes[s] = rel
    return codes


# ── 后端：注解里的权限码 ────────────────────────────────────────────────
def collect_backend_codes():
    """返回 (codes: {code: 出处}, const_defined: {NAME}, const_refs: {NAME: 出处})。"""
    codes, const_def, const_refs = {}, {}, {}
    for dirpath, dirnames, filenames in os.walk(BACKEND_DIR):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIR_NAMES]
        norm = dirpath.replace('\\', '/')
        if '/src/test' in norm:
            continue
        for fn in filenames:
            if not fn.endswith('.java'):
                continue
            p = os.path.join(dirpath, fn)
            rel = os.path.relpath(p, ROOT).replace(os.sep, '/')
            src = JAVA_COMMENT_RE.sub(blank_out, read(p))
            for m in CONST_DEF_RE.finditer(src):
                const_def[m.group(1)] = m.group(2)
            for m in ANNO_RE.finditer(src):
                args = m.group(1)
                found = STR_RE.findall(args)
                for c in found:
                    codes.setdefault(c, '%s:%d' % (rel, src[:m.start()].count(NL) + 1))
                if found:
                    continue
                # 没有字符串字面量 ⇒ 可能是常量引用，记录下来供诊断（不当成合法码）
                for name in CONST_REF_RE.findall(args):
                    const_refs.setdefault(name, '%s:%d' % (rel, src[:m.start()].count(NL) + 1))
    # 常量值本身也是代码在用的码，一并纳入合法集合（否则 "常量引用" 会被误判成差异）
    for name in const_refs:
        if name in const_def:
            codes.setdefault(const_def[name], '常量 %s' % name)
    return codes, const_def, const_refs


# ── 前端：pc-admin 源码里写死的权限码 ──────────────────────────────────
# ① v-permission / v-permission.disabled
V_PERM_RE = re.compile(r'''v-permission(?:\.\w+)*\s*=\s*(["'])(.*?)\1''', re.S)
# ② export-permission / add-permission / delete-permission
PROP_PERM_RE = re.compile(
    r'''\b(?:export|add|delete|edit|view|import)-permission\s*=\s*(["'])(.*?)\1''', re.S)
# 前端注释：<!-- --> 与 // 、/* */
VUE_COMMENT_RE = re.compile(r'<!--.*?-->|//[^' + NL + r']*|/\*.*?\*/', re.S)
# 单个字符串字面量（v-permission="'a:b:c'" 与 v-permission="a:b:c" 两种写法都认）
LITERAL_RE = re.compile(r"""^['"`]([^'"`]+)['"`]$""")
CODE_SHAPE_RE = re.compile(r'^[A-Za-z][A-Za-z0-9_\-]*(?::[A-Za-z0-9_\-]+)+$')


def extract_literals(raw):
    """从属性值里抽出可能的权限码字面量。

    返回 (codes, unresolved)：
      · codes：形如 a:b:c 的字面量（`'a:b:c'` 或裸写 a:b:c）；
      · unresolved：常量引用 / 三元 / 含插值 —— 静态判定不了，只统计不比对。
    """
    raw = raw.strip()
    if not raw:
        return [], None
    m = LITERAL_RE.match(raw)
    if m:
        val = m.group(1)
        return ([val], None) if CODE_SHAPE_RE.match(val) else ([], raw)
    if CODE_SHAPE_RE.match(raw):
        return [raw], None
    # 三元 / 逻辑表达式：把里面所有带引号的字面量都收进来（本仓有
    # v-permission="activeTab === 'oper' ? 'log:oper:export' : 'log:login:export'" 这种写法）
    inner = re.findall(r"""['"]([A-Za-z][A-Za-z0-9_\-]*(?::[A-Za-z0-9_\-]+)+)['"]""", raw)
    if inner:
        return inner, None
    return [], raw  # PERM.CREATE 之类


def collect_frontend_codes(app_dir):
    """返回 (usages: {code: [文件:行]}, unresolved: {raw: [文件:行]}, 文件数)。

    测试文件也扫：`v-permission` 在单测里同样是"前端声称存在的码"，一起比对不会产生
    假差异（测试用的码本来就是从真码里挑的），反而能覆盖到页面之外的引用。
    """
    usages = collections.defaultdict(list)
    unresolved = collections.defaultdict(list)
    src_root = os.path.join(app_dir, 'src')
    files = []
    for ext in ('vue', 'ts'):
        files.extend(glob.glob(os.path.join(src_root, '**', '*.%s' % ext), recursive=True))
    for p in sorted(files):
        rel = os.path.relpath(p, ROOT).replace(os.sep, '/')
        src = VUE_COMMENT_RE.sub(blank_out, read(p))
        for regex in (V_PERM_RE, PROP_PERM_RE):
            for m in regex.finditer(src):
                line = src[:m.start()].count(NL) + 1
                codes, bad = extract_literals(m.group(2))
                for c in codes:
                    usages[c].append('%s:%d' % (rel, line))
                if bad:
                    unresolved[bad].append('%s:%d' % (rel, line))
    return usages, unresolved, len(files)


def rel(path):
    try:
        return os.path.relpath(path, ROOT).replace(os.sep, '/')
    except ValueError:
        return str(path).replace(os.sep, '/')


def emit_summary(text):
    path = os.environ.get('GITHUB_STEP_SUMMARY')
    if path:
        try:
            with io.open(path, 'a', encoding='utf-8') as f:
                f.write(text + '\n')
        except OSError:
            pass


def main():
    ap = argparse.ArgumentParser(description='前端权限码 vs 后端真源（注解 + Flyway 种子）审计')
    ap.add_argument('--app-dir', default=DEFAULT_APP, help='前端 app 目录（默认 frontend/apps/pc-admin）')
    ap.add_argument('--strict', action='store_true', help='存在差异时以退出码 1 结束（门禁模式）')
    ap.add_argument('--list-valid', action='store_true', help='额外打印后端合法码清单')
    ap.add_argument('--list-files', action='store_true', help='额外打印被扫描的文件数')
    args = ap.parse_args()

    if not os.path.isdir(args.app_dir):
        print('脚本异常：前端 app 目录不存在：%s' % args.app_dir, file=sys.stderr)
        return 2
    if not os.path.isdir(MIGRATION_DIR):
        print('脚本异常：Flyway 迁移目录不存在：%s' % MIGRATION_DIR, file=sys.stderr)
        return 2

    migrations = sorted(glob.glob(os.path.join(MIGRATION_DIR, '*.sql')))
    be_codes, const_def, const_refs = collect_backend_codes()
    sql_codes = collect_sql_permission_codes(migrations)
    valid = dict(sql_codes)
    for code, where in be_codes.items():
        valid.setdefault(code, where)

    usages, unresolved, n_files = collect_frontend_codes(args.app_dir)

    missing = sorted(c for c in usages if c not in valid)

    print('== 前端权限码对账（%s）==' % rel(args.app_dir))
    print('  扫描前端文件:        %d 个（*.vue / *.ts）' % n_files)
    print('  前端写死的权限码:    %d 个（去重后）' % len(usages))
    print('  后端注解权限码:      %d 个' % len(be_codes))
    print('  后端 Flyway 种子:    %d 个（%d 个迁移文件）' % (len(sql_codes), len(migrations)))
    print('  后端合法码合计:      %d 个（两处取并集）' % len(valid))
    print('  注解用到的类内常量:  %d 个（已展开 %d 个）'
          % (len(const_refs), len([n for n in const_refs if n in const_def])))
    print()
    print('== 前端有、后端没有（注解与 Flyway 都没声明过）: %d 个 ==' % len(missing))
    for c in missing:
        locs = usages[c]
        print('  %-44s %2d 处  %s' % (c, len(locs), locs[0]))
        for loc in locs[1:6]:
            print('  %-44s         %s' % ('', loc))
        if len(locs) > 6:
            print('  %-44s         ... 其余 %d 处' % ('', len(locs) - 6))
    if not missing:
        print('  （无）')

    if unresolved:
        print()
        print('== 无法静态判定（常量引用 / 表达式，未参与比对）: %d 个 ==' % len(unresolved))
        for raw, locs in sorted(unresolved.items()):
            print('  %-44s %2d 处  %s' % (raw, len(locs), locs[0]))

    if args.list_valid:
        print()
        print('== 后端合法码（%d 个）==' % len(valid))
        for c in sorted(valid):
            print('  ' + c)

    summary = ['### 前端权限码对账', '',
               '| 项 | 数量 |', '| --- | --- |',
               '| 前端写死的码 | %d |' % len(usages),
               '| 后端注解 | %d |' % len(be_codes),
               '| Flyway 种子 | %d |' % len(sql_codes),
               '| **前端有、后端没有** | **%d** |' % len(missing)]
    if missing:
        summary.append('')
        summary.append('差异清单：' + '、'.join('`%s`' % c for c in missing))
    emit_summary('\n'.join(summary))

    if args.strict and missing:
        print()
        print('❌ --strict：存在 %d 个前端有、后端没有的权限码（这些按钮对非超管永远不可见）。'
              % len(missing), file=sys.stderr)
        return 1
    if missing:
        print()
        print('ℹ️  审计模式（未阻断）。加 --strict 可在门禁里生效。')
    return 0


if __name__ == '__main__':
    sys.exit(main())
