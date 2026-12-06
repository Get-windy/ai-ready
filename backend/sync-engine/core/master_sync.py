"""
基础资料（主数据）同步

**为什么单独一个阶段**：单据同步只能"顺带"建出被单据用到的资料
（实测商品 28、客户 15），而源系统的真实档案是商品 3283 / 客户 3357 / 供应商 211 /
仓库 3 / 银行账户 34 —— 没被单据用到的资料一条也进不来。用户要的「配好账号密码
就能完整同步」必须包含这一步。

**方法名全部来自抓包**（见记忆 `ql361-api-map.md`），与直觉完全不同：
客户是 `bas.customer.getlist`（不是 client）、仓库是 `bas.store.getlist`（不是 stock）、
商品是 `bas.baseinfomanager.getlist?bastype=goods`（不是 goods）。

执行顺序有依赖，`MASTER_ORDER` 已排好：
    资料档案 → 商品分类 → 商品标签 → 客户等级 → 价格等级 → 等级价格关联

⚠️ 本模块直接建表数据（不走 TargetAdapter 的业务表映射），因为它写的是**档案表**
而不是单据表，字段映射规则完全不同（没有 billcode/billdate 那套）。
"""
from __future__ import annotations

import asyncio
import datetime
import json
import re
from typing import Any, Dict, List, Optional, Tuple

from loguru import logger

from core.ids import next_id

# ── 请求参数骨架 ──
R_PAGE = {"orders": "", "parid": 0, "pagetype": "erp", "displaytype": "tree",
          "pagerow": 1000, "pagenumber": 0}
CP_BASE = {"pnode": "00000", "root": "00000", "keywords": "", "showline": False,
           "showtree": False, "showstop": False}


def _c(**kw) -> Dict[str, Any]:
    base = dict(CP_BASE)
    base.update(kw)
    return base


# ══════════════════════════════════════════════════════════════════
# 数据源定义（全部经抓包验证）
# ══════════════════════════════════════════════════════════════════

# kind → (源方法, reportparam, conditionparam)
SOURCES: Dict[str, Tuple[str, Dict[str, Any], Dict[str, Any]]] = {
    "goods": ("cc.erp.bll.bas.baseinfomanager.getlist", R_PAGE,
              _c(root="00000", bastype="goods", showtree=False, showstop="2", showline=True)),
    # ── 期初应收 / 期初应付 ──
    # **不是业务单据，是账套启用时的基线余额** —— 所以归在基础资料阶段，
    # 与 `partybalance`（往来余额）/`acctbalance`（资金余额）/`stock`（库存现存量）
    # 同一类。用户口径（2026-10-15）：「期初应收和期初应付应该都算是基础资料吧！」
    #
    # ⚠️ 只能走**报表口径**：ql361 没有这两个类型的单据接口 ——
    #    `billbllmanager.getdatalist` 对 821/822 直接报「对不起，您没有此操作的权限」。
    #    报表名 = `ap_no_settlement_hx_list`（应付）/ `ar_no_settlement_hx_list`（应收）。
    "partyopenpay": ("cc.erp.bll.report.reportmanager.getdatalist", R_PAGE,
                     _c(pageid="ap_no_settlement_hx_list")),
    "partyopenrecv": ("cc.erp.bll.report.reportmanager.getdatalist", R_PAGE,
                      _c(pageid="ar_no_settlement_hx_list")),
    # 员工/职员档案（ql361 里叫 clerk，实测 15 人）。空条件即可取全量。
    # ⚠️ 别和 `operator`（系统登录账号，5 个）搞混 —— 那是能登录系统的人，
    #    而 clerk 是**业务上的人**（经手人/开单人/审核人引用的是它）。
    #    用户口径（2026-10-15）：「登录账号不要同步，我们到时候自己绑定」。
    "clerk": ("cc.erp.bll.bas.clerk.getlist", R_PAGE, _c()),
    "customer": ("cc.erp.bll.bas.customer.getlist", R_PAGE,
                 _c(root="00001", bastype="customer", showstop=False, showline=True)),
    "supplier": ("cc.erp.bll.bas.supplier.getlist", R_PAGE,
                 _c(root="00002", bastype="supplier", showstop="2", showline=True)),
    # 物流公司：同样是「往来单位」的一种（Party.roles 支持 LOGISTICS）
    "logistics": ("cc.erp.bll.bas.logistics.getlist", R_PAGE,
                  _c(root="00000", bastype="logistics", showline=True)),
    "store": ("cc.erp.bll.bas.store.getlist", R_PAGE,
              _c(root="00000", bastype="store", showtree=True)),
    # ⚠️ 银行账户：pnode 必须指到「银行存款」节点；**不能带 underpnode**（会限制回 2 条）
    "account": ("cc.erp.bll.bas.account.getlist",
                {**R_PAGE, "pagetype": "bank", "displaytype": "list"},
                _c(pnode="0000100002", root="00000", bastype="bank", pagetype="bank")),
    # 商品分类：商品接口的树形模式
    "category": ("cc.erp.bll.bas.baseinfomanager.getlist",
                 {**R_PAGE, "displaytype": "tree"},
                 _c(root="00000", bastype="goods", showtree=True, showstop="2", showline=False)),
    # 商品标签
    "tag": ("cc.erp.bll.bas.basgoodstags.getcanusedatalist", R_PAGE, {}),
    # 客户类型（= 客户等级 + 价格关联都在这一份数据里）
    "grade": ("cc.erp.bll.bas.dealertype.getlist", R_PAGE,
              _c(root="00000", bastype="dealertype", showtree=True)),
    # 商品品牌 / 计量单位 / 客户区域 —— 都走 `baseinfomanager` 的 bastype 分发
    "brand": ("cc.erp.bll.bas.baseinfomanager.getlist", R_PAGE,
              _c(root="00000", bastype="brand")),
    "unit": ("cc.erp.bll.bas.baseinfomanager.getlist", R_PAGE,
             _c(root="00000", bastype="unit")),
    "region": ("cc.erp.bll.bas.baseinfomanager.getlist", R_PAGE,
               _c(root="00000", bastype="region")),
    # 商品条码：独立接口，数据量最大（实测 6138 条）
    "barcode": ("cc.erp.bll.bas.barcode.getlist", R_PAGE, _c()),
}

# ── 往来单位分类树（客户 / 供应商）──
# ql361 的往来单位本身就是一棵树：root=00001(全部客户) / 00002(全部供应商) / 00003(物流公司)。
# 元组 = (取数方法, root, bastype, showstop, party_type, roles)
#
# ⚠️ 物流（00003）实测**没有下级分类**：68 家叶子直接挂在「物流公司」下（stage=2），
#    `showtree=True` 也拿不到分类；「其他往来单位」在 ql361 根本没有数据源（bastype 试遍
#    都报"不支持"）⇒ 只处理客户与供应商两类，物流/其他页面分类树为空是**符合源端事实**的。
PARTY_CATEGORY_ROOTS: List[Tuple[str, str, str, Any, int, str]] = [
    ("cc.erp.bll.bas.customer.getlist", "00001", "customer", False, 1, "CUSTOMER"),
    ("cc.erp.bll.bas.supplier.getlist", "00002", "supplier", "2", 2, "SUPPLIER"),
]

# BFS 展开分类树的节点上限（防源端树异常大时把同步拖死；实测客户 60 + 供应商 11）
PARTY_CATEGORY_MAX_NODES = 800

# kind → (目标表, 幂等键列, [(源字段, 目标列)])
TARGETS: Dict[str, Tuple[str, str, List[Tuple[str, str]]]] = {
    "goods": ("erp_product", "product_code", [
        ("fullname", "product_name"), ("code", "product_code"), ("spec", "spec"),
        ("ufullname", "unit"), ("bufullname", "unit"), ("brandfullname", "brand"),
        # ⚠️ 商品**真实**的分类挂在树节点上：`pnode` = 其分类节点的编码（如 1000210001），
        #    与 `erp_product_category.category_code`（现在存分类节点的 tnode）对得上 ⇒ 按它关联。
        #    而 `goodsclassname`（旧映射到 category）**源端根本没回填**：实测 3291 条里 3288 条是
        #    「其他」，正是"商品和分类脱节"的根源（2026-10-16）。
        ("pnode", "category_code"), ("shelflife", "shelf_life_days"),
        ("saletaxrate", "tax_rate"), ("remark", "remark"),
        ("easycode", "product_code_alias"), ("isstandard", "is_standard_product"),
        ("urtailprice", "retail_price"), ("origin", "origin"), ("pattern", "model"),
        ("imgurl", "image_url"), ("qty", "available_stock"),
        # 以下 5 个是「源端有值、目标列却整列为空」的补映射（实测非空率见注释）；
        # 语义都对着实体 `erp/erp-stock/.../entity/Product.java` 的字段注释核过：
        #   near_expiry_days 注释「近效期天数」↔ batchwarndays（982/1000，值如 45）
        #   use_coupon 注释「使用优惠券 0=否 1=是」↔ applycoupon（1000/1000）
        #   barcode 注释「条形码」↔ commonunitbarcode（531/1000）
        #   purchase_price ↔ recbuyprice（145/1000，多为 0，聊胜于无）
        #   mall_shelf_status「上架状态」↔ isputon（989/1000）
        # ⚠️ 刻意没补 `mixsaleprice`：值像「最低售价」而 standard_price 注释是「标准售价」，
        #    语义对不上就不写（宁可空着，也别写错 —— 欠款抓错那次的教训）。
        ("batchwarndays", "near_expiry_days"),
        ("applycoupon", "use_coupon"),
        ("commonunitbarcode", "barcode"),
        ("recbuyprice", "purchase_price"),
        ("isputon", "mall_shelf_status"),
        # ── 商品特性开关（2026-10-17 用户实报「没同步商品开启商品特性」）──
        # 实测（前 1000 条商品）：
        #   isbatchno / batchno 都是 990 个 1、10 个 0，且**逐行完全相同**
        #     ⇒ 源端一个「保质期/批次号」特性同时写这两个字段，不是一个值一个开关。
        #        目标侧对应两列：
        #          is_batch_expiry_managed = 商品表单那个「保质期/批次号」勾选框（用户要的就是它）
        #          is_batch_managed        = 系统配置「批号管理」的统计口径（SysConfigMapper）
        #        两列都写，否则配置页的统计会与商品上的勾选对不上。
        #   isserial 全为 0（该租户没有启用序列号的商品）—— 仍然映射：
        #     它决定「序列号管理」统计与以后新商品的行为，不是"源端没值就不写"。
        #   skuid 是该接口里**唯一**的 SKU 字段（1000/1000 非空且唯一，如 82813924）。
        #     目标是 varchar，`_coerce` 会转成字符串 —— int 直接写 varchar 会被
        #     asyncpg 拒（`expected str, got int`，2026-09-28 踩过）。
        ("isbatchno", "is_batch_expiry_managed"),
        ("batchno", "is_batch_managed"),
        ("isserial", "is_serial_managed"),
        ("skuid", "sku"),
    ]),
    # 期初应收/应付 → 往来台账（finance_receivable / finance_payable）。
    # 与 803~806 的往来调整**共用同一本台账**，靠 `source_bill_type`（'822'/'821'）
    # 区分"期初"与"往来调整"。
    # ⚠️ 幂等键用 `source_id`（=源侧 billid）：台账没有独立单据号列，
    #    而 ql361 的红冲单与原单共用单据号，用单号做键会互相覆盖。
    "partyopenrecv": ("finance_receivable", "source_id", [
        ("billcode",  "source_no"),        # QCYSKD-YYYYMMDD-NNN
        ("billid",    "source_id"),
        ("billtype",  "source_bill_type"),
        ("billmoney", "total_amount"),     # 期初挂账金额
        ("jremain",   "remaining_amount"), # 未结金额
        ("cfullname", "customer_name"),
        ("billdate",  "due_date"),
        ("remark",    "remark"),
    ]),
    "partyopenpay": ("finance_payable", "source_id", [
        ("billcode",  "source_no"),        # QCYFKD-YYYYMMDD-NNN
        ("billid",    "source_id"),
        ("billtype",  "source_bill_type"),
        ("billmoney", "total_amount"),
        ("jremain",   "remaining_amount"),
        ("cfullname", "supplier_name"),    # 应付侧列名是 supplier_name（应收侧才是 customer_name）
        ("billdate",  "due_date"),
        ("remark",    "remark"),
    ]),
    # 员工/职员档案 → hr_employee。
    # 只映射**语义一一对应**的列；`position`（源侧是"老板"这类中文名，而目标是 id）
    # 与 `bid`（ql361 的部门 id，与我们 sys_department 的 id 不是同一套）**刻意不写** ——
    # 写错比空着更糟（会显示成别人的部门）。这两项的关联留到"按名字解析"再做。
    # `user_id`（登录账号）也**不写**：用户口径「登录账号不要同步，我们到时候自己绑定」。
    "clerk": ("hr_employee", "employee_no", [
        ("code",         "employee_no"),
        ("fullname",     "employee_name"),
        ("tel",          "phone"),
        ("gender",       "gender"),
        ("idcard",       "id_card"),
        ("joinworkdate", "hire_date"),
        ("memo",         "remark"),
        # ⚠️ `flag` **不映射到 status**：ql361 的 flag 与本系统的状态机（试用2/在职1/离职0）
        #    不是同一套口径，直接写会把全部同步员工落成「离职」（2026-10-29 实报）。
        #    status 是本系统**本地管理**的状态（转正/离职/复职），同步不应覆盖；
        #    新插入的行走库默认值 1（在职），已存在的行保持原状态。
        ("email",        "email"),
        ("birthday",     "birth_date"),
    ]),
    # ★ 客户与供应商都是 **biz_party**（ERP 往来单位），用 `roles` 区分身份。
    #   ⚠️ 不是 crm_customer（那是 CRM 模块的客户），也不是 erp_supplier
    #      （该表**没有实体**，是遗留表）。用户两次强调过这个区分。
    #   实体判据：`cn.aiedge.erp.party.entity.Party` → `@TableName("biz_party")`，
    #   接口是 `MdCustomerController` / `PartyController`。
    "customer": ("biz_party", "party_code", [
        ("fullname", "party_name"), ("code", "party_code"),
        ("briefname", "short_name"), ("address", "address"), ("tel", "phone"),
        ("taxno", "tax_number"), ("bankname", "bank_name"),
        ("accountno", "bank_account"), ("fax", "fax"),
        ("legalperson", "legal_person"), ("memo", "remark"),
        ("email", "email"), ("website", "website"),
        # 以下 7 个是「源端有值、目标列却整列为空」的补映射（2026-09-28 实测非空率）：
        #   easycode 1000/1000、lng·lat 967、rfullname 997、fromtypename 1000、
        #   defaultclerkbfullname 1000、lasttradedate 833（源端无 bankname/legalperson/
        #   email/website 这些字段，taxno·accountno·fax 源端本就是 0/1000，别误当漏映射）
        ("easycode", "mnemonic_code"),
        ("lng", "longitude"), ("lat", "latitude"),
        ("rfullname", "region"),
        ("fromtypename", "customer_source"),
        # ⚠️ 我方「默认经手人」取 `defaultcfullname`（默认业务员姓名，如 杨生淮/高晓丽），
        #    **不是** `defaultclerkbfullname` —— 后者实测值是「管理部」，是**部门**。
        #    （同一个坑在详情 header 的 `bfullname` 上踩过一次，这次是第二回。）
        ("defaultcfullname", "default_handler_name"),
        ("lasttradedate", "last_trade_time"),
        # ★ 源系统的 createtime = 客户**真实建档日期**（实测 1000/1000 非空，如 2022-11-05 20:45:13）。
        #   本表原有的 create_time 是「这行数据写进我们库的时间」——外链同步批量导入时它等于导入时刻，
        #   与建档日期无关，按它筛「新增日期」筛到的是导入批次。故补此映射（配迁移 V11.611.0 加列）。
        ("createtime", "establish_time"),
    ]),
    "supplier": ("biz_party", "party_code", [
        ("fullname", "party_name"), ("code", "party_code"),
        ("briefname", "short_name"), ("address", "address"), ("tel", "phone"),
        ("taxno", "tax_number"), ("bankname", "bank_name"),
        ("accountno", "bank_account"), ("fax", "fax"),
        ("legalperson", "legal_person"), ("memo", "remark"),
        ("email", "email"), ("website", "website"),
        # 与「客户」同源字段、同处置：源系统 createtime = 真实建档日期
        # （我方 create_time 只是入库时刻，批量导入会挤在同一个时间戳上）
        ("createtime", "establish_time"),
    ]),
    # 物流公司：与客户/供应商同落 biz_party，身份换成 LOGISTICS
    "logistics": ("biz_party", "party_code", [
        ("fullname", "party_name"), ("code", "party_code"),
        ("briefname", "short_name"), ("address", "address"), ("tel", "phone"),
        ("taxno", "tax_number"), ("bankname", "bank_name"),
        ("accountno", "bank_account"), ("fax", "fax"),
        ("memo", "remark"), ("email", "email"),
        # 同上：真实建档日期（源 createtime）→ establish_time
        ("createtime", "establish_time"),
    ]),
    # 商品品牌
    "brand": ("erp_product_brand", "brand_name", [
        ("fullname", "brand_name"), ("easycode", "mnemonic_code"),
        ("remark", "remark"),
    ]),
    # 计量单位（落"单位字典"表；`erp_product_unit` 是商品的多单位，不是字典）
    "unit": ("erp_product_unit_dict", "unit_name", [
        ("fullname", "unit_name"), ("easycode", "mnemonic_code"),
        ("remark", "remark"), ("isdefault", "is_default"),
    ]),
    # 客户区域（树，简化为平铺；parent_id 留待需要层级时再补）
    "region": ("erp_customer_region", "region_code", [
        ("rid", "region_code"), ("fullname", "region_name"),
        ("stage", "region_level"), ("sonno", "sort_order"),
    ]),
    "store": ("erp_warehouse", "warehouse_code", [
        ("fullname", "warehouse_name"), ("code", "warehouse_code"),
        ("fulladdr", "address"), ("address", "address"),
        ("dutyofficer", "contact_person"), ("easycode", "easy_code"),
        ("memo", "remark"),
    ]),
    # ⚠️ finance_account **没有 account_code 列**（有 easy_code / subject_code）——
    #    幂等键用 easy_code，写 account_code 会让整批"跳过 34 条"而不报错。
    "account": ("finance_account", "easy_code", [
        ("fullname", "account_name"), ("code", "subject_code"),
        ("briefname", "brief_name"),
        ("bankaccount", "bank_account"), ("bankaccountname", "account_holder"),
        ("bankaddress", "bank_name"), ("easycode", "easy_code"),
        ("memo", "remark"), ("nature", "account_type"),
    ]),
}

