"""
ql361 ERP → AI-Ready 数据字段映射配置

定义 ql361.com 系统 19 种单据类型到 AI-Ready ERP 业务表的完整字段映射。
所有 ql361 单据共享相同的头部字段结构，通过 billtype 区分业务类型。

★ 核心设计：**「源字段 → 目标列候选列表」**，而不是「源字段 → 单个目标列」。
  原因：同一份源数据要写进 11 张目标表，而它们的列名并不统一——
  `erp_sale_outbound` 的金额列叫 `total_amount`，`erp_receipt` 叫 `receipt_amount`，
  `erp_payment` 叫 `payment_amount`；日期列有的叫 `order_date`、有的叫 `bill_date`。
  写死单列名 ⇒ 目标表没这一列 ⇒ `_filter_by_columns` 静默丢弃 ⇒ **金额/日期整列丢失且不报错**
  （2026-09-28 实测：801 收款单 4.3 万条的金额列就是 `receipt_amount`，全空）。
  给出候选列表后，由目标表实际列自动裁剪，一份映射适配全部目标表。

映射规则说明:
  - billcode      → *_no            (单据编号)
  - billdate      → *_date / bill_date (单据日期)
  - dfullname     → customer_name / supplier_name (对方单位名称，按表自动选)
  - totalmoney    → 原价合计；discountmoney1 → **折后成交额**（不是折扣额！）
  - discountamount→ 真正的优惠金额
  - status        → status
  - soutfullname  → 出库仓库；sinfullname → 入库仓库
"""
from __future__ import annotations

from typing import Any, Dict, List, Optional, Tuple

# 头部映射条目类型：(ql361 源字段, [目标列候选...], 转换函数名或 None)
HeaderRule = Tuple[str, List[str], Optional[str]]
# 明细映射条目类型：(ql361 明细行字段, [目标列候选...], 转换函数名或 None)
DetailRule = Tuple[str, List[str], Optional[str]]


# ========================================================================
# 字段值转换函数
# ========================================================================

def _to_float(value: Any) -> Optional[float]:
    """转换为浮点数；无法转换或 None 时返回 None"""
    if value is None:
        return None
    try:
        return float(str(value).replace(",", ""))
    except (ValueError, TypeError):
        return None


def _to_int(value: Any) -> Optional[int]:
    """
    转换为整数；无法转换或 None 时返回 None。

    ⚠️ 先试精确 `int()`：源系统里的 id（billid、gid、sid…）可能是 61 位雪花，
    经 float 中转会丢掉末位（`int(float("2104228493089542145")) == ...144`）。
    """
    if value is None:
        return None
    s = str(value).strip()
    try:
        return int(s)
    except (ValueError, TypeError):
        pass
    try:
        return int(float(s))
    except (ValueError, TypeError):
        return None


def _to_bool(value: Any) -> Optional[bool]:
    """转换为布尔；ql361 里 1/0、'1'/'0'、true/false 都出现过"""
    if value is None or value == "":
        return None
    if isinstance(value, bool):
        return value
    s = str(value).strip().lower()
    if s in ("1", "true", "t", "yes", "y"):
        return True
    if s in ("0", "false", "f", "no", "n"):
        return False
    return None


def _to_str(value: Any) -> Optional[str]:
    """转换为字符串；None 输入返回 None"""
    if value is None:
        return None
    return str(value)


def _to_date(value: Any) -> Optional[str]:
    """转换为日期字符串 YYYY-MM-DD；处理 ql361 常见的 '2026-05-23 14:30:00' 格式"""
    if value is None:
        return None
    s = str(value).strip()
    if not s:
        return None
    # ql361 用 '1990-01-01' / '1970-01-01' 表示「无日期」
    if s[:10] in ("1900-01-01", "1970-01-01", "1990-01-01"):
        return None
    return s[:10]


def _to_datetime(value: Any) -> Optional[str]:
    """转换为 'YYYY-MM-DD HH:MM:SS'，供 timestamp 列使用"""
    if value is None:
        return None
    s = str(value).strip()
    if not s or s[:10] in ("1900-01-01", "1970-01-01", "1990-01-01"):
        return None
    return s[:19] if len(s) >= 19 else s


def _upper(value: Any) -> Optional[str]:
    """转换为大写"""
    if value is None:
        return None
    return str(value).upper()


def _lower(value: Any) -> Optional[str]:
    """转换为小写"""
    if value is None:
        return None
    return str(value).lower()


def _none_if_empty(value: Any) -> Optional[Any]:
    """空字符串转换为 None，其余保持原值"""
    if value is None:
        return None
    if isinstance(value, str) and value.strip() == "":
        return None
    return value


def _sum_pair(a: Any) -> Optional[float]:
    """占位：保持 _TRANSFORM_MAP 可扩展（未使用）"""
    return _to_float(a)


