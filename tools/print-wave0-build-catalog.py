# -*- coding: utf-8 -*-
"""
Wave 0：把系统租户的 179 套标准 v2 模板提升为内置目录，并补齐缺失编码与标签场景。

数据口径（2026-11-19）：
  · 系统租户 tenant_id=1 共有 180 行模板；其中 `销售订单（对标模板）` 是历史
    components 迁移模板（无 sections），不属于标准 v2，**不进入内置目录**；
  · 其余 179 行（覆盖 179 个 pageCode）原样导出，template_json 不重写；
  · `sale` 的正文以业务租户正在使用的富字段版本为准：系统租户的 `销售订单（标准 v2）`
    内容较旧（缺欠款/签字/买家备注），若直接导出会把旧版发给新租户；
  · 额外补齐 3 个缺失编码：purchase-inquiry（明细）+ erp-shipment / erp:batch（标签）；
  · 标签目录共 6 套：BOX、LOGISTICS、BATCH_BARCODE、COMBO_BARCODE、BARCODE、LOCATION_BARCODE。

用法（默认 dry-run，只统计；--apply 才写文件）：
  python tools/print-wave0-build-catalog.py
  python tools/print-wave0-build-catalog.py --apply
"""
import io
import json
import re
import sys
from pathlib import Path

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / 'backend/erp/erp-printing/src/main/resources/print/builtin-templates.json'
ARCHIVE_DIR = ROOT / 'tool-results/print-wave0'
SYSTEM_TENANT = 1
CATALOG_SCENE = 'DOC'

DB = dict(host='localhost', dbname='devdb', user='devuser', password='devuser123')


# ── 标签组件 ────────────────────────────────────────────────────────────
def comp(type_, x, y, w, h, **kw):
    style = {}
    for key in ('fontSize', 'fontWeight', 'textAlign', 'color', 'backgroundColor', 'fontFamily'):
        if key in kw:
            style[key] = kw.pop(key)
    item = {'type': type_, 'x': x, 'y': y, 'w': w, 'h': h}
    item.update(kw)
    item['style'] = style
    return item


def text(x, y, w, h, content, **kw):
    item = comp('label', x, y, w, h, content=content, **kw)
    if 'fontSize' in kw:
        item['fontSize'] = kw['fontSize']
    return item


def field(x, y, w, h, name, **kw):
    fmt = kw.pop('format', None)
    item = comp('field', x, y, w, h, field=name, **kw)
    if fmt:
        item['formatConfig'] = fmt
    if 'fontSize' in kw:
        item['fontSize'] = kw['fontSize']
    return item


def barcode(x, y, w, h, name, fmt='CODE128'):
    return comp('barcode', x, y, w, h, field=name, barcodeFormat=fmt)


def qrcode(x, y, w, h, name):
    return comp('qrcode', x, y, w, h, field=name, errorCorrectionLevel='M')


def label_json(scene, width, height, components):
    return {
        'version': 3,
        'scene': scene,
        'templateMode': 'LABEL',
        'paperSize': 'CUSTOM',
        'paperWidth': width,
        'paperHeight': height,
        'marginTop': 0,
        'marginBottom': 0,
        'marginLeft': 0,
        'marginRight': 0,
        'labelsPerRow': 1,
        'gridSize': 2,
        'guides': {'h': [], 'v': []},
        'components': components,
    }


def label_spec(spec_id, name, page_code, scene, width, height, components):
    return {
        'specId': spec_id,
        'name': name,
        'businessType': scene,
        'docTitle': name,
        'docNoField': '',
        'pageCodes': [page_code],
        'fields': [],
        'columns': [],
        'tableDataSource': None,
        'listColumns': [],
        'totalFields': [],
        'templateJson': label_json(scene, width, height, components),
        'scene': scene,
        'templateMode': 'LABEL',
        'paperSize': 'CUSTOM',
        'paperWidth': width,
        'paperHeight': height,
        'marginTop': 0,
        'marginBottom': 0,
        'marginLeft': 0,
        'marginRight': 0,
    }


