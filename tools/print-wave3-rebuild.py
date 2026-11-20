# -*- coding: utf-8 -*-
"""
Wave 3：重建 P2 明细单据模板（5 套）。

用法：
  python tools/print-wave3-rebuild.py            # dry-run
  python tools/print-wave3-rebuild.py --apply    # 写系统租户 → 重建目录 → 同步业务租户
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

TPL = {}

TPL['stock-bom'] = dict(
    title='生产模板（BOM）',
    header=[
        (4, 'bomNo', 'BOM 编号'), (4, 'bomName', 'BOM 名称'),
        (4, 'bomType', 'BOM 类型'),
        (4, 'productCode', '成品编码'), (4, 'productName', '成品名称'),
        (4, 'productSpec', '成品规格'),
        (4, 'productUnit', '单位'), (4, 'outputQuantity', '产出数量', 'num'),
        (4, 'totalCost', '总成本', 'num'),
        (4, 'effectiveDate', '生效日期', 'date'), (4, 'expireDate', '失效日期', 'date'),
        (4, 'status', '状态'),
        (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('物料编码', 'productCode', '84px'),
        ('物料名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('用量', 'quantity', '52px', 'right', 'sum', 2),
        ('成本价', 'unitCost', '60px', 'right', None, 2),
        ('成本', 'cost', '72px', 'right', 'sum', 2),
        ('损耗率', 'wastageRate', '54px', 'right'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (4, 'outputQuantity', '产出数量', 'num'),
        (4, 'totalCost', '总成本', 'num'),
        (4, 'status', '状态'),
        (12, 'totalCost', '成本大写', 'rmb'),
    ],
    signs='编制：____________    审核：____________    审批：____________',
)

TPL['dms-route-list'] = dict(
    title='配送路线单',
    header=[
        (4, 'routeCode', '路线编码'), (4, 'routeName', '路线名称'),
        (4, 'routeType', '路线类型'),
        (4, 'deliveryPersonName', '配送员'), (4, 'vehicleNo', '车辆'),
        (4, 'planDate', '计划日期', 'date'),
        (4, 'totalPoints', '站点数'), (4, 'completedPoints', '已完成'),
        (4, 'totalDistance', '总距离', 'num'),
        (4, 'totalDuration', '总时长', 'num'),
        (12, 'startPoint', '起点'), (12, 'endPoint', '终点'),
        (12, 'remark', '备注'),
    ],
    columns=[
        ('序号', 'lineNo', '40px', 'center'),
        ('订单号', 'orderNo', '90px'),
        ('客户', 'customerName', 'auto'),
        ('电话', 'customerPhone', '86px'),
        ('地址', 'address', 'auto'),
        ('距离', 'distanceFromPrev', '56px', 'right', None, 2),
        ('预计到达', 'etaTime', '90px'),
        ('签收人', 'signee', '70px'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalPoints', '站点数'),
        (3, 'completedPoints', '已完成'),
        (3, 'totalDistance', '总距离', 'num'),
        (3, 'totalDuration', '总时长', 'num'),
    ],
    signs='调度：____________    司机：____________    日期：________',
)

TPL['quality-standard'] = dict(
    title='质量标准',
    header=[
        (4, 'standardCode', '标准编号'), (4, 'standardName', '标准名称'),
        (4, 'inspectionType', '检验类型'),
        (4, 'sampleRate', '抽样比例'),
        (4, 'passThreshold', '合格阈值'),
        (4, 'status', '状态'),
        (12, 'description', '标准说明'),
        (12, 'inspectionItems', '检验项目'),
    ],
    summary=[
        (4, 'sampleRate', '抽样比例'),
        (4, 'passThreshold', '合格阈值'),
        (4, 'status', '状态'),
    ],
    signs='编制：____________    审核：____________    批准：____________',
)

TPL['fixed-asset-inventory'] = dict(
    title='资产盘点单',
    header=[
        (4, 'inventoryNo', '盘点单号'), (4, 'inventoryDate', '盘点日期', 'date'),
        (4, 'status', '单据状态'),
        (4, 'assetCode', '资产编码'), (4, 'assetName', '资产名称'),
        (4, 'departmentName', '使用部门'),
        (4, 'expectedLocation', '账面地点'), (4, 'actualLocation', '实盘地点'),
        (4, 'expectedStatus', '账面状态'), (4, 'actualStatus', '实盘状态'),
        (4, 'expectedCustodian', '账面使用人'), (4, 'actualCustodian', '实盘使用人'),
        (4, 'checkResult', '盘点结果'),
        (12, 'remark', '备注'),
    ],
    summary=[
        (4, 'checkResult', '盘点结果'),
        (4, 'status', '单据状态'),
        (4, 'inventoryDate', '盘点日期', 'date'),
    ],
    signs='盘点人：____________    复核：____________    使用人：____________',
)

TPL['fixed-asset-purchase'] = dict(
    title='资产购置单',
    header=[
        (4, 'purchaseNo', '购置单号'), (4, 'applyDate', '申请日期', 'date'),
        (4, 'status', '单据状态'),
        (4, 'title', '购置主题'), (4, 'applicantName', '申请人'),
        (4, 'departmentName', '申请部门'),
        (4, 'assetName', '资产名称'), (4, 'categoryName', '资产类别'),
        (4, 'specification', '规格型号'),
        (4, 'supplierName', '供应商'),
        (4, 'quantity', '数量', 'num'),
        (4, 'estimatedAmount', '预计金额', 'num'),
        (4, 'actualAmount', '实际金额', 'num'),
        (4, 'expectedDeliveryDate', '预计到货', 'date'),
        (4, 'actualDeliveryDate', '实际到货', 'date'),
        (12, 'purchaseReason', '购置理由'),
        (12, 'approvalComment', '审批意见'), (12, 'remark', '备注'),
    ],
    summary=[
        (3, 'quantity', '数量', 'num'),
        (3, 'estimatedAmount', '预计金额', 'num'),
        (3, 'actualAmount', '实际金额', 'num'),
        (3, 'status', '单据状态'),
        (12, 'actualAmount', '实际金额大写', 'rmb'),
    ],
    signs='申请人：____________    部门负责人：____________    审批：____________',
)


def load_catalog():
    with io.open(CATALOG, encoding='utf-8') as f:
        return json.load(f)


def specs_by_page(catalog):
    result = {}
    root = (catalog.get('scene') or 'DOC').upper()
    for spec in catalog['specs']:
        scene = (spec.get('scene') or root).upper()
        if scene != 'DOC' or len(spec.get('pageCodes') or []) != 1:
            continue
        result[spec['pageCodes'][0]] = spec
    return result


def update_rows(cur, tenant_id, page, name, template_json):
    cur.execute(
        """
        UPDATE sys_print_template
           SET template_json = %s::jsonb, paper_size = 'A4', paper_width = 210,
               paper_height = 297, margin_top = 10, margin_bottom = 10,
               margin_left = 10, margin_right = 10,
               updated_at = NOW(), version = version + 1
         WHERE tenant_id = %s AND page_code = %s AND scene = 'DOC'
           AND template_name = %s AND deleted = 0
        """,
        (json.dumps(template_json, ensure_ascii=False), tenant_id, page, name),
    )
    return cur.rowcount


def main():
    apply = '--apply' in sys.argv
    catalog = load_catalog()
    specs = specs_by_page(catalog)
    print(f'Wave 3 模板 {len(TPL)} 套，目录命中 {sum(1 for p in TPL if p in specs)} 套')
    for page, cfg in TPL.items():
        spec = specs.get(page)
        tpl = build(cfg)
        cols = len(tpl['sections'].get('items', {}).get('columns') or [])
        print(f'  {page:26s} 名称={spec["name"] if spec else "MISSING":24s} 明细列={cols:2d}')

    if not apply:
        print('dry-run：未写库。加 --apply 执行。')
        return

    conn = psycopg2.connect(**DB)
    cur = conn.cursor()
    for page, cfg in TPL.items():
        name = specs[page]['name']
        rows = update_rows(cur, SYSTEM_TENANT, page, name, build(cfg))
        if rows != 1:
            raise SystemExit(f'系统租户更新行数异常: {page} / {name} -> {rows}')
    conn.commit()

    subprocess.run([sys.executable, str(ROOT / 'tools/print-wave0-build-catalog.py'), '--apply'],
                   check=True, cwd=str(ROOT))

    catalog = load_catalog()
    specs = specs_by_page(catalog)
    for page in TPL:
        name = specs[page]['name']
        rows = update_rows(cur, BUSINESS_TENANT, page, name, specs[page]['templateJson'])
        if rows != 1:
            raise SystemExit(f'业务租户更新行数异常: {page} / {name} -> {rows}')
    conn.commit()
    print(f'Wave 3：系统租户与业务租户各更新 {len(TPL)} 套')


if __name__ == '__main__':
    main()