# 转换函数注册表，供 transform_value() 按名查找
_TRANSFORM_MAP: Dict[str, Any] = {
    "to_float": _to_float,
    "to_int": _to_int,
    "to_bool": _to_bool,
    "to_str": _to_str,
    "to_date": _to_date,
    "to_datetime": _to_datetime,
    "upper": _upper,
    "lower": _lower,
    "none_if_empty": _none_if_empty,
}


# ========================================================================
# 单据类型 → AI-Ready 目标表映射
# 每个条目 = [主表, ...明细表]
# map_ql361_to_ai_ready() 返回主表映射
# ========================================================================

BILL_TYPE_TABLE_MAPPING: Dict[str, List[str]] = {
    # ── 销售 ──
    "601": ["erp_sale_outbound", "erp_sale_outbound_item"],          # 销售出库单
    # ⚠️ 602/603/605 原先全指向 `erp_sale_outbound`（与 601 同表）——**错的**：
    #    退货单/换货单/退货申请写进出库单表会与真实出库单混在一起（同一张表两种单据）。
    #    项目里本来就有专门的表，按字段语义对齐：
    #      602 销售退货单   → erp_sale_return_doc（有 return_doc_no / warehouse_id / handler_id，是执行单）
    #      603 销售换货单   → erp_sale_exchange（有 exchange_no）
    #      605 销售退货申请 → erp_sale_return（有 applicant_id / apply_time / return_type，是申请单）
    "602": ["erp_sale_return_doc", "erp_sale_return_doc_item"],      # 销售退货单
    "603": ["erp_sale_exchange", "erp_sale_exchange_item"],          # 销售换货单
    "604": ["erp_sale_order", "erp_sale_order_item"],                # 销售订单
    "605": ["erp_sale_return", "erp_sale_return_item"],              # 销售退货申请单
    "607": ["erp_retail_order", "erp_retail_order_item"],            # 零售单
    "612": ["erp_sale_pre_order", "erp_sale_pre_order_item"],        # 预订货单
    # ── 采购 ──
    "501": ["erp_purchase_inbound", "erp_purchase_inbound_item"],   # 采购入库单
    "502": ["erp_purchase_return"],                                  # 采购退货单
    "504": ["erp_purchase_order"],                                   # 采购订单
    # ── 库存 ──
    "702": ["erp_stock_transfer"],                                   # 调拨单
    "705": ["erp_stock_damage"],                                     # 报损单
    "706": ["erp_stock_overflow"],                                   # 报溢单
    "707": ["erp_stock_cost_adjust"],                                # 成本调价单
    "709": ["erp_stock_take"],                                       # 抽盘
    "711": ["erp_stock_out"],                                        # 其他出库单
    # ⚠️ 715 借出单原先也挤在 `erp_stock_out`（与 711 同表），但项目里有**专门的借出表**：
    #    `wms_borrow_order`（有 order_no / direction 借出借入方向 / borrow_date /
    #    expected_return_date / returned_quantity —— 是"要还"的资产，与"其他出库"的
    #    一次性消耗性质不同）。混在一起会让借出单看起来像永久出库、也无法跟踪归还。
    "715": ["wms_borrow_order", "wms_borrow_order_item"],            # 借出单
    "733": ["erp_stock_assemble", "erp_stock_assemble_item"],        # 组装单
    # ── 资金 / 往来 ──
    "801": ["erp_receipt"],                                          # 收款单
    "802": ["erp_payment"],                                          # 付款单
    "803": ["finance_receivable"],                                   # 应收增加单
    "804": ["finance_receivable"],                                   # 应收减少单
    "805": ["finance_payable"],                                      # 应付增加单
    "806": ["finance_payable"],                                      # 应付减少单
    "807": ["erp_pre_receipt"],                                      # 预收款单
    "808": ["erp_pre_payment"],                                      # 预付款单
    "809": ["erp_pre_receipt"],                                      # 预订货收款单
    # ── 财务 ──
    "901": ["erp_cash_transfer"],                                    # 提现存现转款单
    "903": ["erp_expense_doc"],                                      # 费用单
    "904": ["fin_other_income_doc"],                                 # 其他收入单
    "905": ["finance_voucher", "finance_voucher_item"],              # 会计凭证
}

