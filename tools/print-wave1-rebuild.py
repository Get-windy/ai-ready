# -*- coding: utf-8 -*-
"""
Wave 1：重建 P0 明细单据模板（20 套）。

口径（对应 docs/打印模板重建总待办-20261119.md 第 2.2 / 3 节）：
  · 五段骨架：pageHeader / docHeader / items / summary / pageFooter；
  · A4 纵向明细列不超过 10 列；
  · 字段名一律取装配器真实输出的键（手写装配器看 data.put，通用装配器看实体属性），
    不引用只有 ID 的字段；
  · 明细按 items 循环，数量/金额列带 agg=sum；
  · 金额列两位小数，summary 带金额大写；
  · 模板名保持不变（幂等键不变），只覆盖正文与纸型。

用法：
  python tools/print-wave1-rebuild.py                # dry-run：打印每页列数与字段
  python tools/print-wave1-rebuild.py --apply        # 写系统租户 → 重建目录 → 同步业务租户
"""
import io
import json
import subprocess
import sys
from pathlib import Path

import psycopg2

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / 'backend/erp/erp-printing/src/main/resources/print/builtin-templates.json'
SYSTEM_TENANT = 1
BUSINESS_TENANT = 2104228493089542145
DB = dict(host='localhost', dbname='devdb', user='devuser', password='devuser123')


def num(decimals=2):
    return {'type': 'number', 'decimals': decimals, 'thousands': True}


def date():
    return {'type': 'date', 'pattern': 'yyyy-MM-dd'}


def fmt_of(kind):
    return {'num': num(), 'date': date(), 'rmb': {'type': 'rmbUpper'}}.get(kind)


def head_item(span, field, label, kind=None):
    item = {'span': span, 'type': 'field', 'field': field, 'label': label}
    if kind:
        item['formatConfig'] = fmt_of(kind)
    return item


def col(header, field, width, align=None, agg=None, digits=None):
    item = {'header': header, 'field': field, 'width': width}
    if align:
        item['align'] = align
    if agg:
        item['agg'] = agg
    if digits is not None:
        item['digits'] = digits
    return item


def build(cfg):
    """按五段骨架生成 sections 模板。"""
    header_items = [
        {'type': 'label', 'content': cfg['title'],
         'style': {'fontSize': '18px', 'textAlign': 'center',
                   'fontWeight': 'bold', 'lineHeight': '26px'}},
    ]
    if cfg.get('title_field'):
        header_items.append({'type': 'field', 'field': cfg['title_field'],
                             'style': {'fontSize': '10px', 'textAlign': 'right'}})

    sections = {
        'pageHeader': {'repeat': True, 'height': 18, 'items': header_items},
        'docHeader': {'columns': 12, 'items': [head_item(*item) for item in cfg['header']]},
        'summary': {'columns': 12,
                    'items': [head_item(*item) for item in cfg['summary']]},
        'pageFooter': {
            'repeat': True,
            'position': 'bottom',
            'items': [
                {'type': 'label', 'content': cfg['signs'],
                 'style': {'fontSize': '12px', 'textAlign': 'left'}},
                {'type': 'pageNumber', 'format': '第{0}页 / 共{1}页',
                 'style': {'fontSize': '11px', 'textAlign': 'right'}},
            ],
        },
    }

    columns = cfg.get('columns') or []
    if columns:
        sections['items'] = {
            'field': 'items',
            'columns': [col(*item) for item in columns],
            'repeatHeader': True,
            'rowHeight': 7,
            'rowsPerPage': 0,
            'fillBlankRows': False,
            'emptyWhenNoData': True,
            'totalLabel': '合计',
        }

    note = cfg.get('note')
    if note:
        sections['pageFooter']['items'].insert(0, {
            'type': 'label', 'content': note,
            'style': {'fontSize': '10px', 'textAlign': 'left', 'color': '#666'},
        })

    return {
        'version': 2,
        'margin': {'top': 10, 'right': 10, 'bottom': 12, 'left': 10},
        'pageWidth': 210,
        'pageHeight': 297,
        'paperSize': 'A4',
        'freeLayout': False,
        'sections': sections,
    }


