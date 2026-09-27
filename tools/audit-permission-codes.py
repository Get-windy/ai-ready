# -*- coding: utf-8 -*-
"""
权限码对账：代码里注解引用的权限码 vs sys_permission 表中实际存在的权限码。

背景：若注解引用了库中不存在的权限码，该接口对**所有非超管用户**都是拒绝的
（StpInterfaceImpl 只认角色-权限关联里有的码）——即"补注解"如果不同时补种子数据，
会把功能直接锁死。所以补注解前必须先做这个对账。

## 闭环（2026-09-27 确立）

**注解是「权限点是否存在」的唯一真源**，库里的 sys_permission 是它的生成结果：

    写 @SaCheckPermission("x:y:z")
      → python tools/audit-permission-codes.py --check   # 发现缺口，非 0 退出（门禁）
      → python tools/gen-permission-seed.py              # 从本脚本产出的 json 生成补码迁移
      → 落库
      → 复跑 --check 应为 0

缺口的后果很重且**静默**：码不存在 ⇒ 接口对非超管一律 403，而权限矩阵里那个勾选框
看起来还在（勾了也不生效）。所以 --check 进 CI / 提交前门禁，而不是靠人记得跑。

用法:
    python tools/audit-permission-codes.py            # 体检报告 + 写 json
    python tools/audit-permission-codes.py --check    # 门禁：有缺口则 exit 1
"""
import argparse
import collections
import io
import json
import os
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BACKEND = os.path.join(ROOT, 'backend')
JSON_OUT = os.path.join(ROOT, 'tools', 'audit-permission-codes.json')
CONN = dict(host='localhost', port=5432, dbname='devdb', user='devuser', password='devuser123')

# 匹配权限类注解 —— 注意**不含** @SaCheckRole / @RequiresRole：
# 那几个的参数是角色编码，混进来会在「库中没有」清单里产生纯误报。
#   @SaCheckPermission("a:b:c") / @SaCheckPermission({"a","b"}) / @RequirePermission("a")
#   @RequiresPermission(...) 来自 cn.aiedge.common.permission（HR 与固定资产在用）
ANNO = re.compile(
    r'@(?:SaCheckPermission|RequirePermission|RequiresPermission)\s*\(([^)]*)\)', re.S)
STR = re.compile(r'"([^"]+)"')

# 扫描前先剔除注释：javadoc 里举例写的 @SaCheckPermission(...) 会被当成真实注解，
# 在「代码引用了但库中没有」清单里产生误报（2026-09-26 实测到一次：
# SetMenuConfigController 的类注释里写了 @SaCheckPermission("set:menu-config:view|update")）。
# 用等长空白替换而不是删除，保证后续行号仍然准确。
NL = chr(10)
COMMENT = re.compile('//[^' + NL + ']*|/[*].*?[*]/', re.S)


def strip_comments(src):
    def _blank(m):
        t = m.group(0)
        return NL * t.count(NL) if NL in t else ' ' * len(t)

    return COMMENT.sub(_blank, src)


def scan_java():
    refs = collections.defaultdict(list)   # code -> [文件:行]
    for dirpath, dirnames, filenames in os.walk(BACKEND):
        dirnames[:] = [d for d in dirnames if d != 'target']
        parts = dirpath.replace('\\', '/').split('/')
        if 'src/test' in '/'.join(parts):
            continue
        for fn in filenames:
            if not fn.endswith('.java'):
                continue
            p = os.path.join(dirpath, fn)
            try:
                src = open(p, encoding='utf-8').read()
            except Exception:
                continue
            src = strip_comments(src)
            for m in ANNO.finditer(src):
                for code in STR.findall(m.group(1)):
                    line = src[:m.start()].count('\n') + 1
                    rel = os.path.relpath(p, ROOT).replace('\\', '/')
                    refs[code].append('%s:%d' % (rel, line))
    return refs


def query_codes():
    import psycopg2
    with psycopg2.connect(**CONN) as conn:
        with conn.cursor() as cur:
            cur.execute("SELECT permission_code FROM sys_permission WHERE deleted = 0")
            return set(r[0] for r in cur.fetchall() if r[0])


def main():
    parser = argparse.ArgumentParser(description='权限码对账（注解 vs 库）')
    parser.add_argument('--check', action='store_true',
                        help='门禁模式：存在「代码引用但库中没有」的码时以非 0 退出')
    parser.add_argument('--no-json', action='store_true', help='不写 audit-permission-codes.json')
    args = parser.parse_args()

    refs = scan_java()
    db = query_codes()

    used = set(refs)
    missing = sorted(c for c in used if c not in db)
    unused = sorted(c for c in db if c not in used)

    print('代码引用权限码: %d 个' % len(used))
    print('库中权限码:     %d 个' % len(db))
    print('交叉命中:       %d 个' % len(used & db))
    print()
    print('== 代码引用了但库中没有（这些接口目前对非超管一律拒绝）: %d 个 ==' % len(missing))
    for c in missing:
        locs = refs[c]
        print('  %-46s %2d处  %s' % (c, len(locs), locs[0]))
    print()
    print('== 库中有但代码未引用（%d 个，仅列前 60）==' % len(unused))
    for c in unused[:60]:
        print('  ' + c)
    if len(unused) > 60:
        print('  ... 其余 %d 个' % (len(unused) - 60))

    if not args.no_json:
        out = {
            'used': sorted(used),
            'db': sorted(db),
            'missing_in_db': missing,
            'unused_in_code': unused,
            'refs': {k: v for k, v in refs.items()},
        }
        with open(JSON_OUT, 'w', encoding='utf-8') as f:
            json.dump(out, f, ensure_ascii=False, indent=1)
        print()
        print('已写入 tools/audit-permission-codes.json')

    if args.check:
        print()
        if missing:
            print('门禁失败：%d 个权限码被代码引用、库中不存在 —— 这些接口对非超管一律 403。' % len(missing))
            print('修法：python tools/gen-permission-seed.py 生成补码迁移 → 落库 → 复跑本命令。')
            sys.exit(1)
        print('门禁通过：代码引用的 %d 个权限码全部存在于库中。' % len(used))


if __name__ == '__main__':
    main()
