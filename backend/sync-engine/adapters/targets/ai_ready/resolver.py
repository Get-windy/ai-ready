"""
名称 → ID 解析器

自动查询或创建客户、供应商、仓库、商品等参照数据。
实现"导入即自动创建"，无需手动维护参照表。

⚠️ 为什么必须自动建档：
   业务单据的 `customer_id` / `supplier_id` / `warehouse_id` / `product_id` 都是
   指向**资料表**的外键。资料没同步时这些外键只能解析成 0 ——
   用户看到的就是「订单里客户是空的、商品行全是空」。2026-09-27 实测正是如此。
   本模块让单据同步**顺带把用到的资料档案建出来**，所以即使基础资料接口暂时拿不到
   （ql361 的客户/商品列表接口方法名尚未确认），单据也不会挂着空外键。

   顺带的好处：ql361 商品明细行本身就带着相当完整的商品属性
   （条码/规格/单位/品牌/零售价/成本价/图片/重量/体积/税率/保质期），
   建出来的商品档案是**可用**的，不是只有一个名字的空壳。
"""
from __future__ import annotations

import hashlib
from datetime import date, datetime
from typing import Any, Dict, List, Optional, Tuple

from loguru import logger
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession

from core.ids import next_id


def _generate_code(name: str, prefix: str = "QL") -> str:
    """根据名称生成唯一编码（仅在没有真实编码可用时兜底）"""
    if not name:
        name = "unknown"
    h = hashlib.md5(name.encode("utf-8")).hexdigest()[:8].upper()
    return f"{prefix}-{h}"


def _coerce(value: Any, db_type: str) -> Any:
    """把源值转成目标列能接受的形式（避免 bigint 收到 str 之类整批 abort）"""
    if value is None:
        return None
    t = (db_type or "").lower()
    if t in ("integer", "bigint", "smallint"):
        s = str(value).strip()
        # ⚠️ **先试精确的 int()，不要一上来就经过 float**：
        #    float 只有 53 位尾数，而本系统的雪花 ID / tenant_id 有 61 位 ——
        #    `int(float("2104228493089542145"))` == 210422849308954214**4**，
        #    整整差 1（2026-09-28 实测：自动建的客户/商品档案全落到了**隔壁租户**上，
        #    本租户查询一条也看不到，单据外键却指着别人的档案 —— 跨租户数据串台）。
        try:
            return int(s)
        except (ValueError, TypeError):
            pass
        try:
            return int(float(s))
        except (ValueError, TypeError):
            return None
    if t in ("numeric", "real", "double precision", "money"):
        try:
            return float(str(value).replace(",", ""))
        except (ValueError, TypeError):
            return None
    if t.startswith("timestamp") or t == "date":
        if isinstance(value, datetime):
            return value
        if isinstance(value, date):
            return datetime.combine(value, datetime.min.time())
        s = str(value).strip()
        for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%dT%H:%M:%S", "%Y-%m-%d"):
            try:
                return datetime.strptime(s[:19 if "H" in fmt else 10], fmt)
            except ValueError:
                continue
        return None
    if t == "boolean":
        return bool(value)
    # 其余按文本处理；过长值截断到 4000 以免 varchar 越界
    s = str(value)
    return s[:4000]