# ── 缺失的明细：采购询价单 ──────────────────────────────────────────────
def purchase_inquiry_spec():
    num = {'type': 'number', 'decimals': 2, 'thousands': True}
    return {
        'specId': 'purchase-inquiry-1',
        'name': '采购询价单（标准 v2）',
        'businessType': 'purchase_inquiry',
        'docTitle': '采购询价单',
        'docNoField': 'inquiryNo',
        'pageCodes': ['purchase-inquiry'],
        'fields': [],
        'columns': [],
        'tableDataSource': 'items',
        'listColumns': [],
        'totalFields': [],
        'templateJson': {
            'margin': {'top': 10, 'right': 10, 'bottom': 12, 'left': 10},
            'version': 2,
            'pageWidth': 210,
            'pageHeight': 297,
            'paperSize': 'A4',
            'freeLayout': False,
            'sections': {
                'pageHeader': {
                    'repeat': True,
                    'height': 16,
                    'items': [
                        {'type': 'label', 'content': '采购询价单',
                         'style': {'fontSize': '18px', 'textAlign': 'center',
                                   'fontWeight': 'bold', 'lineHeight': '26px'}},
                    ],
                },
                'docHeader': {
                    'columns': 12,
                    'items': [
                        {'span': 4, 'type': 'field', 'field': 'inquiryNo', 'label': '询价单号'},
                        {'span': 4, 'type': 'field', 'field': 'createdAt', 'label': '询价日期',
                         'formatConfig': {'type': 'date', 'pattern': 'yyyy-MM-dd'}},
                        {'span': 4, 'type': 'field', 'field': 'deadlineDate', 'label': '报价截止',
                         'formatConfig': {'type': 'date', 'pattern': 'yyyy-MM-dd'}},
                        {'span': 6, 'type': 'field', 'field': 'title', 'label': '询价标题'},
                        {'span': 3, 'type': 'field', 'field': 'inquiryType', 'label': '询价类型'},
                        {'span': 3, 'type': 'field', 'field': 'urgencyLevel', 'label': '紧急程度'},
                        {'span': 4, 'type': 'field', 'field': 'publishDate', 'label': '发布日期',
                         'formatConfig': {'type': 'date', 'pattern': 'yyyy-MM-dd'}},
                        {'span': 4, 'type': 'field', 'field': 'budget', 'label': '预算金额',
                         'formatConfig': num},
                        {'span': 4, 'type': 'field', 'field': 'quoteCount', 'label': '报价家数'},
                        {'span': 12, 'type': 'field', 'field': 'requirementDesc', 'label': '需求说明'},
                    ],
                },
                'items': {
                    'field': 'items',
                    'repeatHeader': True,
                    'rowHeight': 7,
                    'rowsPerPage': 0,
                    'fillBlankRows': False,
                    'emptyWhenNoData': True,
                    'columns': [
                        {'header': '行号', 'field': 'lineNo', 'width': '44px', 'align': 'center'},
                        {'header': '商品编码', 'field': 'productCode', 'width': '90px'},
                        {'header': '商品名称', 'field': 'productName', 'width': 'auto'},
                        {'header': '规格', 'field': 'specification', 'width': '80px'},
                        {'header': '单位', 'field': 'unit', 'width': '48px', 'align': 'center'},
                        {'header': '数量', 'field': 'quantity', 'width': '60px',
                         'align': 'right', 'agg': 'sum', 'digits': 2},
                        {'header': '参考单价', 'field': 'unitPrice', 'width': '70px',
                         'align': 'right', 'digits': 2},
                        {'header': '金额', 'field': 'amount', 'width': '80px',
                         'align': 'right', 'agg': 'sum', 'digits': 2},
                        {'header': '备注', 'field': 'remark', 'width': '90px'},
                    ],
                },
                'summary': {
                    'columns': 12,
                    'items': [
                        {'span': 3, 'type': 'field', 'field': 'totalQuantity', 'label': '数量合计',
                         'formatConfig': num},
                        {'span': 3, 'type': 'field', 'field': 'totalAmount', 'label': '金额合计',
                         'formatConfig': num},
                        {'span': 6, 'type': 'field', 'field': 'budget', 'label': '预算金额（大写）',
                         'formatConfig': {'type': 'rmbUpper'}},
                    ],
                },
                'pageFooter': {
                    'repeat': True,
                    'position': 'bottom',
                    'items': [
                        {'type': 'label',
                         'content': '制单：____________    审核：____________    供应商报价确认：____________',
                         'style': {'fontSize': '12px', 'textAlign': 'left'}},
                        {'type': 'pageNumber', 'format': '第{0}页 / 共{1}页',
                         'style': {'fontSize': '11px'}},
                    ],
                },
            },
        },
        'scene': 'DOC',
        'templateMode': 'PAGE',
        'paperSize': 'A4',
        'paperWidth': 210,
        'paperHeight': 297,
        'marginTop': 10,
        'marginBottom': 10,
        'marginLeft': 10,
        'marginRight': 10,
    }