# 单据类型 → 目标表上「本次同步来源」的标注值（写进 source_type / source_order 等）
BILL_TYPE_SOURCE_LABEL: Dict[str, str] = {
    "601": "ql361销售出库", "602": "ql361销售退货", "603": "ql361销售换货",
    "604": "ql361销售订单", "605": "ql361退货申请", "607": "ql361零售",
    "612": "ql361预订货单",
    "501": "ql361采购入库", "502": "ql361采购退货", "504": "ql361采购订单",
    "702": "ql361调拨", "705": "ql361报损", "706": "ql361报溢",
    "707": "ql361成本调价", "709": "ql361抽盘", "711": "ql361其他出库",
    "801": "ql361收款", "802": "ql361付款",
    "803": "ql361应收增加", "804": "ql361应收减少",
    "805": "ql361应付增加", "806": "ql361应付减少",
    "807": "ql361预收款", "808": "ql361预付款", "809": "ql361预订货收款",
    "901": "ql361提现转款", "903": "ql361费用", "904": "ql361其他收入",
    "905": "ql361会计凭证",
}


# ========================================================================
# 通用头部映射（19 种单据共享；差异由 BILL_TYPE_HEADER_OVERRIDES 覆盖）
# ========================================================================
#
# 目标列候选「全列一遍」是安全的：目标表没有的列会被 _filter_by_columns 丢掉，
# 且同一目标列若被多条规则命中，**只写非 None 值**（后面的精确规则覆盖前面的泛化规则）。
COMMON_HEADER_FIELDS: List[HeaderRule] = [
    # ── 单据标识 ──
    # ⚠️ 刻意**不**含 `order_no` / `receipt_date` / `payment_date`：
    #    这些列名在别的表里另有含义（erp_receipt.order_no 是「关联业务单号」、
    #    erp_sale_order.payment_date 是「付款日期」），列进候选就会被误写。
    #    真正以它们作单据号/单据日期的类型，在 BILL_TYPE_HEADER_OVERRIDES 里单独声明。
    ("billcode",            ["outbound_no", "inbound_no", "return_no",
                             "receipt_no", "payment_no", "transfer_no",
                             "damage_no", "overflow_no", "adjust_no", "stock_take_no",
                             "stock_out_no", "pre_receipt_no", "pre_payment_no",
                             "retail_no", "check_no", "doc_no", "voucher_no"], "to_str"),
    ("billdate",            ["outbound_date", "order_date", "inbound_date", "return_date",
                             "bill_date", "damage_date", "overflow_date", "adjust_date",
                             "stock_take_date", "stock_out_date", "doc_date",
                             "income_date", "voucher_date"], "to_date"),
    ("status",              ["status"], "to_int"),

    # ── 对方单位（销售单→customer_*，采购单→supplier_*，靠目标表列裁剪自动选）──
    ("dfullname",           ["customer_name", "supplier_name", "partner_name"], "to_str"),
    ("dcode",               ["customer_code", "supplier_no", "partner_code"], "to_str"),
    ("dealertypefullname",  ["customer_level", "customer_grade_name"], "to_str"),
    ("dealertypeid",        ["customer_grade_code"], "to_str"),

    # ── 金额（**关键**：不同目标表金额列名不同，这里全列候选）──
    ("totalmoney",          ["total_amount", "receipt_amount", "payment_amount",
                             "pre_receipt_amount", "pre_payment_amount",
                             "total_adjust_amount", "total_diff_amount", "amount"], "to_float"),
    ("taxmoney",            ["tax_amount"], "to_float"),
    ("taxedmoney",          ["total_amount_with_tax"], "to_float"),
    # discountmoney1 是**折后成交额**（≈ totalmoney），不是折扣额 —— 见文件头说明
    ("discountmoney1",      ["bill_amount", "final_amount"], "to_float"),
    ("discountamount",      ["discount_amount"], "to_float"),
    ("premoney",            ["received_amount", "paid_amount"], "to_float"),
    ("jshjmoney",           ["settled_amount"], "to_float"),

    # ── 数量 / 物理属性 ──
    ("qty",                 ["total_quantity"], "to_float"),
    ("outqty",              ["shipped_quantity"], "to_float"),
    ("returnqty",           ["return_quantity"], "to_float"),
    ("weight",              ["total_weight", "weight"], "to_float"),
    ("volume",              ["total_volume", "volume"], "to_float"),
    ("print_count",         ["print_count"], "to_int"),

    # ── 仓库（出库仓 → warehouse_name/from_warehouse_name；入库仓 → to_warehouse_name）──
    # 仓库：出库仓 → warehouse_name / from_warehouse_name；入库仓 → to_warehouse_name。
    # 仓库**编码**列（soutcode/sincode）在各业务表都没有对应列 ⇒ 只进 ext_info。
    ("soutfullname",        ["warehouse_name", "from_warehouse_name"], "to_str"),
    ("sinfullname",         ["to_warehouse_name"], "to_str"),

    # ── 人员 / 部门 ──
    # bfullname 实测为**部门**（如 '管理部'），早期误映射为 salesman_name
    ("bfullname",           ["dept_name", "department_name"], "to_str"),
    ("dutyofficer",         ["salesman_name", "sales_person_name"], "to_str"),
    ("creatorfullname",     ["creator_name", "create_by_name"], "to_str"),
    ("postorfullname",      ["bookkeeper_name", "poster_name"], "to_str"),
    ("postdate",            ["bookkeeping_time", "poster_time"], "to_datetime"),
    ("auditorfullname",     ["auditor_name", "approved_by_name"], "to_str"),
    ("auditdate",           ["audit_time", "approved_time"], "to_datetime"),

    # ── 联系人 / 收货信息 ──
    ("contactor",           ["contact_name"], "to_str"),
    ("phone",               ["contact_phone", "receiver_phone"], "to_str"),
    ("comestorecontactor",  ["receiver_name"], "to_str"),
    ("comestorephone",      ["receiver_phone"], "to_str"),
    ("d_address",           ["shipping_address", "contact_address"], "to_str"),
    ("storeaddr",           ["shipping_address"], "to_str"),

    # ── 往来银行 / 税号 / 授信 ──
    ("afullname1",          ["bank_name"], "to_str"),
    ("accountno",           ["bank_account"], "to_str"),
    ("depositbank",         ["bank_name"], "to_str"),
    ("taxno",               ["tax_no"], "to_str"),
    ("creditlimit",         ["credit_limit"], "to_float"),

    # ── 结算 / 配送 ──
    ("settlementmethodname",["settlement_method"], "to_str"),
    ("deliverytypename",    ["delivery_method"], "to_str"),
    ("rfullname",           ["delivery_route", "region"], "to_str"),
    ("expressno",           ["waybill_no"], "to_str"),
    ("freightmoney",        ["shipping_fee", "freight"], "to_float"),
    ("collectionmoney",     ["cod_amount"], "to_float"),
    ("couponmoney1",        ["coupon_amount"], "to_float"),
    ("promotionmoney1",     ["promo_discount"], "to_float"),

    # ── 关联单据 / 来源 ──
    ("orderbillcode",       ["source_bill_no", "purchase_order_no"], "to_str"),
    ("sourcebillcode",      ["source_order", "source_bill_no", "source_no"], "to_str"),
    ("sourcebilltype",      ["source_type"], "to_int"),

    # ── 备注 / 附件 / 单据类型 ──
    ("remark",              ["remark"], "none_if_empty"),
    ("comment",             ["summary", "order_remark", "buyer_remark"], "none_if_empty"),
    ("customerremark",      ["customer_remark"], "none_if_empty"),
    ("attachment",          ["attachment"], "none_if_empty"),
    ("paytype",             ["payment_method"], "to_str"),
    ("paytypename",         ["payment_method"], "to_str"),
    ("ifsettledtext",       ["settle_status"], "to_str"),
    # stfullname（'正常销售'）无对应业务列（erp_sale_order.sale_type 是 Integer 枚举）
    # ⇒ 只进 ext_info，不映射。
]