class NameResolver:
    """
    名称 → ID 解析器（异步）

    使用数据库连接查找或自动创建参照记录。会话内缓存避免重复查询。

    Examples:
        >>> async with session.begin():
        ...     r = NameResolver(session, tenant_id=2104228493089542145)
        ...     cid = await r.resolve_customer("某客户")
        ...     pid = await r.resolve("product", "某商品", extra={"product_code": "P001"})
    """

    # ⚠️ 客户与供应商**都落 `biz_party`**（ERP 往来单位），用 `party_type` / `roles`
    #    区分身份 —— 与 `core/master_sync.py` 的基础资料同步同一口径。
    #    - **不是 `crm_customer`**（那是 CRM 模块的公海客户，不参与交易；
    #      写进去的后果：ERP 的客户下拉（读 biz_party）解析不到 id，
    #      单据详情上的「客户」退化成一串雪花数字，且 CRM 公海被灌进上千条假线索）。
    #    - **不是 `erp_supplier`**（V11.544.0 已并入 biz_party，该表已不存在）。
    #    `identity` 里的固定列会同时用于「查已有」与「自动建档」，
    #    否则同一张表里客户/供应商/物流会互相串号。
    _ENTITY_CONFIG = {
        "customer": {
            "table": "biz_party",
            "name_col": "party_name",
            "code_col": "party_code",
            # 源数据里的编码列名与目标列名不同：ql361 的 `dcode` → `customer_code`
            "code_src": "customer_code",
            "identity": {"party_type": 1, "roles": "CUSTOMER"},
            "defaults": {"status": 1, "deleted": 0},
        },
        "supplier": {
            "table": "biz_party",
            "name_col": "party_name",
            "code_col": "party_code",
            "code_src": "supplier_code",
            "identity": {"party_type": 2, "roles": "SUPPLIER"},
            "defaults": {"status": 1, "deleted": 0},
        },
        # 单据上的「往来单位」：ql361 只在单据头给一个**名字 + 编码**
        #（903 费用单的 `dfullname` / `dcode`），没有明确的客户/供应商身份列
        #（`dtypefullname` 实测全是**客户等级名**：零售客户 / A餐饮客户）。
        # 落 biz_party 时：
        #   · **查询不限身份**（identity 留空）—— 同名档案不管是客户还是供应商都直接挂上，
        #     否则会给同一个单位建出第二张档案（实测这批单位在库里多是供应商身份，
        #     编码 spgy049 / gys026 与源编码一致）；
        #   · 未命中才建档，按**其他往来单位**（party_type=4，与「资料 → 其他往来单位」
        #     同口径）—— 单据上没有任何字段能区分客户/供应商，写成客户或供应商都会误导。
        "expense_partner": {
            "table": "biz_party",
            "name_col": "party_name",
            "code_col": "party_code",
            "code_src": "partner_code",
            "defaults": {"party_type": 4, "roles": "OTHER", "status": 1, "deleted": 0},
        },
        # 单据上的「付款账户 / 收款账户」：ql361 只给一个账户名（`afullname1` … ），
        # 对应我们的 `finance_account`（银行账户/现金账户主数据）。
        #   · 表用的是 `deleted_flag` 而不是 `deleted`，所以要显式声明删除列；
        #   · **只解析、不自动建档**（auto_create=False）：财务账户是含银行账号、科目、
        #     余额的主数据，凭一个名字凭空建一条会污染余额与对账；
        #     匹配不上就让它留空 —— 账户名本身仍在 `pay_account_name` 里，页面照样看得见。
        # 单据上的「人」：经手人 / 开单人 / 审核人 / 记账人 / 部门。
        # ql361 在单据里只给**名字**：经手人是 `cfullname`（我方业务员），
        # 开单人 `creatorfullname`、审核人 `auditorfullname`、记账人 `postorfullname`、
        # 部门 `bfullname`；`dutyofficer` 是**对方联系人**（不是经手人）。
        # 我们落 `*_name` 文本列之外还有 id 列
        # （erp_sale_order.salesman_id / erp_sale_outbound.sales_person_id 等）。
        #
        # ⚠️ **只解析、绝不自动建档**（auto_create=False）：员工是**人**，
        #    凭一个名字凭空建一条"张三"的档案毫无意义，还会污染员工名册与权限分配。
        #    匹配不上就留空 —— 名字本身已落在文本列里，页面照样看得见（与 expense_account 同口径）。
        #    ⇒ 前提是**员工档案先同步进来**（见 core/master_sync.py 的 `clerk`，
        #      用户口径 2026-10-15：「员工同步以后就可以和业务单据里面的经手人、开单人、
        #      审核人关联了」）。
        "employee": {
            "table": "hr_employee",
            "name_col": "employee_name",
            "code_col": "employee_no",
            "deleted_col": "deleted",
            "auto_create": False,
            "defaults": {"deleted": 0},
        },
        "expense_account": {
            "table": "finance_account",
            "name_col": "account_name",
            "code_col": "easy_code",
            "deleted_col": "deleted_flag",
            "auto_create": False,
            "defaults": {"status": 1},
        },
        "warehouse": {
            "table": "erp_warehouse",
            "name_col": "warehouse_name",
            "code_col": "warehouse_code",
            "defaults": {"status": 1, "deleted": 0},
        },
        # 商品：erp_product.status 是**字符串**列（'1' 启用），别写成 int
        "product": {
            "table": "erp_product",
            "name_col": "product_name",
            "code_col": "product_code",
            "defaults": {"status": "1", "deleted": 0},
        },
    }

    # 建档时顺便落库的业务属性：{实体: [(源数据里的列, 目标表的列)]}
    # 只在**新建**档案时使用；命中已有档案不会覆盖用户维护过的数据。
    _ENTITY_EXTRA: Dict[str, List[Tuple[str, str]]] = {
        # 键 = **源数据里的列名**，值 = biz_party 的目标列名
        "customer": [
            ("customer_code", "party_code"),              # 与 code_col 重合，会自动去重
            ("receiver_phone", "phone"),
            ("shipping_address", "address"),
            # biz_party.party_level 是 **varchar**，装的是等级**名**（不是等级 id）
            ("customer_level", "party_level"),
            ("tax_no", "tax_number"),
            ("bank_name", "bank_name"),
            ("bank_account", "bank_account"),
        ],
        "supplier": [
            ("supplier_code", "party_code"),
        ],
        "warehouse": [
            ("warehouse_code", "warehouse_code"),
            ("warehouse_name", "warehouse_name"),
        ],
        "product": [
            ("product_code", "product_code"),             # 与 code_col 重合，会自动去重
            ("barcode", "barcode"),
            ("specification", "spec"),
            ("unit", "unit"),
            ("brand", "brand"),
            ("model", "model"),
            ("origin", "origin"),
            ("retail_price", "retail_price"),
            ("cost_price", "cost_price"),
            ("image", "image_url"),
            ("weight", "weight"),
            ("volume", "volume"),
            ("tax_rate", "tax_rate"),
            ("shelf_life", "shelf_life_days"),
        ],
    }

    def __init__(self, session: AsyncSession, tenant_id: int = 1):
        self._session = session
        self._tenant_id = tenant_id
        # {entity_type: {name_lower: id}}
        self._cache: Dict[str, Dict[str, int]] = {}
        # {entity_type: {code: id}}：商品等按编码查更准
        self._code_cache: Dict[str, Dict[str, int]] = {}
        # {table: {column: data_type}}
        self._col_types: Dict[str, Dict[str, str]] = {}
        # 追踪新创建的记录数
        self._created: Dict[str, int] = {}

    # ── 内省 ──

    async def _table_columns(self, table: str) -> Dict[str, str]:
        """目标表列名 → 数据类型（建档时做类型转换用），会话内缓存"""
        cached = self._col_types.get(table)
        if cached is not None:
            return cached
        rows = await self._session.execute(
            text(
                "SELECT column_name, data_type FROM information_schema.columns "
                "WHERE table_schema='public' AND table_name=:t"
            ),
            {"t": table},
        )
        cols = {r[0]: r[1] for r in rows.fetchall()}
        self._col_types[table] = cols
        return cols

    # ── 主入口 ──

    async def resolve(
        self,
        entity_type: str,
        name: str,
        extra: Optional[Dict[str, Any]] = None,
    ) -> int:
        """
        解析名称到 ID，不存在则自动创建。

        Args:
            entity_type: customer / supplier / warehouse / product
            name:        名称
            extra:       建档时想一并写入的属性（键为**源数据结构里的列名**），
                         另外 `code_col` 的值会被当作真实编码优先使用
                         （例如商品用 ql361 的 gcode，而不是生成的哈希码）。
        """
        if not name or not str(name).strip():
            return 0

        name = str(name).strip()
        name_key = name.lower()
        extra = extra or {}
        cfg = self._ENTITY_CONFIG.get(entity_type)
        if not cfg:
            return 0

        code_col = cfg["code_col"]
        # 源数据里的编码列名可能不叫目标列名（ql361 的 dcode 落成 customer_code，
        # 而目标列是 biz_party.party_code）—— 按 `code_src` 取，取不到才退回同名。
        real_code = extra.get(cfg.get("code_src") or code_col)
        real_code = str(real_code).strip() if real_code not in (None, "") else None

        # 1) 编码命中缓存（比名称更准：同名不同编码是两个商品）
        code_cache = self._code_cache.setdefault(entity_type, {})
        if real_code and real_code in code_cache:
            return code_cache[real_code]

        # 2) 名称命中缓存
        cache = self._cache.setdefault(entity_type, {})
        if name_key in cache:
            return cache[name_key]

        table = cfg["table"]
        name_col = cfg["name_col"]

        # 软删列：本仓不统一（`biz_party` 等是 `deleted`，`finance_account` 是 `deleted_flag`），
        # 写死 `deleted = 0` 会在后一类表上直接报「列不存在」。
        deleted_col = cfg.get("deleted_col") or "deleted"

        # 身份条件：客户/供应商/物流共用 biz_party 时靠 party_type / roles 区分，
        # 不加这一条会把「同名供应商」当成客户挂到销售单上。
        identity = cfg.get("identity") or {}
        ident_sql = "".join(f" AND {k} = :ident_{k}" for k in identity)  # 列名来自本文件常量，非用户输入
        ident_params = {f"ident_{k}": v for k, v in identity.items()}

        # 3) 数据库查找：**必须限定本租户** —— 不同租户的同名客户/供应商是两条独立档案，
        #    漏 tenant_id 会把 A 租户的单据挂到 B 租户的往来单位上（跨租户数据串台）。
        existing: Optional[int] = None
        if real_code:
            row = await self._session.execute(
                text(
                    f"SELECT id FROM {table} "
                    f"WHERE {code_col} = :code AND tenant_id = :tid AND {deleted_col} = 0"
                    f"{ident_sql} LIMIT 1"
                ),
                {"code": real_code, "tid": self._tenant_id, **ident_params},
            )
            found = row.scalar_one_or_none()
            if found is not None:
                existing = int(found)

        if existing is None:
            row = await self._session.execute(
                text(
                    f"SELECT id FROM {table} "
                    f"WHERE LOWER({name_col}) = :name AND tenant_id = :tid AND {deleted_col} = 0"
                    f"{ident_sql} "
                    f"LIMIT 1"
                ),
                {"name": name_key, "tid": self._tenant_id, **ident_params},
            )
            found = row.scalar_one_or_none()
            if found is not None:
                existing = int(found)

        # 3b) 名称兜底：**不限身份**再查一次，命中就复用，绝不新建。
        #
        # 为什么必须补这一层：客户与供应商共用 `biz_party`，而同一个单位在源系统里
        # 两种身份都有是常态，master 同步按源档案却可能只建了其中一种。上面按身份查
        # 因此会落空，随后 `_auto_create` 就给**已经存在的同名单位**再建一条 ——
        # 2026-10-02 实测这样产生了 29 组「同一单位一条 CUSTOMER + 一条 SUPPLIER」，
        # 编码一条是源编码、另一条是 QL- 哈希码，人工无从分辨。
        #
        # 复用后把当前身份补进 `roles`（逗号分隔多值），`party_type` 保持原值作主身份：
        # 客户/供应商列表的查询口径本就是「本类型 ∪ roles 含该身份」（见
        # `MdCustomerController` 的 `showAsRole` 分支与 `ROLE_BY_PARTY_TYPE`），
        # 所以补完之后该单位在两个列表里都看得到，而档案只有一条。
        # 这与同文件 `expense_partner` 的口径一致（它干脆不带 identity 查）。
        if existing is None and identity:
            row = await self._session.execute(
                text(
                    f"SELECT id FROM {table} "
                    f"WHERE LOWER({name_col}) = :name AND tenant_id = :tid AND {deleted_col} = 0 "
                    f"LIMIT 1"
                ),
                {"name": name_key, "tid": self._tenant_id},
            )
            found = row.scalar_one_or_none()
            if found is not None:
                existing = int(found)
                # 留痕（2026-10-02 补）：这是唯一一处"按名称就把两条档案认成同一个单位"的地方。
                # `biz_party` 没有税号/统一社会信用代码列，做不了强标识匹配 ⇒ 同名不同主体
                # （两家同名店、两个同名自然人）会被误并。语义保持不变（与 expense_partner 同口径），
                # 但每次都记下来：事后要核对/回滚时，靠这行日志能捞出发起并的那些行。
                logger.warning(
                    "名称兜底复用（存在同名不同主体的误并风险，请留意）: table={} name={} partyId={} roles={}",
                    table, name_key, existing, identity.get("roles"),
                )
                await self._append_role(table, existing, identity.get("roles"))

        if existing is not None:
            cache[name_key] = existing
            if real_code:
                code_cache[real_code] = existing
            return existing

        # 4) 自动创建（`auto_create=False` 的实体只解析已有档案，匹配不上就返回 0）
        if cfg.get("auto_create") is False:
            cache[name_key] = 0
            return 0
        new_id = await self._auto_create(entity_type, name, cfg, extra)
        if new_id:
            cache[name_key] = new_id
            if real_code:
                code_cache[real_code] = new_id
        return new_id

    async def _append_role(self, table: str, row_id: int, role: Optional[str]) -> None:
        """把身份补进既有行的 `roles`（逗号分隔多值，幂等）。列不存在或已含该身份则不动。

        只在「同名但另一身份」的复用路径上调用，是 3b) 兜底命中后的收尾：
        `party_type` 代表主身份、保持原值，多身份由 `roles` 表达。
        """
        if not role:
            return
        cols = await self._table_columns(table)
        if "roles" not in cols:
            return
        row = await self._session.execute(
            text(f"SELECT roles FROM {table} WHERE id = :id"),
            {"id": row_id},
        )
        current = row.scalar_one_or_none()
        parts = [p.strip() for p in str(current or "").split(",") if p.strip()]
        if role in parts:
            return
        parts.append(role)
        await self._session.execute(
            text(f"UPDATE {table} SET roles = :roles WHERE id = :id"),
            {"roles": ",".join(parts), "id": row_id},
        )

    async def _auto_create(
        self,
        entity_type: str,
        name: str,
        cfg: dict,
        extra: Dict[str, Any],
    ) -> int:
        """自动创建参照记录"""
        table = cfg["table"]
        name_col = cfg["name_col"]
        code_col = cfg["code_col"]
        defaults = cfg.get("defaults", {})

        col_types = await self._table_columns(table)

        # 真实编码优先（商品用 ql361 的 gcode、客户用 dcode），拿不到才生成哈希码。
        # ⚠️ 必须按 `code_src`（**源数据里的列名**）取：客户的编码在 data 里叫
        # `customer_code`、目标列才叫 `party_code`，只看 `code_col` 永远取不到
        # ⇒ 自动建出来的档案编码是哈希码，而不是源系统的编码。
        real_code = extra.get(cfg.get("code_src") or code_col)
        code_val = str(real_code).strip() if real_code not in (None, "") else _generate_code(name)

        cols: List[str] = []
        params: Dict[str, Any] = {}

        def put(col: str, val: Any) -> None:
            if col in cols or col not in col_types:
                return
            coerced = _coerce(val, col_types.get(col, "character varying"))
            if coerced is None:
                return
            cols.append(col)
            params[col] = coerced

        put(name_col, name)
        put(code_col, code_val)

        # 身份列（party_type / roles）跟 defaults 一样是建档必备，漏了会建出「无身份」的往来单位
        for k, v in (cfg.get("identity") or {}).items():
            put(k, v)

        for k, v in defaults.items():
            # ⚠️ 不要对 tenant_id 做 str()：本仓的 tenant_id 列都是 **bigint**，
            #    传字符串会被 asyncpg 拒（`'str' object cannot be interpreted as an integer`），
            #    而且这条错误在自动建档路径上只是 WARNING —— 表现为"供应商/客户档案永远建不出来"。
            put(k, self._tenant_id if k == "tenant_id" else v)

        # 盖租户章：这几张表都有 tenant_id 列，漏掉会写出 tenant_id = NULL 的行
        # —— 正常查询一条也看不到（孤儿档案）。
        put("tenant_id", self._tenant_id)

        # 顺带把源数据里已有的档案属性建进去，让档案是"可用"的而不是空壳
        for src_col, dst_col in self._ENTITY_EXTRA.get(entity_type, []):
            if dst_col in (name_col, code_col):
                continue
            val = extra.get(src_col)
            if val in (None, ""):
                continue
            put(dst_col, val)

        # 主键必须由应用层给：本系统主键是雪花（MyBatis-Plus ASSIGN_ID），
        # erp_supplier / erp_product 等表的 id 列**没有** nextval 默认值，不给就 NOT NULL 违约
        # （2026-09-27 实测：自动建供应商失败 → 事务 abort → 整批采购订单全灭）。
        if "id" in col_types:
            cols.append("id")
            params["id"] = next_id()

        if not cols:
            return 0

        try:
            # 单条一个 SAVEPOINT：建参照失败不能把整批单据的事务打成 aborted
            async with self._session.begin_nested():
                result = await self._session.execute(
                    text(
                        f"INSERT INTO {table} ({', '.join(cols)}) "
                        f"VALUES (:{', :'.join(params.keys())}) "
                        f"RETURNING id"
                    ),
                    params,
                )
                new_id = result.scalar_one()
            self._created[entity_type] = self._created.get(entity_type, 0) + 1
            logger.debug("自动创建 {}: [{}] id={}", entity_type, name, new_id)
            return int(new_id)
        except Exception as e:
            logger.warning(
                "创建 {} [{}] 失败: {}",
                entity_type, name, str(e).strip().splitlines()[0][:180],
            )
            return 0

    # ── 便捷方法 ──

    async def resolve_customer(self, name: str, extra: Optional[Dict[str, Any]] = None) -> int:
        return await self.resolve("customer", name, extra)

    async def resolve_supplier(self, name: str, extra: Optional[Dict[str, Any]] = None) -> int:
        return await self.resolve("supplier", name, extra)

    async def resolve_warehouse(self, name: str, extra: Optional[Dict[str, Any]] = None) -> int:
        return await self.resolve("warehouse", name, extra)

    async def resolve_product(self, name: str, extra: Optional[Dict[str, Any]] = None) -> int:
        return await self.resolve("product", name, extra)

    @property
    def stats(self) -> Dict[str, int]:
        """解析统计"""
        return {
            **{f"{k}_resolved": len(v) for k, v in self._cache.items()},
            **{f"{k}_created": v for k, v in self._created.items()},
        }

    @property
    def created_total(self) -> int:
        """累计新建的档案数（供调用方汇总）"""
        return sum(self._created.values())


