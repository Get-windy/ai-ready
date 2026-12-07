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

import json
import time
from typing import Any, Dict, List, Optional, Tuple, Union

from loguru import logger

# 头部映射条目类型：(ql361 源字段, [目标列候选...], 转换函数名或 None)
HeaderRule = Tuple[str, List[str], Optional[str]]
# 明细映射条目类型：(ql361 明细行字段, [目标列候选...], 转换函数名或 None)
DetailRule = Tuple[str, List[str], Optional[str]]


# ========================================================================
# 人员姓名别名（离职员工 → 当前接手人）
# ========================================================================
# 用户口径（2026-12-03）：「刘睿、盛剑是以前离职的员工，后面都应该改名成其他人员了」。
# ql361 的历史单据把经手人/记账人固化成离职员工姓名；增量同步再次拉到这些单时
# 会覆盖本地已改正的数据，所以映射阶段统一改写到接手人。
# 判定依据：两人名下客户的 biz_party.default_handler_name 全部已是「杨生淮」。
EMPLOYEE_NAME_ALIASES: Dict[str, str] = {
    "刘睿": "杨生淮",
    "盛剑": "杨生淮",
}
# 需要套用别名的**人员来源字段**与**人员目标列**。
# ⚠️ `dutyofficer` / `contactor` 是**客户联系人**，不属于员工，不能套用；
#    `cfullname` 在 821/822 期初单里表示往来单位名称，也不能套用 —— 所以
#    必须同时校验目标列是人员列，而不是只看源字段。
_PERSON_SOURCE_FIELDS = {
    "cfullname", "postorfullname", "creatorfullname", "auditorfullname",
}
_PERSON_TARGET_COLUMNS = {
    "salesman_name", "sales_person_name", "handler_name", "purchaser_name",
    "buyer_name", "bookkeeper_name", "poster_name", "creator_name",
    "create_by_name", "auditor_name", "approved_by_name",
}