# pricegrade / gradeprice 是**从客户等级派生**出来的（ql361 没有独立接口），
# 但仍要登记在这里，否则 run_master_sync 的 `kind not in SOURCES` 会把它们跳过。
DERIVED_FROM_GRADE = {"pricegrade", "gradeprice"}
SOURCES["pricegrade"] = SOURCES["grade"]
SOURCES["gradeprice"] = SOURCES["grade"]
SOURCES["partygrade"] = SOURCES["customer"]
SOURCES["partybalance"] = SOURCES["customer"]
SOURCES["productprice"] = SOURCES["goods"]
SOURCES["subject"] = SOURCES["account"]
SOURCES["acctbalance"] = SOURCES["account"]
SOURCES["stock"] = SOURCES["store"]
SOURCES["productunit"] = SOURCES["goods"]
SOURCES["pricerule"] = SOURCES["goods"]
SOURCES["acctperiod"] = SOURCES["goods"]
SOURCES["contact"] = SOURCES["customer"]
# 往来单位分类树：真正的方法/参数按 `PARTY_CATEGORY_ROOTS` 逐类型取（客户、供应商两套），
# 这里登记只为通过 run_master_sync 的 `kind not in SOURCES` 校验。
SOURCES["partycategory"] = SOURCES["customer"]
# 商品图片本地化：数据源就是已同步的商品主档（不调 ql361 接口），
# 登记在这里只是为了「同步此项」能通过 kind 校验。
SOURCES["image"] = SOURCES["goods"]

# 执行顺序（**依赖决定**，别按直觉排）：
#   · 客户档案要引用客户等级的 id ⇒ grade 必须排在 customer **之前**
#     （曾经把 customer 排在前面，结果等级表还空着，3357 条客户的 customer_level 全没关联上）
#   · 等级价格关联依赖 grade 与 pricegrade
#   · 商品分类会回填商品的 category_id ⇒ category 排在 goods 之后
MASTER_ORDER = [
    # ★ 员工/职员**排在最前**（2026-10-15，用户口径）：
    #   「先同步员工，再同步其他基础资料，因为基础资料尤其是客户、供应商、物流、
    #     其他往来单位可能都有经手人字段要管理」。
    #   两处依赖它，顺序错了就落不上：
    #     · 往来单位档案的 `defaultcfullname`（默认经手人）→ biz_party.default_handler_id
    #     · 业务单据的经手人（源 `cfullname`，不是 `dutyofficer`）/ 开单人 / 审核人
    #       → salesman_id / sales_person_id / handler_id / purchaser_id / creator_id / auditor_id
    "clerk",
    "grade", "pricegrade", "gradeprice",     # 等级 + 价格等级 + 两者关联
    "goods", "category",                     # 商品 → 分类（分类会回填商品）
    "customer", "partygrade", "contact",     # 往来单位（客户/供应商/物流同表）→ 等级关联 → 主联系人
    "supplier", "logistics",
    "partycategory",                 # 往来单位分类树（建分类 + 把叶子挂到分类上，会更新 biz_party）
    "store", "account",
    "tag", "brand", "unit", "region",
    "barcode",        # 依赖商品已同步（按 product_code 关联）
    "productprice",   # 商品各价格等级的价格（来自商品档案的 presaleprice1~8）
    "subject",        # 会计科目（树，逐层展开）
    "partyopenrecv",  # 期初应收单（账套启用基线，报表口径）
    "partyopenpay",   # 期初应付单（同上）
    # ⚠️ **partybalance / acctbalance / stock 默认不跑**（2026-10-15，用户口径）：
    #    「库存应该是**核对为准**，只要是采购和销售正确，库存和资金肯定就基本自然对的，
    #      如果哪里有问题再补充！」
    #    这三项不是"档案"（有则更新、无则新增），而是拿旧系统的**当前存量数字**去
    #    **覆盖**本系统的对应数字 —— 而本系统的库存/资金是**由采购-销售单据算出来的**，
    #    覆盖等于把算出来的正确结果抹掉。
    #    kind 定义与实现都保留着（在 MASTER_ABSOLUTE_KINDS 里，也不属于档案同步），
    #    将来要做成"**核对**（对比源侧存量 vs 本地算出来的量，不一致就报差异）"
    #    时直接启用即可 —— 比"覆盖"正确得多。
    # "partybalance",  # 往来应收应付余额（含期初，由报表拿）—— 改为核对，见上
    # "acctbalance",   # 资金账户级余额（明细账，pagerow 要够大）—— 改为核对，见上
    # "stock",         # 库存现存量（pageid=stock_status + 按仓库 sid）—— 改为核对，见上
    "productunit",    # 商品多单位 + 每单位价格（GetGoodsPriceModifyDataSource）
    "pricerule",      # 客户/级别指定价（PriceManager.GetPriceRules，type 区分）
    "acctperiod",     # 会计期间（空参数即可）
]

# kind → 该类资料会**写入或更新**的目标表。
# 用途：同步收尾时按"本次真的写过的表"执行 ANALYZE（见 core/db.analyze_tables）——
# 基础资料也是批量写入，统计陈旧时规划器会选错计划。
# 与上面的 SOURCES / TARGETS 是同一份事实的手工清单：改同步逻辑时要同步更这里，
# 别去猜表名（例如 stock 已不再直写 erp_stock，落的是两张调整单表）。
MASTER_SYNC_TABLES: Dict[str, Tuple[str, ...]] = {
    "grade": ("biz_customer_grade",),
    "pricegrade": ("erp_product_grade",),
    "gradeprice": ("erp_customer_grade_price",),
    "goods": ("erp_product",),
    "category": ("erp_product_category", "erp_product"),   # 分类建表 + 回填商品的 category_id
    "customer": ("biz_party",),
    "clerk": ("hr_employee",),
    "supplier": ("biz_party",),
    "logistics": ("biz_party",),
    "partygrade": ("biz_party_grade_relation",),
    "contact": ("biz_party_contact",),
    "partycategory": ("biz_party_category", "biz_party"),   # 建分类 + 把叶子挂到 biz_party
    "store": ("erp_warehouse",),
    "account": ("finance_account",),
    "tag": ("erp_mall_tag",),
    "brand": ("erp_product_brand",),
    "unit": ("erp_product_unit_dict",),
    "region": ("erp_customer_region",),
    "barcode": ("erp_product_barcode",),
    "productprice": ("erp_product_grade_price",),
    "subject": ("finance_account_subject",),
    "partyopenrecv": ("finance_receivable",),
    "partyopenpay": ("finance_payable",),
    # ⚠️ 这里只能放**本系统的目标表名**。原先这两项各混进了一个**源端 pageid**
    # （`finance_assets_treebyaxuiliaryaccount` / `finance_detail` —— 都是 ql361 的报表名），
    # 而消费方（清库 `_purgeable_tables`、同步后的 `analyze_tables`）把它们当本地表用：
    #     清库时 `SELECT COUNT(*) FROM finance_assets_treebyaxuiliaryaccount`
    #     → PG 报「关系不存在」→ **整个事务被 abort** → 后面每一张表的 COUNT/DELETE 全部连坐失败
    #     → 用户点清库看到「共删 0 行（0 表）」，而数据一行没动（2026-10-16 实报）。
    # 源端 pageid 属于「怎么取数」，该写在各自的同步实现里（见 `_sync_party_balance`
    # 里的 `pageid` 常量），不属于「落到哪张表」。
    "partybalance": ("biz_party",),
    "acctbalance": ("finance_account",),
    "stock": ("erp_stock_adjustment", "erp_stock_adjustment_item"),
    "productunit": ("erp_product_unit",),
    "pricerule": ("erp_customer_grade_price", "erp_customer_product_price"),
    "acctperiod": ("fin_accounting_period",),
}

# 会以【源系统的绝对量】覆盖本系统基础资料的 kind —— 阶段二起必须跳过它们。
#
# 为什么单列出来（2026-10-14）：
#   这三项与"档案类"同步有本质区别 —— 档案是"有则更新、无则新增"，而这三项是拿旧系统的
#   **当前存量数字**去**覆盖**本系统的对应数字：
#     · stock        → 建 erp_stock_adjustment(ABSOLUTE_MIRROR/DRAFT)，Java 侧 30 秒自动过账，
#                      StockServiceImpl.adjustToAbsolute 把库存**置为源值**；
#     · acctbalance  → UPDATE finance_account SET balance = 源值；
#     · partybalance → 先把本租户 biz_party 的余额列**清零**，再按源报表整表重写。
#   双系统并行期（阶段二）两边都在动库存资金，旧系统的这些绝对量**已经不准**，
#   拿它覆盖本系统 = 把并行期真实发生过的出入库、收付款抹掉，且不报错、只体现为数字变错。
#   ⇒ 由 run_master_sync 的 phase 参数决定是否执行（见 core/db.py 的
#     phase_allows_master_absolute_write）。
MASTER_ABSOLUTE_KINDS = ("partybalance", "acctbalance", "stock")


def _parse_default_price(s: str) -> Tuple[str, float]:
    """ql361 的价格规则字符串 → (价格方案名, 系数)。例：'餐饮店*1.22' → ('餐饮店', 1.22)"""
    s = (s or "").strip()
    m = re.match(r"^(.*?)\*([0-9.]+)$", s)
    if m:
        try:
            return m.group(1), float(m.group(2))
        except ValueError:
            pass
    return (s or "默认价"), 1.0


# ══════════════════════════════════════════════════════════════════
# 数据库小工具（档案表结构简单，直接用 SQL 写；不走 TargetAdapter 的单据映射）
# ══════════════════════════════════════════════════════════════════

def _cols(cur, table: str) -> set:
    cur.execute("SELECT column_name FROM information_schema.columns "
                "WHERE table_schema='public' AND table_name=%s", (table,))
    return {r[0] for r in cur.fetchall()}


def _coerce(v: Any, t: str) -> Any:
    """按目标列类型转值；失败返回 None（宁可少写一列，也不要整条失败）"""
    if v is None or v == "":
        return None
    if t in ("integer", "bigint", "smallint"):
        s = str(v).strip()
        try:
            return int(s)
        except (ValueError, TypeError):
            try:
                return int(float(s))
            except (ValueError, TypeError):
                return None
    if t in ("numeric", "real", "double precision"):
        try:
            return float(str(v).replace(",", ""))
        except (ValueError, TypeError):
            return None
    if t.startswith("timestamp"):
        # 源端给的是 "2026-08-02 00:00:00" 这类文本；交给 PG 隐式转换。
        # （create_time/update_time 这类列本来就不出现在映射表里，不会误覆盖）
        s = str(v).strip()
        return s[:19] if len(s) >= 10 else None
    if t == "date":
        s = str(v).strip()
        return s[:10] if len(s) >= 8 else None
    return str(v)[:4000]


def _coltypes(cur, table: str) -> Dict[str, str]:
    cur.execute("SELECT column_name, data_type FROM information_schema.columns "
                "WHERE table_schema='public' AND table_name=%s", (table,))
    return {r[0]: r[1] for r in cur.fetchall()}


def _resolve_employee_id(cur, tenant_id: int, name: Any) -> int:
    """
    按**名字**查员工 id（`hr_employee`）；查不到返回 0。

    <p>**只查、不建**：员工是"人"，凭一个名字凭空建档会污染员工名册与权限分配
    （与 `resolver.py` 里 `employee` 实体的 `auto_create=False` 同口径）。</p>

    <p>所以 `clerk`（员工档案）必须**先同步**，这里才查得到 —— 这正是
    `MASTER_ORDER` 把 `clerk` 排在所有往来单位之前的原因。</p>
    """
    nm = str(name or "").strip()
    if not nm:
        return 0
    try:
        cur.execute(
            "SELECT id FROM hr_employee WHERE tenant_id = %s AND employee_name = %s "
            "AND deleted = 0 LIMIT 1",
            (tenant_id, nm),
        )
        row = cur.fetchone()
        return int(row[0]) if row else 0
    except Exception:  # noqa: BLE001 - 解析失败不该中断整批资料的写入
        return 0