# ── 名称列 → FK 列映射规则 ──
#
# (数据里的名称列, 目标表的外键列, 实体类型)
# ⚠️ 商品这条是 2026-09-28 加的：没有它，明细行的 `product_id` 恒为 0，
#    表现就是「订单里的商品全是空的」。
NAME_FK_RULES: List[Tuple[str, str, str]] = [
    ("customer_name", "customer_id", "customer"),
    ("supplier_name", "supplier_id", "supplier"),
    # 单据上的「往来单位」（erp_expense_doc.partner_name / partner_id 等）—— 见
    # `_ENTITY_CONFIG["expense_partner"]`：不限身份查、未命中按客户建档。
    ("partner_name", "partner_id", "expense_partner"),
    # 单据上的「付款账户 / 收款账户」（ql361 只给账户名）→ finance_account。只解析已有档案。
    ("pay_account_name", "pay_account_id", "expense_account"),
    ("pay_account2_name", "pay_account2_id", "expense_account"),
    ("pay_account3_name", "pay_account3_id", "expense_account"),
    ("pay_account4_name", "pay_account4_id", "expense_account"),
    ("warehouse_name", "warehouse_id", "warehouse"),
    ("from_warehouse_name", "from_warehouse_id", "warehouse"),
    ("to_warehouse_name", "to_warehouse_id", "warehouse"),
    ("product_name", "product_id", "product"),
    # 单据上的「人」→ hr_employee（只解析已有档案，见 _ENTITY_CONFIG["employee"]）。
    # 目标表没有对应 id 列时（如 erp_sale_order 只有 creator_name、没有 creator_id），
    # resolve_record_fks 会自然跳过，名字列本身保留 —— 不会报错。
    ("salesman_name", "salesman_id", "employee"),          # 经手人（销售订单）
    ("sales_person_name", "sales_person_id", "employee"),  # 经手人（销售出库 / 收款单）
    ("handler_name", "handler_id", "employee"),            # 经手人（退货 / 换货 / 预收 / 费用…）
    ("purchaser_name", "purchaser_id", "employee"),        # 经手人（采购入库 / 退货 / 付款单）
    ("buyer_name", "buyer_id", "employee"),                # 采购员（采购订单）
    ("auditor_name", "auditor_id", "employee"),            # 审核人
    ("bookkeeper_name", "bookkeeper_id", "employee"),      # 记账人 / 过账人
    ("creator_name", "creator_id", "employee"),            # 开单人
]


