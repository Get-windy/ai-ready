"""
QL361 数据源适配器

实现 SourceAdapter 接口，用于从来肯云商（ql361.com）同步数据。

支持的同步流程:
1. 登录认证（新版 JSON 登录 + 子域名认证）
2. 分页拉取单据数据（全量/增量），使用 billbllmanager.getdatalist
3. 按需获取单据详情

API 端点: 22stable.ql361.com/v_22stable/api.cc
"""
from __future__ import annotations

from datetime import datetime
from typing import Any, Dict, List, Optional

from loguru import logger

from core.source import SourceAdapter

from .auth import QLAuthManager, QLAuthError
from .client import QLAPIClient


# 已知的单据类型映射
KNOWN_BILL_TYPES: Dict[str, str] = {
    "601": "销售出库单",
    "604": "销售订单",
    "504": "采购订单",
    "801": "收款单",
}

# billtype 代码与中文名的双向映射
BILL_TYPE_CODES: Dict[int, str] = {
    601: "销售出库单",
    604: "销售订单",
    504: "采购订单",
    801: "收款单",
}

# 少数单据类型的列表**必须**走报表接口，否则拿到的只是子集。
#
# 背景（2026-10-15 实测，用户报障「销售订单只有 51 条」）：
# `billbllmanager.getdatalist` 传 `billtype=604` 只返回 **51** 条，而同一天同一时段
# 界面上是 **3511** 条、全量 **16426** 条。原因是——
# **微信商城下的销售订单（16375 条）不在 ERP 单据主表里**，那个接口查的是主表
# ⇒ 商城单一张都拿不到（我们那 51 条的 `fromsys` 全是 0 = 自建）。
# 报表接口是 UNION 口径，两边都能看到：
#     sale_order_track_all  = 16426（商城 16375 + 自建 51）
#     sale_order_track_mall = 16375（商城）
#
# 值 = 报表接口的 `pageid`**服务端预定义的 SQL 键名**，猜不出来、只能实测确定：
#   · 名字对但 SQL 没配 ⇒ 报「SQL语句不存在:erp.xxx」
#   · 名字根本不存在   ⇒ 报「报表名称」错误
#
# ⚠️ 其他单据类型**暂不改**：`buy_order_track`（采购订单）与 `billbllmanager` 的
# 504 结果一致（都是 10 条），说明这个坑目前只出在销售订单上。日后哪个类型再发现
# 同样的量级异常，照这里的格式加一行即可。
REPORT_PAGEID_BY_BILLTYPE: Dict[str, str] = {
    "604": "sale_order_track_all",
}