# ========================================================================
# 各单据类型的差异覆盖
# ========================================================================
#
# 只在「通用映射放不对」时写这里。放在通用映射**之后**应用，
# 因此可以修正通用映射给出的错误落点。
BILL_TYPE_HEADER_OVERRIDES: Dict[str, List[HeaderRule]] = {
    # 采购入库单：对方是供应商；仓库是**入库仓**
    "501": [
        ("sinfullname", ["warehouse_name"], "to_str"),
        ("orderbillcode", ["order_no"], "to_str"),
        ("dfullname",   ["supplier_name"], "to_str"),
    ],
    # 采购退货单：对方是供应商；退货**出库仓**是 soutfullname
    "502": [
        ("soutfullname", ["warehouse_name"], "to_str"),
        ("dmemo",        ["reason"], "to_str"),
        ("orderbillcode", ["purchase_order_no"], "to_str"),
    ],
    # 采购订单：对方是供应商；单据号列叫 order_no
    "504": [
        ("soutfullname", ["warehouse_name"], "to_str"),
        ("billcode",     ["order_no"], "to_str"),
        ("orderbillcode", ["purchase_order_no", "order_no"], "to_str"),
    ],
    # 销售订单：erp_sale_order 的单据号列是 order_no
    "604": [
        ("billcode", ["order_no"], "to_str"),
    ],
    # 销售单 / POS：同样落 erp_sale_order
    "607": [
        ("billcode", ["order_no"], "to_str"),
    ],
    # 计工凭证：占位落在 erp_purchase_order
    "905": [
        ("billcode", ["order_no"], "to_str"),
    ],
    # 销售退货单（602）：货退**回**仓库（sinfullname），出库仓不适用
    "602": [
        ("sinfullname", ["warehouse_name"], "none_if_empty"),
        ("soutfullname", ["warehouse_name"], None),   # 置空，避免覆盖上一行的正确值
        ("orderbillcode", ["order_no"], "to_str"),
    ],
    # 销售退货申请单（605）：同上，货将退回 sinfullname 仓库
    "605": [
        ("sinfullname", ["warehouse_name"], "none_if_empty"),
        ("returnreason", ["reason"], "to_str"),
        ("orderbillcode", ["order_no"], "to_str"),
    ],
    # 调拨单 / 库存中转：调出仓 → from_，调入仓 → to_
    "702": [
        ("billdate", ["bill_date"], "to_date"),
        ("soutfullname", ["from_warehouse_name"], "to_str"),
        ("sinfullname",  ["to_warehouse_name"], "to_str"),
    ],
    "901": [
        ("billdate", ["bill_date"], "to_date"),
        ("soutfullname", ["from_warehouse_name"], "to_str"),
        ("sinfullname",  ["to_warehouse_name"], "to_str"),
    ],
    # 报损单（903）：只有报损仓（soutfullname）
    "903": [
        ("billdate", ["bill_date"], "to_date"),
        ("soutfullname", ["from_warehouse_name"], "to_str"),
    ],
    # 销售出库 / 换货 / 领料出库：单号列 outbound_no（通用已含），
    # 这里的 order_no 是「关联销售订单号」，由 orderbillcode 填
    "601": [
        ("orderbillcode", ["order_no"], "to_str"),
    ],
    "603": [
        ("orderbillcode", ["order_no"], "to_str"),
    ],
    "904": [
        ("dfullname", ["receiver_name"], "to_str"),
        ("dcode",     [], None),
        ("orderbillcode", ["order_no"], "to_str"),
    ],
    # 收款单：对方是客户，日期列 receipt_date。
    # ⚠️ 收款方式列**也叫 payment_method**（erp_receipt 表里没有 receipt_method，
    #    写错列名不会报错、只会被静默裁掉 —— 表现是"收款方式一直是空的"）。
    "801": [
        ("billdate",    ["receipt_date"], "to_date"),
        ("paytype",     ["payment_method"], "to_str"),
        ("paytypename", ["payment_method"], "to_str"),
        ("orderbillcode", ["order_no"], "to_str"),
    ],
    # 付款单：对方是供应商，日期列 payment_date
    "802": [
        ("billdate",    ["payment_date"], "to_date"),
        ("paytype",     ["payment_method"], "to_str"),
        ("paytypename", ["payment_method"], "to_str"),
        ("orderbillcode", ["order_no"], "to_str"),
    ],
    # ── 2026-09-28 新增/纠正的类型 ──
    # 612 预订货单：erp_sale_pre_order 的单号列叫 order_no（不在通用候选里）
    "612": [
        ("billcode", ["order_no"], "to_str"),
    ],
    # 803/804 应收增减、805/806 应付增减：finance_receivable / finance_payable
    # 是「由源单据生成的往来台账」，没有独立单据号列 —— 把 ql361 的单号写进 source_no，
    # 并登记到 MAIN_UNIQUE_KEYS 保证幂等（否则重跑会重复累加往来金额）。
    "803": [
        ("billcode", ["source_no"], "to_str"),
        # 往来调整单必须同时存 billid：ql361 的**红冲单与原单共用单据号**，
        # 只存 source_no 的话两张单在唯一键上会互相覆盖（只剩一张）。
        ("billid", ["source_id"], "to_int"),
    ],
    "804": [
        ("billcode", ["source_no"], "to_str"),
        ("billid", ["source_id"], "to_int"),
    ],
    "805": [
        ("billcode", ["source_no"], "to_str"),
        ("billid", ["source_id"], "to_int"),
    ],
    "806": [
        ("billcode", ["source_no"], "to_str"),
        ("billid", ["source_id"], "to_int"),
    ],
}


