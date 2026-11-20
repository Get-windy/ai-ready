# -*- coding: utf-8 -*-
"""
补齐 6.1 的 15 个打印入口：新增 10 个 pageCode 的模板并下发。

入口与最终编码：
  erp/partner        -> erp-partner              卡片：往来单位信息
  erp/serial (列表)  -> erp-serial               结果集：序列号清单
  erp/serial (详情)  -> erp-serial               同上（一行数据）
  erp/stock          -> erp-stock                卡片：库存明细
  finance/deposit    -> finance-advance-receipt / finance-advance-payment（复用 Wave 2 模板）
  finance/offset     -> finance-offset           结果集：往来冲销
  finance/receivable -> finance-receivable       结果集：应收明细
  finance/payable    -> finance-payable          结果集：应付明细
  finance/write-off  -> finance-receipt / finance-payment（复用 Wave 1 模板）
  fixed-asset 首页   -> fixed-asset-overview     卡片：资产总览
  fixed-asset 分类   -> fixed-asset-category     结果集：资产分类
  fixed-asset 折旧   -> fixed-asset-depreciation 结果集：折旧记录
  fixed-asset 报表   -> fixed-asset-report       卡片：折旧汇总
  order-center       -> purchase / sale          复用订单模板（按 orderType）
  purchase/inbound   -> purchase-inbound         已有后端装配器

用法：
  python tools/print-61-entries.py            # dry-run
  python tools/print-61-entries.py --apply    # 写系统租户 → 重建目录 → 补业务租户
"""
import importlib.util
import io
import json
import subprocess
import sys
from pathlib import Path

import psycopg2

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / 'backend/erp/erp-printing/src/main/resources/print/builtin-templates.json'
SYSTEM_TENANT = 1
BUSINESS_TENANT = 2104228493089542145
DB = dict(host='localhost', dbname='devdb', user='devuser', password='devuser123')

_spec = importlib.util.spec_from_file_location('wave1', ROOT / 'tools/print-wave1-rebuild.py')
_wave1 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_wave1)
build = _wave1.build

LIST_TEMPLATE = {
    'margin': {'top': 10, 'left': 10, 'right': 10, 'bottom': 12},
    'version': 2,
    'sections': {
        'items': {
            'field': 'rows',
            'columns': [{'field': 'placeholder', 'width': 'auto', 'header': '数据'}],
            'rowHeight': 7,
            'columnsFrom': 'columns',
            'rowsPerPage': 0,
            'repeatHeader': True,
            'fillBlankRows': False,
            'emptyWhenNoData': True,
            'showTotal': True,
            'totalLabel': '合计',
        },
        'pageFooter': {
            'items': [
                {'type': 'field', 'field': 'totalText',
                 'style': {'fontSize': '10px', 'textAlign': 'left'}},
                {'type': 'pageNumber', 'style': {'fontSize': '10px', 'textAlign': 'right'},
                 'format': '第{0}页 / 共{1}页'},
            ],
            'repeat': True,
            'position': 'bottom',
        },
        'pageHeader': {
            'items': [
                {'type': 'field', 'field': 'title',
                 'style': {'fontSize': '16px', 'textAlign': 'center',
                           'fontWeight': 'bold', 'lineHeight': '24px'}},
                {'type': 'field', 'field': 'printTime',
                 'style': {'color': '#666', 'fontSize': '10px', 'textAlign': 'right'}},
            ],
            'height': 16,
            'repeat': True,
        },
    },
    'pageWidth': 210,
    'paperSize': 'A4',
    'freeLayout': False,
    'pageHeight': 297,
}