TPL = {}

# ── 销售 ────────────────────────────────────────────────────────────────
TPL['sale-exchange'] = dict(
    title='销售换货单',
    header=[
        (4, 'exchangeNo', '换货单号'), (4, 'exchangeDate', '换货日期', 'date'),
        (4, 'exchangeType', '换货类型'),
        (4, 'customerCode', '客户编码'), (4, 'customerName', '客户名称'),
        (4, 'customerLevel', '客户等级'),
        (4, 'contactName', '联系人'), (4, 'contactPhone', '联系电话'),
        (4, 'outWarehouseName', '换出仓库'),
        (4, 'inWarehouseName', '换入仓库'), (4, 'handlerName', '经手人'),
        (4, 'originalOrderNo', '原单号'),
        (12, 'exchangeReason', '换货原因'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('换向', 'warehouseTypeName', '48px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'specification', '74px'),
        ('单位', 'unit', '40px', 'center'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '62px', 'right', None, 2),
        ('金额', 'amount', '74px', 'right', 'sum', 2),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'outQuantityTotal', '换出数量', 'num'),
        (2, 'inQuantityTotal', '换入数量', 'num'),
        (3, 'totalAmount', '金额合计', 'num'),
        (3, 'prevDebt', '此前欠款', 'num'),
        (3, 'debtBalance', '欠款余额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='客户签收：____________    制单：____________    审核：____________',
)

TPL['sale-outbound'] = dict(
    title='销售出库单',
    header=[
        (4, 'outboundNo', '出库单号'), (4, 'outboundDate', '出库日期', 'date'),
        (4, 'orderNo', '关联订单'),
        (4, 'customerCode', '客户编码'), (4, 'customerName', '客户名称'),
        (4, 'customerLevel', '客户等级'),
        (4, 'contactName', '联系人'), (4, 'warehouseName', '出库仓库'),
        (4, 'salesPersonName', '销售员'),
        (4, 'departmentName', '部门'), (4, 'receiverName', '收货人'),
        (4, 'receiverPhone', '收货电话'),
        (4, 'logisticsCompany', '物流公司'), (4, 'trackingNumber', '运单号'),
        (4, 'deliveryDriver', '司机'),
        (4, 'settlementMethod', '结算方式'),
        (12, 'shippingAddress', '收货地址'),
        (12, 'remark', '单据备注'), (12, 'buyerRemark', '买家备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'specification', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('出库数量', 'outboundQuantity', '58px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'lineAmount', '74px', 'right', 'sum', 2),
        ('批次', 'batchNo', '72px'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'totalAmount', '金额合计', 'num'),
        (2, 'promoDiscount', '优惠金额', 'num'),
        (2, 'settledAmount', '已结金额', 'num'),
        (2, 'prevArrears', '此前欠款', 'num'),
        (2, 'arrearsBalance', '欠款余额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='客户签收：____________    配送人：____________    制单：____________',
)

TPL['sale-return-apply'] = dict(
    title='销售退货申请单',
    header=[
        (4, 'returnNo', '申请单号'), (4, 'orderDate', '申请日期', 'date'),
        (4, 'customerCode', '客户编码'),
        (4, 'customerName', '客户名称'), (4, 'customerLevel', '客户等级'),
        (4, 'contactName', '联系人'),
        (4, 'contactPhone', '联系电话'), (4, 'warehouseName', '退货仓库'),
        (4, 'handlerName', '经手人'),
        (4, 'deptName', '部门'), (4, 'expectedReceiveDate', '预计退回日期', 'date'),
        (4, 'sourceOrder', '原单号'),
        (12, 'contactAddress', '客户地址'), (12, 'reason', '退货原因'),
        (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '74px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('退货数量', 'returnQuantity', '58px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'lineAmount', '74px', 'right', 'sum', 2),
        ('原因', 'reason', 'auto'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'totalAmount', '金额合计', 'num'),
        (2, 'settledAmount', '已结金额', 'num'),
        (2, 'prevDebt', '此前欠款', 'num'),
        (2, 'debtBalance', '欠款余额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='申请人：____________    审核人：____________    客户签收：____________',
)

TPL['sale-return-doc'] = dict(
    title='销售退货单',
    header=[
        (4, 'returnDocNo', '退货单号'), (4, 'orderDate', '退货日期', 'date'),
        (4, 'returnApplyNo', '退货申请单'),
        (4, 'customerCode', '客户编码'), (4, 'customerName', '客户名称'),
        (4, 'customerLevel', '客户等级'),
        (4, 'contactName', '联系人'), (4, 'contactPhone', '联系电话'),
        (4, 'warehouseName', '退货仓库'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'sourceOrder', '原单号'),
        (4, 'deliveryMethod', '配送方式'), (4, 'logisticsCompany', '物流公司'),
        (4, 'waybillNo', '运单号'),
        (12, 'contactAddress', '客户地址'), (12, 'reason', '退货原因'),
        (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'specification', '72px'),
        ('单位', 'unit', '40px', 'center'),
        ('退货数量', 'returnQuantity', '58px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'lineAmount', '74px', 'right', 'sum', 2),
        ('批次', 'batchBarcode', '72px'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'totalAmount', '金额合计', 'num'),
        (2, 'receivableReduce', '冲减应收', 'num'),
        (2, 'settledAmount', '已结金额', 'num'),
        (2, 'prevDebt', '此前欠款', 'num'),
        (2, 'debtBalance', '欠款余额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='客户签收：____________    制单：____________    审核：____________',
)

# ── 采购 ────────────────────────────────────────────────────────────────
TPL['purchase'] = dict(
    title='采购订单',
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
        ('规格', 'specification', '72px'),
        ('单位', 'unit', '40px', 'center'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '62px', 'right', None, 2),
        ('金额', 'amount', '74px', 'right', 'sum', 2),
        ('批号', 'batchCode', '72px'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'productAmount', '货品金额', 'num'),
        (2, 'discountAmount', '优惠金额', 'num'),
        (2, 'billAmount', '金额合计', 'num'),
        (2, 'receivedAmount', '已收金额', 'num'),
        (2, 'settledAmount', '已结金额', 'num'),
        (12, 'billAmount', '金额大写', 'rmb'),
    ],
    signs='仓管签收：____________    制单：____________    审核：____________',
)

TPL['purchase-inbound'] = dict(
    title='采购入库单',
    header=[
        (4, 'inboundNo', '入库单号'), (4, 'inboundDate', '入库日期', 'date'),
        (4, 'inboundType', '入库类型'),
        (4, 'orderNo', '关联订单'), (4, 'contractNo', '合同号'),
        (4, 'supplierName', '供应商'),
        (4, 'warehouseName', '入库仓库'), (4, 'purchaserName', '采购员'),
        (4, 'departmentName', '部门'),
        (4, 'logisticsCompany', '物流公司'), (4, 'trackingNumber', '运单号'),
        (4, 'expectedArrivalTime', '预计到货', 'date'),
        (4, 'actualArrivalTime', '实际到货', 'date'),
        (4, 'qualityCheckResult', '质检结果'),
        (4, 'warehouseConfirmedTime', '仓库确认', 'date'),
        (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('入库数量', 'inboundQuantity', '56px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'lineAmount', '72px', 'right', 'sum', 2),
        ('批次', 'batchNo', '70px'),
        ('质检', 'qualityStatus', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'totalAmount', '金额合计', 'num'),
        (2, 'taxAmount', '税额', 'num'),
        (2, 'totalAmountWithTax', '价税合计', 'num'),
        (2, 'discountAmount', '优惠金额', 'num'),
        (2, 'settledAmount', '已结金额', 'num'),
        (12, 'totalAmountWithTax', '金额大写', 'rmb'),
    ],
    signs='仓管：____________    质检：____________    审核：____________',
)

TPL['purchase-return'] = dict(
    title='采购退货单',
    header=[
        (4, 'returnNo', '退货单号'), (4, 'returnDate', '退货日期', 'date'),
        (4, 'returnTypeDesc', '退货类型'),
        (4, 'supplierNo', '供应商编码'), (4, 'supplierName', '供应商'),
        (4, 'purchaseOrderNo', '原采购单'),
        (4, 'contactName', '联系人'), (4, 'contactPhone', '联系电话'),
        (4, 'warehouseName', '退货仓库'),
        (4, 'purchaserName', '采购员'), (4, 'departmentName', '部门'),
        (4, 'paymentDeadline', '付款期限', 'date'),
        (12, 'contactAddress', '供应商地址'), (12, 'reason', '退货原因'),
        (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '72px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('退货数量', 'returnQuantity', '58px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'lineAmount', '74px', 'right', 'sum', 2),
        ('批次', 'batchNo', '72px'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'totalAmount', '金额合计', 'num'),
        (2, 'taxAmount', '税额', 'num'),
        (2, 'totalAmountWithTax', '价税合计', 'num'),
        (2, 'paymentAmount', '本次付款', 'num'),
        (2, 'debtBalance', '欠款余额', 'num'),
        (12, 'totalAmountWithTax', '金额大写', 'rmb'),
    ],
    signs='供应商签收：____________    仓管：____________    审核：____________',
)

# ── 财务 / 费用 ──────────────────────────────────────────────────────────
TPL['finance-receipt'] = dict(
    title='收款单',
    header=[
        (4, 'receiptNo', '收款单号'), (4, 'receiptDate', '收款日期', 'date'),
        (4, 'receiptType', '收款类型'),
        (4, 'customerName', '往来单位'), (4, 'orderNo', '关联订单'),
        (4, 'invoiceNo', '关联发票'),
        (4, 'paymentMethod', '收款方式'), (4, 'bankName', '收款银行'),
        (4, 'bankAccount', '收款账户'),
        (4, 'checkNo', '支票号'), (4, 'salesPersonName', '业务员'),
        (4, 'departmentName', '部门'),
        (4, 'prevReceivable', '此前应收', 'num'),
        (4, 'receivableBalance', '应收余额', 'num'),
        (12, 'summary', '摘要'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('关联单号', 'orderNo', '96px'),
        ('发票号', 'invoiceNo', '90px'),
        ('应收金额', 'orderAmount', '66px', 'right', None, 2),
        ('待收金额', 'pendingAmount', '66px', 'right', None, 2),
        ('本次收款', 'verifyAmount', '66px', 'right', 'sum', 2),
        ('本次折扣', 'currentDiscount', '62px', 'right', None, 2),
        ('结算单位', 'settleUnit', 'auto'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'receiptAmount', '收款金额', 'num'),
        (2, 'verifiedAmount', '核销金额', 'num'),
        (2, 'pendingAmount', '待核销', 'num'),
        (2, 'discountAmount', '折扣金额', 'num'),
        (2, 'usePrepaidAmount', '预收使用', 'num'),
        (2, 'receivableBalance', '应收余额', 'num'),
        (12, 'receiptAmount', '金额大写', 'rmb'),
    ],
    signs='出纳：____________    审核：____________    客户签收：____________',
)

TPL['finance-payment'] = dict(
    title='付款单',
    header=[
        (4, 'paymentNo', '付款单号'), (4, 'paymentDate', '付款日期', 'date'),
        (4, 'paymentType', '付款类型'),
        (4, 'supplierName', '往来单位'), (4, 'orderNo', '关联订单'),
        (4, 'invoiceNo', '关联发票'),
        (4, 'paymentMethod', '付款方式'), (4, 'bankName', '付款银行'),
        (4, 'bankAccount', '付款账户'),
        (4, 'checkNo', '支票号'), (4, 'purchaserName', '采购员'),
        (4, 'departmentName', '部门'),
        (4, 'prevPayable', '此前应付', 'num'),
        (4, 'payableBalance', '应付余额', 'num'),
        (12, 'summary', '摘要'), (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('关联单号', 'orderNo', '96px'),
        ('发票号', 'invoiceNo', '90px'),
        ('应付金额', 'orderAmount', '66px', 'right', None, 2),
        ('待付金额', 'pendingAmount', '66px', 'right', None, 2),
        ('本次付款', 'verifyAmount', '66px', 'right', 'sum', 2),
        ('本次折扣', 'currentDiscount', '62px', 'right', None, 2),
        ('结算单位', 'settleUnit', 'auto'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'paymentAmount', '付款金额', 'num'),
        (2, 'verifiedAmount', '核销金额', 'num'),
        (2, 'pendingAmount', '待核销', 'num'),
        (2, 'discountAmount', '折扣金额', 'num'),
        (2, 'usePrepaidAmount', '预付使用', 'num'),
        (2, 'payableBalance', '应付余额', 'num'),
        (12, 'paymentAmount', '金额大写', 'rmb'),
    ],
    signs='出纳：____________    审核：____________    供应商签收：____________',
)

TPL['finance-voucher'] = dict(
    title='记账凭证',
    header=[
        (4, 'voucherNo', '凭证号'), (4, 'voucherDate', '凭证日期', 'date'),
        (2, 'fiscalYear', '会计年度'), (2, 'fiscalPeriod', '会计期间'),
        (4, 'voucherType', '凭证类型'), (4, 'sourceNo', '来源单号'),
        (4, 'handlerName', '制单人'), (4, 'deptName', '部门'),
        (4, 'attachments', '附单据数'),
        (12, 'summary', '摘要'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('摘要', 'summary', 'auto'),
        ('科目编码', 'subjectCode', '80px'),
        ('科目名称', 'subjectName', 'auto'),
        ('明细科目', 'detailSubject', '90px'),
        ('借方金额', 'debitAmount', '76px', 'right', 'sum', 2),
        ('贷方金额', 'creditAmount', '76px', 'right', 'sum', 2),
        ('辅助单位', 'auxUnit', '70px'),
        ('部门', 'auxDept', '70px'),
        ('人员', 'auxStaff', '60px'),
    ],
    summary=[
        (3, 'totalDebit', '借方合计', 'num'),
        (3, 'totalCredit', '贷方合计', 'num'),
        (3, 'totalDebit', '金额大写', 'rmb'),
        (3, 'status', '凭证状态'),
    ],
    signs='制单：____________    审核：____________    记账：____________    附单据数：______',
)

TPL['finance-invoice'] = dict(
    title='发票',
    header=[
        (4, 'invoiceNumber', '发票号码'), (4, 'invoiceDate', '开票日期', 'date'),
        (4, 'invoiceType', '发票类型'),
        (4, 'customerName', '购方名称'), (4, 'customerTaxNumber', '购方税号'),
        (4, 'customerPhone', '购方电话'),
        (8, 'customerAddress', '购方地址'),
        (4, 'supplierName', '销方名称'),
        (4, 'supplierTaxNumber', '销方税号'), (4, 'supplierPhone', '销方电话'),
        (8, 'supplierAddress', '销方地址'),
        (4, 'orderNumber', '关联订单'), (4, 'contractNumber', '合同号'),
        (4, 'paymentTerms', '付款条件'),
        (12, 'notes', '备注'),
    ],
    summary=[
        (3, 'subtotalAmount', '金额', 'num'),
        (3, 'taxAmount', '税额', 'num'),
        (3, 'discountAmount', '折扣', 'num'),
        (3, 'totalAmount', '价税合计', 'num'),
        (3, 'paidAmount', '已付金额', 'num'),
        (3, 'unpaidAmount', '未付金额', 'num'),
        (12, 'totalAmount', '价税合计（大写）', 'rmb'),
    ],
    note='本发票无商品明细行，开票明细以税控系统发票为准。',
    signs='开票人：____________    复核：____________    签收：____________',
)

TPL['expense-application'] = dict(
    title='费用申请单',
    header=[
        (4, 'applicationCode', '申请单号'), (4, 'applyDate', '申请日期', 'date'),
        (4, 'statusDesc', '单据状态'),
        (4, 'applicantName', '申请人'), (4, 'departmentName', '部门'),
        (4, 'expenseTypeDesc', '费用类型'),
        (2, 'currency', '币种'), (4, 'budgetSubjectName', '预算科目'),
        (4, 'budgetAmount', '预算金额', 'num'),
        (4, 'usedBudgetAmount', '已用预算', 'num'),
        (4, 'totalAmount', '申请金额', 'num'),
        (12, 'purpose', '申请事由'), (12, 'description', '费用说明'),
    ],
    columns=[
        ('序号', 'sequenceNumber', '44px', 'center'),
        ('费用项目', 'itemName', 'auto'),
        ('费用日期', 'expenseDate', '76px', 'center'),
        ('数量', 'quantity', '52px', 'right', None, 2),
        ('单价', 'unitPrice', '62px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
        ('发票号', 'invoiceNumber', '92px'),
        ('供应商', 'vendorName', 'auto'),
        ('说明', 'description', 'auto'),
    ],
    summary=[
        (3, 'totalAmount', '申请金额', 'num'),
        (3, 'budgetAmount', '预算金额', 'num'),
        (3, 'usedBudgetAmount', '已用预算', 'num'),
        (3, 'statusDesc', '审批状态'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='申请人：____________    部门负责人：____________    财务审核：____________',
)

TPL['expense-reimbursement'] = dict(
    title='费用报销单',
    header=[
        (4, 'voucherNo', '报销单号'), (4, 'applyDate', '报销日期', 'date'),
        (4, 'reimbursementType', '报销类型'),
        (4, 'applicantName', '报销人'), (4, 'departmentName', '部门'),
        (4, 'status', '单据状态'),
        (4, 'amount', '报销金额', 'num'), (4, 'paymentMethod', '付款方式'),
        (4, 'bankName', '收款银行'), (4, 'bankAccount', '收款账户'),
        (12, 'purpose', '报销事由'), (12, 'description', '费用说明'),
    ],
    columns=[
        ('序号', 'sequenceNumber', '44px', 'center'),
        ('费用项目', 'itemName', 'auto'),
        ('费用日期', 'expenseDate', '76px', 'center'),
        ('数量', 'quantity', '52px', 'right', None, 2),
        ('单价', 'unitPrice', '62px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
        ('发票号', 'invoiceNumber', '92px'),
        ('供应商', 'vendorName', 'auto'),
        ('说明', 'description', 'auto'),
    ],
    summary=[
        (4, 'amount', '报销金额', 'num'),
        (4, 'amount', '金额大写', 'rmb'),
        (4, 'status', '审批状态'),
    ],
    signs='报销人：____________    财务审核：____________    出纳：____________',
)

# ── 库存 / 仓储 ──────────────────────────────────────────────────────────
TPL['stock-in'] = dict(
    title='其他入库单',
    header=[
        (4, 'stockInNo', '入库单号'), (4, 'stockInDate', '入库日期', 'date'),
        (4, 'stockInType', '入库类型'),
        (4, 'partnerCode', '往来单位编码'), (4, 'partnerName', '往来单位'),
        (4, 'warehouseName', '入库仓库'),
        (4, 'handlerName', '经手人'), (4, 'deptName', '部门'),
        (4, 'totalItems', '商品项数'),
        (12, 'summary', '摘要'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '72px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('单价', 'unitPrice', '62px', 'right', None, 2),
        ('金额', 'amount', '74px', 'right', 'sum', 2),
        ('批次', 'batchNo', '72px'),
        ('货位', 'location', 'auto'),
    ],
    summary=[
        (3, 'totalQuantity', '数量合计', 'num'),
        (3, 'totalAmount', '金额合计', 'num'),
        (3, 'totalItems', '商品项数'),
        (3, 'printCount', '打印次数'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='仓管：____________    制单：____________    审核：____________',
)

TPL['stock-transfer'] = dict(
    title='调拨单',
    header=[
        (4, 'transferNo', '调拨单号'), (4, 'billDate', '单据日期', 'date'),
        (4, 'transferType', '调拨类型'),
        (4, 'fromWarehouseName', '调出仓库'), (4, 'toWarehouseName', '调入仓库'),
        (4, 'handlerName', '经手人'),
        (4, 'applicantName', '申请人'), (4, 'departmentName', '部门'),
        (4, 'sourceBillNo', '源单号'),
        (12, 'summary', '摘要'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '84px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '68px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('调出位', 'locationOut', '70px'),
        ('调入位', 'locationIn', '70px'),
        ('数量', 'quantity', '52px', 'right', 'sum', 2),
        ('成本价', 'unitCost', '60px', 'right', None, 2),
        ('金额', 'lineAmount', '72px', 'right', 'sum', 2),
    ],
    summary=[
        (3, 'totalQuantity', '数量合计', 'num'),
        (3, 'totalCostAmount', '成本合计', 'num'),
        (3, 'totalAmount', '调拨金额', 'num'),
        (3, 'totalTransferDiff', '调拨差额', 'num'),
        (12, 'totalAmount', '金额大写', 'rmb'),
    ],
    signs='调出仓：____________    调入仓：____________    审核：____________',
)

TPL['stock-take'] = dict(
    title='盘点单',
    header=[
        (4, 'stockTakeNo', '盘点单号'), (4, 'stockTakeDate', '盘点日期', 'date'),
        (4, 'checkMethod', '盘点方式'),
        (4, 'checkType', '盘点类型'), (4, 'warehouseName', '仓库'),
        (4, 'regionName', '库区'),
        (4, 'handlerName', '盘点人'), (4, 'deptName', '部门'),
        (4, 'linkedBillNo', '关联单号'),
        (12, 'summary', '摘要'), (12, 'remark', '单据备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('批次', 'batchNo', '70px'),
        ('账面数', 'stockQuantity', '56px', 'right', 'sum', 2),
        ('实盘数', 'checkQuantity', '56px', 'right', 'sum', 2),
        ('差异', 'diffQuantity', '52px', 'right', 'sum', 2),
        ('差异金额', 'diffAmount', 'auto', 'right', 'sum', 2),
    ],
    summary=[
        (3, 'totalDiffQuantity', '差异数量', 'num'),
        (3, 'totalDiffAmount', '差异金额', 'num'),
        (3, 'totalItems', '盘点项数'),
        (3, 'printCount', '打印次数'),
    ],
    signs='盘点人：____________    复核：____________    审核：____________',
)

TPL['wh-picking-order'] = dict(
    title='拣货单',
    header=[
        (4, 'taskNo', '拣货任务号'), (4, 'sourceOrderNo', '来源单号'),
        (4, 'sourceType', '来源类型'),
        (4, 'warehouseName', '仓库'), (4, 'customerName', '客户'),
        (4, 'assigneeName', '拣货员'),
        (4, 'priority', '优先级'), (4, 'expectShipTime', '预计发货', 'date'),
        (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('库位', 'locationCode', '80px'),
        ('应拣', 'expectedQuantity', '56px', 'right', 'sum', 2),
        ('实拣', 'pickedQuantity', '56px', 'right', 'sum', 2),
        ('批次', 'batchNo', '70px'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalQuantity', '应拣合计', 'num'),
        (3, 'pickedQuantity', '已拣合计', 'num'),
        (3, 'totalItems', '任务项数'),
        (3, 'assigneeName', '拣货员'),
    ],
    signs='拣货：____________    复核：____________    交接：____________',
)

TPL['wh-shipping-order'] = dict(
    title='发货单',
    header=[
        (4, 'taskNo', '发货任务号'), (4, 'sourceOrderNo', '来源单号'),
        (4, 'customerName', '客户'),
        (4, 'warehouseName', '仓库'), (4, 'carrierName', '物流公司'),
        (4, 'trackingNo', '运单号'),
        (4, 'assigneeName', '发货员'), (4, 'shipTime', '发货时间', 'date'),
        (12, 'remark', '备注'),
    ],
    columns=[
        ('行号', 'lineNo', '40px', 'center'),
        ('商品编码', 'productCode', '86px'),
        ('商品名称', 'productName', 'auto'),
        ('规格', 'productSpec', '70px'),
        ('单位', 'productUnit', '40px', 'center'),
        ('应发数量', 'expectedQuantity', '58px', 'right', 'sum', 2),
        ('扫描数量', 'scannedQuantity', '58px', 'right', 'sum', 2),
        ('确认数量', 'confirmedQuantity', '58px', 'right', 'sum', 2),
        ('批次', 'batchNo', '70px'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (3, 'totalQuantity', '应发合计', 'num'),
        (3, 'scannedQuantity', '已扫合计', 'num'),
        (3, 'totalItems', '任务项数'),
        (3, 'assigneeName', '发货员'),
    ],
    signs='发货人：____________    承运人：____________    客户签收：____________',
)

# ── 配送 ────────────────────────────────────────────────────────────────
TPL['dispatch-task'] = dict(
    title='配送任务单',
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
        ('单价', 'unitPrice', '60px', 'right', None, 2),
        ('金额', 'amount', '72px', 'right', 'sum', 2),
        ('重量', 'weight', '54px', 'right'),
        ('备注', 'remark', 'auto'),
    ],
    summary=[
        (2, 'totalQuantity', '数量合计', 'num'),
        (2, 'goodsAmount', '货品金额', 'num'),
        (2, 'deliveryFee', '配送费', 'num'),
        (2, 'collectOnDelivery', '代收货款', 'num'),
        (2, 'depositAmount', '押金', 'num'),
        (2, 'totalItems', '商品项数'),
        (12, 'goodsAmount', '货品金额大写', 'rmb'),
    ],
    signs='配送人：____________    客户签收：____________    日期：________',
)


def load_catalog():
    with io.open(CATALOG, encoding='utf-8') as f:
        return json.load(f)


def catalog_specs_by_page(catalog):
    result = {}
    root = (catalog.get('scene') or 'DOC').upper()
    for spec in catalog['specs']:
        scene = (spec.get('scene') or root).upper()
        if scene != 'DOC' or len(spec.get('pageCodes') or []) != 1:
            continue
        result[spec['pageCodes'][0]] = spec
    return result


def update_tenant_rows(cur, tenant_id, page, name, template_json):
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
    specs = catalog_specs_by_page(catalog)

    print(f'Wave 1 模板 {len(TPL)} 套，目录命中 '
          f'{sum(1 for p in TPL if p in specs)} 套')
    for page, cfg in TPL.items():
        spec = specs.get(page)
        tpl = build(cfg)
        cols = len(tpl['sections'].get('items', {}).get('columns') or [])
        print(f'  {page:22s} 名称={spec["name"] if spec else "MISSING":24s} '
              f'明细列={cols:2d} 表头字段={len(cfg["header"]):2d}')

    if not apply:
        print('dry-run：未写库。加 --apply 执行。')
        return

    missing = [p for p in TPL if p not in specs]
    if missing:
        raise SystemExit('目录缺少页面: ' + ', '.join(missing))

    conn = psycopg2.connect(**DB)
    cur = conn.cursor()

    # 1) 系统租户：正文升级（名称不变，避免破坏幂等键）
    for page, cfg in TPL.items():
        name = specs[page]['name']
        rows = update_tenant_rows(cur, SYSTEM_TENANT, page, name, build(cfg))
        if rows != 1:
            raise SystemExit(f'系统租户更新行数异常: {page} / {name} -> {rows}')

    conn.commit()
    print(f'系统租户已更新 {len(TPL)} 套')

    # 2) 从系统租户重新生成内置目录（保持「目录 = 系统租户基线」这一口径）
    subprocess.run([sys.executable, str(ROOT / 'tools/print-wave0-build-catalog.py'), '--apply'],
                   check=True, cwd=str(ROOT))

    # 3) 业务租户：按新目录同步正文
    catalog = load_catalog()
    specs = catalog_specs_by_page(catalog)
    for page in TPL:
        name = specs[page]['name']
        rows = update_tenant_rows(cur, BUSINESS_TENANT, page, name, specs[page]['templateJson'])
        if rows != 1:
            raise SystemExit(f'业务租户更新行数异常: {page} / {name} -> {rows}')
    conn.commit()
    print(f'业务租户已同步 {len(TPL)} 套')


if __name__ == '__main__':
    main()