# ========================================================================
# 单据状态翻译（ql361 → 我们）
# ========================================================================
#
# ⚠️ **两边的状态编码毫无关系，直接搬会把状态写废**：
#   ql361（实测 601 销售出库单，接口同时返回 `statusname` 可直接看）：
#       10 = 草稿 / 11 = 审核中 / 20 = 已记账
#   我们的 `OutboundStatus`（erp-sales）：
#       0 草稿 → 1 待审批 → 2 已审批 → 3 待拣货 → 4 拣货中 → 5 已拣货 →
#       6 待打包 → 7 打包中 → 8 已打包 → 9 待发货 → 10 已发货 → 11 已完成 → 12 已取消
#
# 原实现是 `("status", ["status"], "to_int")` 直搬 ⇒ 4 万条销售出库单全写成 `20`，
# 而 20 不在我们的字典里（页面显示不出状态，按 status=11 统计的口径也全落空）。
#
# 语义对齐的依据：用户口径「**单据实际过账才导致库存发生变化、应收应付实际变化**」，
# 而 `SaleOutboundMapper` 的统计条件正是 `WHERE status = 11` —— 所以
# ql361 的「已记账」= 我们的「已完成(11)」。
#
# 下面按**目标表各自的状态机**翻译；没有登记的表不动（宁可保持原值，也别乱写）。

