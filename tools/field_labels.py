# -*- coding: utf-8 -*-
"""字段中文名对照表 —— 供「外链同步 → 字段映射」页做可读说明。

背景（用户 2026-09-29）：「字段映射少一个中文说明，比如联系人啥的，用户看字段也不懂啊！」

说明：
- **源字段**（ql361 接口返回的键，如 `dfullname`）与**目标列**（我们库里的列，如 `customer_name`）
  两边都要中文名，页面才能显示「客户名称 ← 客户名称」这种人话。
- 这里的名字**不是猜的**：凡是本会话真机核对过的（比如 `c_dutyofficer` 是联系人、
  `defaultclerkbfullname` 是部门、`discountmoney1` 是折后成交额），都按核对结果写；
  没有把握的标 `?`，**待业务复核**，不要当成准确值直接对外。
- 改映射或加新字段时，**顺手在这里补中文名**，否则页面上又会退回显示英文字段。
"""

# ── 源字段（ql361 侧）──────────────────────────────────────────────
SOURCE_LABELS = {
    # 单据标识 / 状态
    "billcode": "单据编号", "billid": "单据ID(源)", "billdate": "单据日期",
    "status": "单据状态", "statusname": "状态名称",
    "auditdate": "审核日期", "auditorfullname": "审核人",
    "postdate": "过账日期", "postorfullname": "过账人",
    "creatorfullname": "制单人", "createtime": "创建时间", "modifytime": "修改时间",
    "comment": "摘要", "memo": "备注", "remark": "备注",
    "attachment": "附件",
    # 往来单位
    "dfullname": "客户/供应商名称", "dcode": "客户/供应商编号",
    "d_address": "客户地址", "dlinkman": "客户联系人",
    "dealertypeid": "客户等级ID", "dealertypefullname": "客户等级",
    "dealertype": "客户等级",
    "customerremark": "客户备注", "creditlimit": "信用额度",
    "contactor": "联系人", "c_dutyofficer": "联系人", "cfullname": "经手人（业务员）",
    "c_tel": "联系电话", "c_address": "联系地址", "c_region": "联系区域",
    "c_weixin": "微信", "c_qq": "QQ", "c_mail": "邮箱",
    "comestorecontactor": "到店联系人", "comestorephone": "到店联系电话",
    "dutyofficer": "对方联系人", "bfullname": "部门", "dfullname1": "关联单位",
    "defaultcfullname": "默认业务员", "defaultclerkbfullname": "默认部门",
    "depositbank": "开户行",
    # 金额
    "totalmoney": "金额合计", "totalmoney1": "金额合计(含税)",
    "taxedmoney": "含税金额", "taxmoney": "税额",
    "discountmoney": "折扣金额", "discountmoney1": "折后成交额",
    "discountamount": "优惠金额", "discount": "折扣率", "discountprice": "折扣单价",
    "collectionmoney": "收款金额", "paymoney": "付款金额", "jshjmoney": "结算金额",
    "costmoney": "成本金额", "costgrossprofit": "毛利",
    "couponmoney1": "券抵扣金额", "invoiceamount": "开票金额",
    # 商品明细
    "gcode": "商品货号", "gfullname": "商品名称", "gid": "商品ID(源)",
    "spec": "规格", "model": "型号", "origin": "产地", "brandfullname": "品牌",
    "ufullname": "单位", "bufullname": "大单位", "sfullname": "小单位",
    "barcode": "条码", "imgurl": "商品图片",
    "qty": "数量", "realqty": "实际数量", "availableqty": "可用库存",
    "inqty": "入库数量", "outqty": "出库数量",
    "price": "单价", "taxedprice": "含税单价", "costprice": "成本单价",
    "saleqty": "销售数量", "batchno": "批次号", "batchsinput": "批次录入",
    "expirydate": "到期日期", "producedate": "生产日期",
    # 仓储 / 配送
    "sid": "仓库", "sname": "仓库名称", "sinfullname": "入库仓库",
    "soutfullname": "出库仓库", "locationname": "货位",
    "deliverytypename": "配送方式", "deliverytype": "配送方式编码",
    "routename": "配送线路", "receiver": "收货人", "receiverphone": "收货电话",
    "receiveraddress": "收货地址", "linkman": "联系人",
    # 结算 / 收款
    "paytype": "结算方式", "settlementmethodname": "结算方式名称",
    "accountno": "收款账户", "bankname": "开户行", "easycode": "助记码",
    "ifsettledtext": "结算状态", "settledate": "结算日期",
    "orderbillcode": "来源订单号", "sourcebillcode": "来源单据号",
    "orderno": "订单号", "sourceorderno": "来源单号",
    "reason": "原因", "returnreason": "退货原因",
    "fullname": "名称", "code": "编号", "briefname": "简称", "mnemoniccode": "助记码",
    "isstandard": "是否标品", "shelflife": "保质期", "shelflifetype": "保质期类型",
    "saletaxrate": "销项税率", "saleprice": "销售价", "urtailprice": "零售价",
    "presaleprice": "预售价", "presaleprice1": "预售价1级", "presaleprice2": "预售价2级",
    "presaleprice3": "预售价3级", "presaleprice4": "预售价4级", "presaleprice5": "预售价5级",
    "presaleprice6": "预售价6级", "presaleprice7": "预售价7级", "presaleprice8": "预售价8级",
    "uid": "单位ID(源)", "uname": "单位名称", "urate": "换算率",
    "unitbarcode": "单位条码", "weight": "重量", "volume": "体积", "sonno": "排序号",
    "gnumber": "商品件数", "fulladdr": "详细地址", "address": "地址",
    "tel": "电话", "phone": "手机", "fax": "传真", "email": "邮箱", "website": "网址",
    "taxno": "税号", "legalperson": "法人", "principal": "负责人", "lineno": "行号",
    "c_address_d": "联系地址简称", "afullname1": "辅助属性",
    "totalqty": "数量合计", "totalamount": "金额合计",
    "gift": "赠品", "discountrate": "折扣率", "paydcode": "收付款单号",
    "auditorid": "审核人ID", "auditor": "审核人",
}