class QL361SourceAdapter(SourceAdapter):
    """
    来肯云商数据源适配器

    Args:
        username: 登录账号
        password: 登录密码
        base_url: 主站地址
        bill_types: 要同步的单据类型列表（如 ["601", "604"]），默认全部

    Examples:
        >>> source = QL361SourceAdapter("user", "pass")
        >>> await source.authenticate()
        >>> types = source.get_supported_bill_types()
        >>> page = await source.fetch_page("601", page=0)
    """

    def __init__(
        self,
        username: str,
        password: str,
        base_url: str = "https://www.ql361.com",
        bill_types: Optional[List[str]] = None,
    ):
        self._username = username
        self._password = password
        self._base_url = base_url
        # 是否**显式**给过清单。区分这一点很关键：没给过时「支持清单」应当是注册表全量，
        # 而不是下面这份 4 条的兜底常量（见 get_supported_bill_types 的注释）。
        self._bill_types_explicit = bool(bill_types)
        self._bill_types = bill_types or list(KNOWN_BILL_TYPES.keys())

        self._auth: Optional[QLAuthManager] = None
        self._client: Optional[QLAPIClient] = None
        self._authenticated = False

    @property
    def name(self) -> str:
        return "ql361"

    @property
    def _auth_manager(self) -> QLAuthManager:
        if self._auth is None:
            self._auth = QLAuthManager(
                username=self._username,
                password=self._password,
                base_url=self._base_url,
            )
        return self._auth

    @property
    def client(self) -> QLAPIClient:
        """对外暴露的 QLAPIClient（**公开**属性）。

        ⚠️ 名字必须与调用方一致：核对总数（api_server 的 verify_counts）按 `client` 取，
        而这里原先只有私有的 `_api_client` ⇒ `getattr(source, "client", None)` 恒为 None
        ⇒ 任何单据点「核对总数」都报「该数据源适配器不支持核对（没有 client）」
        （2026-10-16 用户实报，采购订单 504）。统一成一个公开名字，别再拆成两个。
        """
        if self._client is None:
            self._client = QLAPIClient(self._auth_manager)
        return self._client

    async def authenticate(self) -> None:
        """登录 ql361.com"""
        logger.info("QL361 数据源认证中...")
        await self._auth_manager.login()
        self._authenticated = True
        logger.info("QL361 认证成功，子域名: {}", self._auth_manager.subdomain)

    async def fetch_page(
        self,
        bill_type: str,
        page: int = 0,
        page_size: int = 100,
        last_sync: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        从 ql361 拉取一页数据

        使用 billbllmanager.getdatalist 查询。

        Args:
            bill_type: 单据类型代码（如 "601"）
            page: 页码（0-based）
            page_size: 每页条数
            last_sync: 增量同步的截止时间

        Returns:
            {"records": [...], "total": N, "has_more": bool}
        """
        if not self._authenticated:
            await self.authenticate()

        # 增量窗口**回看重叠**：水位取的是“上次开始时间”，而一次同步可能跑很久；
        # 源端时间戳又有秒级/时区误差。回看一段（默认 15 分钟）宁可重复拉，
        # 也不能漏 —— 写入是幂等 upsert，重复数据的代价远小于丢数。
        if last_sync is not None:
            try:
                from datetime import timedelta
                from config import settings
                overlap = max(0, int(getattr(settings, "SYNC_WATERMARK_OVERLAP_MIN", 15)))
                if overlap:
                    last_sync = last_sync - timedelta(minutes=overlap)
            except Exception:                       # noqa: BLE001
                pass

        # 少数类型必须走**报表接口**才拿得到全量（见 REPORT_PAGEID_BY_BILLTYPE）
        report_pageid = REPORT_PAGEID_BY_BILLTYPE.get(str(bill_type))
        if report_pageid:
            return await self._fetch_report_page(report_pageid, page, page_size, last_sync)

        try:
            billtype_code = int(bill_type)
        except ValueError:
            logger.warning("无效的单据类型代码: {}", bill_type)
            return {"records": [], "total": 0, "has_more": False}

        # 增量同步：添加时间筛选
        begindate = last_sync if last_sync else None
        enddate = datetime.now() if last_sync else None

        logger.debug(
            "拉取数据: billtype={}, page={}, page_size={}, last_sync={}",
            bill_type, page, page_size, last_sync,
        )

        result = await self.client.get_bill_list(
            billtype=billtype_code,
            page=page,
            page_size=page_size,
            begindate=begindate,
            enddate=enddate,
        )

        return result

    async def _fetch_report_page(
        self,
        pageid: str,
        page: int,
        page_size: int,
        last_sync: Optional[datetime],
    ) -> Dict[str, Any]:
        """
        用**报表接口**拉一页（见 `REPORT_PAGEID_BY_BILLTYPE` 的说明）。

        与 `billbllmanager.getdatalist` 的差别只有入参：这里传 `conditionparam.pageid`
        （报表名）而不是 `billtype`。返回体结构一样（`data.datasource` + `data.rowcount`），
        所以这里拼成与 `get_bill_list` **完全相同**的 `{"records","total","has_more"}`，
        上游管道（分页、断点续传、字段映射）完全无感。
        """
        condition: Dict[str, Any] = {"pageid": pageid}
        if last_sync:
            # 增量：报表接口同样认 begindate/enddate
            #（实测 `sale_order_track_all` 带 2026-01-01~2026-10-15 得 3511 条）
            condition["begindate"] = last_sync.strftime("%Y-%m-%d %H:%M:%S")
            condition["enddate"] = datetime.now().strftime("%Y-%m-%d %H:%M:%S")

        result = await self.client.call(
            "cc.erp.bll.report.reportmanager.getdatalist",
            {
                "reportparam": {"pagerow": page_size, "pagenumber": page},
                "conditionparam": condition,
            },
        )
        data = result.get("data", {}) or {}
        records = [self._normalize_report_row(r) for r in (data.get("datasource") or [])]
        rowcount = int(data.get("rowcount") or 0)
        logger.debug("报表 {} 第 {} 页：{} 行 / 共 {}", pageid, page, len(records), rowcount)
        return {
            "records": records,
            "total": rowcount,
            "has_more": (page + 1) * page_size < rowcount,
        }

    @staticmethod
    def _normalize_report_row(record: Dict[str, Any]) -> Dict[str, Any]:
        """
        把报表行的字段补齐成"列表接口那一套"（两套接口的字段并不完全一致）。

        实测 `sale_order_track_all` 有 183 个字段、列表接口 97 个，**报表缺 37 个**。
        其中详情 header（434 字段）能补回 14 个，剩下 23 个两边都没有 —— 最要紧的是
        `qty`（单据总数量），它对着映射规则 `("qty", ["total_quantity"])`，
        缺了会让 `erp_sale_order.total_quantity` 整列为空。

        报表里同义的是 **`saleqty`（销售数量）**，这里别名补一份。
        其余 22 个（`paymoney`/`premoney`/`ifred`/`cancopy` 等金额与标记细分）**暂不补**：
        补它们得逐个核语义，而"漏掉 16375 条微信商城订单"这个问题的严重性远高于此。
        真需要时，照这里的写法逐个 `record["新名"] = record["源名"]` 即可。
        """
        if "qty" not in record and "saleqty" in record:
            record["qty"] = record["saleqty"]
        return record

    def get_supported_bill_types(self) -> Dict[str, str]:
        """
        返回本适配器支持的单据类型（**以注册表为单一真源**）。

        ⚠️ 原先这里只认本文件硬编码的 `KNOWN_BILL_TYPES`（4 种），而 Java 侧与前端
        能选到注册表里的全部 19 种 —— 两边清单不一致的后果是
        **「配置里勾了 18 种，实际只同步 4 种」，且不报任何错**
        （2026-09-28 实测：配置 [604,605,504]，605 被静默跳过，日志里连一行提示都没有）。

        改为：优先用注册表声明的清单，注册表取不到才退回本文件的兜底常量。

        ⚠️ 2026-09-30 补第二处：**没显式给过清单时**（`bill_types=None`，例如 `main.py --mode once`、
        以及「测试连接」路径）应当返回**注册表全量**，而不是上面那份 4 条的兜底常量。
        原实现把 `bill_types or list(KNOWN_BILL_TYPES.keys())` 的结果当"支持清单"，
        于是 once 模式下面 `--bill-types 707` 会被判为"不被数据源支持"直接跳过 ——
        与它自己注释里要消灭的「配置勾了 18 种只同步 4 种」是同一个坑的另一半。
        """
        from adapters.sources import SOURCE_REGISTRY

        spec = SOURCE_REGISTRY.get(self.name)
        catalogue = spec.bill_types if (spec and spec.bill_types) else KNOWN_BILL_TYPES

        if not self._bill_types_explicit:
            return dict(catalogue)

        result: Dict[str, str] = {}
        for bt in self._bill_types:
            if bt in catalogue:
                result[bt] = catalogue[bt]
            else:
                logger.warning("单据类型 {} 不在 {} 的支持清单里，将被跳过（配置与本适配器不一致？）",
                               bt, self.name)
        return result

    async def get_bill_detail(
        self,
        bill_type: str,
        bill_id: str,
    ) -> Optional[Dict[str, Any]]:
        """获取单个单据详情"""
        if not self._authenticated:
            await self.authenticate()

        try:
            bt = int(bill_type)
            bid = int(bill_id)
        except ValueError:
            logger.warning("无效的参数: bill_type={}, bill_id={}", bill_type, bill_id)
            return None

        return await self.client.get_bill_detail(bt, bid)

    async def close(self) -> None:
        """释放资源"""
        if self._client:
            self._client = None
        if self._auth:
            await self._auth.close()
            self._auth = None
        self._authenticated = False