# ql361 状态码 → 语义
QL361_STATUS_SEMANTIC: Dict[int, str] = {
    10: "draft",       # 草稿
    11: "in_review",   # 审核中
    20: "posted",      # 已记账（= 过账）
}

# ql361 中文状态名 → 语义（接口直接返回 statusname，比数字更稳，作为首选依据）
QL361_STATUS_NAME_SEMANTIC: Dict[str, str] = {
    "草稿": "draft",
    "审核中": "in_review",
    "已记账": "posted",
    "已作废": "void",
    "作废": "void",
}

# 目标表 → {语义: 该表状态机的码}
STATUS_SEMANTIC_BY_TABLE: Dict[str, Dict[str, int]] = {
    "erp_sale_outbound": {
        "draft": 0,       # DRAFT 草稿
        "in_review": 1,   # PENDING_APPROVAL 待审批
        "posted": 11,     # COMPLETED 已完成（统计口径 `status = 11`）
        "void": 12,       # CANCELLED 已取消
    },
}


def translate_status(table: str, record: Dict[str, Any]) -> None:
    """
    就地翻译单据状态：把 ql361 的 `status` 换成目标业务表的 `status`。

    优先用源端返回的 `statusname`（中文名，语义明确），没有再用数字查表。
    目标表未登记、或源状态没命中映射时**保持原值不动** —— 未知状态宁可留着让人看得见，
    也不要猜一个值盖上去（猜错会让「已过账」看起来像「草稿」）。

    Args:
        table:  目标主表名（决定用哪套状态机）
        record: 源记录（就地修改）
    """
    table_map = STATUS_SEMANTIC_BY_TABLE.get(table)
    if not table_map:
        return

    semantic: Optional[str] = None
    name = record.get("statusname") or record.get("billstatusname")
    if name:
        semantic = QL361_STATUS_NAME_SEMANTIC.get(str(name).strip())
    if semantic is None:
        raw = record.get("status")
        try:
            semantic = QL361_STATUS_SEMANTIC.get(int(raw))
        except (TypeError, ValueError):
            semantic = None
    if semantic is None:
        return

    target = table_map.get(semantic)
    if target is not None:
        record["status"] = target


# ========================================================================
# 公共辅助函数
# ========================================================================

def transform_value(value: Any, transform_name: Optional[str] = None) -> Any:
    """
    对字段值应用转换函数。

    Args:
        value:          原始值
        transform_name: 转换函数名称（见 _TRANSFORM_MAP 键）
                        None 表示不做转换，直接返回原值

    Returns:
        转换后的值
    """
    if transform_name is None:
        return value
    func = _TRANSFORM_MAP.get(transform_name)
    if func is None:
        return value
    return func(value)


def header_rules(bill_type: str) -> List[HeaderRule]:
    """通用头部映射 + 本类型的差异覆盖（覆盖项在后，故可修正前者的落点）"""
    return list(COMMON_HEADER_FIELDS) + list(BILL_TYPE_HEADER_OVERRIDES.get(bill_type, []))