# ── 6 个标签场景 ────────────────────────────────────────────────────────
def label_specs():
    return [
        label_spec(
            'label-barcode-1', '商品条码（标签）', 'md:barcode', 'BARCODE', 40, 30,
            [
                field(1, 1, 38, 4.5, 'productName', fontSize=10, fontWeight='bold', textAlign='center'),
                field(1, 5.5, 20, 4, 'spec', fontSize=8),
                field(21, 5.5, 18, 4, 'unitName', fontSize=8, textAlign='center'),
                barcode(2, 10, 36, 11, 'barcode'),
                field(2, 21.5, 36, 3.5, 'barcode', fontSize=8, textAlign='center'),
                text(2, 25.5, 8, 3.5, '售价', fontSize=8),
                field(10, 25.5, 28, 3.5, 'retailPrice', fontSize=9,
                      format={'type': 'number', 'decimals': 2, 'thousands': False}),
            ],
        ),
        label_spec(
            'label-batch-1', '批次条码（标签）', 'erp:batch', 'BATCH_BARCODE', 50, 30,
            [
                field(1, 1, 48, 4.5, 'batchNo', fontSize=11, fontWeight='bold', textAlign='center'),
                field(1, 6, 30, 4, 'productName', fontSize=8, textAlign='center'),
                field(31, 6, 18, 4, 'spec', fontSize=7, textAlign='right'),
                text(1, 10.5, 8, 3.5, '生产', fontSize=7),
                field(9, 10.5, 14, 3.5, 'productionDate', fontSize=7),
                text(25, 10.5, 8, 3.5, '到期', fontSize=7),
                field(33, 10.5, 16, 3.5, 'expiryDate', fontSize=7),
                barcode(5, 15, 40, 10, 'batchNo'),
                field(1, 25.5, 48, 3.5, 'batchNo', fontSize=8, textAlign='center'),
            ],
        ),
        label_spec(
            'label-logistics-1', '物流面单（标签）', 'erp-shipment', 'LOGISTICS', 100, 150,
            [
                text(5, 3, 90, 6, '物流面单', fontSize=14, fontWeight='bold', textAlign='center'),
                field(5, 12, 45, 6, 'receiverName', fontSize=12, fontWeight='bold'),
                field(52, 12, 43, 6, 'receiverPhone', fontSize=11),
                text(5, 20, 16, 4, '收货地址', fontSize=9),
                field(21, 20, 74, 14, 'shippingAddress', fontSize=10),
                text(5, 37, 16, 4, '订单号', fontSize=9),
                field(21, 37, 74, 4, 'orderNo', fontSize=9),
                text(5, 43, 16, 4, '发货单号', fontSize=9),
                field(21, 43, 74, 4, 'shipmentNo', fontSize=9),
                text(5, 49, 16, 4, '物流公司', fontSize=9),
                field(21, 49, 74, 4, 'logisticsCompany', fontSize=9),
                barcode(10, 57, 80, 22, 'trackingNo'),
                field(10, 80, 80, 4, 'trackingNo', fontSize=10, textAlign='center'),
                qrcode(5, 92, 22, 22, 'trackingNo'),
                text(32, 95, 63, 5, '收件人签收：________________', fontSize=10),
                text(32, 105, 63, 5, '签收日期：__________________', fontSize=10),
                text(5, 132, 90, 5, '备注：____________________', fontSize=9),
            ],
        ),
        label_spec(
            'label-box-1', '箱号（标签）', 'erp-shipment', 'BOX', 100, 100,
            [
                text(5, 3, 90, 6, '箱号标签', fontSize=14, fontWeight='bold', textAlign='center'),
                text(5, 12, 15, 5, '客户', fontSize=10),
                field(20, 12, 75, 5, 'customerName', fontSize=10),
                text(5, 19, 15, 5, '送货地址', fontSize=10),
                field(20, 19, 75, 12, 'shippingAddress', fontSize=10),
                text(5, 33, 15, 6, '箱号', fontSize=10),
                field(20, 33, 50, 6, 'boxNo', fontSize=14, fontWeight='bold'),
                text(5, 43, 15, 5, '品名', fontSize=10),
                field(20, 43, 75, 5, 'productName', fontSize=10),
                text(5, 50, 15, 5, '数量', fontSize=10),
                field(20, 50, 30, 5, 'quantity', fontSize=10),
                barcode(10, 60, 80, 20, 'boxNo'),
                field(5, 82, 90, 4, 'boxNo', fontSize=10, textAlign='center'),
            ],
        ),
        label_spec(
            'label-combo-1', '套餐条码（标签）', 'mall-product-combo', 'COMBO_BARCODE', 60, 40,
            [
                field(2, 2, 56, 6, 'kitName', fontSize=11, fontWeight='bold', textAlign='center'),
                field(2, 9, 56, 4, 'kitCode', fontSize=8, textAlign='center'),
                field(2, 14, 56, 4, 'kitPrice', fontSize=9, textAlign='center',
                      format={'type': 'number', 'decimals': 2, 'thousands': False}),
                barcode(3, 20, 54, 12, 'barcode'),
                field(2, 33, 56, 4, 'barcode', fontSize=8, textAlign='center'),
            ],
        ),
        label_spec(
            'label-location-1', '货位码（标签）', 'md:location', 'LOCATION_BARCODE', 50, 30,
            [
                text(2, 2, 10, 4, '仓库', fontSize=8),
                field(12, 2, 36, 4, 'warehouseName', fontSize=9),
                field(2, 8, 31, 6, 'locationCode', fontSize=14, fontWeight='bold', textAlign='center'),
                qrcode(35, 7, 13, 13, 'locationCode'),
                barcode(2, 15, 32, 10, 'locationCode'),
                field(2, 25.5, 46, 3.5, 'locationCode', fontSize=8, textAlign='center'),
            ],
        ),
    ]


