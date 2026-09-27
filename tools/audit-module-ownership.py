# -*- coding: utf-8 -*-
"""模块归属门禁：sys_permission / sys_menu 的每一行都必须有 module_code，且指向已注册模块。

## 为什么需要它

归属（`module_code`）是迁移 `V11.529.0` 一次性回填的**快照**（口径见
`tools/derive-module-ownership.py`，生成器 `tools/gen-module-ownership-migration.py`）。
之后新增的权限码 / 菜单不会有归属 —— 没有门禁的话漂移会重新长出来，而且症状是
「新加的码不受模块门约束」：可能是本该拦的没拦（越权面），也可能是本该放行的被拦。

对标 Odoo：`ir_model_data.module` 是随模块声明一起写入的，所以永远不会有"没归属的行"；
本仓靠这道门禁 + 回填生成器维持同样的不变量。

## 口径

1. `deleted = 0` 的行必须有 `module_code`；
2. `module_code` 必须能在 `sys_module` 里找到 —— 例外是 `base`（平台通用，显式不参与模块门，
   `sys_module` 里没有它）。

## 用法

    python tools/audit-module-ownership.py            # 报告 + 分布
    python tools/audit-module-ownership.py --check    # 门禁：有漂移则 exit 1
"""
import argparse
import collections
import io
import os
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CONN = dict(host='localhost', port=5432, dbname='devdb', user='devuser', password='devuser123')

BASE = 'base'


def main():
    parser = argparse.ArgumentParser(description='模块归属门禁（module_code 完整性）')
    parser.add_argument('--check', action='store_true', help='有漂移则非 0 退出')
    args = parser.parse_args()

    import psycopg2
    with psycopg2.connect(**CONN) as conn:
        with conn.cursor() as cur:
            cur.execute("SELECT module_code FROM sys_module WHERE deleted = 0")
            registered = set(r[0] for r in cur.fetchall() if r[0])

            problems = []
            dist = {}

            for table, label in (('sys_permission', '权限码'), ('sys_menu', '菜单')):
                cur.execute(
                    "SELECT COUNT(*) FROM %s WHERE deleted = 0" % table)
                total = cur.fetchone()[0]

                cur.execute(
                    "SELECT module_code, COUNT(*) FROM %s WHERE deleted = 0 "
                    "GROUP BY module_code ORDER BY 2 DESC" % table)
                rows = cur.fetchall()
                dist[label] = rows

                cur.execute(
                    "SELECT COUNT(*) FROM %s WHERE deleted = 0 AND module_code IS NULL" % table)
                missing = cur.fetchone()[0]
                if missing:
                    problems.append('%s：%d/%d 行没有 module_code' % (label, missing, total))

                cur.execute(
                    "SELECT DISTINCT module_code FROM %s WHERE deleted = 0 "
                    "AND module_code IS NOT NULL AND module_code <> %s" % (table, '%s'),
                    (BASE,))
                unknown = sorted(c for (c,) in cur.fetchall() if c not in registered)
                if unknown:
                    problems.append('%s：module_code 指向未注册模块 %s' % (label, unknown))

    for label, rows in dist.items():
        total = sum(n for _, n in rows)
        print('%s：共 %d 行' % (label, total))
        for code, n in rows:
            print('  %-14s %d' % (code if code else '(NULL)', n))
        print()

    if args.check:
        if problems:
            print('门禁失败：')
            for p in problems:
                print('  - ' + p)
            print()
            print('修法：给新增的码/菜单补 module_code（跑 '
                  'tools/gen-module-ownership-migration.py 重新生成回填，或直接在迁移里显式赋值）。')
            sys.exit(1)
        print('门禁通过：归属完整，且全部指向已注册模块。')


if __name__ == '__main__':
    main()