def map_ql361_to_ai_ready(bill_type: str, record: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    """
    将一条 ql361 单据记录映射为 AI-Ready 目标表数据。

    Args:
        bill_type: 单据类型代码（如 "601", "702"）
        record:    ql361 API 返回的原始记录字典（列表行与详情 header 合并后的结果）

    Returns:
        {
            "table": "erp_sale_outbound",  # 目标表名
            "data": {"outbound_no": "...", "total_amount": 244.0, ...}
        }
        如果 bill_type 无对应映射，返回 None。

    Notes:
        - 返回值里**可能带上目标表并不存在的列名**（候选列），由调用方的
          `_filter_by_columns` 按目标表实际列裁剪 —— 这是刻意设计，见文件头。
        - 只有非 None 的值会写入；后写的精确规则覆盖先写的泛化规则。
        - tenant_id 需由调用层注入；customer_id / product_id 等外键由解析器补。
    """
    tables = BILL_TYPE_TABLE_MAPPING.get(bill_type)
    if not tables:
        return None

    target_table = tables[0]  # 第一个是主表

    data: Dict[str, Any] = {}
    for ql361_field, targets, transform_name in header_rules(bill_type):
        if not targets:
            continue
        raw = record.get(ql361_field)
        if raw is None or (isinstance(raw, str) and raw.strip() == ""):
            continue
        value = transform_value(raw, transform_name)
        if value is None:
            continue
        for col in targets:
            data[col] = value

    return {
        "table": target_table,
        "data": data,
    }


# ========================================================================
# 单据**明细行**字段映射（ql361 getfulldata 的 body 行 → erp_*_item）
# ========================================================================
#
# 为什么必须单独一份、不能复用主表映射：
# 列表接口 `getdatalist` 返回的是**单据头**（97 个字段，没有商品行）；
# 商品行只能从详情接口 `getfulldata` 的 `body` 里取（**每行 327 个字段**，字段名与头部完全不同）。
# 2026-09-28 实测的后果：拿主表映射去套明细表 ⇒ 商品/数量/单价全空，
# 而整单金额因字段名巧合被塞进了 `discount_amount`（244.00 落进折扣列）。
#
# 各单据类型的商品行结构一致（都是 ql361 的商品明细行），故共用一份；
# 目标列名不统一的问题同样用「候选列表 + 按目标表裁剪」解决
# （如规格列：erp_sale_order_item 叫 specification，erp_sale_outbound_item 叫 product_spec）。
DETAIL_FIELD_MAPPINGS: Dict[str, List[DetailRule]] = {
    "*": [
        # ── 商品标识 ──
        ("gcode",         ["product_code", "item_code"],       "none_if_empty"),
        ("gfullname",     ["product_name"],                    "none_if_empty"),
        ("barcode",       ["barcode"],                         "none_if_empty"),
        ("minibarcode",   ["small_unit_barcode"],              "none_if_empty"),
        # ⚠️ 图片链接：ql361 给的是绝对 URL（https://img1.ql361.com/...）。
        #    先原样落库；图片本地化阶段会下载并改写为本地地址（见 image_localizer）。
        ("imgurl",        ["image", "image_url"],              "none_if_empty"),

        # ── 规格 / 品牌 / 产地 ──
        ("spec",          ["specification", "product_spec"],   "none_if_empty"),
        ("model",         ["model"],                           "none_if_empty"),
        ("origin",        ["origin"],                          "none_if_empty"),
        ("brandfullname", ["brand"],                           "none_if_empty"),
        ("shelflife",     ["shelf_life"],                      "to_str"),

        # ── 单位 ──
        ("nufullname",    ["unit", "product_unit"],            "none_if_empty"),
        ("mufullname",    ["small_unit"],                      "none_if_empty"),
        ("bufullname",    ["pricing_unit"],                    "none_if_empty"),

        # ── 货位 / 区域 ──
        ("gpcode",        ["location"],                        "none_if_empty"),
        ("sacode",        ["area"],                            "none_if_empty"),

        # ── 批号 / 生产日期 / 有效期 ──
        ("batchno",       ["batch_code", "batch_no"],          "none_if_empty"),
        ("batchsinput",   ["production_date"],                 "to_date"),
        ("expiredate",    ["expiry_date", "validity_date"],    "to_date"),

        # ── 数量（订货 / 出库 / 入库 / 拣货 / 未完成）──
        ("qty",           ["quantity", "order_quantity"],      "to_float"),
        ("outqty",        ["outbound_quantity", "shipped_quantity",
                           "shipped_quantity_detail"],         "to_float"),
        ("pickqty",       ["picked_quantity"],                 "to_float"),
        ("inqty",         ["inbound_quantity"],                "to_float"),
        ("unfinishedoutqty", ["unshipped_quantity", "pending_quantity"], "to_float"),

        # ── 小单位 / 包装 ──
        ("mqty",          ["small_unit_quantity"],             "to_float"),
        ("packagevalue1", ["big_pack"],                        "to_float"),
        ("packagevalue2", ["mid_pack"],                        "to_float"),
        ("packagevalue3", ["small_pack"],                      "to_float"),
        ("qtyrate",       ["conversion_relation"],             "to_str"),

        # ── 价格 ──
        ("price",         ["unit_price"],                      "to_float"),
        ("mprice",        ["small_unit_price"],                "to_float"),
        ("taxedprice",    ["unit_price_with_tax"],             "to_float"),
        ("initmprice",    ["original_price"],                  "to_float"),
        ("discountprice", ["discounted_unit_price"],           "to_float"),
        ("retailprice",   ["retail_price"],                    "to_float"),
        ("recentsaleprice", ["latest_sale_price"],             "to_float"),
        ("presaleprice",  ["wholesale_price"],                 "to_float"),
        ("costprice",     ["cost_price"],                      "to_float"),

        # ── 金额 ──
        ("totalmoney",    ["amount", "line_amount"],           "to_float"),
        ("taxedmoney",    ["amount_with_tax"],                 "to_float"),
        ("taxmoney",      ["tax_amount"],                      "to_float"),
        ("discountamount", ["discount_amount"],                "to_float"),
        ("discountmoney", ["discounted_amount"],               "to_float"),
        ("discountmoney1", ["favorable_amount"],               "to_float"),
        ("costmoney",     ["cost_amount"],                     "to_float"),
        ("costgrossprofit", ["gross_profit"],                  "to_float"),

        # ── 折扣 / 税率 ──
        ("discount",      ["discount_rate", "discount_percent"], "to_float"),
        ("saletaxrate",   ["tax_rate"],                        "to_float"),

        # ── 库存快照 ──
        ("phqty",         ["book_stock"],                      "to_float"),
        ("availableqty",  ["available_stock"],                 "to_float"),

        # ── 赠品 / 积分 ──
        ("isgift",        ["gift"],                            "to_bool"),
        ("exchangedscore", ["exchange_points"],                "to_float"),
        ("usedscore",     ["used_points"],                     "to_float"),

        # ── 物理属性 / 备注 ──
        ("volume",        ["volume"],                          "to_float"),
        ("weight",        ["weight"],                          "to_float"),
        ("remark",        ["remark"],                          "none_if_empty"),
        ("comment",       ["line_attribute"],                  "none_if_empty"),
    ],
}


def map_detail_row(bill_type: str, row: Dict[str, Any]) -> Dict[str, Any]:
    """
    把 ql361 的一条**商品明细行**映射成目标明细表的列值。

    Args:
        bill_type: 单据类型（当前各类型共用一份映射，保留参数以便将来分化）
        row: `getfulldata` 返回的 body 行

    Returns:
        {目标列名: 值}；只包含非 None 值。返回值可能含目标表不存在的列名，
        由调用方的 `_filter_by_columns` 裁剪。
    """
    field_list = DETAIL_FIELD_MAPPINGS.get(bill_type) or DETAIL_FIELD_MAPPINGS["*"]
    data: Dict[str, Any] = {}
    for ql361_field, targets, transform_name in field_list:
        raw = row.get(ql361_field)
        if raw is None or (isinstance(raw, str) and raw.strip() == ""):
            continue
        value = transform_value(raw, transform_name)
        if value is None:
            continue
        for col in targets:
            data[col] = value
    return data


# ========================================================================
# 未映射字段兜底（ext_info）
# ========================================================================
#
# 用户要求「所有同步过来的数据我们都有对应数据字段，不能遗漏」。
# 业务列只能承载**语义明确**的字段；ql361 头部还有 400+ 个内部计算字段
# （canfinished* / posted* / buf* 之类）没有任何业务含义，硬塞进业务列只会制造噪音。
# 因此分两层：
#  1) 语义明确的字段 → 业务列（上面的映射）
#  2) 其余非空字段    → ext_info（JSON 文本），保证一个字段都不丢

def unmapped_fields(record: Dict[str, Any], mapped_sources: set[str]) -> Dict[str, Any]:
    """
    挑出「未被业务映射覆盖、且值非空」的源字段，供写入 ext_info。

    跳过空值/纯零值可以显著压缩体积：一张单据 435 个字段里，
    真正有内容的通常只有几十个，其余全是 0 / '' / False 的占位列。
    """
    out: Dict[str, Any] = {}
    for key, value in record.items():
        if key in mapped_sources:
            continue
        if value is None or value == "" or value == [] or value == {}:
            continue
        if isinstance(value, (int, float)) and not isinstance(value, bool) and value == 0:
            continue
        if value is False:
            continue
        out[key] = value
    return out


def header_mapped_sources(bill_type: str) -> set[str]:
    """本单据类型头部映射**声明消费**的源字段名（不判断目标表是否真有那些列）"""
    return {src for src, _t, _f in header_rules(bill_type)}


def detail_mapped_sources(bill_type: str) -> set[str]:
    """明细映射**声明消费**的源字段名"""
    field_list = DETAIL_FIELD_MAPPINGS.get(bill_type) or DETAIL_FIELD_MAPPINGS["*"]
    return {src for src, _t, _f in field_list}


def landed_header_sources(bill_type: str, table_cols: set[str]) -> set[str]:
    """
    头部映射中**真正落到了目标表实际列**上的源字段。

    ⚠️ 与 `header_mapped_sources` 的区别很关键：后者只看「映射表里声明了」，
    前者还要求「目标表真有那一列」。用错版本会让**映射到不存在列的字段
    既进不了业务列、又被排除在 ext_info 之外 —— 凭空丢失**。
    （例：`stfullname → sale_type_desc` 而 erp_sale_order 没有这列。）
    """
    return {
        src for src, targets, _f in header_rules(bill_type)
        if any(t in table_cols for t in targets)
    }


def landed_detail_sources(table_cols: set[str]) -> set[str]:
    """明细映射中真正落到了目标表实际列上的源字段（语义同 landed_header_sources）"""
    rules = DETAIL_FIELD_MAPPINGS.get("*") or []
    return {
        src for src, targets, _f in rules
        if any(t in table_cols for t in targets)
    }