async def resolve_record_fks(
    data: Dict[str, Any],
    resolver: NameResolver,
    existing_cols: set[str],
) -> Dict[str, Any]:
    """
    将映射后的数据中的文本名称字段解析为 FK ID

    1. 遍历规则，找到 data 中的名称字段
    2. 如果目标表不存在该文本列，则移除（文本信息已进 ext_info 兜底）
    3. 如果目标表有对应的 FK 列，则解析名称并写入 ID
       解析时会带上该条数据里已有的档案属性（编码/规格/条码/单位/价格…），
       让自动建出来的档案是**可用**的，而不是只有名字的空壳。

    Args:
        data: 映射后的数据字典
        resolver: 名称解析器
        existing_cols: 目标表的列名集合

    Returns:
        解析完成的数据字典
    """
    for name_col, fk_col, entity_type in NAME_FK_RULES:
        name_val = data.get(name_col)
        if not name_val:
            # 名称列在目标表里不存在时也要清掉，避免把未知列带进 INSERT
            if name_col in data and name_col not in existing_cols:
                del data[name_col]
            continue

        # 文本列在目标表中不存在 → 移除
        if name_col not in existing_cols and name_col in data:
            del data[name_col]

        # 目标表有 FK 列 → 解析名称
        if fk_col in existing_cols:
            id_ = await resolver.resolve(entity_type, str(name_val), extra=data)
            if id_:
                data[fk_col] = id_

    return data