# ── 导出 ────────────────────────────────────────────────────────────────
PLACEHOLDER_RE = re.compile(r'^\{\{\s*([A-Za-z0-9_]+)\s*\}\}$')


def normalize_placeholders(template_json):
    """把页眉里写死成文本的 `{{companyName}}` 改成字段组件。

    这 11 套历史模板（合同/收付款/凭证/固定资产/费用）把占位符当正文印，
    数据一到就会在纸上打出 `{{companyName}}`。改为 type=field 后，有值打印公司名，
    无值留空，符合「模板里不允许出现未替换占位文本」的验收项。
    """
    sections = (template_json or {}).get('sections') or {}
    for section in sections.values():
        if not isinstance(section, dict):
            continue
        for item in section.get('items') or []:
            if not isinstance(item, dict) or item.get('type') != 'label':
                continue
            match = PLACEHOLDER_RE.match(str(item.get('content') or '').strip())
            if match:
                item['type'] = 'field'
                item['field'] = match.group(1)
                item.pop('content', None)
    return template_json


def doc_spec_from_row(row, override_json=None):
    template_id, page_code, name, tpl, paper_size, pw, ph, mt, mb, ml, mr = row
    tpl = normalize_placeholders(override_json if override_json is not None else tpl)
    return {
        'specId': f'db-{template_id}',
        'name': name,
        'businessType': '',
        'docTitle': '',
        'docNoField': '',
        'pageCodes': [page_code],
        'fields': [],
        'columns': [],
        'tableDataSource': None,
        'listColumns': [],
        'totalFields': [],
        'templateJson': tpl,
        'scene': 'DOC',
        'templateMode': 'PAGE',
        'paperSize': paper_size,
        'paperWidth': float(pw) if pw is not None else None,
        'paperHeight': float(ph) if ph is not None else None,
        'marginTop': float(mt) if mt is not None else None,
        'marginBottom': float(mb) if mb is not None else None,
        'marginLeft': float(ml) if ml is not None else None,
        'marginRight': float(mr) if mr is not None else None,
    }