# ── 目标列（我们库里的）────────────────────────────────────────────
TARGET_LABELS = {
    # 单据标识 / 日期 / 状态
    "outbound_no": "出库单号", "inbound_no": "入库单号", "return_no": "退货单号",
    "return_doc_no": "退货单号", "exchange_no": "换货单号", "receipt_no": "收款单号",
    "payment_no": "付款单号", "transfer_no": "调拨单号", "damage_no": "报损单号",
    "overflow_no": "报溢单号", "adjust_no": "调价单号", "stock_take_no": "盘点单号",
    "stock_out_no": "出库单号", "pre_receipt_no": "预收款单号",
    "pre_payment_no": "预付款单号", "retail_no": "零售单号", "check_no": "盘点单号",
    "doc_no": "单据编号", "voucher_no": "凭证号", "order_no": "订单号",
    "assemble_no": "组装单号", "source_no": "来源单号", "source_id": "来源单据ID",
    "source_type": "来源类型",
    "outbound_date": "出库日期", "inbound_date": "入库日期", "return_date": "退货日期",
    "bill_date": "单据日期", "order_date": "订单日期", "receipt_date": "收款日期",
    "payment_date": "付款日期", "damage_date": "报损日期", "overflow_date": "报溢日期",
    "adjust_date": "调价日期", "stock_take_date": "盘点日期",
    "stock_out_date": "出库日期", "doc_date": "单据日期", "income_date": "收入日期",
    "voucher_date": "凭证日期", "create_time": "创建时间", "update_time": "更新时间",
    "audit_time": "审核时间", "approved_time": "审批时间", "check_time": "盘点时间",
    "status": "单据状态", "settlement_status": "结算状态", "settle_status": "结算状态",
    "auditor_name": "审核人", "approved_by_name": "审批人", "creator_name": "制单人",
    "bookkeeper_name": "记账人", "bookkeeping_time": "记账时间",
    "handler_name": "经手人", "salesman_name": "经手人", "sales_person_name": "经手人",
    "purchaser_name": "经手人（采购员）", "buyer_name": "采购员",
    "dept_name": "部门", "summary": "摘要", "remark": "备注",
    "attachment": "附件", "version_no": "版本号", "cancel_reason": "取消原因",
    # 往来单位
    "customer_name": "客户名称", "customer_code": "客户编号", "customer_level": "客户等级",
    "supplier_name": "供应商名称", "supplier_no": "供应商编号",
    "partner_name": "往来单位名称", "partner_code": "往来单位编号",
    "receiver_name": "收货人", "contact_name": "联系人", "contact_phone": "联系电话",
    "contact_address": "联系地址", "handler_id": "经手人ID", "dept_id": "部门ID",
    "customer_remark": "客户备注", "partner_id": "往来单位ID",
    # 金额
    "total_amount": "金额合计", "total_amount_with_tax": "含税金额合计",
    "tax_amount": "税额", "bill_amount": "折后成交额", "discount_amount": "优惠金额",
    "receipt_amount": "收款金额", "payment_amount": "付款金额",
    "pre_receipt_amount": "预收款金额", "pre_payment_amount": "预付款金额",
    "total_adjust_amount": "调价金额", "total_diff_amount": "差异金额",
    "amount": "金额", "line_amount": "行金额", "line_no": "行号",
    "paid_amount": "已付/已收金额", "remaining_amount": "未结金额",
    "received_amount": "已收金额", "cost_amount": "成本金额",
    "cod_amount": "代收金额", "gross_profit": "毛利", "net_amount": "净额",
    # 商品明细
    "product_code": "商品货号", "product_name": "商品名称", "product_id": "商品ID",
    "product_spec": "规格", "specification": "规格", "model": "型号", "origin": "产地",
    "brand": "品牌", "unit": "单位", "barcode": "条码", "image": "商品图片",
    "image_url": "商品图片", "quantity": "数量", "available_stock": "可用库存",
    "book_stock": "账面库存", "unit_price": "单价", "unit_price_with_tax": "含税单价",
    "cost_price": "成本单价", "retail_price": "零售价", "wholesale_price": "批发价",
    "min_sale_price": "最低售价", "batch_no": "批次号", "batch_code": "批次号",
    "production_date": "生产日期", "expiry_date": "到期日期", "validity_date": "有效期",
    "big_pack": "大包装", "medium_pack": "中包装", "small_pack": "小包装",
    "small_unit": "小单位", "conversion_rate": "换算率", "warehouse_name": "仓库",
    "warehouse_id": "仓库ID", "location": "货位", "spec": "规格",
    "level": "层级", "direction": "余额方向", "subject_code": "科目编号",
    "subject_name": "科目名称", "subject_type": "科目类型", "is_leaf": "是否末级",
    "mnemonic_code": "助记码", "parent_id": "上级ID", "category": "分类",
    "category_id": "分类ID", "category_code": "分类编号", "category_name": "分类名称",
    "sort_order": "排序号", "account_name": "账户名称", "bank_account": "银行账号",
    "bank_name": "开户行", "balance": "余额", "easy_code": "助记码",
    "opening_receivable": "期初应收", "opening_payable": "期初应付",
    "opening_pre_received": "期初预收", "opening_prepaid": "期初预付",
    "current_debt": "当前欠款", "credit_limit": "信用额度",
    "period_code": "期间编码", "period_year": "会计年度", "period_month": "会计月份",
    "start_date": "开始日期", "end_date": "结束日期", "reason": "原因",
}


def cn_source(field: str) -> str:
    """源字段中文名；没有登记时**原样返回字段名**（页面至少还能看出是哪个字段）。"""
    return SOURCE_LABELS.get(field, field)


def cn_target(col: str) -> str:
    """目标列中文名；没有登记时原样返回列名。"""
    return TARGET_LABELS.get(col, col)
