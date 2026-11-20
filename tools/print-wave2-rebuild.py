# -*- coding: utf-8 -*-
"""
Wave 2：重建 P1 明细单据模板（26 套，purchase-inquiry 已在 Wave 0 完成）。

口径同 Wave 1：五段骨架、A4 明细 ≤10 列、字段名取装配器真实输出、金额两位小数 + 大写。
模板名保持不变，只覆盖正文与纸型。

用法：
  python tools/print-wave2-rebuild.py            # dry-run
  python tools/print-wave2-rebuild.py --apply    # 写系统租户 → 重建目录 → 同步业务租户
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

# ── 销售 / 采购 ─────────────────────────────────────────────────────────
TPL['sale-pre-order'] = dict(
    title='预订货单',
    header=[
        (4, 'orderNo', '预订单号'), (4, 'orderDate', '单据日期', 'date'),
        (4, 'depositDeadline', '订金截止', 'date'),
        (4, 'customerCode', '客户编码'), (4, 'customerName', '客户名称'),
        (4, 'customerLevel', '客户等级'),
        (4, 'receiverName', '收货人'), (4, 'receiverPhone', '收货电话'),
        (4, 'warehouseName', '提货仓库'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'region', '区域'),
        (12, 'shippingAddress', '收货地址'), (12, 'customerRemark', '客户备注'),
        (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'specification', '68px'),
        ('单位', 'unit', '40px', 'center'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
        ('已订', 'orderedQuantity', '52px', 'right', 'sum', 2),
        ('未订', 'unOrderedQuantity', '52px', 'right', 'sum', 2),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'totalAmount', '订单金额', 'num'),
        (2, 'depositAmount', '订金金额', 'num'),
        (2, 'receivedDeposit', '已收订金', 'num'),
        (2, 'unreceivedDeposit', '未收订金', 'num'),
        (2, 'depositBalance', '订金余额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='客户签收：____________    经手人：____________    审核：____________',
)

TPL['sale-retail'] = dict(
    title='零售单',
    header=[
        (4, 'retailNo', '零售单号'), (4, 'orderDate', '销售日期', 'date'),
        (4, 'settlementMethod', '结算方式'),
        (4, 'customerCode', '客户编码'), (4, 'customerName', '客户名称'),
        (4, 'customerLevel', '客户等级'),
        (4, 'warehouseName', '门店/仓库'), (4, 'cashierName', '收银员'),
        (4, 'handlerName', '经手人'),
        (4, 'memberCardNo', '会员卡号'), (4, 'memberName', '会员名称'),
        (4, 'paymentMethod', '支付方式'),
        (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'specification', '66px'),
        ('单位', 'unit', '40px', 'center'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'lineAmount', '72px', 'right', 'sum', 2),
        ('折扣', 'discountedAmount', '60px', 'right', None, 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'amount', '商品金额', 'num'),
        (2, 'totalDiscount', '优惠合计', 'num'),
        (2, 'payableAmount', '应付金额', 'num'),
        (2, 'totalReceived', '实收金额', 'num'),
        (2, 'changeAmount', '找零', 'num'),
        (12, 'payableAmount', '金额大写', 'rmb'),
    ],
    note='退换说明：商品未拆封且不影响二次销售，凭本小票 7 日内办理退换。',
    signs='收银员：____________    客户签收：____________',
)

TPL['purchase-exchange'] = dict(
    title='采购换货单',
    header=[
        (4, 'exchangeNo', '换货单号'), (4, 'exchangeDate', '换货日期', 'date'),
        (4, 'exchangeType', '换货类型'),
        (4, 'supplierCode', '供应商编码'), (4, 'supplierName', '供应商'),
        (4, 'contactName', '联系人'),
        (4, 'contactPhone', '联系电话'), (4, 'outWarehouseName', '换出仓库'),
        (4, 'inWarehouseName', '换入仓库'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'originalOrderNo', '原单号'),
        (4, 'paymentDeadline', '付款期限', 'date'),
        (12, 'contactAddress', '供应商地址'), (12, 'exchangeReason', '换货原因'),
        (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('换向', 'warehouseTypeName', '48px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'specification', '70px'),
        ('单位', 'unit', '40px', 'center'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'outQuantityTotal', '换出数量', 'num'),
        (2, 'inQuantityTotal', '换入数量', 'num'),
        (2, 'totalAmount', '金额合计', 'num'),
        (2, 'prevDebt', '此前欠款', 'num'),
        (2, 'debtBalance', '欠款余额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='供应商签收：____________    仓管：____________    审核：____________',
)

TPL['purchase-receive'] = dict(
    title='采购收货单',
    header=[
        (4, 'orderNo', '采购单号'), (4, 'orderDate', '单据日期', 'date'),
        (4, 'purchaseType', '采购类型'),
        (4, 'supplierName', '供应商'), (4, 'supplierCode', '供应商编码'),
        (4, 'warehouseName', '收货仓库'),
        (4, 'purchaserName', '采购员'), (4, 'contactName', '联系人'),
        (4, 'contactPhone', '联系电话'),
        (4, 'expectedReceiveTime', '到货时限', 'date'),
        (4, 'sourceBillNo', '源单编号'),
        (12, 'contactAddress', '供应商地址'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'specification', '70px'),
        ('单位', 'unit', '40px', 'center'),
        ('订货数量', 'quantity', '58px', 'right', 'sum', 2),
        ('已收数量', 'receivedQuantityDetail', '58px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalQuantity', '订货数量', 'num'),
        (3, 'totalReceivedQuantity', '已收数量', 'num'),
        (3, 'billAmount', '金额合计', 'num'),
        (3, 'receivedAmount', '已收金额', 'num'),
        (12, 'billAmount', '金额大写', 'rmb'),
    ],
    signs='收货人：____________    仓管：____________    供应商：____________',
)

TPL['ship-query'] = dict(
    title='销售出库单（发货联）',
    header=[
        (4, 'outboundNo', '出库单号'), (4, 'outboundDate', '出库日期', 'date'),
        (4, 'orderNo', '关联订单'),
        (4, 'customerName', '客户名称'), (4, 'receiverName', '收货人'),
        (4, 'receiverPhone', '收货电话'),
        (4, 'deliveryMethod', '配送方式'), (4, 'logisticsCompany', '物流公司'),
        (4, 'trackingNumber', '运单号'),
        (4, 'deliveryDriver', '司机'), (4, 'warehouseName', '出库仓库'),
        (12, 'shippingAddress', '收货地址'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '88px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'specification', '72px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('出库数量', 'outboundQuantity', '60px', 'right', 'sum', 2),
        ('关联订单', 'orderNo', '96px'),
        ('批次', 'batchNo', '74px'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (4, 'totalQuantity', '出库数量合计', 'num'),
        (4, 'boxCount', '箱数'),
        (4, 'totalWeight', '总重量', 'num'),
    ],
    note='本联用于发货交接，不含价格；结算以销售出库单财务联为准。',
    signs='发货人：____________    司机：____________    客户签收：____________',
)

TPL['dispatch-query'] = dict(
    title='配送任务单（调度联）',
    header=[
        (4, 'taskNo', '任务号'), (4, 'orderNo', '关联订单'),
        (4, 'deliveryDate', '配送日期', 'date'),
        (4, 'customerName', '客户'), (4, 'customerPhone', '客户电话'),
        (4, 'routeArea', '配送线路'),
        (4, 'riderName', '配送员'), (4, 'riderPhone', '配送员电话'),
        (4, 'vehicleName', '车辆'),
        (4, 'dispatchType', '配送方式'), (4, 'priority', '优先级'),
        (4, 'deliverymanName', '送货人'),
        (12, 'customerAddress', '客户地址'),
        (12, 'sourceAddress', '发货地址'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'spec', '70px'),
        ('单位', 'unit', '40px', 'center'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('重量', 'weight', '54px', 'right'),
        ('体积', 'volume', '54px', 'right'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalQuantity', '数量合计', 'num'),
        (3, 'totalItems', '商品项数'),
        (3, 'deliveryFee', '配送费', 'num'),
        (3, 'collectOnDelivery', '代收货款', 'num'),
    ],
    signs='调度：____________    配送：____________    客户签收：____________',
)

# ── CRM ──────────────────────────────────────────────────────────────────
TPL['crm-quotation'] = dict(
    title='报价单',
    header=[
        (4, 'quotationNo', '报价单号'), (4, 'version', '版本'),
        (4, 'quotationDate', '报价日期', 'date'),
        (4, 'customerName', '客户名称'), (4, 'contactName', '联系人'),
        (4, 'salesPersonName', '销售员'),
        (4, 'validFrom', '有效期起', 'date'), (4, 'validTo', '有效期止', 'date'),
        (4, 'currency', '币种'),
        (4, 'paymentTerms', '付款条件'), (4, 'deliveryTerms', '交货条件'),
        (4, 'deliveryDays', '交货天数'),
        (12, 'deliveryAddress', '交货地址'),
        (4, 'receiverName', '收货人'), (4, 'receiverPhone', '收货电话'),
        (12, 'remark', '报价说明'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'lineAmount', '72px', 'right', 'sum', 2),
        ('税率', 'taxRate', '54px', 'right'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalAmount', '报价金额', 'num'),
        (3, 'discountAmount', '优惠金额', 'num'),
        (3, 'taxAmount', '税额', 'num'),
        (3, 'finalAmount', '最终金额', 'num'),
        (12, 'finalAmount', '金额大写', 'rmb'),
    ],
    note='本报价单有效期以「有效期起止」为准，逾期需重新确认。',
    signs='报价人：____________    审核：____________    客户确认：____________',
)

TPL['crm-contract-doc'] = dict(
    title='合同',
    header=[
        (4, 'contractNo', '合同编号'), (4, 'contractName', '合同名称'),
        (4, 'contractType', '合同类型'),
        (4, 'customerName', '乙方/客户'), (4, 'contactName', '联系人'),
        (4, 'signDate', '签订日期', 'date'),
        (4, 'startDate', '生效日期', 'date'), (4, 'endDate', '到期日期', 'date'),
        (4, 'status', '合同状态'),
        (4, 'contractAmount', '合同金额', 'num'),
        (4, 'paidAmount', '已付金额', 'num'),
        (4, 'pendingAmount', '未付金额', 'num'),
        (4, 'paymentTerms', '付款条件'), (4, 'paymentDays', '付款天数'),
        (4, 'deliveryTerms', '交付条件'),
        (4, 'salesPersonName', '销售员'), (4, 'departmentName', '部门'),
        (4, 'signedBy', '签订人'),
        (12, 'signedLocation', '签订地点'), (12, 'remark', '备注'),
    ],
    columns=[
        ('序号', 'clauseNo', '44px', 'center'),
        ('条款类型', 'clauseType', '80px'),
        ('条款标题', 'clauseTitle', 'auto'),
        ('条款内容', 'clauseContent', 'auto'),
        ('必选', 'mandatory', '46px', 'center'),
        ('备注', 'remark', '90px'),
    ],
    summary=[
        (3, 'contractAmount', '合同金额', 'num'),
        (3, 'paidAmount', '已付金额', 'num'),
        (3, 'pendingAmount', '未付金额', 'num'),
        (3, 'paymentDays', '付款天数'),
        (12, 'contractAmount', '合同金额大写', 'rmb'),
    ],
    note='本合同正文与条款以双方签章文本为准；打印件仅作核对。',
    signs='甲方（签章）：____________    乙方（签章）：____________    签订日期：________',
)

# ── 库存 / 仓储 ──────────────────────────────────────────────────────────
TPL['stock-split'] = dict(
    title='拆分单',
    header=[
        (4, 'splitNo', '拆分单号'), (4, 'splitDate', '拆分日期', 'date'),
        (4, 'warehouseName', '仓库'),
        (4, 'outWarehouseName', '拆出仓库'), (4, 'inWarehouseName', '拆入仓库'),
        (4, 'handlerName', '经手人'),
        (4, 'deptName', '部门'), (4, 'bomNo', '拆分模板'),
        (4, 'productCode', '成品编码'), (4, 'productName', '成品名称'),
        (4, 'productSpec', '成品规格'), (4, 'productUnit', '单位'),
        (4, 'splitQuantity', '拆分数量', 'num'),
        (12, 'summary', '摘要'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('批次', 'batchNo', '70px'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('成本价', 'unitCost', '60px', 'right', None, 2),
        ('成本金额', 'cost', '72px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'splitQuantity', '拆分数量', 'num'),
        (3, 'subTotalCost', '拆出成本', 'num'),
        (3, 'outputTotalCost', '拆入成本', 'num'),
        (3, 'totalCost', '成本合计', 'num'),
        (12, 'totalCost', '成本大写', 'rmb'),
    ],
    signs='拆分人：____________    复核：____________    审核：____________',
)

TPL['stock-assemble'] = dict(
    title='组装单',
    header=[
        (4, 'assembleNo', '组装单号'), (4, 'assembleDate', '组装日期', 'date'),
        (4, 'warehouseName', '仓库'),
        (4, 'outWarehouseName', '组件出库仓'), (4, 'inWarehouseName', '成品入库仓'),
        (4, 'handlerName', '经手人'),
        (4, 'deptName', '部门'), (4, 'bomNo', '组装模板'),
        (4, 'productCode', '成品编码'), (4, 'productName', '成品名称'),
        (4, 'productSpec', '成品规格'), (4, 'productUnit', '单位'),
        (4, 'assembleQuantity', '组装数量', 'num'),
        (12, 'summary', '摘要'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('批次', 'batchNo', '70px'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('成本价', 'unitCost', '60px', 'right', None, 2),
        ('成本金额', 'cost', '72px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'assembleQuantity', '组装数量', 'num'),
        (3, 'subTotalCost', '组件成本', 'num'),
        (3, 'assembleFee', '组装费用', 'num'),
        (3, 'totalCost', '成本合计', 'num'),
        (12, 'totalCost', '成本大写', 'rmb'),
    ],
    signs='组装人：____________    复核：____________    审核：____________',
)

TPL['stock-overflow'] = dict(
    title='报溢单',
    header=[
        (4, 'overflowNo', '报溢单号'), (4, 'overflowDate', '报溢日期', 'date'),
        (4, 'warehouseName', '仓库'),
        (4, 'locationCode', '货位'), (4, 'sourceType', '来源类型'),
        (4, 'handlerName', '经手人'),
        (4, 'deptName', '部门'),
        (12, 'summary', '报溢说明'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('批次', 'batchNo', '70px'),
        ('货位', 'location', '70px'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('成本价', 'unitCost', '60px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
    ],
    summary=[
        (4, 'totalQuantity', '报溢数量', 'num'),
        (4, 'totalAmount', '报溢金额', 'num'),
        (4, 'totalItems', '商品项数'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='盘点人：____________    复核：____________    审核：____________',
)

TPL['stock-damage'] = dict(
    title='报损单',
    header=[
        (4, 'damageNo', '报损单号'), (4, 'damageDate', '报损日期', 'date'),
        (4, 'warehouseName', '仓库'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'damageCause', '报损原因'),
        (12, 'summary', '报损说明'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('批次', 'batchNo', '70px'),
        ('货位', 'location', '70px'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('成本价', 'unitCost', '60px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
    ],
    summary=[
        (4, 'totalQuantity', '报损数量', 'num'),
        (4, 'totalAmount', '报损金额', 'num'),
        (4, 'totalItems', '商品项数'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='报损人：____________    复核：____________    审核：____________',
)

TPL['stock-cost-adjust'] = dict(
    title='成本调价单',
    header=[
        (4, 'adjustNo', '调价单号'), (4, 'adjustDate', '调价日期', 'date'),
        (4, 'adjustType', '调价类型'),
        (4, 'warehouseName', '仓库'), (4, 'handlerName', '经手人'),
        (4, 'deptName', '部门'),
        (4, 'reasonType', '调价原因'), (12, 'reasonDesc', '原因说明'),
        (12, 'summary', '摘要'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '68px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('批次', 'batchNo', '66px'),
        ('数量', 'currentQuantity', '52px', 'right', 'sum', 2),
        ('旧成本', 'oldCost', '58px', 'right', None, 2),
        ('新成本', 'newCost', '58px', 'right', None, 2),
        ('差额', 'diffAmount', 'auto', 'right', 'sum', 2),
    ],
    summary=[
        (4, 'totalItems', '调价项数'),
        (4, 'totalAdjustAmount', '调价差额', 'num'),
        (4, 'status', '单据状态'),
        (12, 'totalAdjustAmount', '差额大写', 'rmb'),
    ],
    signs='制单：____________    复核：____________    审核：____________',
)

TPL['wh-borrow-in'] = dict(
    title='借进单',
    header=[
        (4, 'orderNo', '借进单号'), (4, 'borrowDate', '借入日期', 'date'),
        (4, 'expectedReturnDate', '预计归还', 'date'),
        (4, 'partnerCode', '借出方编码'), (4, 'partnerName', '借出方'),
        (4, 'warehouseName', '仓库'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'borrowQuantity', '借入数量', 'num'),
        (12, 'summary', '摘要'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'unit', '40px', 'center'),
        ('批次', 'batchCode', '70px'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'price', '60px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalQuantity', '借入数量', 'num'),
        (3, 'returnedQuantity', '已归还', 'num'),
        (3, 'nonProcessedQuantity', '未归还', 'num'),
        (3, 'borrowAmount', '借入金额', 'num'),
        (12, 'borrowAmount', '金额大写', 'rmb'),
    ],
    signs='借入人：____________    仓管：____________    审核：____________',
)

TPL['wh-borrow-out'] = dict(
    title='借出单',
    header=[
        (4, 'orderNo', '借出单号'), (4, 'borrowDate', '借出日期', 'date'),
        (4, 'expectedReturnDate', '预计归还', 'date'),
        (4, 'partnerCode', '借入方编码'), (4, 'partnerName', '借入方'),
        (4, 'warehouseName', '仓库'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'borrowQuantity', '借出数量', 'num'),
        (12, 'summary', '摘要'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'unit', '40px', 'center'),
        ('批次', 'batchCode', '70px'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'price', '60px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalQuantity', '借出数量', 'num'),
        (3, 'returnedQuantity', '已归还', 'num'),
        (3, 'nonProcessedQuantity', '未归还', 'num'),
        (3, 'borrowAmount', '借出金额', 'num'),
        (12, 'borrowAmount', '金额大写', 'rmb'),
    ],
    signs='借出人：____________    仓管：____________    审核：____________',
)

TPL['wh-move-order'] = dict(
    title='移库单',
    header=[
        (4, 'taskNo', '移库任务号'), (4, 'warehouseName', '仓库'),
        (4, 'moveType', '移库类型'),
        (4, 'sourceType', '来源类型'), (4, 'sourceNo', '来源单号'),
        (4, 'assigneeName', '执行人'),
        (4, 'fromLocationCode', '源货位'), (4, 'toLocationCode', '目标货位'),
        (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '68px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('批次', 'batchNo', '66px'),
        ('源货位', 'fromLocationCode', '74px'),
        ('目标货位', 'toLocationCode', '74px'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (4, 'totalQuantity', '应移数量', 'num'),
        (4, 'movedQuantity', '已移数量', 'num'),
        (4, 'totalItems', '商品项数'),
    ],
    signs='执行人：____________    复核：____________    仓管：____________',
)

# ── 固定资产 ────────────────────────────────────────────────────────────
TPL['fixed-asset-doc'] = dict(
    title='固定资产卡片',
    header=[
        (4, 'assetCode', '资产编码'), (4, 'assetName', '资产名称'),
        (4, 'categoryName', '资产类别'),
        (4, 'specification', '规格型号'), (4, 'brand', '品牌'),
        (4, 'purchaseDate', '购置日期', 'date'),
        (4, 'originalValue', '原值', 'num'),
        (4, 'accumulatedDepreciation', '累计折旧', 'num'),
        (4, 'netValue', '净值', 'num'),
        (4, 'salvageValue', '残值', 'num'),
        (4, 'usefulLife', '使用年限'),
        (4, 'monthlyDepreciation', '月折旧额', 'num'),
        (4, 'depreciationMethod', '折旧方法'),
        (4, 'departmentName', '使用部门'),
        (4, 'custodianName', '使用人'),
        (4, 'location', '存放地点'), (4, 'useStatus', '使用状态'),
        (4, 'status', '资产状态'),
        (4, 'supplierName', '供应商'), (4, 'invoiceNo', '发票号'),
        (4, 'warrantyEndDate', '保修截止', 'date'),
        (12, 'description', '备注'),
    ],
    summary=[
        (3, 'originalValue', '原值', 'num'),
        (3, 'accumulatedDepreciation', '累计折旧', 'num'),
        (3, 'netValue', '净值', 'num'),
        (3, 'salvageValue', '残值', 'num'),
        (12, 'originalValue', '原值大写', 'rmb'),
    ],
    signs='使用人：____________    保管人：____________    制单：____________    审核：____________',
)

TPL['fixed-asset-disposal'] = dict(
    title='资产处置单',
    header=[
        (4, 'disposalNo', '处置单号'), (4, 'disposalDate', '处置日期', 'date'),
        (4, 'disposalType', '处置方式'),
        (4, 'assetCode', '资产编码'), (4, 'assetName', '资产名称'),
        (4, 'netValue', '账面净值', 'num'),
        (4, 'disposalAmount', '处置金额', 'num'),
        (4, 'gainLoss', '处置损益', 'num'),
        (4, 'status', '单据状态'),
        (12, 'reason', '处置原因'), (12, 'approvalComment', '审批意见'),
    ],
    summary=[
        (4, 'netValue', '账面净值', 'num'),
        (4, 'disposalAmount', '处置金额', 'num'),
        (4, 'gainLoss', '处置损益', 'num'),
        (12, 'disposalAmount', '处置金额大写', 'rmb'),
    ],
    signs='申请人：____________    审核：____________    财务：____________',
)

TPL['fixed-asset-transfer'] = dict(
    title='资产调拨单',
    header=[
        (4, 'transferNo', '调拨单号'), (4, 'transferDate', '调拨日期', 'date'),
        (4, 'status', '单据状态'),
        (4, 'assetCode', '资产编码'), (4, 'assetName', '资产名称'),
        (4, 'transferTime', '调拨时间'),
        (4, 'fromDepartmentName', '调出部门'),
        (4, 'fromCustodianName', '调出使用人'),
        (4, 'toDepartmentName', '调入部门'), (4, 'toCustodianName', '调入使用人'),
        (12, 'reason', '调拨原因'), (12, 'approvalComment', '审批意见'),
    ],
    summary=[
        (4, 'fromDepartmentName', '调出部门'),
        (4, 'toDepartmentName', '调入部门'),
        (4, 'status', '单据状态'),
    ],
    signs='调出方：____________    调入方：____________    审核：____________',
)

# ── 资金 / 费用 ──────────────────────────────────────────────────────────
TPL['finance-advance-payment'] = dict(
    title='预付款单',
    header=[
        (4, 'prePaymentNo', '预付款单号'), (4, 'paymentDate', '付款日期', 'date'),
        (4, 'partnerCode', '供应商编码'),
        (4, 'supplierName', '供应商'), (4, 'sourceNo', '关联单号'),
        (4, 'amount', '预付金额', 'num'),
        (4, 'usedAmount', '已核销', 'num'), (4, 'remainingAmount', '未核销', 'num'),
        (4, 'prevAmount', '此前预付', 'num'),
        (4, 'paymentMethod', '付款方式'), (4, 'bankName', '付款银行'),
        (4, 'bankAccount', '付款账户'),
        (4, 'transactionNo', '交易号'), (4, 'handlerName', '经办人'),
        (4, 'deptName', '部门'),
        (12, 'summary', '摘要'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('账户号', 'accountNo', 'auto'),
        ('账户名称', 'accountName', 'auto'),
        ('金额', 'amount', '90px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'amount', '预付金额', 'num'),
        (3, 'usedAmount', '已核销', 'num'),
        (3, 'remainingAmount', '未核销', 'num'),
        (3, 'prevAmount', '此前预付', 'num'),
        (12, 'amount', '金额大写', 'rmb'),
    ],
    signs='经办人：____________    审核：____________    出纳：____________',
)

TPL['finance-advance-receipt'] = dict(
    title='预收款单',
    header=[
        (4, 'preReceiptNo', '预收款单号'), (4, 'receiptDate', '收款日期', 'date'),
        (4, 'partnerCode', '客户编码'),
        (4, 'customerName', '客户'), (4, 'sourceNo', '关联单号'),
        (4, 'amount', '预收金额', 'num'),
        (4, 'giftAmount', '赠送金额', 'num'),
        (4, 'totalAmount', '合计金额', 'num'),
        (4, 'usedAmount', '已核销', 'num'), (4, 'remainingAmount', '未核销', 'num'),
        (4, 'paymentMethod', '收款方式'), (4, 'bankName', '收款银行'),
        (4, 'bankAccount', '收款账户'),
        (4, 'transactionNo', '交易号'), (4, 'handlerName', '经办人'),
        (4, 'deptName', '部门'),
        (12, 'summary', '摘要'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('账户号', 'accountNo', 'auto'),
        ('账户名称', 'accountName', 'auto'),
        ('金额', 'amount', '90px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'amount', '预收金额', 'num'),
        (3, 'giftAmount', '赠送金额', 'num'),
        (3, 'remainingAmount', '未核销', 'num'),
        (3, 'totalAmount', '合计金额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='经办人：____________    审核：____________    出纳：____________',
)

TPL['finance-ar-ap-adjust'] = dict(
    title='应收应付调整单',
    header=[
        (4, 'docNo', '调整单号'), (4, 'docDate', '调整日期', 'date'),
        (4, 'directionName', '调整方向'),
        (4, 'partnerType', '往来类型'), (4, 'partnerCode', '往来编码'),
        (4, 'partnerName', '往来单位'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'totalAmount', '调整金额', 'num'),
        (12, 'summary', '摘要'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('科目编码', 'subjectCode', 'auto'),
        ('科目名称', 'subjectName', 'auto'),
        ('金额', 'amount', '90px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (4, 'totalAmount', '调整金额', 'num'),
        (4, 'directionName', '调整方向'),
        (4, 'handlerName', '经手人'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='制单：____________    审核：____________    记账：____________',
)

TPL['finance-cash-transfer'] = dict(
    title='提现存现转款单',
    header=[
        (4, 'docNo', '单据号'), (4, 'docDate', '单据日期', 'date'),
        (4, 'fromAccountType', '转出类型'),
        (4, 'fromAccountName', '转出账户'), (4, 'fromSubjectCode', '转出科目'),
        (4, 'fromAmount', '转出金额', 'num'),
        (4, 'fee', '手续费', 'num'), (4, 'toAmount', '转入金额', 'num'),
        (4, 'totalAmount', '合计金额', 'num'),
        (4, 'handlerName', '经办人'), (4, 'deptName', '部门'),
        (12, 'summary', '用途'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('转入账号', 'toAccountNo', 'auto'),
        ('转入账户', 'toAccountName', 'auto'),
        ('账户类型', 'toAccountType', '80px'),
        ('转入科目', 'toSubjectCode', '90px'),
        ('金额', 'amount', '90px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'fromAmount', '转出金额', 'num'),
        (3, 'fee', '手续费', 'num'),
        (3, 'toAmount', '转入金额', 'num'),
        (3, 'totalAmount', '合计金额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='出纳：____________    审核：____________    记账：____________',
)

TPL['finance-expense-doc'] = dict(
    title='费用单',
    header=[
        (4, 'docNo', '费用单号'), (4, 'docDate', '单据日期', 'date'),
        (4, 'expenseType', '费用类型'),
        (4, 'partnerCode', '往来编码'), (4, 'partnerName', '往来单位'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'totalAmount', '费用金额', 'num'),
        (4, 'payAccountName', '付款账户'), (4, 'payAmount', '付款金额', 'num'),
        (4, 'payAccount2Name', '付款账户2'), (4, 'payAmount2', '付款金额2', 'num'),
        (4, 'payAccount3Name', '付款账户3'), (4, 'payAmount3', '付款金额3', 'num'),
        (4, 'payAccount4Name', '付款账户4'), (4, 'payAmount4', '付款金额4', 'num'),
        (12, 'summary', '摘要'), (12, 'remark', '备注'),
    ],
    summary=[
        (3, 'totalAmount', '费用金额', 'num'),
        (3, 'payAmount', '付款金额', 'num'),
        (3, 'payAmount2', '付款金额2', 'num'),
        (3, 'payAmount3', '付款金额3', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='经办人：____________    审核：____________    记账：____________',
)

TPL['finance-budget-plan'] = dict(
    title='预算编制表',
    header=[
        (4, 'budgetNo', '预算单号'), (4, 'budgetDate', '编制日期', 'date'),
        (4, 'fiscalYear', '预算年度'),
        (4, 'departmentName', '编制部门'), (4, 'handlerName', '编制人'),
        (4, 'status', '审批状态'),
        (4, 'totalAmount', '预算总额', 'num'),
        (4, 'totalApprovedAmount', '已批金额', 'num'),
        (4, 'totalUsedAmount', '已用金额', 'num'),
        (4, 'totalRemainingAmount', '剩余金额', 'num'),
        (4, 'totalFrozenAmount', '冻结金额', 'num'),
        (4, 'executionRate', '执行率'),
        (12, 'description', '编制说明'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('科目编码', 'subjectCode', 'auto'),
        ('科目名称', 'subjectName', 'auto'),
        ('预算金额', 'budgetAmount', '76px', 'right', 'sum', 2),
        ('已用金额', 'usedAmount', '70px', 'right', 'sum', 2),
        ('剩余金额', 'remainingAmount', '70px', 'right', 'sum', 2),
        ('冻结金额', 'frozenAmount', '66px', 'right', None, 2),
        ('执行率', 'executionRate', '58px', 'right'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalAmount', '预算总额', 'num'),
        (3, 'totalUsedAmount', '已用金额', 'num'),
        (3, 'totalRemainingAmount', '剩余金额', 'num'),
        (3, 'executionRate', '执行率'),
        (12, 'totalAmount', '预算总额大写', 'rmb'),
    ],
    signs='编制：____________    审核：____________    审批：____________',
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

    print(f'Wave 2 模板 {len(TPL)} 套，目录命中 {sum(1 for p in TPL if p in specs)} 套')
    for page, cfg in TPL.items():
        spec = specs.get(page)
        tpl = build(cfg)
        cols = len(tpl['sections'].get('items', {}).get('columns') or [])
        print(f'  {page:26s} 名称={spec["name"] if spec else "MISSING":26s} '
              f'明细列={cols:2d} 表头字段={len(cfg["header"]):2d}')

    if not apply:
        print('dry-run：未写库。加 --apply 执行。')
        return

    missing = [p for p in TPL if p not in specs]
    if missing:
        raise SystemExit('目录缺少页面: ' + ', '.join(missing))

    conn = psycopg2.connect(**DB)
    cur = conn.cursor()
    for page, cfg in TPL.items():
        name = specs[page]['name']
        rows = update_rows(cur, SYSTEM_TENANT, page, name, build(cfg))
        if rows != 1:
            raise SystemExit(f'系统租户更新行数异常: {page} / {name} -> {rows}')
    conn.commit()
    print(f'系统租户已更新 {len(TPL)} 套')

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
    print(f'业务租户已同步 {len(TPL)} 套')


if __name__ == '__main__':
    main()