def load_system_rows(cur):
    cur.execute(
        """
        SELECT template_id, page_code, template_name, template_json, paper_size,
               paper_width, paper_height, margin_top, margin_bottom, margin_left, margin_right
        FROM sys_print_template
        WHERE tenant_id = %s AND deleted = 0 AND (template_json ? 'sections')
        ORDER BY page_code, template_id
        """,
        (SYSTEM_TENANT,),
    )
    return cur.fetchall()


def load_rich_sale_template(cur):
    """业务租户正在使用的销售订单富字段模板（与旧目录 sale_order_1 完全一致）。"""
    cur.execute(
        "SELECT template_json FROM sys_print_template "
        "WHERE tenant_id = 2104228493089542145 AND page_code = 'sale' AND deleted = 0 LIMIT 1"
    )
    row = cur.fetchone()
    if not row:
        raise SystemExit('未找到业务租户的销售订单模板，无法校验 sale 正文')
    return row[0]


def main():
    apply = '--apply' in sys.argv
    conn = psycopg2.connect(**DB)
    cur = conn.cursor()

    rows = load_system_rows(cur)
    print(f'系统租户标准 v2 行数: {len(rows)}')

    rich_sale = load_rich_sale_template(cur)
    specs = []
    for row in rows:
        template_id, page_code, name = row[0], row[1], row[2]
        if page_code == 'purchase-inquiry':
            # 本脚本显式补充的规格，重复执行时不能从库里再导出一份
            continue
        if page_code == 'sale' and name == '销售订单（标准 v2）':
            # 系统租户这一套内容较旧；内置目录以业务租户的富字段版本为准
            spec = doc_spec_from_row(row, override_json=rich_sale)
            spec['name'] = '销售订单（标准 v2）'
            specs.append(spec)
        else:
            specs.append(doc_spec_from_row(row))

    page_codes = {code for spec in specs for code in spec['pageCodes']}
    print(f'导出 pageCode 数: {len(page_codes)}')

    # 明细 / 结果集分类归档（结果集：items.field = rows）
    detail = [s for s in specs if s['templateJson']['sections'].get('items', {}).get('field') != 'rows']
    result_set = [s for s in specs if s['templateJson']['sections'].get('items', {}).get('field') == 'rows']
    print(f'明细模板: {len(detail)}，结果集模板: {len(result_set)}')

    specs.append(purchase_inquiry_spec())
    specs.extend(label_specs())

    catalog = {
        'version': 2,
        'description': (
            '平台内置打印模板目录（2026-11-19 Wave 0）：系统租户 179 套标准 v2 模板 + '
            '采购询价单 + 6 个标签场景。旧 50 套历史路由规格已下线。'
        ),
        'scene': CATALOG_SCENE,
        'specs': specs,
    }

    final_pages = {code for spec in specs for code in spec['pageCodes']}
    label_count = sum(1 for spec in specs if spec['templateMode'] == 'LABEL')
    print(f'最终规格: {len(specs)}，pageCode: {len(final_pages)}，标签: {label_count}')
    for required in ('erp-shipment', 'erp:batch', 'purchase-inquiry'):
        assert required in final_pages, f'缺失编码: {required}'
    assert label_count == 6, '标签场景必须是 6 套'

    if not apply:
        print('dry-run：未写文件。加 --apply 写入。')
        return

    ARCHIVE_DIR.mkdir(parents=True, exist_ok=True)
    for name, data in (('export-detail.json', detail), ('export-result-set.json', result_set)):
        with io.open(ARCHIVE_DIR / name, 'w', encoding='utf-8') as f:
            json.dump(data, f, ensure_ascii=False, indent=1)
    with io.open(CATALOG, 'w', encoding='utf-8') as f:
        json.dump(catalog, f, ensure_ascii=False, indent=1)
    print(f'已写入: {CATALOG}')
    print(f'已归档: {ARCHIVE_DIR}/export-detail.json, export-result-set.json')


if __name__ == '__main__':
    main()