def alias_person_name(src_field: str, target_col: str, value: Any) -> Any:
    """把离职员工的历史姓名改写成当前接手人（仅内部人员字段 → 人员列）"""
    if (src_field not in _PERSON_SOURCE_FIELDS
            or target_col not in _PERSON_TARGET_COLUMNS
            or not isinstance(value, str)):
        return value
    return EMPLOYEE_NAME_ALIASES.get(value.strip(), value)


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
    "502": ["erp_purchase_return",  "erp_purchase_return_item"],     # 采购退货单
    "504": ["erp_purchase_order",   "erp_purchase_order_item"],      # 采购订单
    # ── 库存 ──
    # ⚠️ 第 2 项是**明细表**，不能省：落库时 `detail_tables = tables[1:]`
    #    （adapters/targets/ai_ready/adapter.py），只登记主表 ⇒ 明细整块不写，
    #    且**不报错、不打日志**。2026-09-30 体检时这 8 类全是空的。
    "702": ["erp_stock_transfer",   "erp_stock_transfer_item"],      # 调拨单
    "705": ["erp_stock_damage",     "erp_stock_damage_item"],        # 报损单
    "706": ["erp_stock_overflow",   "erp_stock_overflow_item"],      # 报溢单
    "707": ["erp_stock_cost_adjust","erp_stock_cost_adjust_item"],   # 成本调价单
    "709": ["erp_stock_take",       "erp_stock_take_item"],          # 抽盘
    "711": ["erp_stock_out",        "erp_stock_out_item"],           # 其他出库单
    # ⚠️ 715 借出单原先也挤在 `erp_stock_out`（与 711 同表），但项目里有**专门的借出表**：
    #    `wms_borrow_order`（有 order_no / direction 借出借入方向 / borrow_date /
    #    expected_return_date / returned_quantity —— 是"要还"的资产，与"其他出库"的
    #    一次性消耗性质不同）。混在一起会让借出单看起来像永久出库、也无法跟踪归还。
    "715": ["wms_borrow_order", "wms_borrow_order_item"],            # 借出单
    "733": ["erp_stock_assemble", "erp_stock_assemble_item"],        # 组装单
    # 508 采购费用分摊单：**只有单据头**（源侧 19 个字段，没有商品明细），
    # 故只登记主表。目标表 `erp_cost_sharing` 早就建好了（sharing_no/supplier_name/
    # account_time/department_name…），2026-10-15 之前只是漏了在引擎侧登记它。
    "508": ["erp_cost_sharing"],                                     # 采购费用分摊单
    # ── 资金 / 往来 ──
    "801": ["erp_receipt"],                                          # 收款单
    "802": ["erp_payment"],                                          # 付款单
    "803": ["finance_receivable"],                                   # 应收增加单
    "804": ["finance_receivable"],                                   # 应收减少单
    "805": ["finance_payable"],                                      # 应付增加单
    "806": ["finance_payable"],                                      # 应付减少单
    # 821/822 **不是核销记录，是期初应付/应收单**（实测 billname='期初应付单'，
    # 单号前缀 QCYFKD-/QCYSKD-）。它们没有独立单据接口（`billbllmanager` 直接报
    # 「对不起，您没有此操作的权限」），只能走报表口径取数；字段与往来台账同构
    #（billmoney=总额、jremain=未结、cfullname=往来单位）⇒ 直接进既有台账，
    # 靠 `source_bill_type` 与 803/804 的往来调整区分开。
    "821": ["finance_payable"],                                      # 期初应付单
    "822": ["finance_receivable"],                                   # 期初应收单
    # 807/809 是**两张单据共用一个主表**（预收款单 / 预订货收款单），明细表也同一张；
    # 明细按 (tenant_id, pre_receipt_id) 先删后插，两张单的主表行不同 ⇒ 互不干扰。
    "807": ["erp_pre_receipt",      "erp_pre_receipt_item"],         # 预收款单
    "808": ["erp_pre_payment",      "erp_pre_payment_item"],         # 预付款单
    "809": ["erp_pre_receipt",      "erp_pre_receipt_item"],         # 预订货收款单
    # ── 财务 ──
    # 801/802 收付款单**刻意不登记明细**：ql361 的收付款单详情 body 恒为 0 行
    #（核销信息全在 header 的 billarap/oldarap/artotal 里），登记了也没有一行数据。
    "901": ["erp_cash_transfer",    "erp_cash_transfer_item"],       # 提现存现转款单
    "903": ["erp_expense_doc",      "erp_expense_item"],             # 费用单
    "904": ["fin_other_income_doc", "fin_other_income_doc_item"],    # 其他收入单
    # ⚠️ 905（对方会计凭证）**刻意不登记**（2026-10-18）：
    #    本系统的总账由业务单据自算生成，同步对方的凭证既重复又污染总账。
    #    历史上它曾灌入 20 万张空壳凭证 / 68 万条无科目无金额明细 —— 已清理。
    #    这里删掉映射，即便配置里误加回 "905"，同步引擎也会因无目标表而跳过。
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
    "508": "ql361采购费用分摊", "821": "ql361期初应付", "822": "ql361期初应收",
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
    # ⚠️ status **不做类型转换**：适配器在映射之前已调用 `translate_status()`，
    #    此处拿到的已是目标表状态码。这里若写 to_int，会把 varchar 状态机
    #    （pre_payment/pre_receipt 的 confirmed、voucher 的 posted）转成 None 丢掉。
    ("status",              ["status"], None),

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
    ("returnqty",           ["return_quantity", "returned_quantity"], "to_float"),
    ("weight",              ["total_weight", "weight"], "to_float"),
    ("volume",              ["total_volume", "volume"], "to_float"),
    ("print_count",         ["print_count"], "to_int"),

    # ── 红冲关联（2026-10-15）──
    # ql361 的**红冲单与原单共用单据号**，只按单据号落库会互相覆盖 ——
    # 实测 602 的 XSTHD-20230130-001：原单 ifred=1 金额 +12，红冲单 ifred=2 金额 -12，
    # 业务表只剩原单 ⇒ 一笔已被冲销的退货照旧计入金额/数量（虚高且无提示）。
    # 落法对齐业界标准（SAP 用 BKPF-STBLG/STJAH 互链、ERPNext 一律追加不覆盖）：
    # **两张都留 + 双向关联**。`source_id`(=billid) 是同号两张单的区分钥匙，
    # 也进幂等键（见 adapter.py 的 MAIN_UNIQUE_KEYS）；`source_red` 原样留 ifred 做留痕。
    # 写入后由 adapter 回填 `is_reversed` / `reversed_by_id` 建立双向关联。
    ("billid",              ["source_id"], "to_int"),
    ("ifred",               ["source_red"], "to_int"),

    # ── 仓库（出库仓 → warehouse_name/from_warehouse_name；入库仓 → to_warehouse_name）──
    # 仓库：出库仓 → warehouse_name / from_warehouse_name；入库仓 → to_warehouse_name。
    # 仓库**编码**列（soutcode/sincode）在各业务表都没有对应列 ⇒ 只进 ext_info。
    ("soutfullname",        ["warehouse_name", "from_warehouse_name"], "to_str"),
    ("sinfullname",         ["to_warehouse_name"], "to_str"),

    # ── 人员 / 部门 ──
    # bfullname 实测为**部门**（如 '管理部'），早期误映射为 salesman_name
    ("bfullname",           ["dept_name", "department_name"], "to_str"),
    # ★ 经手人 = `cfullname`（我方业务员/经办人），**不是** `dutyofficer`。
    #   2026-12-03 实测（601/604/801/807）：`dutyofficer` 与 `contactor` 同值
    #   （张竑/刘燕/米静…，即**客户/供应商的联系人**），`cfullname` 才是我方
    #   业务员（杨生淮/高晓丽/尤立勇…，与 903 费用单「经手人」口径一致）。
    #   旧映射把 `dutyofficer` 落到 salesman_name ⇒ 外链同步的销售订单
    #   「经手人 = 客户联系人」（2026-12-03 用户实报）。
    #   目标列名因表而异：订单 salesman_name / 出库与收款 sales_person_name /
    #   退货·换货·预收·费用 handler_name / 采购 purchaser_name。
    #   （821/822 期初单、508 费用分摊里 `cfullname` 另有含义，由各自的
    #     BILL_TYPE_HEADER_OVERRIDES 覆盖，不受本行影响。）
    ("cfullname",           ["salesman_name", "sales_person_name", "handler_name",
                             "purchaser_name", "buyer_name"], "to_str"),
    # `dutyofficer` 是**对方联系人**：作为 `contact_name` 的兜底，必须排在
    # `contactor` **之前** —— 有 `contactor` 时以它为准（603 实测两者可能不同：
    # dutyofficer=赵蒙、contactor=赵娜，页面选的是赵娜）。
    ("dutyofficer",         ["contact_name"], "to_str"),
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
        # ⚠️ 原先写 `order_no`，但 `erp_retail_order` **没有** order_no 列、
        #    只有 NOT NULL 的 `retail_no` ⇒ 单据号无处可落、写入必违约。
        #    这里覆盖了通用候选里的 `retail_no`，属于"专属声明写反"的典型。
        ("billcode", ["retail_no"], "to_str"),
    ],
    # ⚠️ 905（对方会计凭证）已停用（2026-10-18）：不再生成映射，见 BILL_TYPE_TABLE_MAPPING。
    # 销售退货单（602）：货退**回**仓库（sinfullname），出库仓不适用
    "602": [
        # ⚠️ 必须显式声明：`billcode` 的通用候选里**没有 `return_doc_no`**，
        #    该列又是 NOT NULL ⇒ 不声明就会 null 值违约、整批 3005 条全失败
        #    （`NotNullViolationError: null value in column "return_doc_no"`）。
        #    这类"目标表主键列不在候选列表里"的坑，改映射目标表时最容易踩。
        ("billcode", ["return_doc_no"], "to_str"),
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
    # ⚠️ 901/903 原先照抄了 702 调拨单的 `bill_date` —— 但它们的**目标表日期列完全不同**：
    #    702 落 `erp_stock_transfer.bill_date`（该表确有此列，故 702 正确），
    #    而 901 落 `erp_cash_transfer`、903 落 `erp_expense_doc`，两表的日期列都叫 **doc_date**。
    #    写错的列名不会报错、只会被 `_filter_by_columns` 静默裁掉 ⇒ `doc_date` 永远是 NULL
    #    ⇒ 列表页默认按「本周/近一周」筛日期，`WHERE doc_date BETWEEN ...` 命中 0 行
    #    ⇒ **同步显示成功、页面却一条看不到**（2026-09-30 费用单就是这个症状）。
    #    原注释「报损单（903）」也是错的：903 是费用单，报损单是 705（走通用规则落 damage_date）。
    "901": [
        ("billdate", ["doc_date"], "to_date"),
        # ── 转出账户 / 金额口径（源表头是「转出方」，明细 body 才是转入账户）──
        # 源 901「提现转款单」实测表头：
        #   afullname1 转出账户名（如「微信账户」）      → from_account_name
        #   totalmoney 转出总额（如 821.00）            → from_amount
        #   fmoney     手续费（如 4.93）                → fee
        #   bodymoney  转入金额（转账出 - 手续费=816.07）→ to_amount
        # ⚠️ `totalmoney` 的通用规则已把它落到 `total_amount`（本单金额，需保留），
        #    这里**追加** `from_amount`，不能把 `total_amount` 顶掉。
        # 原先只映射了 billdate ⇒ from_account_name/from_amount/fee/to_amount 全空，
        # 凭证只能借 1001 / 贷 1001（转出转入科目相同）。
        ("afullname1", ["from_account_name"], "to_str"),
        ("fmoney",     ["fee"],               "to_float"),
        ("totalmoney", ["from_amount"],       "to_float"),
        ("bodymoney",  ["to_amount"],         "to_float"),
    ],
    "903": [
        ("billdate", ["doc_date"], "to_date"),
        # 「往来单位费用 / 内部费用」：源里**没有**这个字段，由 adapter 按「有没有往来单位」
        # 派生进 source_record 的 `expense_type`（见 ai_ready/adapter.py 的说明），
        # 这里只需要把它落到目标表同名同口径的列上。
        ("expense_type", ["expense_type"], "to_int"),
        # ── 付款资金账户（这笔费用从哪个账户支出、各支出多少）──
        # ql361 用 `afullnameN`（账户名）+ `moneyN`（金额）表达，实测列表行有
        # `afullname1='蚂蚁花呗' / money1=2062.13`；目标表 `erp_expense_doc` 正好
        # 预留了 4 组 `pay_account*_name` / `pay_amount*` 列。
        # ⚠️ 必须在这里**覆盖**通用规则：通用把 `afullname1` 指向的是 `bank_name`，
        #    而该表没有 bank_name 列 ⇒ 账户名会被静默裁掉、页面显示不出从哪支出。
        ("afullname1", ["pay_account_name"],  "to_str"),
        ("money1",     ["pay_amount"],        "to_float"),
        ("afullname2", ["pay_account2_name"], "to_str"),
        ("money2",     ["pay_amount2"],       "to_float"),
        ("afullname3", ["pay_account3_name"], "to_str"),
        ("money3",     ["pay_amount3"],       "to_float"),
        ("afullname4", ["pay_account4_name"], "to_str"),
        ("money4",     ["pay_amount4"],       "to_float"),
        # 以下通用候选列在 `erp_expense_doc` 里**不存在**，源值一直被静默裁掉
        #（同步时刷一串"目标列不存在"的告警）。该表没有结算方式/银行/含税总额这些列，
        # 资金信息用上面那 4 组表达 —— 显式置空，别再生成无效规则。
        ("depositbank",          [], None),   # → bank_name（该表无此列）
        ("settlementmethodname", [], None),   # → settlement_method
        ("paytype",              [], None),   # → payment_method
        ("paytypename",          [], None),   # → payment_method
        ("ifsettledtext",        [], None),   # → settle_status
        ("taxedmoney",           [], None),   # → total_amount_with_tax
        ("jshjmoney",            [], None),   # → settled_amount
    ],
    # 销售出库 / 换货 / 领料出库：单号列 outbound_no（通用已含），
    # 这里的 order_no 是「关联销售订单号」，由 orderbillcode 填
    "601": [
        ("orderbillcode", ["order_no"], "to_str"),
    ],
    "603": [
        # 同 602：`billcode` 通用候选里没有 `exchange_no`，而它是 NOT NULL 主键列
        ("billcode", ["exchange_no"], "to_str"),
        ("orderbillcode", ["order_no"], "to_str"),
        # 日期列是 `exchange_date`，不在 `billdate` 的通用候选里（见文件头"日期列"说明）
        ("billdate", ["exchange_date"], "to_date"),
    ],
    "715": [
        # `billcode` 通用候选里没有 `order_no`（那是刻意排除的，见文件头注释），
        # 但 `wms_borrow_order` 的单据号列正是 `order_no` 且 NOT NULL
        ("billcode", ["order_no"], "to_str"),
        ("billdate", ["borrow_date"], "to_date"),
    ],
    "733": [
        # 同理：`erp_stock_assemble` 的单据号列叫 `assemble_no`，不在通用候选里
        ("billcode", ["assemble_no"], "to_str"),
        ("billdate", ["assemble_date"], "to_date"),
    ],
    # ── 807/808/809：预收款单 / 预付款单 / 预订货收款单 ──
    # 它们的主日期列是 receipt_date / payment_date，**同样不在 `billdate` 通用候选里**。
    # 不单独声明时，种子脚本 `_pick()` 会退化成"候选第一项"（`outbound_date`），
    # 落库前被 `_filter_by_columns` 按目标表列静默裁掉 ⇒ 日期永远 NULL
    # ⇒ 列表页默认按「本周/近一周」筛，`WHERE receipt_date BETWEEN ...` 命中 0 行
    # ⇒ **同步日志显示成功、页面一条看不到**（2026-09-30 费用单/预收款单即此症状）。
    "807": [
        ("billdate", ["receipt_date"], "to_date"),
        # 资金账户：ql361 用 afullname1（账户名）+ money1（本次预收金额）表达。
        # 目标表 erp_pre_receipt 的账户列叫 bank_account（没有 bank_name），
        # 金额列叫 pre_receipt_amount —— 通用规则指向 bank_name / 无金额，会整列丢失。
        ("afullname1", ["bank_account"], "to_str"),
        ("money1",     ["pre_receipt_amount"], "to_float"),
    ],
    "808": [
        ("billdate", ["payment_date"], "to_date"),
        # 同 807：afullname1 → bank_account，money1 → pre_payment_amount
        ("afullname1", ["bank_account"], "to_str"),
        ("money1",     ["pre_payment_amount"], "to_float"),
    ],
    "809": [
        ("billdate", ["receipt_date"], "to_date"),   # 与 807 同落 erp_pre_receipt
    ],
    "904": [
        # `fin_other_income_doc` **没有 receiver_name / order_no 列**：
        #   往来单位落 partner_name / partner_code（与 903 费用单同口径），
        #   原先写 receiver_name 会让 dfullname 整个丢掉；orderbillcode 也没有列可落。
        ("dfullname",     ["partner_name"], "to_str"),
        ("orderbillcode", [], None),
        # 收款资金账户（与 903 的付款账户对称）：ql361 用 `afullnameN` + `moneyN` 表达，
        # 目标表有 receipt_account1..4 / receipt_amount1..4。通用规则把 afullname1 指向
        # `bank_name`（该表恰好有这一列），但那语义是"银行名"、装不下"现金收入"这类账户名。
        ("afullname1", ["receipt_account1"], "to_str"),
        ("money1",     ["receipt_amount1"],  "to_float"),
        ("afullname2", ["receipt_account2"], "to_str"),
        ("money2",     ["receipt_amount2"],  "to_float"),
        ("afullname3", ["receipt_account3"], "to_str"),
        ("money3",     ["receipt_amount3"],  "to_float"),
        ("afullname4", ["receipt_account4"], "to_str"),
        ("money4",     ["receipt_amount4"],  "to_float"),
        # 该表没有 payment_method / total_amount_with_tax / settled_amount 列 → 显式删除，
        # 别再生成"目标列不存在"的无效规则（值会被静默裁掉并刷告警）
        ("paytype",     [], None),
        ("paytypename", [], None),
        ("taxedmoney",  [], None),
        ("jshjmoney",   [], None),
    ],
    # 收款单：对方是客户，日期列 receipt_date。
    # ⚠️ 收款方式列**也叫 payment_method**（erp_receipt 表里没有 receipt_method，
    #    写错列名不会报错、只会被静默裁掉 —— 表现是"收款方式一直是空的"）。
    "801": [
        ("billdate",    ["receipt_date"], "to_date"),
        ("paytype",     ["payment_method"], "to_str"),
        ("paytypename", ["payment_method"], "to_str"),
        ("orderbillcode", ["order_no"], "to_str"),
        # 收款资金账户拆分：ql361 用 afullnameN + moneyN，目标表是 receipt_accountN +
        # receipt_amountN。通用规则把 afullname1 指向 bank_name（该表没有这一列），
        # 会静默裁掉 ⇒ 账户名与拆分金额全空，各资金账户无法记账（2026-10-18 实报）。
        ("afullname1", ["receipt_account1"], "to_str"),
        ("money1",     ["receipt_amount1"],  "to_float"),
        ("afullname2", ["receipt_account2"], "to_str"),
        ("money2",     ["receipt_amount2"],  "to_float"),
        ("afullname3", ["receipt_account3"], "to_str"),
        ("money3",     ["receipt_amount3"],  "to_float"),
        ("afullname4", ["receipt_account4"], "to_str"),
        ("money4",     ["receipt_amount4"],  "to_float"),
    ],
    # 付款单：对方是供应商，日期列 payment_date
    "802": [
        ("billdate",    ["payment_date"], "to_date"),
        ("paytype",     ["payment_method"], "to_str"),
        ("paytypename", ["payment_method"], "to_str"),
        ("orderbillcode", ["order_no"], "to_str"),
        # 付款资金账户拆分（与 801 对称）：payment_accountN + payment_amountN
        ("afullname1", ["payment_account1"], "to_str"),
        ("money1",     ["payment_amount1"],  "to_float"),
        ("afullname2", ["payment_account2"], "to_str"),
        ("money2",     ["payment_amount2"],  "to_float"),
        ("afullname3", ["payment_account3"], "to_str"),
        ("money3",     ["payment_amount3"],  "to_float"),
        ("afullname4", ["payment_account4"], "to_str"),
        ("money4",     ["payment_amount4"],  "to_float"),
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
    # ── 508 采购费用分摊单 ──
    # 目标表 erp_cost_sharing 是既有表，列名与其它单据表不同（sharing_no / account_time /
    # department_name / create_by_name / supplier_*），这里逐列对上。
    "508": [
        ("billcode",         ["sharing_no"],       "to_str"),
        ("billdate",         ["sharing_date"],     "to_date"),
        # 源侧记账时间列叫 postdate；目标表里叫 account_time（不是 bookkeeping_time）
        ("postdate",         ["account_time"],     "to_datetime"),
        ("totalmoney",       ["total_amount"],     "to_float"),
        ("cid",              ["supplier_id"],      "to_int"),
        # ⚠️ 源侧 `cfullname` 是**经手人**（实测 '高晓丽'），不是供应商名；
        #    508 的源数据根本没有供应商名称（dfullname 为空、cid 只是 id）。
        #    旧映射把它写进 supplier_name，等于把业务员当成供应商。
        #    经手人由通用规则落到 erp_cost_sharing.handler_name。
        ("bfullname",        ["department_name"],  "to_str"),
        ("creatorfullname",  ["create_by_name"],   "to_str"),
        ("postorfullname",   ["bookkeeper_name"],  "to_str"),
        ("comment",          ["summary"],          "to_str"),
    ],
    # ── 821/822 期初应付/应收单 ──
    # 与 803~806 的往来调整共用同一本台账（finance_payable / finance_receivable），
    # 因此**沿用同一套落法**：源单号落 source_no、billid 落 source_id（幂等键），
    # 并额外把来源类型码写进 source_bill_type，便于报表区分"期初"与"往来调整"。
    "821": [
        ("billcode",   ["source_no"],         "to_str"),
        ("billid",     ["source_id"],         "to_int"),
        ("billtype",   ["source_bill_type"],  "to_str"),
        ("billmoney",  ["total_amount"],      "to_float"),
        ("jremain",    ["remaining_amount"],  "to_float"),
        ("cfullname",  ["customer_name"],     "to_str"),
        ("billdate",   ["due_date"],          "to_date"),
        ("remark",     ["remark"],            "to_str"),
    ],
    "822": [
        ("billcode",   ["source_no"],         "to_str"),
        ("billid",     ["source_id"],         "to_int"),
        ("billtype",   ["source_bill_type"],  "to_str"),
        ("billmoney",  ["total_amount"],      "to_float"),
        ("jremain",    ["remaining_amount"],  "to_float"),
        ("cfullname",  ["customer_name"],     "to_str"),
        ("billdate",   ["due_date"],          "to_date"),
        ("remark",     ["remark"],            "to_str"),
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
    # 草稿
    "草稿": "draft", "未审核": "draft",
    # 审核中（各单据叫法不同）
    "审核中": "in_review", "待审核": "in_review", "已审核": "posted", "已审批": "posted",
    # 终态（业务完成）—— **各单据类型的数字码完全不同，但中文名可归一类**：
    #   604 销售订单用 30「交易完成」/22「发货完成」/19「已取消」，
    #   601 销售出库用 20「已记账」，
    #   709 盘点用「已盘点」……所以**只靠数字字典认不全，必须走名字**。
    "已记账": "posted", "交易完成": "posted", "发货完成": "posted", "已完成": "posted",
    "已盘点": "posted", "已入库": "posted", "已出库": "posted", "已收货": "posted",
    # 取消 / 作废 / 拒绝
    "已取消": "void", "已作废": "void", "作废": "void", "已拒绝": "void", "已驳回": "void",
}

# 目标表 → {语义: 该表状态机的码}
#
# 每个码都取自对应 Java 实体的 `status` 字段注释（不要凭直觉填）。
# ⚠️ **没登记的表不写 status**（见 translate_status）：ql361 的值域是
#    10草稿/11审核中/20已记账，直接落进去会显示成我们字典里不存在的数字，
#    比留空更误导。要补哪张表，先去实体注释里抄状态机。
#
# ⚠️ 码值类型必须与目标列一致：绝大多数表的 `status` 是 Integer，
#    但 `erp_pre_payment` / `erp_pre_receipt` / `finance_voucher` 的 `status` 是
#    varchar（draft/confirmed/posted…）⇒ 值写字符串，不能写 0/1（PostgreSQL 不会隐式转）。
STATUS_SEMANTIC_BY_TABLE: Dict[str, Dict[str, Union[int, str]]] = {
    # SaleOutbound：「0草稿→1待审批→2已审批→…→11已完成→12已取消」
    "erp_sale_outbound": {
        "draft": 0, "in_review": 1, "posted": 11, "void": 12,
    },
    # SaleOrder：「0-草稿 1-待审核 2-待发货 3-部分发货 4-发货完成 5-交易完成 6-已取消」
    "erp_sale_order": {
        "draft": 0, "in_review": 1, "posted": 5, "void": 6,
    },
    # SalePreOrder：「0=草稿 1=审核中 2=待订货 3=部分订货 4=已订货 5=已完成 -1=已取消」
    "erp_sale_pre_order": {
        "draft": 0, "in_review": 1, "posted": 5, "void": -1,
    },
    # SaleExchange：「0草稿 1待审核 2已审核 4已完成 5已拒绝 6已取消」
    "erp_sale_exchange": {
        "draft": 0, "in_review": 1, "posted": 4, "void": 6,
    },
    # SaleReturn(退货申请)：「0草稿 1待审批 2已审批 3已完成 4已取消」
    "erp_sale_return": {
        "draft": 0, "in_review": 1, "posted": 3, "void": 4,
    },
    # PurchaseOrder：「0草稿/1待审批/2已审批/3已下达/4已取消/5履行中/6已完成」
    "erp_purchase_order": {
        "draft": 0, "in_review": 1, "posted": 6, "void": 4,
    },
    # CashTransfer：「状态 0-草稿 1-已记账 2-已取消」
    "erp_cash_transfer": {
        "draft": 0, "in_review": 0, "posted": 1, "void": 2,
    },
    # ExpenseDoc：「状态 0-草稿 1-已记账 2-已取消」
    "erp_expense_doc": {
        "draft": 0, "in_review": 0, "posted": 1, "void": 2,
    },
    # StockTake：「1 已保存，2 已盘点(处理完成)」
    "erp_stock_take": {
        "draft": 1, "in_review": 1, "posted": 2, "void": 1,
    },
    # 以下取自各自的 *Status 枚举（erp-purchase / erp-sales 包里）：
    # InboundStatus：0草稿/1待审批/2已审批/3待收货/4已收货/5待质检/6已质检/7待入库/8已入库/9已完成/10已取消
    "erp_purchase_inbound": {
        "draft": 0, "in_review": 1, "posted": 9, "void": 10,
    },
    # ReceiptStatus：0草稿/1待审批/2已审批/3已拒绝/4待核销/5核销中/6已核销/7已完成/8已取消
    "erp_receipt": {
        "draft": 0, "in_review": 1, "posted": 6, "void": 8,
    },
    # ReturnStatus：0草稿/1待审批/2已审批/3已驳回/4已完成/5已取消
    "erp_purchase_return": {
        "draft": 0, "in_review": 1, "posted": 4, "void": 5,
    },
    # StockTransferStatus：0草稿/1待审批/2已审批/3已拒绝/4调拨中/5已完成/6已取消
    "erp_stock_transfer": {
        "draft": 0, "in_review": 1, "posted": 5, "void": 6,
    },

    # ── 2026-10-16 补齐：此前 16 张目标主表未登记，status 被整列摘掉 ──
    # 码值逐条取自实体注释 / 枚举 / Service 里的 setStatus 调用（见各行注释）。
    # 不写没有对应语义的键：translate_status 命中不到会摘掉 status，不会瞎猜。

    # SaleReturnDoc（602 销售退货单）：
    #   前端 STATUS_MAP：0草稿/1待审核/2已审核/3已完成/4已取消；
    #   SaleReturnDocServiceImpl.approve() 在 status=2 时落 bookkeeping_time 并回写库存/凭证
    #   ⇒ ql361「已记账」对应本地「已审核(2)」，不是「已完成(3)」（3 需再调 complete()）。
    "erp_sale_return_doc": {
        "draft": 0, "in_review": 1, "posted": 2, "void": 4,
    },
    # RetailOrder：实体注释「0=草稿 1=已完成 2=挂单 3=已作废」（无审核环节）
    "erp_retail_order": {
        "draft": 0, "posted": 1, "void": 3,
    },
    # StockAssemble：Service 状态机 0草稿/1待审批/2已审批/3已执行(记账)/4已拒绝/5已取消
    "erp_stock_assemble": {
        "draft": 0, "in_review": 1, "posted": 3, "void": 5,
    },
    # StockCostAdjust：0草稿/1待审批/2已审批/3已执行(记账)/4已拒绝/5已取消
    "erp_stock_cost_adjust": {
        "draft": 0, "in_review": 1, "posted": 3, "void": 5,
    },
    # StockDamage：0草稿 → execute() 直接置 1(已记账) ；2 已作废（无审核环节）
    "erp_stock_damage": {
        "draft": 0, "posted": 1, "void": 2,
    },
    # StockOut：0草稿/1待审批/2已审批/3已出库(记账)/4已拒绝/5已取消
    "erp_stock_out": {
        "draft": 0, "in_review": 1, "posted": 3, "void": 5,
    },
    # StockOverflow：0草稿/1待审批/2已审批/3已执行(记账)/4已拒绝/5已取消
    "erp_stock_overflow": {
        "draft": 0, "in_review": 1, "posted": 3, "void": 5,
    },
    # CostSharing：实体注释「0-草稿 1-已完成 2-已取消」；Service 记账时 status=1 + account_time
    "erp_cost_sharing": {
        "draft": 0, "posted": 1, "void": 2,
    },
    # OtherIncomeDoc：实体注释「0-草稿 1-已记账/已入账」（无取消态）
    "fin_other_income_doc": {
        "draft": 0, "posted": 1,
    },
    # Payment（802）：复用 ReceiptStatus
    #   0草稿/1待审批/2已审批/3已拒绝/4待核销/5核销中/6已核销/7已完成/8已取消。
    #   ql361「已记账」= 付款单已生效，本地在 approve() 置 2（之后才是核销流程）
    #   ⇒ posted 保守取 2（已审批），不冒充「已核销(6)/已完成(7)」。
    "erp_payment": {
        "draft": 0, "in_review": 1, "posted": 2, "void": 8,
    },
    # PrePayment：varchar，Service 常量 draft/confirmed/offset/recovered/refunded；
    #   create 直接 confirmed、confirm() 也置 confirmed ⇒ posted = "confirmed"。
    "erp_pre_payment": {
        "draft": "draft", "posted": "confirmed",
    },
    # PreReceipt：varchar，draft/confirmed/received/offset/forfeited/refunded；
    #   记账节点 confirm() = confirmed（received 是「已收款」入口态，不是记账）
    "erp_pre_receipt": {
        "draft": "draft", "posted": "confirmed",
    },
    # Voucher：varchar，draft/audited/posted/reversed。
    #   ql361 的 11「审核中」没有对应态（audited 是已审核，不是审核中）；
    #   ql361 的 void「作废」也不等于 reversed「已冲销」⇒ 这两个键都不登记。
    "finance_voucher": {
        "draft": "draft", "posted": "posted",
    },
    # WmsBorrowOrder：0草稿/1待审批/2已审批/3部分归还/4已归还/5已取消；
    #   记账 post() 置 STATUS_APPROVED(2) ⇒ ql361「已记账」= 2，不是「已归还」。
    "wms_borrow_order": {
        "draft": 0, "in_review": 1, "posted": 2, "void": 5,
    },
    # ⚠️ finance_payable / finance_receivable **刻意不登记**：
    #   它们的 status 是 varchar 的往来台账状态 normal/overdue/written_off(/bad_debt)，
    #   表示「是否逾期/是否已核销」，与单据工作流（草稿/审核/记账）不是同一维度。
    #   把 ql361 的已记账翻成 normal 会让「逾期」判断失真，宁可不写。
}


def source_status_semantic(record: Dict[str, Any]) -> Optional[str]:
    """取源端状态语义（draft/in_review/posted/void）；认不出返回 None。"""
    name = record.get("statusname") or record.get("billstatusname")
    if name:
        semantic = QL361_STATUS_NAME_SEMANTIC.get(str(name).strip())
        if semantic:
            return semantic
    raw = record.get("status")
    try:
        return QL361_STATUS_SEMANTIC.get(int(raw))
    except (TypeError, ValueError):
        return None


def is_final_source_status(record: Dict[str, Any]) -> bool:
    """
    是否为**终态**（已记账/交易完成/已出库/已取消/已作废…）。

    业务口径（2026-12-06 用户确认）：完结单不会改，除非红冲。
    红冲会改变状态的 statusname/ifred 等列表字段 ⇒ 指纹变化，仍会重新拉详情。
    认不出状态的一律返回 False（保守：每次都拉详情）。
    """
    return source_status_semantic(record) in ("posted", "void")


def translate_status(table: str, record: Dict[str, Any]) -> None:
    """
    就地翻译单据状态：把 ql361 的 `status` 换成目标业务表的 `status`。

    优先用源端返回的 `statusname`（中文名，语义明确），没有再用数字查表。
    目标表未登记、源状态没命中映射、或该表状态机没有对应语义时**摘掉 status**
    （落库走表默认值）—— ql361 的 10/11/20 与各业务表码表无关，原样落库会显示成
    字典里不存在的状态码，比留空更误导；源值仍保留在 ext_info 里可追溯。

    Args:
        table:  目标主表名（决定用哪套状态机）
        record: 源记录（就地修改）
    """
    table_map = STATUS_SEMANTIC_BY_TABLE.get(table)
    if not table_map:
        # 该表还没登记状态机 ⇒ **把 status 摘掉**，不要落 ql361 的原值。
        # 原先的实现是"未登记就保持原值"，结果 4 万条出库单全写成 20、
        # 销售订单写成 19/22/30 —— 页面按我们的字典解释，显示成不存在的状态码，
        # 比留空更容易误导（空值至少不会让人误以为"已完成"）。
        # 源值不会丢：`_attach_ext_info` 已把 status/statusname 兜进 ext_info。
        record.pop("status", None)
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
        record.pop("status", None)     # 认不出的状态值同样不写，避免落进陌生码
        return

    target = table_map.get(semantic)
    if target is not None:
        record["status"] = target
    else:
        record.pop("status", None)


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
            data[col] = alias_person_name(ql361_field, col, value)

    return {
        "table": target_table,
        "data": data,
    }


# ========================================================================
# 映射的**数据驱动**加载（sync_field_mapping 表优先，代码仅作种子）
# ========================================================================
#
# 用户口径（2026-09-29）：「字段映射关系就是要写入数据表里面动态管理，
# 这样同步平台有变动只需要修改映射关系，不需要改代码。」
#
# 所以运行时的优先级是：
#   1. `sync_field_mapping` 表里该 (config_id, bill_type) 的记录（可在「设置 → 外链同步 →
#      字段映射」页直接改，**改完无需改代码、无需重启**）；
#   2. 表里没有时，回退到本文件的硬编码映射（保证首次接入/新类型仍能跑）。
#
# 表里存的是**已经裁剪好的单一目标列**（不像代码里是候选列表），所以规则更直接。

# ── 映射 v2（V11.753.0__Mature_Sync_Mapping_Model.sql）读取口径 ──
#
# v2 给 `sync_field_mapping` 加了这些列（**只加列，不删旧列**）：
#   · scope            HEADER / DETAIL —— 显式区分表头与明细，不再靠「明细.」前缀猜；
#   · mapping_status   DRAFT / PUBLISHED —— 本引擎**只读已发布**的映射；
#   · transform_config JSONB —— 结构化转换参数（date_format / scale / trim / value / default …）；
#   · value_map_code   —— 指向 `sync_value_mapping.map_code` 的值字典（枚举转换）；
#   · profile_id / mapping_version / source_type —— 方案与版本元数据。
#
# ⚠️ 兼容旧库是硬要求：迁移没跑过的库没有这些列，按新 SQL 查会直接 UndefinedColumn。
#    本模块用 `information_schema.columns` 先探一次列，再决定用新 SQL 还是旧 SQL；
#    若探测本身失败（表不存在 / 权限不足），再退一层 try/except(UndefinedColumn)。
#
# ⚠️ 返回结构**保持不变**：`{"header": [(源字段, 目标列, 转换)], "detail": [...]}`。
#    转换参数一律**编码进第三元（转换名）**，不新增键、不改元组长度 —— 调用方
#    （adapters/targets/ai_ready/adapter.py 的 map_with_db_rules / _write_details）
#    只需按名解析，其余逻辑零改动。

# 进程内缓存 {(source_type, bill_type, profile): (缓存时刻, 规则)}。
# TTL 让"改了映射"在没有重启引擎的情况下也能在一段时间后自动生效。
_DB_RULE_CACHE: Dict[Tuple[str, str, str],
                     Tuple[float, Optional[Dict[str, List[Tuple[str, str, str]]]]]] = {}
_DB_RULE_CACHE_TTL = 300.0      # 秒；改完映射最多等 5 分钟，或重启引擎立即生效

# 明细字段的旧标记：导出脚本把明细行的 source_label 写成「明细.<中文名>」
_DETAIL_LABEL_PREFIX = "明细."

# 值字典（sync_value_mapping）里表示「平台通用」的租户
_PLATFORM_TENANT_ID = 0


def _parse_jsonb(value: Any) -> Any:
    """
    宽松解析 JSONB 列。

    psycopg2 对 JSONB 默认已经反序列化成 dict/list；只有显式注册了
    `psycopg2.extras.register_default_json` 之类或旧驱动才拿到字符串。
    两种都要吃得下，且**解析失败不抛**（一格坏 JSON 不该让整批映射作废）。
    """
    if value is None or isinstance(value, (dict, list, int, float, bool)):
        return value
    if isinstance(value, (bytes, bytearray)):
        try:
            value = value.decode("utf-8")
        except Exception:                        # noqa: BLE001
            return None
    if isinstance(value, str):
        s = value.strip()
        if not s:
            return None
        try:
            return json.loads(s)
        except (ValueError, TypeError):
            return value                         # 不是 JSON：原样返回，交给调用方判断
    return value


def parse_transform_expr(conv: Optional[str]) -> Tuple[Optional[str], Optional[dict]]:
    """
    拆解「转换表达式」→ `(转换函数名, 参数字典)`。

    表达式两种形态：
      · `to_float`                     —— 纯函数名（旧数据、代码种子映射都是这种）；
      · `to_float:{"scale":2}`         —— 函数名 + JSON 参数（v2 的 transform_config）；
      · `enum:{"a":"b"}`               —— 枚举值字典（value_map_code 解析结果内联）；
      · `direct:{...}` / `direct`      —— 不转换，参数忽略。

    解析不出来时**退化成 direct 语义**（返回 None 函数名），绝不让一条怪表达式
    变成「值被丢掉」。
    """
    if not conv:
        return None, None
    text_ = str(conv).strip()
    name, sep, tail = text_.partition(":")
    name = name.strip() or None
    params: Optional[dict] = None
    if sep:
        parsed = _parse_jsonb(tail)
        if isinstance(parsed, dict):
            params = parsed
        elif parsed is not None and name == "enum":
            # `enum:xx` 指向的是字典码而不是内联 JSON —— 这里没有字典可查，
            # 返回 None 让上层保留原值（宁可不转，也不能清空）
            return None, None
    return name, params


# ── transform_config 语义（与 Java/迁移侧的回填口径对齐）──────────────────
# 迁移把旧数据回填成：
#   default    → {"value": <default_value>}
#   to_date    → {"format": "yyyy-MM-dd"}
#   to_float   → {"scale": 2}
#   to_str     → {"trim": true}
# 其余类型 → {}（无参数）。
# 这里按**保守**方向实现：只做不会改变既有行为的加工（小数位、日期格式、去空白、
# 空值默认值），未来新增的字段（prefix/suffix、regex 之类）不认识就忽略并留日志。
_DATE_FORMAT_PY = {
    "yyyy-MM-dd": "%Y-%m-%d",
    "yyyy/MM/dd": "%Y/%m/%d",
    "yyyyMMdd": "%Y%m%d",
    "yyyy-MM-dd HH:mm:ss": "%Y-%m-%d %H:%M:%S",
}


def _apply_transform_params(value: Any, name: Optional[str],
                            params: Optional[dict], raw: Any) -> Any:
    """把 transform_config / enum 字典**作用到已转换的值**上（就地语义，返回新值）"""
    if not params or value is None:
        # `default` 的 {"value": x} 用在**源值为空**时；空值在调用方已被跳过，
        # 所以这里只需处理「值非空」的加工。
        return value

    # ① 枚举字典：{源值: 目标值}；没有命中时原样返回（不让未知码变成空）
    if name == "enum" or "items" in params or "mapping" in params:
        table = params.get("items") or params.get("mapping") or params
        if isinstance(table, dict) and table:
            key = str(raw).strip() if not isinstance(raw, (dict, list)) else raw
            if key in table:
                return table[key]
            if raw in table:
                return table[raw]
            return value                       # 命中不到：保留原值（translate 后仍可用）

    # ② 小数位：{"scale": 2}
    scale = params.get("scale")
    if name in ("to_float",) and isinstance(scale, int) and 0 <= scale <= 12:
        try:
            return round(float(value), scale)
        except (TypeError, ValueError):
            return value

    # ③ 日期格式：{"format": "yyyy-MM-dd"}
    fmt = params.get("format")
    if name in ("to_date", "to_datetime") and isinstance(fmt, str):
        py_fmt = _DATE_FORMAT_PY.get(fmt)
        if py_fmt:
            try:
                from datetime import datetime as _dt
                moment = _dt.strptime(str(value), "%Y-%m-%d" if len(str(value)) == 10
                                      else "%Y-%m-%d %H:%M:%S")
                return moment.strftime(py_fmt)
            except (ValueError, TypeError):
                return value
        # 不认识的格式（如 'yyyy年MM月dd日'）：保持原值并提示一次，
        # 绝不返回 None —— 那会让日期整列变空
        logger.debug("transform_config.format={} 暂不支持，保持原值", fmt)

    # ④ 去空白：{"trim": true}
    if params.get("trim") is True and isinstance(value, str):
        return value.strip()

    return value


def _compile_transform_expr(convert_type: Optional[str],
                            transform_config: Any,
                            value_map_code: Optional[str],
                            value_maps: Optional[Dict[str, Any]]) -> str:
    """
    把 (transform_type, transform_config, value_map_code) 合成**一个**转换表达式。

    为什么要合成：返回结构必须保持三元组（见上方说明），所以参数只能挂在第三元。
    优先级：值字典（value_map_code）> 结构化参数（transform_config）。
      · 有字典 → `enum:{...}`，字典里没命中的值由 `_apply_transform_params` 原样返回；
      · 无字典但有参数 → `to_float:{"scale":2}` 这类；
      · 都没有 → 原样的函数名（与改造前**完全一致**，旧映射行为不变）。
    """
    name = (convert_type or "direct").strip() or "direct"
    params: Optional[dict] = None
    if isinstance(transform_config, dict):
        params = {k: v for k, v in transform_config.items() if v not in (None, "", [], {})}
        # 只保留认识的键，避免把无关元数据（如 {"fromMigration":true}）塞进表达式
        # 反而让解析端误判成参数
        params = {k: v for k, v in params.items()
                  if k in ("scale", "format", "trim", "value", "items", "mapping", "prefix", "suffix")}
        if not params:
            params = None

    if value_map_code:
        items = (value_maps or {}).get(str(value_map_code))
        if isinstance(items, dict) and items:
            # 字典命中优先级最高：枚举值必须按字典翻，不能再叠小数位/日期加工
            return f"enum:{json.dumps(items, ensure_ascii=False, default=str)}"
        logger.debug("value_map_code={} 在 sync_value_mapping 里没有条目，忽略",
                     value_map_code)

    if params:
        return f"{name}:{json.dumps(params, ensure_ascii=False, default=str)}"
    return name


def _load_value_maps(cur, source_type: str,
                     tenant_id: int = _PLATFORM_TENANT_ID) -> Dict[str, Any]:
    """
    读值字典 `sync_value_mapping`（v2 新表）→ `{map_code: items}`。

    · 表不存在（旧库）或读失败 ⇒ 返回空字典，映射照常按 transform_type 生效；
    · 租户口径：函数签名没有 tenant 参数（调用方不传），**优先平台通用 tenant_id=0**；
      若传了具体租户，则「该租户优先、platform 兜底」（同码时以租户那份为准）。
    """
    maps: Dict[str, Any] = {}
    try:
        cur.execute(
            "SELECT map_code, items_json FROM sync_value_mapping "
            "WHERE source_type = %s AND deleted = 0 AND status = 1 "
            "  AND tenant_id IN (%s, %s) "
            "ORDER BY tenant_id DESC",             # 具体租户排在 0 前面 → 先写先赢
            (source_type, tenant_id, _PLATFORM_TENANT_ID),
        )
        for code, items in cur.fetchall():
            if not code or code in maps:
                continue
            parsed = _parse_jsonb(items)
            if isinstance(parsed, dict) and parsed:
                maps[str(code)] = parsed
    except Exception as e:                           # noqa: BLE001
        # 旧库没有 sync_value_mapping、或列名不一致：不影响主流程，滚动事务避免后续查询失败
        logger.debug("读取 sync_value_mapping 失败（旧库可忽略）: {}", str(e)[:120])
    return maps


def _has_v2_columns(cur) -> bool:
    """
    探测 `sync_field_mapping` 是否已有 v2 列（scope / mapping_status / transform_config…）。

    用 `information_schema.columns` 一次性拿全部列名：一次往返、不产生错误事务。
    探测本身失败（表不存在 / 权限不足）时按**旧库**处理，让上层走旧 SQL。
    """
    try:
        cur.execute(
            "SELECT column_name FROM information_schema.columns "
            "WHERE table_name = 'sync_field_mapping' "
            "  AND column_name IN ('scope', 'mapping_status', 'transform_config', 'value_map_code')"
        )
        cols = {row[0] for row in cur.fetchall()}
    except Exception as e:                           # noqa: BLE001
        logger.debug("探测 sync_field_mapping 列失败，按旧库处理: {}", str(e)[:120])
        return False
    # 只要没有 mapping_status 就按旧库读：v2 的「只读已发布」前提不成立时，
    # 继续用旧口径（status=1）才与改造前一致
    return "mapping_status" in cols


def _query_mapping_rows(cur, bill_type: str, profile: str, v2: bool,
                        tenant_id: int) -> List[tuple]:
    """
    按「平台通用/本租户 + 单据类型 + 方案」查映射行。

    口径：`source_config_id = 0` 是**约定值**（表里该列 NOT NULL），表示「该同步平台通用」。
    方案行可以落在 `tenant_id=0`（平台通用方案）或具体租户（租户自有方案）。
    这里必须带 tenant_id：否则两个租户都建了同名 profile 时会把两家的行混在一起。
    """
    if v2:
        # v2：只读**已发布**（DRAFT 是编辑中的草稿，读进来会让半成品映射上生产）
        sql = (
            "SELECT source_field, source_label, target_field, transform_type, "
            "       scope, transform_config, value_map_code "
            "FROM sync_field_mapping "
            "WHERE source_config_id = 0 AND bill_type = %s AND profile = %s "
            "  AND tenant_id = %s "
            "  AND deleted = 0 AND status = 1 AND mapping_status = 'PUBLISHED' "
            "ORDER BY sort_order"
        )
    else:
        # 旧库：没有 mapping_status / scope，只能按 status=1 判「已启用」
        sql = (
            "SELECT source_field, source_label, target_field, transform_type, "
            "       NULL, NULL, NULL "
            "FROM sync_field_mapping "
            "WHERE source_config_id = 0 AND bill_type = %s AND profile = %s "
            "  AND tenant_id = %s "
            "  AND deleted = 0 AND status = 1 "
            "ORDER BY sort_order"
        )
    cur.execute(sql, (bill_type, profile, tenant_id))
    return cur.fetchall()


def _fetch_mapping_rows(cur, bill_type: str, profile: str, v2: bool,
                        tenant_id: int) -> List[tuple]:
    """
    读取顺序（租户隔离）：
      ① 本租户 + 指定方案；② 平台通用 + 指定方案；
      ③ 本租户 + default；④ 平台通用 + default。
    这样租户自有方案优先，平台方案兜底，且不会把两个租户的同名方案混在一起。
    """
    tid = int(tenant_id or _PLATFORM_TENANT_ID)
    rows = _query_mapping_rows(cur, bill_type, profile, v2, tid)
    if not rows and tid != 0:
        rows = _query_mapping_rows(cur, bill_type, profile, v2, 0)
    if not rows and profile != "default":
        rows = _query_mapping_rows(cur, bill_type, "default", v2, tid)
        if not rows and tid != 0:
            rows = _query_mapping_rows(cur, bill_type, "default", v2, 0)
    return rows


def load_db_mappings(bill_type: str,
                     source_type: str = "ql361",
                     profile: str = "default",
                     tenant_id: int = _PLATFORM_TENANT_ID
                     ) -> Optional[Dict[str, List[Tuple[str, str, str]]]]:
    """
    从 `sync_field_mapping` 读**该同步平台通用**的字段映射（映射模型 v2）。

    ★ 口径（用户 2026-09-29）：「这个字段映射关系和同步平台数据应该是**所有租户都可以通用的**！
      只是 a 租户同步过来的就同步到自己的租户内」。所以：
        · **映射规则**是**同步平台级**的 —— 一条记录服务所有租户，改一处全租户生效；
          用 `source_config_id = 0` 标识（表里该列 NOT NULL，不能用 NULL 表达）。
        · **同步过来的数据**才按租户隔离（写入时盖 `tenant_id`）。
        · **登录账号等隐私**属于各租户的 `sync_data_source`（那条本来就按租户存）。

    v2 读取口径（V11.753.0 迁移之后）：
        · `mapping_status = 'PUBLISHED'` —— **只读已发布映射**，DRAFT 一律不读；
        · `scope = 'DETAIL'` 判定明细行；scope 为空 / 列不存在时**回退**旧的
          `source_label` 前缀「明细.」判断（旧库、旧数据都还能跑）；
        · `transform_config` 与 `value_map_code` 一并取出，编译进第三元表达式
          （见 `_compile_transform_expr`）；
        · `value_map_code` 按 `(source_type, map_code)` 从 `sync_value_mapping` 取
          `items_json`，**优先平台通用 tenant_id=0**（函数原本没有租户维度）。

    Args:
        bill_type:   单据类型（如 "601"）
        source_type: 同步平台类型（"ql361"），同时用于查值字典
        profile:     映射方案（default = 平台通用那套）
        tenant_id:   值字典的租户维度（默认 0 = 平台通用；传具体租户时该租户优先）

    Returns:
        `{"header": [(源字段, 目标列, 转换), ...], "detail": [...]}`；
        没有通用记录 / 读表失败时返回 None（调用方回退到代码里的种子映射）。
        第三元「转换」的形态见 `parse_transform_expr`：
        纯函数名（旧）、`名称:{参数}`（transform_config）、`enum:{字典}`（value_map_code）。

    说明：结果按 (source_type, bill_type, profile) 进程内缓存 300 秒 —— 一次同步要处理
    几万条记录，不能每条都查库；改完映射最多等 5 分钟，或重启引擎立即生效。
    """
    key = (source_type, bill_type, profile, int(tenant_id or _PLATFORM_TENANT_ID))
    cached = _DB_RULE_CACHE.get(key)
    if cached is not None and (time.time() - cached[0]) < _DB_RULE_CACHE_TTL:
        return cached[1]
    result = None
    try:
        import psycopg2
        from config import settings
        conn = psycopg2.connect(
            host=settings.DB_HOST, port=settings.DB_PORT, user=settings.DB_USER,
            password=settings.DB_PASSWORD, dbname=settings.DB_NAME, connect_timeout=5,
        )
        try:
            cur = conn.cursor()
            v2 = _has_v2_columns(cur)
            try:
                fetched = _fetch_mapping_rows(cur, bill_type, profile, v2, tenant_id)
            except Exception as e:                   # noqa: BLE001
                # 兜底：迁移只跑了一半（列名有、值不对）或权限受限 —— 退回旧口径，
                # 不能让同步整体失败。psycopg2 报错后事务已 aborted，必须 rollback 再重试。
                undef = type(e).__name__ in ("UndefinedColumn", "ProgrammingError")
                if not undef:
                    raise
                logger.warning("按 v2 口径读 sync_field_mapping 失败（{}），回退旧口径",
                               str(e)[:120])
                conn.rollback()
                cur = conn.cursor()
                v2 = False
                fetched = _fetch_mapping_rows(cur, bill_type, profile, v2, tenant_id)

            # 值字典（v2 新表；旧库/读失败时是空字典 → 只用 transform_type，行为与旧版一致）
            value_maps = _load_value_maps(cur, source_type, tenant_id) if v2 else {}

            header, detail = [], []
            for row in fetched:
                src, label, tgt, conv, scope = row[0], row[1], row[2], row[3], row[4]
                tcfg = row[5] if len(row) > 5 else None
                vcode = row[6] if len(row) > 6 else None
                if not src or not tgt:
                    continue
                # 明细判定：v2 的 scope 优先；为空/不存在时回退「明细.」前缀
                is_detail = (str(scope or "").strip().upper() == "DETAIL"
                             or str(label or "").startswith(_DETAIL_LABEL_PREFIX))
                expr = _compile_transform_expr(conv, _parse_jsonb(tcfg), vcode, value_maps)
                (detail if is_detail else header).append((src, tgt, expr))
            cur.close()
        finally:
            conn.close()
        if header or detail:
            result = {"header": header, "detail": detail}
    except Exception as e:                       # noqa: BLE001
        # 读表失败不能拖垮同步：静默回退代码默认（并留一行日志便于排查）
        logger.warning("读取 sync_field_mapping 失败，回退代码默认映射: {}", str(e)[:120])
        result = None
    _DB_RULE_CACHE[key] = (time.time(), result)
    return result


def clear_mapping_cache() -> None:
    """清空映射缓存（Java 侧发布映射后可调用，免等 300 秒 TTL）"""
    _DB_RULE_CACHE.clear()


def map_with_db_rules(record: Dict[str, Any],
                      rules: List[Tuple[str, str, str]],
                      target_table: str) -> Dict[str, Any]:
    """
    按**表里来的规则**映射一条记录（与 map_ql361_to_ai_ready 同语义，但目标列已确定）。

    Args:
        record:       源记录
        rules:        [(源字段, 目标列, 转换), ...]；转换可能是：
                        · 纯函数名（旧映射 / 代码种子）—— 行为与改造前完全一致；
                        · `名称:{参数}` —— transform_config（scale/format/trim…）；
                        · `enum:{字典}` —— value_map_code 解析出的枚举值字典。
        target_table: 目标主表名（仅用于返回结构对齐）
    """
    data: Dict[str, Any] = {}
    for src_field, tgt_col, conv in rules:
        raw = record.get(src_field)
        if raw is None or (isinstance(raw, str) and raw.strip() == ""):
            continue
        # status 已由 translate_status() 翻成**目标表自己的码**：
        #   · 整型状态机（0/1/2…）再走 to_int 无害；
        #   · 字符串状态机（confirmed/posted/draft）走 to_int 会变成 None，
        #     表现为"新同步的单据状态整列为空/默认值"。
        # 因此这里对 status 原样落库，不再套转换函数。
        if src_field == "status" and tgt_col == "status":
            value = raw
        else:
            name, params = parse_transform_expr(conv)
            value = transform_value(raw, name)
            # 参数加工（枚举字典 / 小数位 / 日期格式 / 去空白）——无参数时是空操作
            value = _apply_transform_params(value, name, params, raw)
        if value is None:
            continue
        data[tgt_col] = alias_person_name(src_field, tgt_col, value)
    return {"table": target_table, "data": data}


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
_FUND_BILL_DETAIL_RULES: List[DetailRule] = [
    # ql361 的**资金/凭证类**单据（901 提存转款 / 903 费用 / 904 其他收入 /
    # 807、809 预收款 / 808 预付款）详情 body **不是商品行**，而是**会计分录行**：
    # 实测非空字段 19~23 个，核心是 acode(科目编码) / afullname(科目名) /
    # jd(借贷方向) / tnode / totalmoney(金额) / remark —— **没有** gcode/gfullname/qty。
    # 若拿商品行映射（下面的 "*"）去套，只有 `amount` 一列能落进去，写出来就是
    # 「金额有值、费用项目与科目全空」的假明细（2026-09-30 实测确认）。
    # 目标表列名不统一（expense_code / income_no / to_account_no / account_no …），
    # 仍旧用「候选列表 + 按目标表裁剪」解决。
    # 候选顺序即优先级：种子脚本 `_pick()` 只取**第一个在目标表里存在**的列
    # （erp_expense_item 有 expense_code + subject_code，erp_cash_transfer_item
    #   有 to_account_no + to_subject_code），主列排在前面。
    ("acode",      ["expense_code", "income_no", "account_no", "to_account_no",
                    "subject_code", "to_subject_code"],                "none_if_empty"),
    ("afullname",  ["expense_name", "income_name", "account_name",
                    "to_account_name", "subject_name"],                "none_if_empty"),
    ("totalmoney", ["amount"],                                         "to_float"),
    ("remark",     ["remark"],                                         "none_if_empty"),
]

DETAIL_FIELD_MAPPINGS: Dict[str, List[DetailRule]] = {
    # 资金类单据走分录行规则（见上）；其余单据（商品行）落到 "*"
    "901": _FUND_BILL_DETAIL_RULES,
    "903": _FUND_BILL_DETAIL_RULES,
    "904": _FUND_BILL_DETAIL_RULES,
    "807": _FUND_BILL_DETAIL_RULES,
    "808": _FUND_BILL_DETAIL_RULES,
    "809": _FUND_BILL_DETAIL_RULES,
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
        ("bufullname",    ["pricing_unit", "product_unit", "small_unit"], "none_if_empty"),

        # ── 货位 / 区域 ──
        ("gpcode",        ["location"],                        "none_if_empty"),
        ("sacode",        ["area", "region"],                    "none_if_empty"),

        # ── 批号 / 生产日期 / 有效期 ──
        ("batchno",       ["batch_code", "batch_no"],          "none_if_empty"),
        ("batchsinput",   ["production_date"],                 "to_date"),
        ("expiredate",    ["expiry_date", "validity_date"],    "to_date"),

        # ── 数量（订货 / 出库 / 入库 / 拣货 / 未完成）──
        # 退货类明细表（602 退货单 / 605 退货申请 / 502 采购退货）没有 quantity，
        # 它的"本行数量"列叫 return_quantity ⇒ 追加候选，否则退货明细的数量永远是空。
        # ⚠️ 抽盘单（709）的 qty 是**账面数量**（→ stock_quantity），不是本行的通用候选，
        #    它走下面的 709 专属规则；此处**不要**把 stock_quantity 加进来，
        #    否则其它表一旦有同名列会被误配。
        ("qty",           ["quantity", "order_quantity", "return_quantity"], "to_float"),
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
        # 单价：`price` 兜底是为了 wms_borrow_order_item（借出单，列名就叫 price）；
        # 放在最后 ⇒ 只有前两个都不存在的表才会用到它。
        ("price",         ["unit_price", "unit_cost", "price"],  "to_float"),
        ("mprice",        ["small_unit_price"],                "to_float"),
        ("taxedprice",    ["unit_price_with_tax"],             "to_float"),
        ("initmprice",    ["original_price"],                  "to_float"),
        ("discountprice", ["discounted_unit_price"],           "to_float"),
        ("retailprice",   ["retail_price"],                    "to_float"),
        ("recentsaleprice", ["latest_sale_price"],             "to_float"),
        ("presaleprice",  ["wholesale_price"],                 "to_float"),
        # 成本价：各表列名不统一（成本调价单叫 old/new_cost 是特例，见 707 专属规则）
        ("costprice",     ["cost_price", "unit_cost", "ref_cost_price"], "to_float"),

        # ── 金额 ──
        ("totalmoney",    ["amount", "line_amount"],           "to_float"),
        ("taxedmoney",    ["amount_with_tax"],                 "to_float"),
        ("taxmoney",      ["tax_amount"],                      "to_float"),
        ("discountamount", ["discount_amount"],                "to_float"),
        ("discountmoney", ["discounted_amount"],               "to_float"),
        ("discountmoney1", ["favorable_amount"],               "to_float"),
        # 成本金额：退货类明细表没有 cost_amount，叫 ref_cost_amount（参考成本金额）
        ("costmoney",     ["cost_amount", "ref_cost_amount"],  "to_float"),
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

    # ── 707 成本调价单：明细行的语义是「原成本 → 新成本 → 差额」，**不是**通用商品行 ──
    # 目标表 erp_stock_cost_adjust_item 的列是 current_quantity / old_cost / new_cost /
    # old_amount / new_amount / diff_amount，通用候选（quantity / unit_price / amount…）
    # 一个都对不上 ⇒ 落库时被 `_filter_by_columns` 全裁掉，明细行只剩商品名与批次
    # （2026-09-30 实测：该表 15 处核心字段落空）。
    # 源字段取自 getfulldata 的 body 实测（tools/ql361-detail-peek.py 707）：
    #   qty=30.0  precostprice=28.1177  newcostprice=25.0
    #   precostmoney=843.53  newcostmoney=750.0  totalmoney=-93.53（差额）
    "707": [
        ("qty",          ["current_quantity"], "to_float"),
        ("precostprice", ["old_cost"],         "to_float"),
        ("newcostprice", ["new_cost"],         "to_float"),
        ("precostmoney", ["old_amount"],       "to_float"),
        ("newcostmoney", ["new_amount"],       "to_float"),
        ("totalmoney",   ["diff_amount"],      "to_float"),
        ("mqty",         ["piece_quantity"],   "to_float"),
    ],

    # ── 709 抽盘：明细行是「账面 / 实盘 / 差异」，列名同样是抽盘专用的 ──
    # erp_stock_take_item：stock_quantity(账面) / check_quantity(实盘) / diff_quantity(差异)
    # / cost_price / diff_amount。
    # 源字段取自 getfulldata 的 body 实测（tools/ql361-detail-peek.py 709）：
    #   qty=6.0(账面)  realqty=4.0(实盘)  offsetqty=2.0(差异)
    #   costprice=44.5  offsetmoney=89.0(差异金额)
    "709": [
        ("qty",        ["stock_quantity"],  "to_float"),
        ("realqty",    ["check_quantity"],  "to_float"),
        ("offsetqty",  ["diff_quantity"],   "to_float"),
        ("costprice",  ["cost_price"],      "to_float"),
        ("offsetmoney", ["diff_amount"],    "to_float"),
    ],
}


def detail_source_fields(bill_type: str) -> set[str]:
    """明细映射声明消费的源字段名（用于漂移巡检区分表头/明细字段）。"""
    return {src for src, _targets, _conv in detail_rule_list(bill_type)}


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
    field_list = detail_rule_list(bill_type)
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


def detail_rule_list(bill_type: str) -> List[DetailRule]:
    """
    某单据类型的**明细映射规则**（通用 + 专属，专属的同名源字段覆盖通用）。

    ⚠️ 口径必须与 `tools/seed-sync-field-mappings.py` 的 `collect_bill_mappings` 一致。
    原先这里写的是 `DETAIL_FIELD_MAPPINGS.get(bill_type) or DETAIL_FIELD_MAPPINGS["*"]`
    —— 专属规则**替换**通用规则。对 707 成本调价 / 709 抽盘这类"核心列名与通用商品行不同、
    但商品名/规格/批次仍走通用规则"的单据，会在「DB 映射缺失」的兜底路径下把商品行信息
    整段丢掉，两条路径行为不一致（2026-09-30 修正）。
    """
    merged: Dict[str, DetailRule] = {}
    for src, targets, conv in DETAIL_FIELD_MAPPINGS.get("*", []):
        merged[src] = (src, targets, conv)
    for src, targets, conv in DETAIL_FIELD_MAPPINGS.get(bill_type, []):
        merged[src] = (src, targets, conv)
    return list(merged.values())


def detail_mapped_sources(bill_type: str) -> set[str]:
    """明细映射**声明消费**的源字段名"""
    field_list = detail_rule_list(bill_type)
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