CARDS = {
    'erp-partner': dict(
        name='往来单位信息（标准 v2）',
        title='往来单位信息',
        header=[
            (4, 'partnerCode', '单位编码'), (4, 'partnerName', '单位名称'),
            (4, 'categoryName', '单位分类'),
            (4, 'gradeName', '单位等级'), (4, 'contactPerson', '联系人'),
            (4, 'contactPhone', '联系电话'),
            (4, 'contactEmail', '电子邮箱'), (4, 'settleType', '结算方式'),
            (4, 'creditLimit', '信用额度', 'num'),
            (4, 'currentBalance', '当前余额', 'num'),
            (4, 'unifiedSocialCode', '统一社会信用代码'),
            (4, 'taxId', '税号'),
            (4, 'legalPerson', '法人代表'),
            (4, 'province', '省份'),
            (4, 'city', '城市'), (4, 'district', '区县'),
            (12, 'detailAddress', '详细地址'), (12, 'remark', '备注'),
        ],
        summary=[
            (4, 'creditLimit', '信用额度', 'num'),
            (4, 'currentBalance', '当前余额', 'num'),
            (4, 'gradeName', '单位等级'),
        ],
        signs='制单：____________    审核：____________    单位确认：____________',
    ),
    'erp-stock': dict(
        name='库存明细卡（标准 v2）',
        title='库存明细卡',
        header=[
            (4, 'productCode', '商品编码'), (4, 'productName', '商品名称'),
            (8, 'specification', '规格'),
            (4, 'unit', '单位'), (4, 'warehouseName', '仓库'),
            (4, 'quantity', '当前库存', 'num'),
            (4, 'minStock', '安全库存', 'num'),
            (4, 'maxStock', '最高库存', 'num'),
            (4, 'lastInboundDate', '最近入库', 'date'),
            (4, 'lastOutboundDate', '最近出库', 'date'),
            (8, 'barcode', '条码'), (8, 'location', '货位'),
        ],
        summary=[
            (4, 'quantity', '当前库存', 'num'),
            (4, 'minStock', '安全库存', 'num'),
            (4, 'maxStock', '最高库存', 'num'),
        ],
        signs='仓管：____________    复核：____________    日期：________',
    ),
    'fixed-asset-overview': dict(
        name='资产总览（标准 v2）',
        title='固定资产总览',
        header=[
            (4, 'assetCount', '资产总数'),
            (4, 'purchaseCount', '购置单数'),
            (4, 'depreciationCount', '折旧记录数'),
            (4, 'disposalCount', '处置单数'),
            (4, 'inventoryCount', '盘点单数'),
            (4, 'lastUpdateTime', '数据更新时间'),
        ],
        summary=[
            (4, 'assetCount', '资产总数'),
            (4, 'purchaseCount', '购置单数'),
            (4, 'depreciationCount', '折旧记录数'),
        ],
        signs='制表：____________    审核：____________    日期：________',
    ),
    'fixed-asset-report': dict(
        name='资产报表（标准 v2）',
        title='固定资产折旧汇总',
        header=[
            (4, 'assetCount', '资产数量'),
            (4, 'totalOriginalValue', '资产原值', 'num'),
            (4, 'totalAccumulatedDepreciation', '累计折旧', 'num'),
            (4, 'totalNetValue', '资产净值', 'num'),
        ],
        summary=[
            (4, 'totalOriginalValue', '资产原值', 'num'),
            (4, 'totalAccumulatedDepreciation', '累计折旧', 'num'),
            (4, 'totalNetValue', '资产净值', 'num'),
            (12, 'totalOriginalValue', '资产原值大写', 'rmb'),
        ],
        signs='制表：____________    审核：____________    日期：________',
    ),
}

LISTS = {
    'erp-serial': '序列号清单（标准 v2）',
    'finance-receivable': '结果集模板（标准·v2）',
    'finance-payable': '结果集模板（标准·v2）',
    'finance-offset': '结果集模板（标准·v2）',
    'fixed-asset-category': '结果集模板（标准·v2）',
    'fixed-asset-depreciation': '结果集模板（标准·v2）',
}


def upsert(cur, page, name, template_json, is_list):
    cur.execute(
        "SELECT template_id FROM sys_print_template WHERE tenant_id=%s AND page_code=%s "
        "AND scene='DOC' AND template_name=%s AND deleted=0",
        (SYSTEM_TENANT, page, name),
    )
    row = cur.fetchone()
    payload = json.dumps(template_json, ensure_ascii=False)
    if row:
        cur.execute(
            "UPDATE sys_print_template SET template_json=%s::jsonb, paper_size='A4', "
            "paper_width=210, paper_height=297, margin_top=10, margin_bottom=10, "
            "margin_left=10, margin_right=10, status='PUBLISHED', updated_at=NOW(), "
            "version=version+1 WHERE template_id=%s",
            (payload, row[0]),
        )
        return 'UPDATED'
    cur.execute(
        """
        INSERT INTO sys_print_template (
          tenant_id, page_code, scene, template_mode, template_name, template_json,
          paper_size, paper_width, paper_height, margin_top, margin_bottom, margin_left, margin_right,
          status, is_default, version, created_by, created_at, updated_at, deleted
        ) VALUES (%s,%s,'DOC','PAGE',%s,%s::jsonb,'A4',210,297,10,10,10,10,
                  'PUBLISHED',TRUE,1,NULL,NOW(),NOW(),0)
        RETURNING template_id
        """,
        (SYSTEM_TENANT, page, name, payload),
    )
    return 'INSERTED'


def main():
    apply = '--apply' in sys.argv
    print(f'6.1 新增卡片 {len(CARDS)} 个、结果集 {len(LISTS)} 个')
    for page, cfg in CARDS.items():
        print(f'  卡片 {page:26s} {cfg["name"]}')
    for page, name in LISTS.items():
        print(f'  结果集 {page:26s} {name}')

    if not apply:
        print('dry-run：未写库。加 --apply 执行。')
        return

    conn = psycopg2.connect(**DB)
    cur = conn.cursor()
    for page, cfg in CARDS.items():
        print('card', page, upsert(cur, page, cfg['name'], build(cfg), False))
    for page, name in LISTS.items():
        print('list', page, upsert(cur, page, name, LIST_TEMPLATE, True))
    conn.commit()

    subprocess.run([sys.executable, str(ROOT / 'tools/print-wave0-build-catalog.py'), '--apply'],
                   check=True, cwd=str(ROOT))
    subprocess.run([sys.executable, str(ROOT / 'tools/print-wave0-seed.py'), str(BUSINESS_TENANT), '--apply'],
                   check=True, cwd=str(ROOT))
    print('目录重建 + 业务租户补种完成')


if __name__ == '__main__':
    main()