def _upsert(cur, table: str, cols: set, data: Dict[str, Any], keycol: str,
            tenant_id: int, extra_where: str = "", extra_params: tuple = ()) -> Optional[int]:
    """
    按 keycol + tenant_id 幂等写入，返回主键 id。

    `extra_where` 用于**同一张表里区分身份**的场景：客户与供应商都落 `biz_party`，
    而两者的编码可能撞车（ql361 侧客户码与供应商码都是纯数字），
    所以查重要带上 `roles`，否则供应商会覆盖掉同码的客户。
    """
    if "tenant_id" in cols:
        data["tenant_id"] = tenant_id
    if "deleted" in cols and "deleted" not in data:
        data["deleted"] = 0
    cur.execute(f"SELECT id FROM {table} WHERE {keycol} = %s AND tenant_id = %s "
                f"{extra_where} LIMIT 1", (data[keycol], tenant_id, *extra_params))
    found = cur.fetchone()
    if found:
        sets = ", ".join(f"{k} = %s" for k in data)
        cur.execute(f"UPDATE {table} SET {sets} WHERE id = %s",
                    list(data.values()) + [found[0]])
        return int(found[0])
    if "id" in cols:
        data["id"] = next_id()
    ks = list(data)
    cur.execute(f"INSERT INTO {table} ({','.join(ks)}) "
                f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
    return data.get("id")


# 资金账户在 ql361 里挂在**两个**节点下：1001 库存现金（现金 / 店面备用金 / 敦煌店面备用金 …）
# 与 1002 银行存款（农业银行一 / 微信账户 / 支付宝账户 …）。
# ⚠️ 2026-09-30 之前只拉了「银行存款」一个节点 ⇒ 现金类账户从来没同步过来，
#    费用单上「现金 / 店面备用金」这类付款账户因此挂不上档案（252 条单据受影响）。
ACCOUNT_PNODES = ("0000100001", "0000100002")


async def _fetch_pages(client, method: str, rp: Dict[str, Any],
                       cp: Dict[str, Any]) -> List[Dict[str, Any]]:
    """拉一个条件组合下的全部行（自动翻页：ql361 单页上限 1000，商品 3283 只取首页会漏 2/3）"""
    rows: List[Dict[str, Any]] = []
    page = 0
    while True:
        pr = dict(rp)
        pr["pagenumber"] = page
        r = await client.call(method, {"reportparam": pr, "conditionparam": dict(cp)})
        data = (r.get("data") or {}) if isinstance(r, dict) else {}
        batch = data.get("datasource") or []
        if not batch:
            break
        rows.extend(batch)
        total = int(data.get("rowcount") or 0)
        if len(rows) >= total or page > 20:
            break
        page += 1
    return rows


async def _fetch_all(client, kind: str) -> List[Dict[str, Any]]:
    """按 kind 拉全部（自动翻页；`account` 需要合并现金 + 银行两个节点）"""
    method, rp, cp = SOURCES[kind]
    if kind != "account":
        return await _fetch_pages(client, method, rp, cp)

    merged: List[Dict[str, Any]] = []
    seen: set = set()
    for pnode in ACCOUNT_PNODES:
        for row in await _fetch_pages(client, method, rp, {**cp, "pnode": pnode}):
            # 账户编码（缺失时退回名称）去重，避免两个节点间出现重复行
            key = str(row.get("code") or row.get("acode") or row.get("fullname") or id(row))
            if key in seen:
                continue
            seen.add(key)
            merged.append(row)
    return merged


async def _sync_simple(client, cur, conn, kind: str, tenant_id: int,
                       mapping_profile: str = "default",
                       source_type: str = "ql361") -> str:
    """
    批量 upsert 型资料（商品/客户/供应商/仓库/银行账户/标签/客户等级）。

    <p><b>字段映射驱动（2026-12-06）</b>：先按代码里的基线字段对（保证不漏列），
    再用 `sync_field_mapping` 里<b>已发布</b>的 `master:&lt;kind&gt;` 映射覆盖同名列
    —— 这样映射页改字段/加转换是真的会生效，同时未配置的列仍按基线写入。</p>
    """
    # 资料项的已发布映射（header 即字段级规则；明细 scope 不适用于资料）
    master_rules: List[Tuple[str, str, str]] = []
    try:
        from adapters.mapping.ql361_mapping import load_db_mappings
        loaded = load_db_mappings(f"master:{kind}", source_type,
                                  mapping_profile or "default", tenant_id)
        master_rules = list((loaded or {}).get("header") or [])
        if master_rules:
            logger.info("资料 {} 使用已发布映射 {} 条（profile={}）",
                        kind, len(master_rules), mapping_profile or "default")
    except Exception as e:                       # noqa: BLE001
        logger.warning("读取资料 {} 的字段映射失败，按代码基线执行: {}", kind, str(e)[:120])
    table, keycol, pairs = TARGETS.get(kind) or (None, None, None)
    if kind == "tag":
        table, keycol, pairs = "erp_mall_tag", "tag_code", [
            ("fullname", "tag_name"), ("gtid", "tag_code"), ("weight", "sort_order")]
    elif kind == "grade":
        table, keycol, pairs = "biz_customer_grade", "grade_code", [
            ("fullname", "grade_name"), ("dealertypeid", "grade_code")]

    rows = await _fetch_all(client, kind)
    types = _coltypes(cur, table)
    cols = set(types)
    ok = skip = fail = 0

    # 商品标签：ql361 用**位掩码**编码 —— 商品上的 `tag` 是位组合，
    # 标签定义里的 `fvalue` 是位值（1/2/4/8/16/…）。必须按位解析成标签名，
    # 否则写进 `mall_tags` 的只是一串看不懂的数字（例：tag=526336 → 524288+2048 两个标签）。
    tag_bits: List[Tuple[int, str]] = []
    if kind == "goods" and "mall_tags" in cols:
        try:
            for t in await _fetch_all(client, "tag"):
                fv = t.get("fvalue")
                nm = str(t.get("fullname") or "").strip()
                if fv and nm:
                    tag_bits.append((int(fv), nm))
        except Exception as e:                       # noqa: BLE001
            logger.warning("拉取商品标签定义失败，本次不解析标签位: {}", str(e)[:100])
    for row in rows:
        # 商城标签：优先复用标准槽位（TAG_1..TAG_20），而不是每次同步都新增独立行。
        #   ① 同名标签已存在 → 更新排序并启用；
        #   ② 否则占用一个默认占位（名称「标签N」）→ 改名 + 启用；
        #   ③ 槽位用尽才走下方原逻辑新增（tag_code = 源 gtid）。
        # 这样字典始终保持「20 个槽位 + 真实标签名」，未启用的占位不产生噪音。
        if kind == "tag":
            name = str(row.get("fullname") or "").strip()
            if not name:
                skip += 1
                continue
            try:
                sort_order = int(row.get("weight") or 0)
            except (TypeError, ValueError):
                sort_order = 0
            try:
                cur.execute(
                    "SELECT id FROM erp_mall_tag WHERE tenant_id = %s AND deleted = 0 "
                    "AND tag_name = %s LIMIT 1", (tenant_id, name))
                hit = cur.fetchone()
                if hit:
                    cur.execute(
                        "UPDATE erp_mall_tag SET status = 1, sort_order = %s, update_time = now() "
                        "WHERE id = %s", (sort_order, hit[0]))
                    ok += 1
                    continue
                cur.execute(
                    "SELECT id FROM erp_mall_tag WHERE tenant_id = %s AND deleted = 0 "
                    "AND tag_name ~ '^标签[0-9]+$' "
                    "ORDER BY sort_order ASC, id ASC LIMIT 1 FOR UPDATE",
                    (tenant_id,))
                slot = cur.fetchone()
                if slot:
                    cur.execute(
                        "UPDATE erp_mall_tag SET tag_name = %s, status = 1, sort_order = %s, "
                        "update_time = now() WHERE id = %s",
                        (name, sort_order, slot[0]))
                    ok += 1
                    continue
            except Exception as e:                       # noqa: BLE001
                conn.rollback()
                fail += 1
                if fail <= 3:
                    logger.warning("tag 槽位复用失败 [{}]: {}",
                                   name[:24], str(e).splitlines()[0][:110])
                continue

        data: Dict[str, Any] = {}
        for src, dst in pairs:
            if dst not in cols:
                continue
            val = _coerce(row.get(src), types[dst])
            if val is not None:
                data[dst] = val
        # 已发布映射覆盖：映射页里配置了哪些目标列，就以映射为准（可带转换）；
        # 没配置的列继续用上面的代码基线，保证不漏字段。
        if master_rules:
            try:
                from adapters.mapping.ql361_mapping import map_record_by_rules
                mapped = (map_record_by_rules(row, master_rules, table).get("data") or {})
                for k, v in mapped.items():
                    if k not in cols or v is None:
                        continue
                    data[k] = v if k == "status" else _coerce(v, types[k])
            except Exception as e:                   # noqa: BLE001
                if fail < 3:
                    logger.warning("资料 {} 应用字段映射失败: {}", kind,
                                   str(e).splitlines()[0][:120])
        # 资金账户的幂等键是 `easy_code`，但源侧它**可以为空**（实测 100101「现金」的
        # easycode 就是空串）—— 那样整条账户会被跳过、永远同步不进来。
        # 用科目编码（源 `code`，账户的科目号，唯一且必有）兜底。
        if kind == "account" and "easy_code" not in data:
            code = str(row.get("code") or "").strip()
            if code:
                data["easy_code"] = code
        if keycol not in data:
            skip += 1
            continue
        # 商品：把位掩码 `tag` 解析成标签名串
        if kind == "goods" and tag_bits:
            raw_tag = row.get("tag")
            try:
                bits = int(raw_tag or 0)
            except (TypeError, ValueError):
                bits = 0
            if bits:
                names = [nm for fv, nm in tag_bits if bits & fv]
                if names:
                    data["mall_tags"] = ",".join(names)

        # 往来单位的身份：客户/供应商/物流公司都落 biz_party，靠 roles 区分
        # （实体 Party 的注释：多重身份，逗号分隔 CUSTOMER/SUPPLIER/LOGISTICS/OTHER）
        if kind in ("customer", "supplier", "logistics"):
            role = {"customer": "CUSTOMER", "supplier": "SUPPLIER",
                    "logistics": "LOGISTICS"}[kind]
            if "roles" in cols:
                data["roles"] = role
            if "party_type" in cols:
                data["party_type"] = {"customer": 1, "supplier": 2,
                                      "logistics": 3}[kind]
            if "status" in cols:
                data["status"] = 1
            # 成交等级：ql361 客户的 `dealertypeid` → biz_customer_grade.**
            # ⚠️ 存**等级名**到 `party_level`：该列是 **varchar**，装不下雪花 id；
            #    正式的等级关联另走 `biz_party_grade_relation`（见 _sync_party_grade）。
            if kind == "customer":
                dtid = row.get("dealertypeid")
                if dtid:
                    cur.execute("SELECT grade_code, grade_name FROM biz_customer_grade "
                                "WHERE grade_code = %s AND tenant_id = %s LIMIT 1",
                                (str(dtid), tenant_id))
                    gr = cur.fetchone()
                    if gr and "party_level" in cols:
                        data["party_level"] = gr[1]

        # 客户等级补充折扣率/描述（来自 defaultprice 的系数）
        if kind == "grade":
            plan, rate = _parse_default_price(str(row.get("defaultprice") or ""))
            if "discount_rate" in cols:
                # ⚠️ 目标列 biz_customer_grade.discount_rate 是**百分数**口径
                # （CustomerGradeServiceImpl.getDiscountRate 无配置时返回 100 = 不打折）；
                # ql361 的 defaultprice 是**系数**（'餐饮店*1.22' → 1.22）。
                # 直接写系数会让 1.22 被当成 1.22%（即用户看到的 *0.01），必须 ×100。
                data["discount_rate"] = round(rate * 100, 4)
            if "description" in cols:
                data["description"] = f"{row.get('defaultprice')}（价格类型 {row.get('salepricetype')}）"
            if "status" in cols:
                data["status"] = 1
        if kind == "tag" and "status" in cols:
            data["status"] = int(row.get("status") or 1)
        # 商品：**必须显式写 status**。`erp_product.status` 的列默认是 `'ENABLED'`，
        # 而读侧（ProductServiceImpl 的查询）按 `status = '1'` 过滤 —— 不写就落成 'ENABLED'，
        # 于是「商品列表默认只查已启用」把它全部滤掉：**商品页一行都看不到**，
        # 而商品价格页没有 status 谓词、照常显示（2026-10-16 用户实报）。
        # 全站口径是 '1'/'0'（同文件 :605 的 customer/supplier/logistics 也是写 1）。
        if kind == "goods" and "status" in cols:
            data["status"] = 1
        # 往来单位的「默认经手人」：源侧给的是**名字**（`defaultcfullname`，已映射到
        # `default_handler_name`），而 `default_handler_id` 要指到 hr_employee。
        # 用户口径（2026-10-15）：「先同步员工，再同步其他基础资料，因为基础资料尤其是
        # 客户、供应商、物流、其他往来单位可能都有经手人字段要管理」。
        # **只查不建** —— 查不到就让 id 留空，名字仍在 `default_handler_name` 里看得见。
        if kind in ("customer", "supplier", "logistics") and "default_handler_id" in cols:
            hid = _resolve_employee_id(cur, tenant_id, data.get("default_handler_name"))
            if hid:
                data["default_handler_id"] = hid
        try:
            # 客户/供应商同表 → 查重必须带 roles，否则同码的供应商会覆盖客户
            extra_w, extra_p = "", ()
            if kind in ("customer", "supplier", "logistics"):
                extra_w = " AND roles = %s"
                extra_p = ({"customer": "CUSTOMER", "supplier": "SUPPLIER",
                            "logistics": "LOGISTICS"}[kind],)
            elif kind == "account":
                # ⚠️ 账户的幂等键 `easy_code` 在源侧**会撞车**：实测 100218 交行信用卡与
                #    100219 建行信用卡的 easycode 都是 `JXXYK` ⇒ 只按它查重会互相覆盖
                #    （后同步的那条把先同步的**连名字一起改掉**，库里因此出现过两条
                #    「建行信用卡」，其中一条实际是交行信用卡）。
                #    追加 `subject_code`（源 `code`，账户唯一且必有）作为第二判据。
                extra_w = " AND subject_code = %s"
                extra_p = (str(row.get("code") or "").strip(),)
            _upsert(cur, table, cols, data, keycol, tenant_id, extra_w, extra_p)
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            fail += 1
            if fail <= 3:
                logger.warning("{} 写入失败 [{}]: {}", kind,
                               str(data.get(keycol))[:24], str(e).splitlines()[0][:110])
    # CRM 客户 = 销售过程主档；ERP 客户 = 交易主档。
    # 同步完 biz_party 后，把已成交客户桥接到 crm_customer（md_partner_id 关联），
    # 让 CRM 的拜访/跟进/商机有客户可选；公海/未成交客户仍由销售在 CRM 新建。
    if kind == "customer":
        _bridge_crm_customers(cur, tenant_id)

    # 客户等级的「级别默认价」还要落 `erp_customer_grade_discount` ——
    # 「商品价格管理 → 客户级别折扣设置」这个 tab 读的就是它（不是 biz_customer_grade）。
    discount_msg = ""
    if kind == "grade":
        dok, dfail = _sync_customer_grade_discount(cur, conn, rows, tenant_id)
        discount_msg = f"；级别折扣写入 {dok} / 失败 {dfail}"

    conn.commit()
    return (f"{kind:10} {table:22} 源 {len(rows):5} → 写入 {ok:5} / 跳过 {skip} / "
            f"失败 {fail}{discount_msg}")


def _sync_customer_grade_discount(cur, conn, rows: List[Dict[str, Any]],
                                  tenant_id: int) -> Tuple[int, int]:
    """
    客户等级默认价 → `erp_customer_grade_discount`。

    <p>客户等级接口每行带 `defaultprice`，形如 `外围餐饮店*1.00` / `零售价*1.00`：
    前半是**基础价类型**（8 个价格等级名、零售价、批发价、最低售价），
    后半是计算符与计算数。商品价格管理页的「客户级别折扣设置」直接读这张表，
    不写它的话该子标签就是空的（2026-12-06 实报）。</p>
    """
    cols = _coltypes(cur, "erp_customer_grade_discount")
    if not cols:
        return 0, 0
    ok = fail = 0
    for row in rows:
        name = str(row.get("fullname") or row.get("dtypefullname") or "").strip()
        dp = str(row.get("defaultprice") or "").strip()
        if not name or not dp:
            continue
        m = re.match(r"^(.*?)([+\-*/])\s*(\d+(?:\.\d+)?)$", dp)
        if not m:
            continue
        base, op, value = m.group(1).strip(), m.group(2), float(m.group(3))
        if not base:
            continue
        gid = None
        try:
            cur.execute(
                "SELECT id FROM biz_customer_grade WHERE tenant_id = %s AND grade_code = %s LIMIT 1",
                (tenant_id, str(row.get("dealertypeid") or "")))
            g = cur.fetchone()
            if g:
                gid = g[0]
        except Exception:                               # noqa: BLE001
            conn.rollback()
        data: Dict[str, Any] = {
            "tenant_id": tenant_id,
            "grade_id": gid,
            "grade_name": name,
            "base_price_type": base,
            "calc_operator": op,
            "calc_value": value,
            "preview_text": f"客户级别【{name}】的订货价格={dp}",
            "status": 1,
            "deleted": 0,
        }
        data = {k: v for k, v in data.items() if k in cols and v is not None}
        try:
            cur.execute(
                "SELECT id FROM erp_customer_grade_discount WHERE tenant_id = %s "
                "AND grade_name = %s AND deleted = 0 LIMIT 1", (tenant_id, name))
            found = cur.fetchone()
            if found:
                sets = ", ".join(f"{k} = %s" for k in data)
                cur.execute(f"UPDATE erp_customer_grade_discount SET {sets} WHERE id = %s",
                            list(data.values()) + [found[0]])
            else:
                if "id" in cols:
                    data["id"] = next_id()
                ks = list(data)
                cur.execute(
                    f"INSERT INTO erp_customer_grade_discount ({','.join(ks)}) "
                    f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
            ok += 1
        except Exception as e:                          # noqa: BLE001
            conn.rollback()
            fail += 1
            if fail <= 3:
                logger.warning("级别折扣写入失败 [{}]: {}", name[:24],
                               str(e).splitlines()[0][:110])
    return ok, fail


def _bridge_crm_customers(cur, tenant_id: int) -> None:
    """
    ERP 已成交客户 → CRM 客户池（md_partner_id 幂等关联）。

    CRM 是销售过程主档（公海/未成交/成交），ERP 是交易主档；
    同步平台写的是 biz_party，这里把已成交客户桥接进 crm_customer，
    让拜访/跟进/商机有客户可选。已存在的 CRM 记录不覆盖（可能已被销售
    补充客户等级/过程字段），只补缺失的。
    """
    cur.execute(
        """
        INSERT INTO crm_customer (
            tenant_id, customer_code, customer_name, phone, address,
            province, city, district, status, status_desc,
            sales_person_id, sales_person_name, current_debt, last_trade_date,
            md_partner_id, created_by, created_at, deleted
        )
        SELECT DISTINCT ON (p.tenant_id, p.party_code)
               p.tenant_id, p.party_code, p.party_name, p.phone, p.address,
               p.province, p.city, p.district, 1, '正常',
               -- biz_party.default_handler_id 是 hr_employee.id；CRM 归属要 sys_user.id
               e.user_id, COALESCE(e.employee_name, p.default_handler_name), p.current_debt,
               p.last_trade_time::date,
               p.id, COALESCE(p.create_by, 0), now(), 0
        FROM biz_party p
        LEFT JOIN hr_employee e
               ON e.id = p.default_handler_id
              AND e.tenant_id = p.tenant_id
              AND e.deleted = 0
        WHERE p.deleted = 0 AND p.party_type = 1 AND p.tenant_id = %s
          AND NOT EXISTS (
              SELECT 1 FROM crm_customer c
               WHERE c.deleted = 0 AND c.tenant_id = p.tenant_id
                 AND c.md_partner_id = p.id)
          AND NOT EXISTS (
              SELECT 1 FROM crm_customer c2
               WHERE c2.deleted = 0 AND c2.tenant_id = p.tenant_id
                 AND c2.customer_code = p.party_code)
        ORDER BY p.tenant_id, p.party_code, p.id
        ON CONFLICT DO NOTHING
        """,
        (tenant_id,),
    )


# ══════════════════════════════════════════════════════════════════
# 往来单位分类（客户 / 供应商）
# ══════════════════════════════════════════════════════════════════

async def _call_with_backoff(client, method: str, postdata: Dict[str, Any],
                             attempts: int = 6, base_delay: float = 2.0) -> Any:
    """
    ql361 请求的退避重试。

    ⚠️ 这是**必需**的，不是保险：ql361 同一账号「后登录踢前登录」，本机同时跑同步
       daemon 与调试脚本时双方会反复互踢（2026-09-30 实测：daemon 跑 905 全量期间，
       分类同步每隔几个请求就被踢一次）。客户端自身那 3 次**快**重试不够用 ——
       整棵分类树 BFS 有几十次请求，任何一次被踢就断掉一个分支
       （客户分类曾因此少 3 个节点，11 个客户挂不上分类）。
    """
    last_err: Optional[Exception] = None
    for i in range(attempts):
        try:
            return await client.call(method, postdata)
        except Exception as e:                           # noqa: BLE001
            last_err = e
            if i < attempts - 1:
                await asyncio.sleep(base_delay * (i + 1))
    raise RuntimeError(f"接口连续 {attempts} 次失败（{method}）: {last_err}")


async def _fetch_party_category_children(client, method: str, root: str, bastype: str,
                                         showstop: Any, pnode: str) -> List[Dict[str, Any]]:
    """取某个分类节点下的**直接子节点**（分类与叶子混在一起，调用方按 `isparent` 过滤）。"""
    cond = _c(root=root, bastype=bastype, showstop=showstop,
              showline=False, showtree=True, pnode=pnode)
    r = await _call_with_backoff(client, method,
                                 {"reportparam": dict(R_PAGE), "conditionparam": cond})
    if not isinstance(r, dict):
        raise RuntimeError(f"分类接口返回异常（{method} pnode={pnode}）")
    return (r.get("data") or {}).get("datasource") or []


async def _fetch_party_leaves(client, kind: str) -> List[Dict[str, Any]]:
    """拉某类型的真实叶子（自动翻页 + 退避重试）—— 回填分类要用它上面的 `pnode`。"""
    method, rp, cp = SOURCES[kind]
    rows: List[Dict[str, Any]] = []
    page = 0
    while True:
        pr = dict(rp)
        pr["pagenumber"] = page
        r = await _call_with_backoff(client, method,
                                     {"reportparam": pr, "conditionparam": dict(cp)})
        data = (r.get("data") or {}) if isinstance(r, dict) else {}
        batch = data.get("datasource") or []
        if not batch:
            break
        rows.extend(batch)
        total = int(data.get("rowcount") or 0)
        if len(rows) >= total or page > 20:
            break
        page += 1
    return rows


async def _collect_party_category_tree(client, method: str, root: str, bastype: str,
                                       showstop: Any) -> Dict[str, Dict[str, Any]]:
    """
    BFS 展开分类树 → {tnode: {tnode, pnode, code, name, sonno}}。

    三个「必须这么做」的点，都是实测踩出来的：
      1. **必须 `showtree=True`**（同步叶子用的是 `showline=True`）。这正是分类树为空的根因：
         旧参数拿回的全是 `isparent=false` 的真实客户/供应商，分类节点一个都没有
         ⇒ `biz_party_category` 0 行 ⇒ 前端左侧分类树全空。
      2. **必须逐层展开**：该接口一次只返回**当前层**（`pnode` 的直接子节点）。
         只调一次（`pnode=00001`）实测只有 12 个客户顶层分类，而叶子的 `pnode` 指向的是
         更深一层（如 `000011000410004` 炸鸡小吃）⇒ 少了这层，三千多个客户挂不上分类。
      3. **必须按 `isparent` 过滤**：返回的子节点里分类与叶子是混在一起的，
         不过滤就会把整份客户/供应商档案当成分类写进 `biz_party_category`。
    """
    nodes: Dict[str, Dict[str, Any]] = {}
    queue: List[str] = [root]
    while queue and len(nodes) < PARTY_CATEGORY_MAX_NODES:
        pnode = queue.pop(0)
        rows = await _fetch_party_category_children(client, method, root, bastype, showstop, pnode)
        for r in rows:
            if not r.get("isparent"):
                continue
            tnode = str(r.get("tnode") or "").strip()
            if not tnode or tnode in nodes:
                continue
            nodes[tnode] = {
                "tnode": tnode,
                "pnode": str(r.get("pnode") or "").strip(),
                "code": str(r.get("code") or "").strip(),
                "name": str(r.get("fullname") or "").strip(),
                "sonno": r.get("sonno"),
            }
            queue.append(tnode)
    if queue:
        logger.warning("分类节点数达到上限 {}，可能未展开完（剩 {} 个待处理）",
                       PARTY_CATEGORY_MAX_NODES, len(queue))
    return nodes


def _category_level(tnode: str) -> int:
    """
    由 `tnode` 推层号（我们的顶层分类 = 1）。

    ql361 的 tnode 每下一层追加 5 位：根 `00001`(5) → `0000110003`(10) → `000011000410001`(15)。
    ⚠️ **不能用返回里的 `stage` 字段**：实测同一层节点会给出 2 或 3（存量二级分类报 2、
       新建的报 3），语义不可靠；而 tnode 长度是稳定的。
    """
    return max(1, len(tnode) // 5 - 1)


def _upsert_party_category(cur, cols: set, data: Dict[str, Any], tenant_id: int,
                           party_type: int) -> Optional[int]:
    """
    `biz_party_category` 的幂等写入，返回主键 id。

    ⚠️ 刻意**不复用通用 `_upsert`**：那张表的 `id` 是 **nextval 序列**（Java 端
       `@TableId(type = IdType.AUTO)`，现存行 id 都是 11/12/… 这种小整数），
       而通用 `_upsert` 只要有 id 列就写雪花 id —— 没必要在一张表里混两种 id 风格。
    幂等键 = (tenant_id, party_type, category_code)。
    """
    code = data["category_code"]
    cur.execute("SELECT id FROM biz_party_category WHERE tenant_id = %s AND party_type = %s "
                "AND category_code = %s AND deleted = 0 LIMIT 1", (tenant_id, party_type, code))
    found = cur.fetchone()
    if found:
        sets = ", ".join(f"{k} = %s" for k in data)
        cur.execute(f"UPDATE biz_party_category SET {sets} WHERE id = %s",
                    list(data.values()) + [found[0]])
        return int(found[0])
    keys = ["tenant_id"] + list(data)
    vals: List[Any] = [tenant_id] + list(data.values())
    if "deleted" in cols:
        keys.append("deleted")
        vals.append(0)
    cur.execute(f"INSERT INTO biz_party_category ({','.join(keys)}) "
                f"VALUES ({','.join(['%s'] * len(keys))}) RETURNING id", vals)
    row = cur.fetchone()
    return int(row[0]) if row else None


async def _link_party_category(client, cur, conn, tenant_id: int, kind: str, roles: str,
                               idmap: Dict[str, int]) -> Tuple[int, int]:
    """
    把叶子（真实客户/供应商）挂到分类上：`biz_party.category_id`。

    叶子里带 `pnode`（父分类的 tnode）⇒ 用刚建好的 `idmap` 直接对上即可。
    ⚠️ 不做这步的后果：分类树有了，但**点分类看不到任何往来单位**
       —— 列表是 `p.category_id = ?` 精确过滤，不会按树前缀自动带出下级。
    ⚠️ 匹配必须带 `roles`：客户码与供应商码都是纯数字，可能撞车（同码不同身份）。

    Returns: (成功更新的行数, 父分类没找到的叶子数)
    """
    leaves = await _fetch_party_leaves(client, kind)
    pairs: List[Tuple[str, str, int]] = []
    seen: set = set()
    missed = 0
    for leaf in leaves:
        if leaf.get("isparent"):          # 叶子批里理论上不该有分类节点，防一手
            continue
        code = str(leaf.get("code") or "").strip()
        if not code:
            continue
        cat_id = idmap.get(str(leaf.get("pnode") or "").strip())
        if not cat_id:
            missed += 1
            continue
        if (code, cat_id) in seen:
            continue
        seen.add((code, cat_id))
        pairs.append((code, roles, cat_id))

    linked = 0
    CHUNK = 500
    for i in range(0, len(pairs), CHUNK):
        chunk = pairs[i:i + CHUNK]
        values = ", ".join(["(%s::varchar, %s::varchar, %s::bigint)"] * len(chunk))
        params: List[Any] = [x for p in chunk for x in p] + [tenant_id]
        cur.execute(
            f"UPDATE biz_party p SET category_id = m.cat_id "
            f"FROM (VALUES {values}) AS m(party_code, roles, cat_id) "
            f"WHERE p.tenant_id = %s AND p.deleted = 0 "
            f"  AND p.party_code = m.party_code AND p.roles = m.roles", params)
        linked += cur.rowcount
        conn.commit()
    return linked, missed


async def _sync_party_category_one(client, cur, conn, tenant_id: int, cols: set,
                                   method: str, root: str, bastype: str, showstop: Any,
                                   party_type: int, roles: str) -> str:
    """同步**一个**往来单位类型（客户或供应商）的分类树，并把它的叶子挂上去。"""
    nodes = await _collect_party_category_tree(client, method, root, bastype, showstop)
    # 从浅到深写：子节点要引用父节点在我们库里的 id
    ordered = sorted(nodes.values(), key=lambda n: (len(n["tnode"]), n["tnode"]))
    idmap: Dict[str, int] = {}
    ok = 0
    for n in ordered:
        data: Dict[str, Any] = {
            "category_code": n["code"] or n["tnode"],
            "category_name": n["name"] or n["tnode"],
        }
        if "party_type" in cols:
            data["party_type"] = party_type
        if "parent_id" in cols:
            # 顶层分类的 pnode = root（00001/00002）⇒ 我们这边固定挂 0，
            # 与后端 PartyCategoryController.applyParent / buildTree 的口径一致
            data["parent_id"] = idmap.get(n["pnode"], 0) or 0
        if "level" in cols:
            data["level"] = _category_level(n["tnode"])
        if "sort_order" in cols:
            data["sort_order"] = int(n["sonno"] or 0)
        if "status" in cols:
            data["status"] = 1
        try:
            oid = _upsert_party_category(cur, cols, data, tenant_id, party_type)
            if oid:
                idmap[n["tnode"]] = oid
                ok += 1
        except Exception as e:                           # noqa: BLE001
            conn.rollback()
            logger.warning("往来单位分类写入失败 [{} {}]: {}", bastype,
                           n["name"][:16], str(e).splitlines()[0][:110])
    conn.commit()
    kind = "customer" if bastype == "customer" else "supplier"
    linked, missed = await _link_party_category(client, cur, conn, tenant_id,
                                                kind, roles, idmap)
    msg = f"{bastype} 分类 {len(nodes)} 条（写入 {ok}）→ 回填往来单位 {linked} 条"
    if missed:
        msg += f"，⚠️ {missed} 条叶子的父分类未取到"
    return msg


async def _sync_party_category(client, cur, conn, tenant_id: int) -> str:
    """
    往来单位分类树 → `biz_party_category`，并把叶子挂到分类上。

    **本函数就是「分类树为空」的修复**：分类与叶子在 ql361 是两个查询模式
    （`showtree=True` 给分类 / `showline=True` 给叶子），旧同步只用了后者，
    库里因此一个分类节点都没有。两者必须**分两次取、写两张表** ——
    混在一起取的话，分类节点会被当成客户写进 `biz_party`。
    """
    cols = _cols(cur, "biz_party_category")
    parts: List[str] = []
    # 每个类型独立兜错：客户回填失败不该把供应商整段带下水（互踢时确实发生过）
    for method, root, bastype, showstop, party_type, roles in PARTY_CATEGORY_ROOTS:
        try:
            parts.append(await _sync_party_category_one(
                client, cur, conn, tenant_id, cols, method, root, bastype,
                showstop, party_type, roles))
        except Exception as e:                           # noqa: BLE001
            conn.rollback()
            logger.warning("{} 分类同步失败: {}", bastype, str(e).splitlines()[0][:120])
            parts.append(f"{bastype} 失败: {str(e).splitlines()[0][:80]}")
    return "partycategory biz_party_category   " + "；".join(parts)


async def _fetch_category_level(client, pnode: str) -> List[Dict[str, Any]]:
    """按 `pnode` 取某一层的分类节点（树形接口只返回当前层）"""
    method, rp, cp = SOURCES["category"]
    pr = dict(rp)
    pr["pagenumber"] = 0
    cond = dict(cp)
    cond["pnode"] = pnode
    r = await client.call(method, {"reportparam": pr, "conditionparam": cond})
    return ((r.get("data") or {}).get("datasource") or [])


async def _sync_category(client, cur, conn, tenant_id: int) -> str:
    """
    商品分类（树 → 平铺，**逐层展开取全**）。

    ⚠️ 树形接口只返回**当前层**：`pnode:"00000"` 只给顶层。必须从根开始，
       对每个节点再用它的 `tnode` 作 `pnode` 展开下一层，直到没有子节点 ——
       否则商品的 `tnode` 是深层路径（如 `100021000110073`），而分类表里只有顶层 13 条，
       商品挂不上真正的分类。
    ⚠️ 必须**按层级从浅到深**写：子节点要引用父节点在我们库里的 id。
    """
    rows: List[Dict[str, Any]] = []
    seen: set = set()
    # 队列带**层深**：category_level 用展开深度算，比源端的 stage 可靠
    queue: List[tuple] = [("00000", 0)]
    while queue:
        pnode, depth = queue.pop(0)
        try:
            level = await _fetch_category_level(client, pnode)
        except Exception as e:                       # noqa: BLE001
            logger.warning("拉分类层 {} 失败: {}", pnode, str(e)[:100])
            continue
        for r in level:
            # ⚠️ **只收分类节点**：ql361 商品树的叶子就是商品本身（isparent=0 / stage=3、
            #    code 是商品编码）。收进来有两层代价，都是实打实踩过的：
            #      ① 商品会被当成分类写进 erp_product_category（分类表里出现"博多家园…果酱"
            #         这种商品名）；
            #      ② 几千个商品节点被排进队列逐个展开 ⇒ 同步拖到 400s 超时被 kill，
            #         原作者因此加了节点上限、并改用 `goodsclassname` 补分类 ——
            #         而那个字段**源端压根没回填**（实测 3288/3291 是「其他」）。
            #    两者合起来就是「商品与商品分类脱节」的成因（2026-10-16 定位）。
            #    过滤后队列里只剩分类节点，既不超时也不需要上限。
            if str(r.get("isparent") or "0") != "1":
                continue
            tnode = str(r.get("tnode") or "")
            if not tnode or tnode in seen:
                continue
            seen.add(tnode)
            r["_depth"] = depth + 1
            rows.append(r)
            queue.append((tnode, depth + 1))
    logger.info("分类：树展开得 {} 个分类节点（只收 isparent=1）", len(rows))
    types = _coltypes(cur, "erp_product_category")
    cols = set(types)
    # 按**层深**排序（子节点要引用父节点在我们库里的 id）；层深用展开深度算，
    # 不能用源端的 stage —— 实测顶层节点 stage 也是 1，区分不出层级
    rows.sort(key=lambda x: (int(x.get("_depth") or 0), str(x.get("tnode") or "")))
    idmap: Dict[str, int] = {}
    ok = 0
    for row in rows:
        # ⚠️ `category_code` 存**节点编码 tnode**（如 10002 / 1000210001），不存 `code`：
        #    商品侧带的 `pnode` 就是父节点的 tnode，两边同口径才关联得上。
        code = str(row.get("tnode") or "").strip()
        name = str(row.get("fullname") or "").strip()
        if not code or not name:
            continue
        data: Dict[str, Any] = {"category_code": code, "category_name": name}
        if "category_level" in cols:
            data["category_level"] = int(row.get("_depth") or 1)
        if "sort_order" in cols:
            data["sort_order"] = int(row.get("sonno") or 0)
        if "parent_id" in cols:
            data["parent_id"] = idmap.get(str(row.get("pnode") or ""), 0) or 0
        try:
            oid = _upsert(cur, "erp_product_category", cols, data, "category_code", tenant_id)
            idmap[str(row.get("tnode") or "")] = oid
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("分类写入失败 [{}]: {}", name[:20], str(e).splitlines()[0][:110])
    conn.commit()

    # 把分类 id 回填到商品（商品原本只有分类名、没有 id 关联）
    linked = 0
    try:
        cur.execute("""
            UPDATE erp_product p SET category_id = cat.id, category = cat.category_name
            FROM erp_product_category cat
            WHERE p.tenant_id = %s AND cat.tenant_id = %s
              AND cat.category_code = p.category_code
        """, (tenant_id, tenant_id))
        linked = cur.rowcount
        conn.commit()
    except Exception as e:                           # noqa: BLE001
        conn.rollback()
        logger.warning("回填商品分类失败: {}", str(e).splitlines()[0][:110])
    return f"category   erp_product_category   源 {len(rows):5} → 写入 {ok:5}；回填商品 {linked} 条"


# ql361 商品档案只有 **8 个自定义价格位**（presaleprice1~8）。零售价/批发价不在这 8 个里：
# 零售价=retailprice、批发价=presaleprice（无编号）。8 个位的名称来自客户等级
# defaultprice 里的“价格等级名”（源用户可改名），顺序按源端价格维护页的列顺序
# （见 docs/Yh-Spec/手动整理对标开发文档/资料模块/商品价格管理开发文档.md）：
#   食堂团餐 / 外围餐饮店 / 餐饮店 / 大团餐 / 重点|vip01 / 连锁|vip / 特价客户 / 自助vip
# 括号内是对应的 salepricetype（5~12，其中 3/4 未被使用）。
_PRICE_SLOT_TYPES = (6, 7, 5, 9, 10, 11, 12, 8)


async def _sync_pricegrade(client, cur, conn, tenant_id: int) -> str:
    """
    价格等级 = 商品档案的 8 个自定义价格位（不是客户等级的 1~12 全量去重）。

    之前按 salepricetype 去重得到 10 个等级（含零售价/批发价），
    又因 3/4 位没有客户等级而缺号 —— 商品 presetprice1~8 只能对上 6 个，
    用户实报“应该是 8 个，且名字是源系统自己改的”。
    """
    rows = await _fetch_all(client, "grade")
    names: Dict[int, str] = {}
    for row in rows:
        ptype = row.get("salepricetype")
        if ptype is None:
            continue
        plan, _rate = _parse_default_price(str(row.get("defaultprice") or ""))
        if plan:
            names.setdefault(int(ptype), plan)

    # slot(1~8) -> 显示名；缺配置时给可辨识的兜底名
    plans: Dict[int, str] = {
        idx: names.get(ptype) or f"价格等级{idx}"
        for idx, ptype in enumerate(_PRICE_SLOT_TYPES, start=1)
    }

    cols = _cols(cur, "erp_product_grade")
    # 清掉历史误建的 9~12 等非价格位行，保证最终正好 8 个
    cur.execute(
        "DELETE FROM erp_product_grade WHERE tenant_id = %s "
        "AND grade_code NOT IN ('1','2','3','4','5','6','7','8')", (tenant_id,))
    removed = cur.rowcount
    ok = 0
    for slot, plan in sorted(plans.items()):
        data: Dict[str, Any] = {"grade_code": str(slot), "grade_name": plan}
        if "grade_level" in cols:
            data["grade_level"] = slot
        if "sort_order" in cols:
            data["sort_order"] = slot
        if "status" in cols:
            data["status"] = 1
        try:
            _upsert(cur, "erp_product_grade", cols, data, "grade_code", tenant_id)
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("价格等级写入失败 [{}]: {}", plan, str(e).splitlines()[0][:110])
    conn.commit()
    detail = ", ".join(f"{slot}={name}" for slot, name in sorted(plans.items()))
    # 计数列（source_total / records_synced）靠 `源 N` / `写入 N` 解析，见
    # _MASTER_COUNT_PATTERNS —— 这句缺了它们，台账就会把"实际写了 8 个等级"
    # 显示成 0 条（2026-12-06 用户实报「价格等级同步 0 条」）。
    return (f"pricegrade erp_product_grade   源 {len(rows)} 个客户等级 → "
            f"写入 {ok} 个 / 清理旧等级 {removed}（{detail}）")


async def _sync_gradeprice(client, cur, conn, tenant_id: int) -> str:
    """
    「级别指定价」= 等级 × 商品/分类，ql361 的客户等级**没有商品维度**
    （`dealertype.getlist` 只有 defaultprice 这一条等级默认价）。

    等级默认价已经写入 `biz_customer_grade.discount_rate`，不能再塞进
    `erp_customer_grade_price` —— 否则「商品 → 级别指定价设置」会显示成
    一串「等级 + 价格规则」，与「客户 → 客户级别」看起来一模一样（用户实报）。

    这里只清理历史误写的等级默认价（无 product/category 的行），不再写入。
    """
    cur.execute("DELETE FROM erp_customer_grade_price WHERE tenant_id = %s "
                "AND product_id IS NULL AND category_id IS NULL", (tenant_id,))
    removed = cur.rowcount
    conn.commit()
    # 必须以「跳过」开头，台账状态才会是 skipped 并带上原因 —— 否则前端显示
    # "success / 0 条"，用户会以为同步失败（2026-12-06 实报）。
    return (f"跳过：级别指定价在 ql361 无商品/分类维度，本项不写入"
            f"（已清理历史等级默认价 {removed} 条）")


async def _sync_party_grade(client, cur, conn, tenant_id: int) -> str:
    """
    往来单位 ↔ 客户等级 的**规范化关联**（`biz_party_grade_relation`）。

    `biz_party.party_level` 只是冗余的等级名快照；这里才是正式关联行
    （party_id + grade_id + grade_code + grade_name）。
    来源仍是 ql361 客户档案上的 `dealertypeid`。
    """
    rows = await _fetch_all(client, "customer")
    cols = _cols(cur, "biz_party_grade_relation")
    ok = skip = 0
    for row in rows:
        dtid = row.get("dealertypeid")
        code = str(row.get("code") or "").strip()
        if not dtid or not code:
            skip += 1
            continue
        cur.execute("SELECT id FROM biz_party WHERE party_code = %s AND tenant_id = %s "
                    "AND roles = 'CUSTOMER' LIMIT 1", (code, tenant_id))
        p = cur.fetchone()
        cur.execute("SELECT id, grade_code, grade_name FROM biz_customer_grade "
                    "WHERE grade_code = %s AND tenant_id = %s LIMIT 1", (str(dtid), tenant_id))
        g = cur.fetchone()
        if not p or not g:
            skip += 1
            continue
        data: Dict[str, Any] = {
            "party_id": p[0], "grade_id": g[0], "grade_code": g[1], "grade_name": g[2],
        }
        if "status" in cols:
            data["status"] = 1
        if "permanent" in cols:
            data["permanent"] = True      # 该列是 **boolean**（传 1 会报类型不符）
        data = {k: v for k, v in data.items() if k in cols}
        try:
            cur.execute("SELECT id FROM biz_party_grade_relation WHERE party_id = %s "
                        "AND grade_id = %s LIMIT 1", (p[0], g[0]))
            found = cur.fetchone()
            if found:
                sets = ", ".join(f"{k} = %s" for k in data)
                cur.execute(f"UPDATE biz_party_grade_relation SET {sets} WHERE id = %s",
                            list(data.values()) + [found[0]])
            else:
                if "id" in cols:
                    data["id"] = next_id()
                ks = list(data)
                cur.execute(f"INSERT INTO biz_party_grade_relation ({','.join(ks)}) "
                            f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("往来单位等级关联失败 [{}]: {}", code[:20], str(e).splitlines()[0][:110])
    conn.commit()
    return f"partygrade biz_party_grade_relation 源 {len(rows):5} → 写入 {ok:5} / 跳过 {skip}"


async def _sync_party_contact(client, cur, conn, tenant_id: int) -> str:
    """
    客户的主联系人 → `biz_party_contact`（前端「资料 → 客户 → 全部联系人」子标签的数据源）。

    ql361 把主联系人**直接挂在客户档案上**（`cfullname` 1000/1000 有值、`c_tel` 998、
    `c_address` 712、`c_region` 565、`c_weixin` 116、`c_qq` 98），而目标侧是独立的
    `biz_party_contact` 表；不搬的话那个子标签永远是空表 ——
    `PartyMapper.xml` 的 `selectContactPage` 是 `FROM biz_party_contact INNER JOIN biz_party`，
    客户同步写得再全也不会让它多出一行。
    """
    rows = await _fetch_all(client, "customer")
    supplier_rows = []
    try:
        supplier_rows = await _fetch_all(client, "supplier")
    except Exception as e:                           # noqa: BLE001
        logger.warning("拉取供应商做联系人失败: {}", str(e)[:90])
    cols = _coltypes(cur, "biz_party_contact")
    if not cols:
        return "contact   biz_party_contact 目标表不存在，跳过"

    # 源字段 → 目标列。
    # ⚠️ **`c_` 前缀那一组才是「对方联系人」**（c_dutyofficer 是联系人姓名），
    #    而**没有 `c_` 前缀的 `cfullname` 是我方业务员** —— 实测「敦煌市阿堡仔店」「金塔县中学」
    #    等几十个客户的 `cfullname` 全是同一个人（杨生淮），且该名字在单据里出现在
    #    `auditorfullname`/`postorfullname`（审核人/过账人）上；而 `c_dutyofficer`
    #    每个客户都不同（魏海军/高俭/彭龙…），供应商「兰州华淇商贸-彭龙」更是把
    #    联系人名字直接写进了档案名。**曾误用 cfullname 当联系人，导致「联系人都变成了业务员」。**
    pairs = [
        ("c_dutyofficer", "contact_name"), ("c_tel", "mobile"),
        ("c_region", "region"), ("c_address", "detail_address"),
        ("c_weixin", "wechat"), ("c_qq", "qq"),
    ]
    ok = skip = fail = 0
    # 客户与供应商的档案字段同构（都有 c_dutyofficer/c_tel/c_address…），一起处理。
    # 物流公司实测**没有**这些联系人字段（只有 tel），故不参与。
    for role, src_rows in (("CUSTOMER", rows), ("SUPPLIER", supplier_rows)):
      for row in src_rows:
        code = str(row.get("code") or "").strip()
        name = str(row.get("c_dutyofficer") or "").strip()
        if not code or not name:
            skip += 1
            continue
        try:
            cur.execute("SELECT id FROM biz_party WHERE party_code = %s AND roles = %s "
                        "AND tenant_id = %s AND deleted = 0 LIMIT 1",
                        (code, role, tenant_id))
            found = cur.fetchone()
            if not found:
                skip += 1
                continue
            party_id = found[0]

            data: Dict[str, Any] = {"contact_name": name}
            if "party_id" in cols:
                data["party_id"] = party_id
            if "is_primary" in cols:
                # 该列是 integer（不是 boolean）—— 传 True 会被 PG 拒：integer 表达式不能是 boolean
                data["is_primary"] = _coerce(1, cols["is_primary"])
            if "status" in cols:
                data["status"] = 1
            for src, dst in pairs:
                if dst not in cols or dst == "contact_name":
                    continue
                v = _coerce(row.get(src), cols[dst])
                if v is not None:
                    data[dst] = v

            # 同一往来单位可能有多位联系人 ⇒ 幂等键是 (party_id, contact_name)
            _upsert(cur, "biz_party_contact", cols, data, "contact_name", tenant_id,
                    " AND party_id = %s", (party_id,))
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            fail += 1
            if fail <= 3:
                logger.warning("联系人写入失败 [{}]: {}", code[:20], str(e).splitlines()[0][:110])
    conn.commit()
    return f"contact    biz_party_contact  源 {len(rows):5} → 写入 {ok:5} / 跳过 {skip} / 失败 {fail}"


# ── 往来单位的应收应付余额（辅助核算余额表） ──
# 科目编码 → (期初列, 当前列, 方向系数)
#   ⚠️ 方向不能一律用「借 − 贷」：资产类（应收/预付）余额在**借方**，负债类（应付/预收）在**贷方**。
#      统一按借方算会让应付/预收变成负数，存进 `opening_payable` 很反直觉。
#      系数 = +1 表示取（借−贷），−1 表示取（贷−借），让四列**都是正数表示"欠多少"**。
_BALANCE_SUBJECTS = {
    "1122": ("opening_receivable", "current_debt", +1),   # 应收账款（资产）
    "1123": ("opening_prepaid", None, +1),                # 预付账款（资产）
    "2202": ("opening_payable", None, -1),                # 应付账款（负债）
    "2203": ("opening_pre_received", None, -1),           # 预收账款（负债）
}


async def _sync_party_balance(client, cur, conn, tenant_id: int,
                              auxiliarytype: str = "63") -> str:
    """
    往来单位的**应收应付余额**（含期初）。

    数据源：`reportmanager.getdatalist` + `pageid=finance_assets_treebyaxuiliaryaccount`，
    `auxiliarytype=63` 是「客户」（实测 2056 行）；每行给出某往来单位在某科目下的
    `initotalj/initotald`（**期初借贷**）与 `qmtotalj/qmtotald`（**期末借贷**）。

    ★ 所以**期初不用倒推** —— 源系统直接给了。倒推只作为校验手段。
    ⚠️ 但**期初列是语义敏感的**：应收账款取的是「借方期初」，应付账款取的是「贷方期初」，
       不能一律用同一个字段，否则方向会反。
    """
    rp = {"orders": "", "parid": 0, "pagetype": "erp", "displaytype": "tree",
          "pagerow": 500, "pagenumber": 0}
    cp = {"pageid": "finance_assets_treebyaxuiliaryaccount", "billtype": "2414",
          "auxiliarytype": auxiliarytype, "pidstart": 47, "pidend": 47,
          "month": "checked", "pagetype": "erp", "stage": "1",
          "periodstart": "2026年9月", "periodend": "2026年9月"}
    # ⚠️ 这个报表**不分页**：实测 `pagenumber=0/1/2` 返回的完全是同一批行
    #    （首尾相同、`rowcount` 为 None）。曾经按通用分页逻辑循环拉取，
    #    结果同一批数据被累加 22 次（45232 = 2056 × 22），余额直接放大二十多倍。
    #    ⇒ **一次拿完**，不要翻页。
    r = await client.call("cc.erp.bll.report.reportmanager.getdatalist",
                          {"reportparam": dict(rp), "conditionparam": dict(cp)})
    raw = ((r.get("data") or {}).get("datasource") or [])

    cols = _cols(cur, "biz_party")

    # 先清零：这几列是「本租户全量重算」，不清零的话，上一轮的值（或错误累加的值）
    # 会残留在没有出现在本次报表里的往来单位上。
    zero_cols = [v[0] for v in _BALANCE_SUBJECTS.values() if v[0] in cols]
    zero_cols += [v[1] for v in _BALANCE_SUBJECTS.values() if v[1] and v[1] in cols]
    zero_cols = sorted(set(zero_cols))
    if zero_cols:
        try:
            sets = ", ".join(f"{c} = 0" for c in zero_cols)
            cur.execute(f"UPDATE biz_party SET {sets} WHERE tenant_id = %s", (tenant_id,))
            conn.commit()
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("往来余额清零失败: {}", str(e).splitlines()[0][:110])

    def _f(v):
        try:
            return float(v or 0)
        except (TypeError, ValueError):
            return 0.0

    def _is_summary(row: Dict[str, Any]) -> bool:
        """报表末尾自带「小计/合计」汇总行，不是真实往来单位 —— 必须排除，
        否则会被当成一个叫"小计"的客户累加进总额。"""
        nm = str(row.get("fullname") or "").strip()
        cd = str(row.get("code") or "").strip()
        return (not cd) or any(k in nm for k in ("小计", "合计", "总计", "合 计"))

    rows = [x for x in raw if not _is_summary(x)]
    skipped = len(raw) - len(rows)

    touched: Dict[str, Dict[str, float]] = {}
    for row in rows:
        code = str(row.get("code") or "").strip()
        acode = str(row.get("acode") or "").strip()
        if not code or acode not in _BALANCE_SUBJECTS:
            continue
        # 借方期初 − 贷方期初：应收类科目余额在借方，应付类在贷方，符号由 jd 决定
        init = _f(row.get("initotalj")) - _f(row.get("initotald"))
        bal = _f(row.get("qmtotalj")) - _f(row.get("qmtotald"))
        acc = touched.setdefault(code, {})
        col_open, col_cur, sign = _BALANCE_SUBJECTS[acode]
        if col_open in cols:
            acc[col_open] = acc.get(col_open, 0.0) + init * sign
        if col_cur and col_cur in cols:
            acc[col_cur] = acc.get(col_cur, 0.0) + bal * sign

    ok = 0
    for code, vals in touched.items():
        if not vals:
            continue
        sets = ", ".join(f"{k} = %s" for k in vals)
        try:
            cur.execute(f"UPDATE biz_party SET {sets} WHERE party_code = %s AND tenant_id = %s",
                        list(vals.values()) + [code, tenant_id])
            if cur.rowcount:
                ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("往来余额写入失败 [{}]: {}", code[:20], str(e).splitlines()[0][:110])
    conn.commit()
    return (f"partybalance biz_party(auxiliarytype={auxiliarytype}) "
            f"报表 {len(raw):5} 行（排除汇总 {skipped} 行）→ 更新 {ok:5} 个往来单位")


async def _sync_barcode(client, cur, conn, tenant_id: int) -> str:
    """
    商品条码（`bas.barcode.getlist`，实测 6138 条）。

    条码行自带 `gcode`（商品编码）→ 按它关联到 `erp_product.product_code` 拿 `product_id`。
    ⚠️ 关联不上的条码**不算失败**（商品可能没同步过来）——单独计数，便于判断缺多少。
    """
    rows = await _fetch_all(client, "barcode")
    cols = _cols(cur, "erp_product_barcode")
    ok = skip = 0
    n_no_barcode = n_no_goods = 0
    for row in rows:
        bc = str(row.get("barcode") or "").strip()
        gcode = str(row.get("gcode") or row.get("code") or "").strip()
        # ⚠️ 源数据里**大量行没有条码**（实测前 4 条 barcode 全空）——那是「商品占位行」
        #    （每个商品在每个单位下都可能有一行，但只有部分填了条码），不是同步失败。
        #    统计上要分开计，否则会被误读成"商品大面积对不上"。
        if not bc:
            n_no_barcode += 1
            continue
        if not gcode:
            skip += 1
            continue
        cur.execute("SELECT id FROM erp_product WHERE product_code = %s AND tenant_id = %s LIMIT 1",
                    (gcode, tenant_id))
        p = cur.fetchone()
        if not p:
            n_no_goods += 1
            skip += 1
            continue
        data: Dict[str, Any] = {"product_id": p[0], "barcode": bc}
        # ⚠️ 手写 INSERT 必须自己盖租户章：漏了会写出 tenant_id = NULL 的行 ——
        #    插入"成功"但任何按租户过滤的查询一条都看不到（`_upsert` 里有这步，
        #    这条自定义路径当时漏了，实测写进去 1825 条却查出 0 条）。
        if "tenant_id" in cols:
            data["tenant_id"] = tenant_id
        if "is_default" in cols:
            data["is_default"] = 1
        if "deleted" in cols:
            data["deleted"] = 0
        try:
            # 查重也要带 tenant_id：否则会匹配到之前漏盖租户章写进去的 NULL 行，
            # 判定为「已存在」而不再插入，结果库里一条正确数据都没有。
            cur.execute("SELECT id FROM erp_product_barcode "
                        "WHERE tenant_id = %s AND product_id = %s AND barcode = %s LIMIT 1",
                        (tenant_id, p[0], bc))
            found = cur.fetchone()
            if found:
                pass                                  # 已存在，不用改
            else:
                if "id" in cols:
                    data["id"] = next_id()
                ks = list(data)
                cur.execute(f"INSERT INTO erp_product_barcode ({','.join(ks)}) "
                            f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("条码写入失败 [{}]: {}", bc[:20], str(e).splitlines()[0][:100])
    conn.commit()
    return (f"barcode    erp_product_barcode      源 {len(rows):5} 条 → 写入 {ok:5} "
            f"（源侧空条码 {n_no_barcode} / 商品对不上 {n_no_goods}）")


async def _sync_product_price(client, cur, conn, tenant_id: int) -> str:
    """
    **商品在各价格等级下的价格**（`erp_product_grade_price`）。

    数据源不必另找接口：**商品档案本身就带** `presaleprice1`~`presaleprice8`
    （实测每个商品都有这 8 个价格列），另带 `retailprice`（零售价）、`mixsaleprice`（最低售价）、
    `refercostprice`（参考成本）。所以直接按 `presalepriceN → grade_code=N` 展开即可。

    ⚠️ 只覆盖 grade_code 1~8：ql361 客户类型里还出现过 9/10/11/12 的价格类型，
       但商品档案没有 `presaleprice9~12` 列 —— 这几档没有商品级价格（由客户等级价格规则推导）。
    """
    rows = await _fetch_all(client, "goods")
    cols = _coltypes(cur, "erp_product_grade_price")
    if not cols:
        return "productprice 目标表不存在，跳过"

    # grade_code → (grade_id, grade_name)（来自已有的价格等级表）
    grade_name: Dict[str, str] = {}
    grade_ids: Dict[str, int] = {}
    cur.execute("SELECT id, grade_code, grade_name FROM erp_product_grade WHERE tenant_id = %s",
                (tenant_id,))
    for gid, gcode, gname in cur.fetchall():
        grade_name[str(gcode)] = gname
        grade_ids[str(gcode)] = int(gid)
    if not grade_ids:
        # 价格等级还没同步时，硬写只会每行都撞 product_grade_id 非空约束，
        # 既慢又刷屏。依赖顺序是 pricegrade → goods → productprice，直接跳过等待下次。
        return "跳过：价格等级表为空，本次不写商品等级价（需先同步 pricegrade）"

    ok = skip = failed = 0
    for row in rows:
        pcode = str(row.get("code") or "").strip()
        if not pcode:
            skip += 1
            continue
        cur.execute("SELECT id FROM erp_product WHERE product_code = %s AND tenant_id = %s LIMIT 1",
                    (pcode, tenant_id))
        p = cur.fetchone()
        if not p:
            skip += 1
            continue
        base = _to_float(row.get("retailprice")) or 0.0
        for n in range(1, 9):
            price = _to_float(row.get(f"presaleprice{n}"))
            if price is None:
                continue
            gcode = str(n)
            gid = grade_ids.get(gcode)
            if "product_grade_id" in cols and gid is None:
                # 源商品有 presalepriceN，但本租户没有对应的价格等级 N：
                # 跳过而不是写一条 product_grade_id 为空的行（该列 NOT NULL）。
                skip += 1
                continue
            data: Dict[str, Any] = {
                "product_id": p[0], "grade_code": gcode,
                "grade_name": grade_name.get(gcode, f"价格等级{gcode}"),
                "grade_price": price, "base_price": base,
                "is_active": 1, "deleted": 0, "tenant_id": tenant_id,
            }
            if gid is not None and "product_grade_id" in cols:
                data["product_grade_id"] = gid
            if base:
                data["discount_rate"] = round(price / base * 100, 4)
            data = {k: v for k, v in data.items() if k in cols}
            try:
                cur.execute("SELECT id FROM erp_product_grade_price "
                            "WHERE tenant_id = %s AND product_id = %s AND grade_code = %s LIMIT 1",
                            (tenant_id, p[0], gcode))
                found = cur.fetchone()
                if found:
                    sets = ", ".join(f"{k} = %s" for k in data)
                    cur.execute(f"UPDATE erp_product_grade_price SET {sets} WHERE id = %s",
                                list(data.values()) + [found[0]])
                else:
                    if "id" in cols:
                        data["id"] = next_id()
                    ks = list(data)
                    cur.execute(f"INSERT INTO erp_product_grade_price ({','.join(ks)}) "
                                f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
                ok += 1
            except Exception as e:                   # noqa: BLE001
                conn.rollback()
                failed += 1
                # 单条失败不阻断整批，但不要把 2.6 万行都刷成 WARNING；
                # 只留前 3 条样本，最后给汇总。
                if failed <= 3:
                    logger.warning("商品价格写入失败 [{} g{}]: {}", pcode[:16], n,
                                   str(e).splitlines()[0][:100])
    conn.commit()
    if failed > 3:
        logger.warning("商品价格写入失败共 {} 条（仅展示前 3 条样本）", failed)
    return (f"productprice erp_product_grade_price 源 {len(rows)} 商品 → 写入 {ok} 条等级价 "
            f"/ 跳过 {skip} / 失败 {failed}")


def _to_float(v: Any) -> Optional[float]:
    try:
        return float(str(v).replace(",", ""))
    except (TypeError, ValueError):
        return None


# 目标表 finance_account_subject.subject_type 的口径是 1资产 2负债 3权益 4成本 5损益；
# ql361 的科目接口**不给**这个字段，只能按科目编码首位推（会计准则编码：
# 1资产 2负债 3共同 4所有者权益 5成本 6损益）—— 实测该租户只有 1/2/4/6 段，
# 且 ql361 自己的一级节点就是 code='1' 资产类 / '2' 负债类 / '4' 所有者权益类 / '6' 损益类，
# 与该规则自洽。共同类(3)在目标字典里无对应，并入权益(3)。
_SUBJECT_TYPE_BY_HEAD = {"1": 1, "2": 2, "3": 3, "4": 3, "5": 4, "6": 5}


async def _sync_subject(client, cur, conn, tenant_id: int) -> str:
    """
    会计科目（`bas.account.getlist` + `bastype=account`），树形需逐层展开。

    与商品分类同理：树接口只返回当前层，`pnode:"00000"` 只给 4 个顶层大类
    （资产类/负债类/所有者权益类/损益类），要拿全部科目得按 `tnode` 逐层展开。
    """
    rows: List[Dict[str, Any]] = []
    seen: set = set()
    queue = ["00000"]
    while queue and len(rows) < 800:
        pnode = queue.pop(0)
        cond = _c(root="00000", bastype="account", showtree=True)
        cond["pnode"] = pnode
        pr = dict(R_PAGE)
        try:
            r = await client.call("cc.erp.bll.bas.account.getlist",
                                  {"reportparam": pr, "conditionparam": cond})
            level = ((r.get("data") or {}).get("datasource") or [])
        except Exception as e:                       # noqa: BLE001
            logger.warning("拉科目层 {} 失败: {}", pnode, str(e)[:90])
            continue
        for x in level:
            tnode = str(x.get("tnode") or "")
            if not tnode or tnode in seen:
                continue
            seen.add(tnode)
            rows.append(x)
            queue.append(tnode)

    cols = _coltypes(cur, "finance_account_subject")
    if not cols:
        return "subject    目标表不存在，跳过"

    # 先按层级排序，父节点先落库，才能回填 parent_id
    rows.sort(key=lambda x: (int(x.get("stage") or 0), str(x.get("tnode") or "")))
    idmap: Dict[str, int] = {}
    ok = 0
    for x in rows:
        acode = str(x.get("code") or "").strip()
        nm = str(x.get("fullname") or "").strip()
        if not acode or not nm:
            continue
        data: Dict[str, Any] = {"subject_code": acode, "subject_name": nm}
        if "subject_type" in cols:
            # 64xx（主营业务成本/其他业务成本/税金及附加）在 ql361 归「损益类」，
            # 本系统按「成本类(4)」参与报表（利润表成本行、资产负债表的存货结转口径），
            # 不能套用首位的 6→5，否则成本科目会被算进损益。
            if acode.startswith("64"):
                data["subject_type"] = 4
            else:
                data["subject_type"] = _SUBJECT_TYPE_BY_HEAD.get(acode[:1], 1)
        if "parent_id" in cols:
            data["parent_id"] = idmap.get(str(x.get("pnode") or ""), 0) or 0
        if "level" in cols:
            data["level"] = int(x.get("stage") or 1)
        if "direction" in cols:
            # 借贷方向口径不同：源系统 ql361 的 jd 是 0=贷、1=借；
            # 本系统 finance_account_subject.direction 是 1=借、2=贷。
            # 只翻译这两个已知值，其余值原样保留（避免把未知口径静默改成贷方）。
            jd = int(x.get("jd") or 0)
            data["direction"] = {0: 2, 1: 1}.get(jd, jd)
        if "is_leaf" in cols:
            data["is_leaf"] = not bool(x.get("isparent"))   # 该列是 **boolean**，传 1 会报类型不符
        if "mnemonic_code" in cols:
            data["mnemonic_code"] = str(x.get("easycode") or "") or None
        if "tenant_id" in cols:
            data["tenant_id"] = tenant_id
        if "deleted_flag" in cols:
            data["deleted_flag"] = 0
        data = {k: v for k, v in data.items() if k in cols and v is not None}
        try:
            cur.execute("SELECT id FROM finance_account_subject "
                        "WHERE tenant_id = %s AND subject_code = %s LIMIT 1", (tenant_id, acode))
            found = cur.fetchone()
            if found:
                sets = ", ".join(f"{k} = %s" for k in data if k != "subject_code")
                cur.execute(f"UPDATE finance_account_subject SET {sets} WHERE id = %s",
                            [v for k, v in data.items() if k != "subject_code"] + [found[0]])
                oid = found[0]
            else:
                if "id" in cols:
                    data["id"] = next_id()
                ks = list(data)
                cur.execute(f"INSERT INTO finance_account_subject ({','.join(ks)}) "
                            f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
                oid = data.get("id")
            idmap[str(x.get("tnode") or "")] = oid
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("科目写入失败 [{}]: {}", acode, str(e).splitlines()[0][:100])
    conn.commit()
    return f"subject    finance_account_subject  源 {len(rows)} 条 → 写入 {ok}"


async def _sync_account_balance(client, cur, conn, tenant_id: int) -> str:
    """
    **资金账户级余额**（`finance_account.balance`）。

    科目余额表只到科目级（"银行存款"一个汇总数，不展开到 34 个账户），
    所以改走**明细账**（`pageid=finance_detail` + `aid`）：它返回该账户的流水，
    其中 `billcode="此前余额"` 那行是期初，最后一行的 `total` 就是当前余额。

    成本：每个账户一次请求（实测 34 个），可接受；账户数再多要考虑并发。
    """
    # 1) 拿账户（叶子节点）—— 现金与银行存款是**两棵不同的树**：
    #    0000100001 = 现金（100101 现金 / 100102 店面备用金 / 100103 敦煌店面备用金）
    #    0000100002 = 银行存款（100201~100234）
    #    原实现只查 0000100002，导致 3 个现金账户余额永远是 0（2026-10-19 用户实报）。
    accounts = []
    for pnode in ("0000100001", "0000100002"):
        acc_cond = _c(pnode=pnode, root="00000", bastype="bank", pagetype="bank")
        acc_cond["showtree"] = False
        r = await client.call("cc.erp.bll.bas.account.getlist",
                              {"reportparam": {**R_PAGE, "pagetype": "bank", "displaytype": "list"},
                               "conditionparam": acc_cond})
        accounts.extend(((r.get("data") or {}).get("datasource") or []))
    # 去重（两棵树理论上不重叠，防御性处理）
    _seen_aid = set()
    accounts = [a for a in accounts
                if a.get("aid") and not (a.get("aid") in _seen_aid or _seen_aid.add(a.get("aid")))]

    cols = _coltypes(cur, "finance_account")
    has_balance = "balance" in cols
    if not has_balance:
        return "acctbalance finance_account 无 balance 列，跳过"

    ok = mismatch = 0
    for acc in accounts:
        aid, name = acc.get("aid"), str(acc.get("fullname") or "").strip()
        if not aid or not name:
            continue
        cpt = {"pageid": "finance_detail", "billtype": "2401",
               "beginmodifydate": "2026-01-01", "endmodifydate": "2026-12-31",
               "reconciliationtype": "0", "afullname": name, "aid": aid,
               "rflag": "-1", "ifred": True, "pagetype": "erp"}
        try:
            # ⚠️ pagerow 必须够大：账户全年流水可达上千行，用小分页会截断，
            #    拿到的"末行"不是期末 —— 症状是**同一批账户每次跑出不同合计**（踩过）。
            # 2026-10-19：100210 皇朝银行对公账户全年 11,664 行，原 10,000 行上限会把末行截断
            # ⇒ 勾稽校验不符被跳过、余额永远 0。单页提到 50,000（实测接口支持），并保留下限告警。
            rr = await client.call("cc.erp.bll.report.reportmanager.getdatalist",
                                   {"reportparam": {**R_PAGE, "pagerow": 50000},
                                    "conditionparam": cpt})
            d = rr.get("data") or {}
            rows = d.get("datasource") or []
            if len(rows) >= 50000:
                logger.warning("账户 {} 流水达到单页上限 50000，余额可能被截断，已跳过", name[:16])
                continue
        except Exception as e:                       # noqa: BLE001
            logger.warning("取账户余额失败 [{}]: {}", name[:16], str(e)[:90])
            continue
        if not rows:
            continue
        # 末行的 total 即当前余额（首行是"此前余额"= 期初）。
        # ⚠️ orders 排序参数实测**无效**（正序/倒序/不传结果一样），所以不能"倒序取首行"。
        bal = _to_float(rows[-1].get("total"))
        if bal is None:
            continue
        # 交叉校验：期初 + Σ借 − Σ贷 应等于末行余额；不等 = 行数被截断，**不写**
        begin = _to_float(rows[0].get("total")) or 0.0
        sd = d.get("sumdatasource") or {}
        calc = begin + (_to_float(sd.get("totalj")) or 0.0) - (_to_float(sd.get("totald")) or 0.0)
        if abs(calc - bal) > 0.01:
            mismatch += 1
            logger.warning("账户 {} 余额校验不符（末行 {:.2f} vs 期初+发生额 {:.2f}），跳过",
                           name[:16], bal, calc)
            continue
        try:
            # 按账户名匹配（ql361 的账户名 = 我们同步时的 account_name）。
            # ★ 同时写**期初余额**（首行「此前余额」）：资金余额页需要的正是
            #   「期初 + 本期借贷 = 期末」三列；只写当前余额的话，凭证流水与余额无法勾稽。
            cur.execute("UPDATE finance_account SET balance = %s, initial_balance = %s, "
                        "initial_period_year = %s "
                        "WHERE tenant_id = %s AND account_name = %s",
                        (bal, begin, datetime.date.today().year, tenant_id, name))
            if cur.rowcount:
                ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("账户余额写入失败 [{}]: {}", name[:16], str(e).splitlines()[0][:100])
        await asyncio.sleep(0.2)
    conn.commit()
    return (f"acctbalance finance_account  账户 {len(accounts)} 个 → 更新 {ok} 个"
            + (f"（校验不符跳过 {mismatch}）" if mismatch else ""))


async def _sync_stock(client, cur, conn, tenant_id: int) -> str:
    """
    **库存现存量（按仓库）** → `erp_stock`。

    ★ 逆向要点（2026-09-28 找到，之前多轮失败都因为缺 `sid`）：
      报表 `cc.erp.bll.report.reportmanager.getdatalist` +
      **`pageid="stock_status"`** + **`sid`=仓库id** + `snode`=仓库tnode。
      **不传 `sid` 恒返回 0 行** —— 这就是"以为 ql361 没有现存量接口"的真正原因。

    返回每行一个商品：`gcode/gfullname/qty/realqty/costprice/costmoney/retailprice/
    retailmoney/borrowqty/lendqty/canpostqty`，按仓库逐仓查即可拿全。
    校验：各仓 `costmoney` 合计应 ≈ 科目余额表的「库存商品」期末。
    """
    rc = _c(root="00000", bastype="store", showtree=True)
    r0 = await client.call("cc.erp.bll.bas.store.getlist",
                           {"reportparam": dict(R_PAGE), "conditionparam": rc})
    stores = ((r0.get("data") or {}).get("datasource") or [])
    if not stores:
        return "stock      erp_stock  没取到仓库，跳过"

    cols = _coltypes(cur, "erp_stock")
    if not cols:
        return "stock      erp_stock  目标表不存在"

    cur.execute("SELECT warehouse_name, id FROM erp_warehouse WHERE tenant_id = %s", (tenant_id,))
    wh_map = {r[0]: r[1] for r in cur.fetchall()}

    # ★ 第三次库存语义改造（2026-10-02 T2 / 拍板 D2）：本函数**不再直写 erp_stock**。
    #   ql361 给的是**绝对量**，而 erp_stock 的写入口是事件式（加/减量）—— 直写会绕过
    #   行锁、乐观锁与审计（2026-10-01 审计 R2/R4 的现场）。改为写「库存调整单」草稿：
    #   source=QL361_SYNC + 本批 batch 号作幂等键，由 Java 侧过账时走唯一写入口
    #   `StockService.adjustToAbsolute`（见 StockAdjustmentServiceImpl）。
    batch = "sync-" + datetime.datetime.now().strftime("%Y%m%d-%H%M%S")

    ok = 0          # 写入的调整明细条数
    skipped = 0     # 空调整（账面已等于目标量）跳过的条数
    for st in stores:
        sid = st.get("sid")
        wname = str(st.get("fullname") or "").strip()
        if not sid or not wname:
            continue
        # ⚠️ 旧实现把"仓库名映射不到"写成 warehouse_id=0（脏行）。调整单的 warehouse_id
        #    是硬语义（过账要按仓定位库存行），映射不到就**整仓跳过**并告警。
        wid = wh_map.get(wname)
        if not wid:
            logger.warning("库存同步：仓库 [{}] 在 erp_warehouse 里没有对应行，整仓跳过", wname[:16])
            continue
        adj_key = f"QL361_SYNC|{batch}|{wid}"
        try:
            cur.execute(
                "INSERT INTO erp_stock_adjustment (id, tenant_id, adjust_no, source, source_batch, "
                "adjust_reason, warehouse_id, warehouse_name, status, idempotency_key, item_count, "
                "diff_quantity, deleted, create_time, update_time) "
                "VALUES (%s, %s, NULL, 'QL361_SYNC', %s, 'ABSOLUTE_MIRROR', %s, %s, 'DRAFT', %s, "
                "0, 0, 0, NOW(), NOW()) "
                "ON CONFLICT (tenant_id, idempotency_key) WHERE deleted = 0 DO NOTHING",
                (next_id(), tenant_id, batch, wid, wname, adj_key))
            cur.execute("SELECT id FROM erp_stock_adjustment WHERE tenant_id = %s "
                        "AND idempotency_key = %s AND deleted = 0", (tenant_id, adj_key))
            got = cur.fetchone()
            conn.commit()
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("库存调整单建/取失败 [{}]: {}", wname[:16], str(e).splitlines()[0][:90])
            continue
        if not got:
            logger.warning("库存同步：调整单建/取失败（仓 {}），整仓跳过", wname[:16])
            continue
        adj_id = got[0]
        cp = {"pageid": "stock_status", "pagetype": "erp", "billtype": "2513",
              "sfullname": "", "gfullname": "", "gid": "", "gnode": "", "keywords": "",
              "showtree": True, "onlywarning": "0",
              "sid": str(sid), "snode": str(st.get("tnode") or "")}
        try:
            rr = await client.call("cc.erp.bll.report.reportmanager.getdatalist",
                                   {"reportparam": {**R_PAGE, "displaytype": "list", "pagerow": 10000},
                                    "conditionparam": cp})
            rows = ((rr.get("data") or {}).get("datasource") or [])
        except Exception as e:                       # noqa: BLE001
            logger.warning("拉库存失败 [{}]: {}", wname[:16], str(e)[:90])
            continue

        for x in rows:
            gcode = str(x.get("gcode") or "").strip()
            nm = str(x.get("gfullname") or "").strip()
            if not nm:
                continue
            pid = None
            if gcode:
                cur.execute("SELECT id FROM erp_product WHERE tenant_id = %s "
                            "AND product_code = %s LIMIT 1", (tenant_id, gcode))
                pr = cur.fetchone()
                pid = pr[0] if pr else None
            if pid is None:
                continue
            # ⚠️ `stock_status` 返回的是**该仓全部商品**（含库存为 0 的占位行）——
            #    实测 3 仓共 9849 行里有 7989 行是 0（81%），整个"中转仓"3283 行全 0。
            #    库存表只应有**有库存的商品×仓库**，所以 0 一律跳过，
            #    否则前端每个仓库都会列出全部 3283 个商品（用户一眼就看出"库存不对"）。
            if (_to_float(x.get("qty")) or 0.0) == 0:
                continue
            qty_after = round(_to_float(x.get("qty")) or 0.0, 2)
            try:
                # ★ 空调整防护（裁决书 §1.1）：账面数量已等于目标量 ⇒ 不建明细、不入账、
                #   不计入 item_count。否则每次同步都会产出"空调整单"，污染台账与审核队列。
                #   （这里读到的只是**建单时**的账面值；过账时的权威 qty_before 由 Java 在行锁内取。）
                cur.execute("SELECT quantity FROM erp_stock WHERE tenant_id = %s AND product_id = %s "
                            "AND warehouse_id = %s AND deleted = 0 ORDER BY id LIMIT 1",
                            (tenant_id, pid, wid))
                row = cur.fetchone()
                cur_qty = float(row[0]) if row and row[0] is not None else 0.0
                if abs(cur_qty - qty_after) < 1e-9:
                    # 把此前残留的**未过账**同业务键明细**软删**掉，否则它会以 0 差异过账
                    cur.execute("UPDATE erp_stock_adjustment_item SET deleted = 1, update_time = NOW() "
                                "WHERE tenant_id = %s AND source_batch = %s AND warehouse_id = %s "
                                "AND product_id = %s AND applied = false",
                                (tenant_id, batch, wid, pid))
                    conn.commit()
                    skipped += 1
                    continue
                # 只写「调整明细」草稿，**不碰 erp_stock**。
                # · 幂等键是**业务键** (tenant, source_batch, warehouse, product)：
                #   明细自身即可判幂等 —— 建单后部分失败重试 / 单据软删后重建 / 误建第二张
                #   同批次单，三种情形都挡得住（裁决书 §1.1）；
                # · 已过账(applied=true)的行不动（不得回改已入账的值）。
                cur.execute(
                    "INSERT INTO erp_stock_adjustment_item (id, tenant_id, adjustment_id, source_batch, "
                    "warehouse_id, product_id, product_code, product_name, qty_before, qty_after, "
                    "diff_qty, unit_cost, applied, deleted, create_time, update_time) "
                    "VALUES (%s, %s, %s, %s, %s, %s, %s, %s, 0, %s, 0, %s, false, 0, NOW(), NOW()) "
                    "ON CONFLICT (tenant_id, source_batch, warehouse_id, product_id) WHERE deleted = 0 "
                    "DO UPDATE SET qty_after = EXCLUDED.qty_after, "
                    "product_code = EXCLUDED.product_code, product_name = EXCLUDED.product_name, "
                    "unit_cost = EXCLUDED.unit_cost, update_time = NOW() "
                    "WHERE erp_stock_adjustment_item.applied = false",
                    (next_id(), tenant_id, adj_id, batch, wid, pid, gcode or None, nm,
                     qty_after, _to_float(x.get("costprice"))))
                # ⚠️ 先提交、再计数（沿用 2026-10-01 审计 R2 的修法）：
                #    逐行提交、提交成功才 ok += 1，避免「汇报写入 N 条但实际一条没落」。
                conn.commit()
                ok += 1
            except Exception as e:                   # noqa: BLE001
                conn.rollback()
                logger.warning("调整明细写入失败 [{}@{}]: {}", nm[:14], wname[:8],
                               str(e).splitlines()[0][:90])
        # 回填明细数（供过账方与前端展示；不影响过账正确性）
        try:
            cur.execute("UPDATE erp_stock_adjustment SET item_count = (SELECT COUNT(*) FROM "
                        "erp_stock_adjustment_item WHERE adjustment_id = %s AND deleted = 0), "
                        "update_time = NOW() WHERE id = %s", (adj_id, adj_id))
            conn.commit()
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("回填调整单明细数失败 [{}]: {}", wname[:16], str(e).splitlines()[0][:80])
        await asyncio.sleep(0.2)
    return (f"stock      erp_stock_adjustment  {len(stores)} 个仓库 → 写入 {ok} 条调整明细"
            f"（空调整跳过 {skipped} 条；批次 {batch}，待 Java 过账；已不再直写 erp_stock）")


async def _sync_product_unit(client, cur, conn, tenant_id: int) -> str:
    """
    **商品的多单位 + 每个单位的价格** → `erp_product_unit`。

    ★ 数据源（2026-09-28 抓包定位，之前一直找不到）：
      `cc.erp.bll.bas.goods.GetGoodsPriceModifyDataSource`
      —— 名字里的 "Modify" 是**页面名**（"价格修改"页的数据源），实际是只读取数，
      所以已加进 `core/readonly.py` 的 EXPLICIT_ALLOW。

    返回是**一行一个"商品×单位"**（实测 4544 行 / 3283 商品），
    同一商品的基础单位与包装单位各一行，各自带完整价格：

    ```
    "夜兰花|夜兰苗"
      包(gunitrate=1)    retailprice=6.0   presaleprice1=5.5   mixsaleprice=5.0
      箱(gunitrate=40)   retailprice=220.0 presaleprice1=220.0 mixsaleprice=195.0
    ```
    ⇒ 这就是「不同单位不同价格」，逐行落进 `erp_product_unit` 的
      `grade_price_1~8` / `retail_price` / `min_sale_price` 等列。
    """
    cp = {"showtree": False, "showstopstatus": 2, "pnode": "00000", "root": "00000",
          "keywords": "", "showline": True, "needcostprice": True, "goodsunit": "-1",
          "buytimerange": "4", "buytime": "", "stockqtyrange": "4", "stockqty": "",
          "gnode": "", "gid": "", "gfullname": "", "deal1name": "", "deal2name": "",
          "brandname": "", "shelfstatus": "-1"}
    cols = _coltypes(cur, "erp_product_unit")
    if not cols:
        return "productunit 目标表不存在，跳过"

    rows: List[Dict[str, Any]] = []
    page = 0
    while True:
        pr = {**R_PAGE, "pagerow": 1000, "pagenumber": page}
        r = await client.call("cc.erp.bll.bas.goods.GetGoodsPriceModifyDataSource",
                              {"reportparam": pr, "conditionparam": dict(cp)})
        d = r.get("data") or {}
        batch = d.get("datasource") or []
        if not batch:
            break
        rows.extend(batch)
        total = int(d.get("rowcount") or 0)
        if len(rows) >= total or page > 30:
            break
        page += 1
        await asyncio.sleep(0.2)

    # 商品编码 → product_id
    cur.execute("SELECT product_code, id FROM erp_product WHERE tenant_id = %s", (tenant_id,))
    pmap = {r[0]: r[1] for r in cur.fetchall()}

    ok = skip = 0
    for x in rows:
        gcode = str(x.get("code") or "").strip()
        pid = pmap.get(gcode)
        uname = str(x.get("ufullname") or "").strip()
        if not pid or not uname:
            skip += 1
            continue
        rate = _to_float(x.get("gunitrate")) or 1.0
        data: Dict[str, Any] = {
            "product_id": pid, "unit_name": uname,
            "is_base_unit": 1 if rate == 1.0 else 0,
            "conversion_rate": rate,
            "barcode": str(x.get("barcode") or "").strip() or None,
            "retail_price": _to_float(x.get("retailprice")),
            "min_sale_price": _to_float(x.get("mixsaleprice")),
            "reference_cost": _to_float(x.get("costprice")),
            "preset_purchase_price": _to_float(x.get("prebuyprice")),
            "tenant_id": tenant_id, "deleted": 0,
        }
        for i in range(1, 9):
            v = _to_float(x.get(f"presaleprice{i}"))
            if v is not None:
                data[f"grade_price_{i}"] = v
        data = {k: v for k, v in data.items() if k in cols and v is not None}
        try:
            cur.execute("SELECT id FROM erp_product_unit WHERE tenant_id = %s "
                        "AND product_id = %s AND unit_name = %s LIMIT 1",
                        (tenant_id, pid, uname))
            found = cur.fetchone()
            if found:
                sets = ", ".join(f"{k} = %s" for k in data)
                cur.execute(f"UPDATE erp_product_unit SET {sets} WHERE id = %s",
                            list(data.values()) + [found[0]])
            else:
                if "id" in cols:
                    data["id"] = next_id()
                ks = list(data)
                cur.execute(f"INSERT INTO erp_product_unit ({','.join(ks)}) "
                            f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("商品单位写入失败 [{}@{}]: {}", gcode[:14], uname[:8],
                           str(e).splitlines()[0][:90])
    conn.commit()
    return (f"productunit erp_product_unit     源 {len(rows)} 行（商品×单位）→ 写入 {ok} / 跳过 {skip}")


# 价格类型 → 商品档案里的基准价列（与 _PRICE_SLOT_TYPES 同一套口径）。
# 1=零售价(retailprice)、2=批发价(presaleprice)、其余 8 个自定义等级对应 presaleprice1~8。
_PRICE_BASE_COL = {
    1: "retailprice", 2: "presaleprice",
    6: "presaleprice1", 7: "presaleprice2", 5: "presaleprice3", 9: "presaleprice4",
    10: "presaleprice5", 11: "presaleprice6", 12: "presaleprice7", 8: "presaleprice8",
}


def _resolve_rule_price(x: Dict[str, Any]) -> float:
    """
    把「基准价类型 + 运算符 + 数值」解析成最终价。

    源行例：`pricetype=5`（餐饮店）、`defaultprice="餐饮店-2"`、`opby=2`，
    商品档案 `presaleprice3=65` ⇒ 最终价 63。
    解析失败时退回该等级基准价，保证目标表 `price`（NOT NULL）有值。
    """
    try:
        ptype = int(x.get("pricetype") or 0)
    except (TypeError, ValueError):
        ptype = 0
    base = _to_float(x.get(_PRICE_BASE_COL.get(ptype, "")))
    if base is None:
        base = _to_float(x.get("presaleprice")) or 0.0

    text = str(x.get("defaultprice") or "").strip()
    # 「指定价 3.34」「指定价 83」= 直接给定最终价，不再按基准价加减
    fixed = re.search(r"指定价\s*(\d+(?:\.\d+)?)", text)
    if fixed:
        return float(fixed.group(1))
    m = re.match(r"^.*?([+\-*/])\s*(\d+(?:\.\d+)?)$", text)
    if not m:
        return base
    op, val = m.group(1), float(m.group(2))
    if op == "+":
        return base + val
    if op == "-":
        return base - val
    if op == "*":
        return base * val
    if op == "/":
        return base / val if val else base
    return base


async def _sync_price_rule(client, cur, conn, tenant_id: int) -> str:
    """
    **两块例外覆盖价** → `erp_customer_product_price`（客户指定价）/ `erp_customer_grade_price`（级别指定价）。

    ★ 数据源（2026-09-28 抓包定位）：
      `CC.ERP.BLL.Bas.PriceManager.GetPriceRules`，用 `conditionparam.type` 区分：
        type=1 → 级别指定价（商品 × 客户级别，「级别指定价设置」tab，page_config_66_DealerTypePriceSet）
        type=2 → 客户指定价（商品 × 客户，  「客户指定价设置」tab，page_config_72_DealerPriceSet）

    返回行是「客户 × 商品 × 单位」的指定价，带算法描述：
      `pricetype`(基准价类型) / `op`(运算符编码) / `opby`(数值) / `defaultprice`(原文)，
      正好落进我方表的 `calc_operator` / `calc_value` / `price_rule` 三列。

    实测：type=1 → 0 条（该租户没设级别指定价）；type=2 → 38 条。
    """
    # 客户编码(dcode)/id(did) → biz_party.id ；商品编码 → erp_product.id
    cur.execute("SELECT party_code, id FROM biz_party WHERE tenant_id = %s", (tenant_id,))
    pmap = {r[0]: r[1] for r in cur.fetchall()}
    cur.execute("SELECT product_code, id FROM erp_product WHERE tenant_id = %s", (tenant_id,))
    gmap = {r[0]: r[1] for r in cur.fetchall()}

    out = []
    total_src = total_ok = total_skip = total_fail = 0
    for type_, table in (("1", "erp_customer_grade_price"), ("2", "erp_customer_product_price")):
        cp = {"type": type_, "dfullname": "", "gfullname": "", "brandname": "",
              "dfullname1": "", "showline": True}
        if type_ == "2":
            cp.update({"did": 0, "gid": 0})
        try:
            r = await client.call("CC.ERP.BLL.Bas.PriceManager.GetPriceRules",
                                  {"reportparam": {**R_PAGE, "pagerow": 1000, "pagenumber": 0},
                                   "conditionparam": cp})
            rows = ((r.get("data") or {}).get("datasource") or [])
        except Exception as e:                       # noqa: BLE001
            logger.warning("取指定价失败 type={}: {}", type_, str(e)[:90])
            continue

        cols = _coltypes(cur, table)
        if not cols:
            continue
        ok = skip = fail = 0
        for x in rows:
            gcode = str(x.get("gcode") or "").strip()
            dcode = str(x.get("dcode") or "").strip()
            pid, cid = gmap.get(gcode), pmap.get(dcode)
            if not pid or not cid:
                skip += 1
                continue
            data: Dict[str, Any] = {
                "tenant_id": tenant_id, "product_id": pid,
                "product_code": gcode, "product_name": str(x.get("gfullname") or ""),
                "unit_name": str(x.get("ufullname") or "").strip() or None,
                "base_price_type": str(x.get("pricetype") or ""),
                "calc_operator": str(x.get("op") if x.get("op") is not None else ""),
                "calc_value": _to_float(x.get("opby")),
                "price_rule": str(x.get("defaultprice") or "") or json.dumps(
                    {k: x.get(k) for k in ("pricetype", "op", "opby", "defaultprice")},
                    ensure_ascii=False),
                "is_active": 1, "deleted": 0, "status": 1,
            }
            if type_ == "2":
                data["customer_id"] = cid
                # 目标表还是 NOT NULL：partner_id / price_type / price
                # （2026-12-06 实报：38 条客户指定价全部因 partner_id 为空写入失败）
                if "partner_id" in cols:
                    data["partner_id"] = cid
                if "price_type" in cols:
                    data["price_type"] = str(x.get("pricetype") or "")
                if "price" in cols:
                    data["price"] = _resolve_rule_price(x)
            else:
                data["grade_name"] = str(x.get("dfullname") or "")
                if "calc_value" in cols:
                    data["calc_value"] = _to_float(x.get("opby")) or 0.0
            data = {k: v for k, v in data.items() if k in cols and v is not None}
            try:
                if type_ == "2":
                    # 与库里的唯一索引 idx_cpp_unique 对齐：
                    # (tenant_id, partner_id, product_id, price_type)
                    cur.execute("SELECT id FROM erp_customer_product_price WHERE tenant_id = %s "
                                "AND partner_id = %s AND product_id = %s AND price_type = %s LIMIT 1",
                                (tenant_id, cid, pid, str(x.get("pricetype") or "")))
                else:
                    cur.execute("SELECT id FROM erp_customer_grade_price WHERE tenant_id = %s "
                                "AND grade_name = %s AND product_id = %s LIMIT 1",
                                (tenant_id, str(x.get("dfullname") or ""), pid))
                found = cur.fetchone()
                if found:
                    sets = ", ".join(f"{k} = %s" for k in data)
                    cur.execute(f"UPDATE {table} SET {sets} WHERE id = %s",
                                list(data.values()) + [found[0]])
                else:
                    if "id" in cols:
                        data["id"] = next_id()
                    ks = list(data)
                    cur.execute(f"INSERT INTO {table} ({','.join(ks)}) "
                                f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
                ok += 1
            except Exception as e:                   # noqa: BLE001
                conn.rollback()
                fail += 1
                logger.warning("指定价写入失败 [{}]: {}", gcode[:14], str(e).splitlines()[0][:90])
        conn.commit()
        total_src += len(rows)
        total_ok += ok
        total_skip += skip
        total_fail += fail
        label = "级别指定价" if type_ == "1" else "客户指定价"
        out.append(f"{label} 源 {len(rows)} → 写入 {ok} / 跳过 {skip} / 失败 {fail}")
    # 台账只解析第一个「源 N / 写入 N」：这里必须给**合计**，
    # 否则 type=1 为 0 时整行会显示成「共 0 条」，把 type=2 的结果也吃掉。
    return (f"pricerule 指定价（级别+客户） 源 {total_src} → 写入 {total_ok} "
            f"/ 跳过 {total_skip} / 失败 {total_fail}；" + "；".join(out))


async def _sync_accounting_period(client, cur, conn, tenant_id: int) -> str:
    """
    **会计期间** → `fin_accounting_period`。

    接口：`cc.erp.bll.bas.accountingperiod.accountingperioddef.getaccounperiodlist`
    （**空参数 `{}` 即可**，实测返回 12 行 = 2026 年 1~12 期）。

    返回字段：`year / monthvalue / month("1期") / begindate / enddate / ordernum /
    sumday / begindatecanmofiy / enddatecanmofiy`。
    """
    r = await client.call(
        "cc.erp.bll.bas.accountingperiod.accountingperioddef.getaccounperiodlist", {})
    d = r.get("data") if isinstance(r, dict) else r
    rows = d if isinstance(d, list) else ((d or {}).get("datasource") or [])
    cols = _coltypes(cur, "fin_accounting_period")
    if not cols:
        return "acctperiod 目标表不存在，跳过"

    ok = skip = 0
    for x in rows:
        year, mv = x.get("year"), x.get("monthvalue")
        if year is None or mv is None:
            skip += 1
            continue
        bd = str(x.get("begindate") or "")[:10]
        ed = str(x.get("enddate") or "")[:10]
        data: Dict[str, Any] = {
            "tenant_id": tenant_id, "period_year": int(year), "period_month": int(mv),
            "period_code": str(x.get("month") or f"{mv}期"),
            "start_date": bd or None, "end_date": ed or None,
            "status": 0, "deleted_flag": 0,
        }
        data = {k: v for k, v in data.items() if k in cols and v is not None}
        try:
            cur.execute("SELECT id FROM fin_accounting_period WHERE tenant_id = %s "
                        "AND period_year = %s AND period_month = %s LIMIT 1",
                        (tenant_id, int(year), int(mv)))
            found = cur.fetchone()
            if found:
                sets = ", ".join(f"{k} = %s" for k in data if k != "tenant_id")
                cur.execute(f"UPDATE fin_accounting_period SET {sets} WHERE id = %s",
                            [v for k, v in data.items() if k != "tenant_id"] + [found[0]])
            else:
                if "id" in cols:
                    data["id"] = next_id()
                ks = list(data)
                cur.execute(f"INSERT INTO fin_accounting_period ({','.join(ks)}) "
                            f"VALUES ({','.join(['%s'] * len(ks))})", [data[k] for k in ks])
            ok += 1
        except Exception as e:                       # noqa: BLE001
            conn.rollback()
            logger.warning("会计期间写入失败 [{}年{}期]: {}", year, mv, str(e).splitlines()[0][:90])
    conn.commit()
    return f"acctperiod fin_accounting_period  源 {len(rows)} 期 → 写入 {ok} / 跳过 {skip}"


# ══════════════════════════════════════════════════════════════════
# 入口
# ══════════════════════════════════════════════════════════════════

# ==================== 基础资料阶段的同步台账 ====================
#
# 为什么基础资料也要落台账（2026-10-16 用户要求）：
#   一次全量同步**先跑基础资料**（商品/客户/供应商/科目/等级价…，实测要好几分钟），
#   而这一段原先**一条台账都不写** —— 台账只在按单据类型拉取时才落行。于是用户点完
#   「立即同步」去翻「同步历史」是空的，分不清"没启动"还是"正在跑"。
#
# 粒度：**每个 kind 一行**，`bill_type = master:<kind>` —— 与「字段映射」页里的
#   `master:<kind>` 分组同名同粒度（见 adapters/sources/__init__.py 的「资料数据」组），
#   所以"哪一类资料出问题"能直接对着映射页看。
#
# 计数列从各 kind 的结果描述里取。⚠️ 这是**best-effort**：各 _sync_* 只回一句中文描述，
#   没有结构化计数可拿；取不到就留空（NULL），绝不因为解析不出来而报错 —— 台账是旁路观测，
#   不该反过来影响同步本身。
_MASTER_COUNT_PATTERNS = (
    ("source_total", re.compile(r"源\s*(\d+)")),
    ("records_synced", re.compile(r"写入\s*(\d+)")),
    ("records_skipped", re.compile(r"跳过\s*(\d+)")),
    ("records_failed", re.compile(r"失败\s*(\d+)")),
)


def _master_row_status(msg: str) -> str:
    """结果描述 → 台账状态。前缀判据与 orchestrator 的 failed 统计同一口径。"""
    text = (msg or "").strip()
    if text.startswith("失败"):
        return "failed"
    if text.startswith("跳过"):
        # 权威方闸门拦下（库存/资金/往来余额在阶段二起不允许被旧系统覆盖）—— 是"没做"，不是"做坏了"
        return "skipped"
    m = _MASTER_COUNT_PATTERNS[3][1].search(text)
    if m and int(m.group(1)) > 0:
        return "partial"
    return "success"


def _history_start(cur, conn, ctx: Dict[str, Any], kind: str) -> Optional[int]:
    """给某个 kind 开一条 running 台账；ctx 为空（独立跑脚本）时返回 None 不记账。"""
    if not ctx:
        return None
    # job_id（V11.754.0）：把这条步骤挂到当前运行的 sync_job 上。
    # 老库没有这一列 → `history_job_id_column()` 返回 "NULL"，同一条 SQL 依然成立
    # （`NULL` 是合法字面量），不必为旧库再维护第二条 INSERT。
    from core.job_recorder import current_job_id, history_job_id_column

    job_col = history_job_id_column()
    params: Tuple[Any, ...] = (
        ctx.get("tenant_id"), ctx.get("config_id"), ctx.get("config_name"),
        ctx.get("source_type"), ctx.get("sync_type") or "full", "master:%s" % kind,
        ctx.get("trigger_type") or "manual",
    )
    if job_col == "job_id":
        params += (current_job_id(),)
    cur.execute(
        "INSERT INTO sync_history (tenant_id, config_id, config_name, source_type, sync_direction, "
        "sync_type, bill_type, status, start_time, last_activity_at, trigger_type, create_time, "
        f"{job_col}) "
        "VALUES (%s, %s, %s, %s, 'inbound', %s, %s, 'running', NOW(), NOW(), %s, NOW(), "
        f"{'%s' if job_col == 'job_id' else 'NULL'}) RETURNING id",
        params)
    log_id = cur.fetchone()[0]
    # ⚠️ 必须**立刻提交**：紧接着的 _sync_* 出错时会 conn.rollback()，
    # 不提交的话这条 running 行会跟着一起消失，"跑失败了却查不到任何记录"。
    conn.commit()
    return log_id


def _history_finish(cur, conn, log_id: Optional[int], msg: str) -> None:
    """收尾某条台账：状态 + 计数 + （失败/跳过时的）原因。"""
    if log_id is None:
        return
    counts: Dict[str, Optional[int]] = {}
    for col, pattern in _MASTER_COUNT_PATTERNS:
        m = pattern.search(msg or "")
        counts[col] = int(m.group(1)) if m else None
    status = _master_row_status(msg)
    cur.execute(
        "UPDATE sync_history SET status = %s, end_time = NOW(), "
        "duration_ms = EXTRACT(EPOCH FROM (NOW() - start_time))::bigint, "
        "source_total = %s, records_synced = %s, records_skipped = %s, records_failed = %s, "
        "error_message = %s, last_activity_at = NOW() WHERE id = %s",
        (status, counts["source_total"], counts["records_synced"], counts["records_skipped"],
         counts["records_failed"],
         ((msg or "")[:400] if status in ("failed", "skipped") else None), log_id))
    conn.commit()


def _recent_master_kinds(cur, tenant_id: int, config_id: int, ttl_seconds: int) -> set:
    """
    最近 TTL 内**已成功**同步过的资料项（台账 `bill_type = master:<kind>`）。

    <p>只认 `success`：`partial`（有失败行）/ `failed` / `skipped`（阶段闸门拦下，根本没做）
    都不算"已同步"，下次必须重试。</p>
    """
    cur.execute(
        "SELECT DISTINCT bill_type FROM sync_history "
        "WHERE tenant_id = %s AND config_id = %s AND bill_type LIKE 'master:%%' "
        "AND status = 'success' AND end_time >= NOW() - make_interval(secs => %s)",
        (tenant_id, config_id, ttl_seconds),
    )
    out = set()
    for (bill_type,) in cur.fetchall():
        if bill_type and ":" in bill_type:
            out.add(bill_type.split(":", 1)[1])
    return out


async def run_master_sync(client, db_dsn: str, tenant_id: int,
                          kinds: Optional[List[str]] = None,
                          phase: Optional[str] = None,
                          history_ctx: Optional[Dict[str, Any]] = None,
                          incremental: bool = False) -> Dict[str, str]:
    """
    执行基础资料同步。

    Args:
        client:    已登录的 QLAPIClient
        db_dsn:    psycopg2 连接串（档案表结构简单，直接用 SQL 写）
        tenant_id: 目标租户
        kinds:     要同步的资料；缺省按 MASTER_ORDER 全跑（顺序有依赖）。
                   **显式传了 kinds 时就是"用户点名要刷这几项"，incremental 不再跳过。**
        phase:     系统切换阶段（见 core/db.py 的 PHASES）。**决定 MASTER_ABSOLUTE_KINDS
                   那三项放不放行** —— 阶段二/三下它们会拿旧系统的不准数字覆盖本系统的
                   准数字，必须跳过。缺省（None）按阶段一处理，即行为与改造前一致。
        history_ctx: 写同步台账要的上下文（config_id / config_name / source_type /
                   trigger_type / sync_type）。**不传就不记账** —— 便于单跑脚本、
                   测试等场景不污染台账。
        incremental: **增量模式**（2026-10-18）。只对"整档调用"（kinds 为空）生效：
                   最近 `MASTER_INCREMENTAL_TTL_SECONDS`（默认 86400 秒 = 24 小时）内
                   **已经成功同步过**的资料项直接跳过，避免用户每点一次「立即同步」
                   （以及每 30 分钟一轮的定时同步）都把几万条档案整档重灌。
                   这不是按源端 modifytime 的行级增量（ql361 各资料接口的过滤参数未验证），
                   而是"**去重式增量**"：保证不会重复拉刚拉过的东西，失败/部分成功的项仍会重试。

    Returns:
        {kind: 结果描述}

    Raises:
        RuntimeError: 上一轮资料同步的工作线程还没收尾（见 core/master_executor.py ⑥）。

    <p><b>线程模型（2026-10-29 事故的修法）</b>：除了 `kinds=["image"]` 这一条，
    整段资料同步都在**一个工作线程的私有事件循环**里执行（`core/master_executor.py`），
    主事件循环只 await 它 —— 资料量上万条时，阻塞写库只拖慢那个线程，
    `/health` 与页面请求照常调度。</p>

    <p>⚠️ 因此本函数**只能在主事件循环里调用**（它要用 `asyncio.sleep` 轮询线程结果），
    内部不能再被别的线程 invoke。图片项例外：`_localize_master_images` 用的是
    SQLAlchemy async 会话（绑定主循环的引擎），**必须留在主循环**跑 —— 见下方 image 分支。</p>
    """
    from core.master_executor import run_in_worker

    kinds = kinds or MASTER_ORDER

    # ⚠️ 只有一个 kind 且是 image 时**不能进线程**：图片本地化走 asyncpg/SQLAlchemy，
    #    而 `core.db` 的 async 引擎绑定主循环，跨 loop 使用会直接崩。
    #    这条路径（同步历史里「同步此项 → 商品图片」）保持原样，在主循环里跑。
    if [k for k in kinds if k in SOURCES] == ["image"]:
        return await _run_master_sync_inline(client, db_dsn, tenant_id, kinds, phase,
                                            history_ctx, incremental)

    # 其余情况整体进工作线程：那里的 psycopg2 连接、日志、台账全按线程私有处理
    return await run_in_worker(
        lambda: _run_master_sync_inline(client, db_dsn, tenant_id, kinds, phase,
                                        history_ctx, incremental),
        label=f"tenant={tenant_id}",
    )


async def _run_master_sync_inline(client, db_dsn: str, tenant_id: int,
                                  kinds: List[str],
                                  phase: Optional[str],
                                  history_ctx: Optional[Dict[str, Any]],
                                  incremental: bool) -> Dict[str, str]:
    """
    资料同步的**主体**（真正干活的那一层）。

    <p>**必须**在 `core/master_executor.run_in_worker` 的工作线程里被 await ——
    本函数自己开/关 psycopg2 连接，那条连接只在调用它的那个线程里用，
    与主事件循环无关（这正是"写库不再卡住事件循环"的实现方式）。</p>

    <p>唯一例外是 `kinds=["image"]`：它不做 SQL 只做图片下载 + SQLAlchemy 写，
    由 `run_master_sync` 在主循环里直接 await（见那里的说明）。</p>
    """
    import psycopg2

    from core.db import phase_allows_master_absolute_write
    from core.master_executor import configure_session

    absolute_write_allowed = phase_allows_master_absolute_write(phase)
    explicit_kinds = bool(kinds)
    results: Dict[str, str] = {}
    conn = psycopg2.connect(db_dsn)
    cur = conn.cursor()
    # 阻塞式 psycopg2 的语句都跑在**工作线程**上，但仍要给等待设上限：
    # 撞上行锁时不能让这个线程一直霸着（详情见 core/master_executor.configure_session）。
    configure_session(cur, conn)
    ctx: Dict[str, Any] = dict(history_ctx) if history_ctx else {}
    if ctx:
        ctx.setdefault("tenant_id", tenant_id)

    # ── 增量：跳过最近已成功的资料项（只对整档调用）──
    # 为什么需要：`sync_config` 每次整批同步都会先跑基础资料，而"立即同步"默认走全量，
    # 于是点一次就把商品/客户/供应商等几万条重新拉一遍（2026-10-18 用户实报"冗余同步"）。
    # 只认 success：partial / failed / skipped 都不算完成，必须重试。
    if incremental and not explicit_kinds and ctx.get("config_id"):
        # 默认 24 小时：基础资料变化慢，且单据同步在找不到档案时会自动建档（resolver），
        # 没必要每 30 分钟一轮的定时同步都把几万条档案重拉一遍。
        # 需要"立刻刷新某一类"时走同步历史的「同步此项」（显式 kinds，不受 TTL 限制）。
        #
        # ⚠️ 这是**优化**不是前置条件：判定失败（环境变量非法/台账查不到）必须退回整档，
        #    绝不能因为"省一次拉取"把正常同步弄挂。
        try:
            ttl = int(os.environ.get("MASTER_INCREMENTAL_TTL_SECONDS", "86400"))
            window = (f"{ttl // 3600} 小时" if ttl >= 3600 else f"{max(1, ttl // 60)} 分钟")
            recent = _recent_master_kinds(cur, tenant_id, int(ctx["config_id"]), ttl)
        except Exception as e:                          # noqa: BLE001
            logger.warning("基础资料增量判定失败，本次按整档执行: {}", str(e)[:160])
            recent = set()
            window = ""
        if recent:
            kinds = [k for k in kinds if k not in recent]
            for k in sorted(recent):
                results[k] = f"跳过：最近 {window}内已成功同步（增量，不重复拉取）"
            logger.info("基础资料增量：跳过最近已同步的 {} 项: {}", len(recent), sorted(recent))

    try:
        for kind in kinds:
            if kind not in SOURCES:
                continue
            log_id = _history_start(cur, conn, ctx, kind)
            # 权威方闸门：不是"某类档案要不要同步"，而是"本系统的存量数字要不要被源覆盖"。
            # 跳过时必须**如实报出来**（写进 results 并打 WARN），否则租户会以为库存资金也同步过了。
            if kind in MASTER_ABSOLUTE_KINDS and not absolute_write_allowed:
                results[kind] = (
                    f"跳过：当前阶段（{phase}）库存/资金/往来余额以本系统为准，"
                    "不允许用旧系统的绝对量覆盖"
                )
                logger.warning("基础资料同步跳过 {}：阶段={} 不允许绝对量覆盖", kind, phase)
                _history_finish(cur, conn, log_id, results[kind])
                continue
            try:
                if kind == "category":
                    msg = await _sync_category(client, cur, conn, tenant_id)
                elif kind == "partycategory":
                    msg = await _sync_party_category(client, cur, conn, tenant_id)
                elif kind == "pricegrade":
                    msg = await _sync_pricegrade(client, cur, conn, tenant_id)
                elif kind == "gradeprice":
                    msg = await _sync_gradeprice(client, cur, conn, tenant_id)
                elif kind == "partygrade":
                    msg = await _sync_party_grade(client, cur, conn, tenant_id)
                elif kind == "contact":
                    msg = await _sync_party_contact(client, cur, conn, tenant_id)
                elif kind == "partybalance":
                    msg = await _sync_party_balance(client, cur, conn, tenant_id)
                elif kind == "barcode":
                    msg = await _sync_barcode(client, cur, conn, tenant_id)
                elif kind == "productprice":
                    msg = await _sync_product_price(client, cur, conn, tenant_id)
                elif kind == "subject":
                    msg = await _sync_subject(client, cur, conn, tenant_id)
                elif kind == "acctbalance":
                    msg = await _sync_account_balance(client, cur, conn, tenant_id)
                elif kind == "stock":
                    msg = await _sync_stock(client, cur, conn, tenant_id)
                elif kind == "image":
                    # 显式点名要刷图片时才走同步路径（默认由 goods 同步后丢后台）
                    def _img_progress(done: int, _log_id=log_id) -> None:
                        try:
                            cur.execute(
                                "UPDATE sync_history SET records_synced = %s, "
                                "last_activity_at = now() WHERE id = %s", (done, _log_id))
                            conn.commit()
                        except Exception:               # noqa: BLE001
                            conn.rollback()
                    stats = await _localize_master_images(tenant_id, on_progress=_img_progress)
                    ok = int(stats.get("downloaded") or 0) + int(stats.get("reused") or 0)
                    failed = int(stats.get("failed") or 0) + int(stats.get("errors") or 0)
                    skipped = int(stats.get("skipped") or 0)
                    msg = (f"image 商品图片本地化 源 {stats.get('total', 0)} 张 → "
                           f"写入 {ok} / 跳过 {skipped} / 失败 {failed}")
                elif kind == "productunit":
                    msg = await _sync_product_unit(client, cur, conn, tenant_id)
                elif kind == "pricerule":
                    msg = await _sync_price_rule(client, cur, conn, tenant_id)
                elif kind == "acctperiod":
                    msg = await _sync_accounting_period(client, cur, conn, tenant_id)
                else:
                    msg = await _sync_simple(
                        client, cur, conn, kind, tenant_id,
                        mapping_profile=ctx.get("mapping_profile") or "default",
                        source_type=ctx.get("source_type") or "ql361")
                results[kind] = msg
                logger.info("资料同步 {}", msg)
            except Exception as e:                   # noqa: BLE001
                conn.rollback()
                results[kind] = f"失败: {str(e).splitlines()[0][:150]}"
                logger.warning("资料同步 {} 失败: {}", kind, str(e).splitlines()[0][:150])
            _history_finish(cur, conn, log_id, results[kind])
    finally:
        # 图片本地化由 orchestrator 在**单据同步结束后**调度（见 sync_config），
        # 这里不再启动：与单据并发写 erp_product 会死锁。
        cur.close()
        conn.close()
    return results


# 后台图片本地化任务的强引用（asyncio 只保留弱引用，不持有会被 GC 掉）
_bg_image_tasks: set = set()
# 同一租户同时只跑一个后台本地化任务：定时同步每 30 分钟触发一次，
# 而 2000+ 张图可能要跑更久，不能叠加出多个下载器抢同一批图。
_bg_image_tenants: set = set()


def _schedule_image_localization(tenant_id: int, history_ctx: Dict[str, Any]) -> None:
    """把商品图片本地化丢到后台，不阻塞基础资料/单据同步。"""
    if tenant_id in _bg_image_tenants:
        logger.info("商品图片本地化仍在后台执行，本次不重复启动（tenant={}）", tenant_id)
        return
    _bg_image_tenants.add(tenant_id)
    try:
        # create_task 会复制当前 contextvars，所以后台行仍能挂到同一个 job_id 上
        task = asyncio.create_task(
            _localize_master_images_bg(tenant_id, dict(history_ctx)))
    except RuntimeError:
        logger.warning("无事件循环，商品图片本地化本次跳过")
        _bg_image_tenants.discard(tenant_id)
        return
    _bg_image_tasks.add(task)

    def _cleanup(_t) -> None:
        _bg_image_tasks.discard(task)
        _bg_image_tenants.discard(tenant_id)

    task.add_done_callback(_cleanup)


async def _localize_master_images_bg(tenant_id: int,
                                     history_ctx: Dict[str, Any]) -> None:
    """
    后台执行图片本地化，并**像其它同步项一样记一条 `master:image` 台账**。

    <p>用户口径（2026-12-06）：图片本地化也是同步项之一，要能看见进度，
    但**不能阻塞**单据同步。所以它跑在后台，同时每处理若干张就刷新
    `records_synced` / `last_activity_at`，前端「同步历史」能看到「已本地化 X / 共 N」。</p>
    """
    begin = end = None
    try:
        from api_server import task_begin, task_end
        begin, end = task_begin, task_end
    except Exception:                                   # noqa: BLE001
        pass
    if begin:
        begin()

    conn = None
    cur = None
    log_id: Optional[int] = None
    try:
        import psycopg2
        from config import settings

        conn = psycopg2.connect(settings.db_url_sync)
        cur = conn.cursor()
        cur.execute("SET lock_timeout = '10s'")
        cur.execute(
            "SELECT count(*) FROM erp_product WHERE tenant_id = %s AND image_url LIKE 'http%%'",
            (tenant_id,))
        total = int(cur.fetchone()[0] or 0)
        if total <= 0:
            logger.info("商品图片本地化: 没有待处理的外链图")
            return

        log_id = _history_start(cur, conn, history_ctx, "image")
        # 运行中就写上总张数，前端才能显示“已本地化 X / 共 N”（否则分母是 ?）
        if log_id is not None:
            cur.execute("UPDATE sync_history SET source_total = %s WHERE id = %s",
                        (total, log_id))
            conn.commit()

        def _on_progress(done: int) -> None:
            """每处理若干张刷新一次台账，让前端进度不是死的。"""
            try:
                cur.execute(
                    "UPDATE sync_history SET records_synced = %s, last_activity_at = now() "
                    "WHERE id = %s", (done, log_id))
                conn.commit()
            except Exception:                           # noqa: BLE001
                try:
                    conn.rollback()
                except Exception:                       # noqa: BLE001
                    pass

        stats = await _localize_master_images(tenant_id, on_progress=_on_progress)
        ok = int(stats.get("downloaded") or 0) + int(stats.get("reused") or 0)
        failed = int(stats.get("failed") or 0) + int(stats.get("errors") or 0)
        skipped = int(stats.get("skipped") or 0)
        msg = (f"image 商品图片本地化 源 {stats.get('total', total)} 张 → "
               f"写入 {ok} / 跳过 {skipped} / 失败 {failed}")
        _history_finish(cur, conn, log_id, msg)
    except Exception as e:                              # noqa: BLE001
        logger.warning("商品图片本地化后台任务失败: {}", str(e)[:160])
        if conn is not None and cur is not None and log_id is not None:
            try:
                conn.rollback()
                _history_finish(cur, conn, log_id,
                                f"失败: {str(e).splitlines()[0][:150]}")
            except Exception:                           # noqa: BLE001
                pass
    finally:
        if cur is not None:
            try:
                cur.close()
            except Exception:                           # noqa: BLE001
                pass
        if conn is not None:
            try:
                conn.close()
            except Exception:                           # noqa: BLE001
                pass
        if end:
            end()



async def _localize_master_images(
    tenant_id: int,
    on_progress=None,
) -> Dict[str, int]:
    """
    Returns:
        {total, downloaded, reused, skipped, failed, errors}
        `on_progress(done)` 每处理若干张回调一次（用于写同步台账进度）。
    """
    """
    把**商品主档里还是外链**的图片下载到本地并关联（用户口径 2026-10-16：
    「外链同步的图片应该同步的时候下载到本地再关联」）。

    为什么必须单独做一次：图片本地化原先只接在**单据**的导入路径上
    （`adapters/targets/ai_ready/adapter.py` 的 insert_batch → `_localize_image_columns`），
    而商品这类基础资料走的是本文件的**裸 SQL upsert** ⇒ 商品图一直是 `img1.ql361.com`
    的外链。后端的 `ProductServiceImpl.fillProductImage` 只认内部图片地址，遇到外链
    解析不出图片记录 ⇒ 一律置空 ⇒ **商品页一张图都看不到**（2026-10-16 用户实报）。

    幂等：只取 `image_url LIKE 'http%'` 的行，已本地化的不会被重复下载。
    """
    try:
        import psycopg2                                  # noqa: F401
        from adapters.targets.ai_ready.adapter import _localize_image_columns
        from config import settings
        from core.db import get_session_factory
        from core.image_localizer import ImageLocalizer
    except Exception as e:                               # noqa: BLE001
        logger.warning("图片本地化组件不可用，本次跳过: {}", str(e)[:120])
        return {"total": 0, "downloaded": 0, "reused": 0, "skipped": 0,
                "failed": 0, "errors": 0}

    # 待处理清单（只取外链；本地地址 / 空值跳过）
    try:
        conn = psycopg2.connect(settings.db_url_sync)
        cur = conn.cursor()
        cur.execute(
            "SELECT id, image_url FROM erp_product "
            "WHERE tenant_id = %s AND image_url LIKE 'http%%'", (tenant_id,))
        pending = [(int(r[0]), str(r[1])) for r in cur.fetchall() if r[1]]
        cur.close()
        conn.close()
    except Exception as e:                               # noqa: BLE001
        logger.warning("取商品外链图片清单失败，本次跳过本地化: {}", str(e)[:120])
        return {"total": 0, "downloaded": 0, "reused": 0, "skipped": 0,
                "failed": 0, "errors": 0}

    if not pending:
        logger.info("商品图片本地化: 没有待处理的外链图")
        return {"total": 0, "downloaded": 0, "reused": 0, "skipped": 0,
                "failed": 0, "errors": 0}
    logger.info("商品图片本地化开始: 待处理 {} 张（后台执行，不影响单据同步）", len(pending))

    fail = 0
    async with get_session_factory()() as session:
        localizer = ImageLocalizer(
            session,
            tenant_id=tenant_id,
            base_path=settings.STORAGE_LOCAL_BASE_PATH,
            enabled=settings.LOCALIZE_IMAGES,
            timeout=settings.IMAGE_DOWNLOAD_TIMEOUT,
            max_bytes=settings.IMAGE_MAX_BYTES,
        )
        try:
            done = 0
            # ⚠️ 必须传一个集合：`_localize_image_columns` 只有拿到它才会把
            # 本地地址**回写 erp_product.image_url**。传 None 时它只下载/复用，
            # 统计里算“成功”，但商品行还是外链 —— 2026-12-06 实测 1278 条“成功”
            # 却只有几十行真正落库，就是这里传了 None。
            synced_product_images: set = set()
            for product_id, url in pending:
                try:
                    await _localize_image_columns(
                        session, {"image_url": url, "product_id": product_id},
                        localizer, tenant_id, synced_product_images)
                except Exception as e:                   # noqa: BLE001
                    fail += 1
                    if fail <= 3:
                        logger.warning("商品图片本地化失败 [{}]: {}", product_id, str(e)[:120])
                done += 1
                # 每 5 张刷一次台账：2021 张图也能看到"已本地化 X / 共 N"
                if on_progress and (done % 5 == 0 or done == len(pending)):
                    on_progress(done)
                # 每 50 张落一次盘：任务中断也不会把已处理的图全部回滚
                if done % 50 == 0:
                    await session.commit()
                    # 若期间又有同步任务开始，先让路，剩下的下次再补，避免写冲突
                    try:
                        from core.orchestrator import sync_busy
                        if sync_busy():
                            logger.info(
                                "检测到新的同步任务，图片本地化暂停于 {}/{}（下次继续）",
                                done, len(pending))
                            break
                    except Exception:                   # noqa: BLE001
                        pass
            await session.commit()
            st = dict(localizer.stats or {})
            st.update({"total": len(pending), "errors": fail})
            logger.info(
                "商品图片本地化: 待处理 {} 张 / 新下载 {} / 复用 {} / 失败 {} / 跳过 {}",
                len(pending), st.get("downloaded"), st.get("reused"),
                st.get("failed"), st.get("skipped"))
            return st
        finally:
            await localizer.close()
