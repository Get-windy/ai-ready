# -*- coding: utf-8 -*-
"""
Wave 0：按新的内置目录给存量租户补跑 seed。

行为与 PrintTemplateSeedService 保持一致：
  · 幂等键 (tenant_id, page_code, scene, template_name)；
  · 已存在则跳过（不覆盖内容，不动 status / is_default）；
  · 该 page + scene 没有默认模板时，把本批第一套设为默认；
  · 新模板直接 PUBLISHED（种子的目的就是立刻能打）。

用法：
  python tools/print-wave0-seed.py 2104228493089542145 --dry-run
  python tools/print-wave0-seed.py 2104228493089542145 --apply
  python tools/print-wave0-seed.py 1 --apply
  # 旧名迁移（把业务租户的 sale 模板改名为目录里的标准名，避免同名重复）：
  python tools/print-wave0-seed.py 2104228493089542145 --apply --rename-sale
"""
import io
import json
import sys
from pathlib import Path

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / 'backend/erp/erp-printing/src/main/resources/print/builtin-templates.json'
DB = dict(host='localhost', dbname='devdb', user='devuser', password='devuser123')

OLD_SALE_NAME = '销售订单_默认模板'
NEW_SALE_NAME = '销售订单（标准 v2）'


def load_specs():
    with io.open(CATALOG, encoding='utf-8') as f:
        catalog = json.load(f)
    root_scene = (catalog.get('scene') or 'DOC').upper()
    specs = []
    for spec in catalog['specs']:
        scene = (spec.get('scene') or root_scene).upper()
        specs.append((scene, spec))
    return specs


def main():
    if len(sys.argv) < 2:
        raise SystemExit('用法: python tools/print-wave0-seed.py <tenantId> [--apply|--dry-run] [--rename-sale]')
    tenant_id = int(sys.argv[1])
    apply = '--apply' in sys.argv
    rename_sale = '--rename-sale' in sys.argv
    overwrite_sale = '--overwrite-sale' in sys.argv

    specs = load_specs()
    conn = psycopg2.connect(**DB)
    conn.autocommit = False
    cur = conn.cursor()

    if rename_sale:
        cur.execute(
            "SELECT template_id FROM sys_print_template WHERE tenant_id=%s AND page_code='sale' "
            "AND scene='DOC' AND template_name=%s AND deleted=0",
            (tenant_id, OLD_SALE_NAME),
        )
        rows = cur.fetchall()
        if len(rows) > 1:
            raise SystemExit('存在多套旧名销售模板，先人工确认')
        if rows:
            cur.execute(
                "UPDATE sys_print_template SET template_name=%s, updated_at=NOW(), version=version+1 "
                "WHERE template_id=%s",
                (NEW_SALE_NAME, rows[0][0]),
            )
            print(f'已改名: {OLD_SALE_NAME} -> {NEW_SALE_NAME}')
        else:
            print('未找到旧名销售模板，跳过改名')

    if overwrite_sale:
        sale_spec = next(
            spec for scene, spec in specs
            if scene == 'DOC' and 'sale' in spec['pageCodes'] and spec['name'] == NEW_SALE_NAME
        )
        cur.execute(
            "UPDATE sys_print_template SET template_json=%s::jsonb, paper_size=%s, "
            "paper_width=%s, paper_height=%s, margin_top=%s, margin_bottom=%s, "
            "margin_left=%s, margin_right=%s, updated_at=NOW(), version=version+1 "
            "WHERE tenant_id=%s AND page_code='sale' AND scene='DOC' AND template_name=%s AND deleted=0",
            (
                json.dumps(sale_spec['templateJson'], ensure_ascii=False),
                sale_spec['paperSize'], sale_spec['paperWidth'], sale_spec['paperHeight'],
                sale_spec['marginTop'], sale_spec['marginBottom'],
                sale_spec['marginLeft'], sale_spec['marginRight'],
                tenant_id, NEW_SALE_NAME,
            ),
        )
        print(f'销售订单正文已按目录覆盖: tenant={tenant_id} rows={cur.rowcount}')

    inserted = skipped = 0
    groups = []
    order = []
    by_group = {}
    for scene, spec in specs:
        for page in spec['pageCodes']:
            key = (page, scene)
            if key not in by_group:
                by_group[key] = []
                order.append(key)
            by_group[key].append(spec)

    for (page, scene) in order:
        ids = []
        for spec in by_group[(page, scene)]:
            name = spec['name']
            cur.execute(
                "SELECT template_id FROM sys_print_template WHERE tenant_id=%s AND page_code=%s "
                "AND scene=%s AND template_name=%s AND deleted=0 LIMIT 1",
                (tenant_id, page, scene, name),
            )
            row = cur.fetchone()
            if row:
                ids.append(row[0])
                skipped += 1
                continue

            paper_size = spec.get('paperSize') or 'A4'
            cur.execute(
                """
                INSERT INTO sys_print_template (
                  tenant_id, page_code, scene, template_mode, template_name, template_json,
                  paper_size, paper_width, paper_height,
                  margin_top, margin_bottom, margin_left, margin_right,
                  status, is_default, version, created_by, created_at, updated_at, deleted
                ) VALUES (
                  %s, %s, %s, %s, %s, %s::jsonb,
                  %s, %s, %s,
                  %s, %s, %s, %s,
                  'PUBLISHED', FALSE, 1, NULL, NOW(), NOW(), 0
                ) RETURNING template_id
                """,
                (
                    tenant_id, page, scene, spec.get('templateMode') or
                    ('LABEL' if scene != 'DOC' else 'PAGE'), name,
                    json.dumps(spec['templateJson'], ensure_ascii=False),
                    paper_size, spec.get('paperWidth'), spec.get('paperHeight'),
                    spec.get('marginTop', 0), spec.get('marginBottom', 0),
                    spec.get('marginLeft', 0), spec.get('marginRight', 0),
                ),
            )
            ids.append(cur.fetchone()[0])
            inserted += 1

        cur.execute(
            "SELECT COUNT(1) FROM sys_print_template WHERE tenant_id=%s AND page_code=%s "
            "AND scene=%s AND is_default=TRUE AND deleted=0",
            (tenant_id, page, scene),
        )
        if cur.fetchone()[0] == 0 and ids:
            cur.execute(
                "UPDATE sys_print_template SET is_default=TRUE, updated_at=NOW() WHERE template_id=%s",
                (ids[0],),
            )
            groups.append((page, scene, ids[0]))

    print(f'tenant={tenant_id} 新增={inserted} 跳过={skipped} 设置默认={len(groups)}')
    for page, scene, tid in groups[:20]:
        print(f'  默认: {page} / {scene} -> {tid}')
    if len(groups) > 20:
        print(f'  … 其余 {len(groups) - 20} 组')

    if apply:
        conn.commit()
        print('已提交')
    else:
        conn.rollback()
        print('dry-run：已回滚')


if __name__ == '__main__':
    main()
