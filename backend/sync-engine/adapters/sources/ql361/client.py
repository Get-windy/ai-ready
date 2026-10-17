"""
QL361 API 客户端

封装对 22stable.ql361.com 后端 API 的 HTTP 调用。

API 端点: 22stable.ql361.com/v_22stable/api.cc
认证方式: URL 查询参数 &s=xxx&tok=xxx
数据格式: POST __postdata=JSON
"""
from __future__ import annotations

import asyncio
import json
import os
import time
import weakref
from datetime import datetime
from typing import Any, Dict, List, Optional

import httpx
from loguru import logger

from config import settings
from core.readonly import assert_readonly_method

from .auth import QLAuthManager, QLAuthError


# 活着的令牌桶（弱引用）—— 供**运行时动态调速率**用（见 set_global_rate）。
#
# 为什么要有这个注册表：每个配置一个 QLAPIClient / 令牌桶，动态调速率必须把**正在跑的
# 那些**也一起改，否则只有新建的生效、在跑的那个还按老速率走（表现成"调了没反应"）。
# 用弱引用是为了不用手动清理：client 被回收，桶自动从集合里消失。
_LIVE_LIMITERS: "weakref.WeakSet" = weakref.WeakSet()


# ── 引擎级速率：**内存 + 落盘**两份状态 ──
#
# 只改"当前活着的桶"是不够的，这是 2026-10-16 用户实报「速率改了没用、重新加载还是
# 原来的硬编码速率」的根因，两条独立的失效路径：
#
#   ① **每次同步都重建桶**：`orchestrator._sync_tenant` 每跑一轮就 `create_source()`
#      造一个新的 QLAPIClient ⇒ 新令牌桶照 `QL361_MAX_RPS` 的默认值初始化。
#      于是"调快了"只对**当前这一轮**有效，下一轮又回到默认值。
#   ② **引擎是按需起停的**：`main.py` 的 idle_autostop 在同步跑完（空闲 120s）后
#      自行退出，后端下次同步再热启动它 ⇒ 进程内的一切状态清零。
#
# 所以速率必须是**引擎级状态**：内存里的 `_CURRENT_RPS` 让此后新建的每个桶都继承它，
# `<engine>/runtime/rate.json` 让引擎重启后还能接着用。两处都不写，用户改的值就活不过
# 一次同步。
_DEFAULT_RPS = 5.0
_RATE_STATE_FILE = settings.project_root / "runtime" / "rate.json"


def _env_default_rps() -> float:
    """
    没有任何已保存速率时用的**出厂默认值**。

    为什么是 5 —— 先把账算清楚：**每页 100 条单要逐个拉详情**，一页耗时 ≈ 100 / RPS
    ⇒ RPS 直接决定同步总时长（详情数 = 单据数，没法批量）：
        RPS=10 ⇒ 10 秒/页 ⇒ 全量 20 万条 ≈ 5.5 小时
        RPS= 5 ⇒ 20 秒/页 ⇒ 全量 20 万条 ≈ 11 小时
        RPS= 2 ⇒ 50 秒/页 ⇒ 全量 20 万条 ≈ 27 小时（试过，被用户当场否掉）
    用户口径（2026-10-15）：「不要把外链系统搞崩溃了…慢慢来，适应人家的节奏」，
    紧接着又明确「1 秒 2 次太慢了，这要猴年马月」—— 两句一起看，要的是**别贴着对方打**，
    不是**越慢越安全**。5 是这两者之间的平衡点。
    """
    try:
        return float(os.environ.get("QL361_MAX_RPS", str(_DEFAULT_RPS)))
    except ValueError:
        logger.warning("QL361_MAX_RPS 不是数字，回退出厂默认值 {}", _DEFAULT_RPS)
        return _DEFAULT_RPS


def _load_rate_state() -> float:
    """读回上次保存的速率；没有（或读坏了）就用 env / 出厂默认值"""
    try:
        saved = float(json.loads(_RATE_STATE_FILE.read_text(encoding="utf-8"))["rps"])
        if saved > 0:
            return saved
        logger.warning("速率存档 {} 里的值非法（{}），忽略", _RATE_STATE_FILE, saved)
    except FileNotFoundError:
        pass                      # 首次运行没有存档，正常
    except Exception as e:                              # noqa: BLE001
        logger.warning("速率存档 {} 读取失败，回退默认值: {}", _RATE_STATE_FILE, e)
    return _env_default_rps()


def _save_rate_state(max_per_second: float) -> None:
    """
    把速率写盘。**写失败不影响本次运行**（内存里已经改了），只是下次重启会回落，
    所以只告警、不抛。
    """
    try:
        _RATE_STATE_FILE.parent.mkdir(parents=True, exist_ok=True)
        _RATE_STATE_FILE.write_text(
            json.dumps({"rps": max_per_second}, ensure_ascii=False),
            encoding="utf-8",
        )
    except Exception as e:                              # noqa: BLE001
        logger.warning("速率存档写失败（本次运行仍然按新速率走）: {}", e)


# 引擎当前速率。**新建的令牌桶一律按它初始化** —— 见 QLAPIClient.__init__。
_CURRENT_RPS: float = _load_rate_state()


def get_global_rate() -> float:
    """当前对外请求速率（请求/秒）—— 供页面回读，见 api_server.get_rate"""
    return _CURRENT_RPS


def live_limiter_count() -> int:
    """当前活着的令牌桶数（= 正在跑的同步数），用于告诉用户"改动作用到了几个桶" """
    return len(_LIVE_LIMITERS)


def set_global_rate(max_per_second: float) -> int:
    """
    改速率：**存档 + 改所有活着的桶**，返回改动了几个桶。

    用户口径（2026-10-15）：「可以动态么！」—— 调速的反馈只能来自跑的过程中
    （对方吃力了就慢一点、嫌久就快一点），要求重启引擎才生效等于逼人中断同步。

    返回 0 是**正常**情况（当前没有正在跑的同步），不是失败：速率已存档，
    下一个新建的桶就按它走。原先这里返回 0 等于"静默什么都没发生"
    （2026-10-15 20:06 那次调 10 就命中了：`作用于 0 个令牌桶`，用户自然以为没用）。
    """
    global _CURRENT_RPS
    rps = max(0.1, float(max_per_second))
    _CURRENT_RPS = rps
    _save_rate_state(rps)
    applied = 0
    for limiter in list(_LIVE_LIMITERS):
        limiter.set_rate(rps)
        applied += 1
    return applied


class RateLimiter:
    """
    简单令牌桶速率限制器

    限制每秒最大请求数，防止 API 被封。

    Args:
        max_per_second: 每秒最大请求数
    """

    def __init__(self, max_per_second: float = 5.0):
        self.max_per_second = max_per_second
        self._tokens = max_per_second
        self._last_refill = time.monotonic()
        self._lock = asyncio.Lock()
        _LIVE_LIMITERS.add(self)

    def set_rate(self, max_per_second: float) -> None:
        """
        运行时改速率（**立即生效**，不用重启）。

        只改上限、不动已积累的令牌数：`acquire` 每次都会读 `self.max_per_second`，
        所以下一个请求就按新速率走；调快时不必等"攒够令牌"，调慢时也不会因为
        手上还有库存而继续猛发（下一次 refill 就被新上限压住了）。
        """
        self.max_per_second = max(0.1, float(max_per_second))

    async def acquire(self) -> None:
        """获取一个令牌，如不足则等待"""
        async with self._lock:
            now = time.monotonic()
            elapsed = now - self._last_refill
            self._tokens = min(
                self.max_per_second,
                self._tokens + elapsed * self.max_per_second,
            )
            self._last_refill = now

            if self._tokens < 1:
                wait = (1 - self._tokens) / self.max_per_second
                await asyncio.sleep(wait)
                self._tokens = 0
                self._last_refill = time.monotonic()
            else:
                self._tokens -= 1


class QLAPIClient:
    """
    QL361 API 客户端

    封装对 ql361.com 的所有 API 调用。
    自动处理认证、请求频率、重试。

    Args:
        auth: 认证管理器
        max_requests_per_second: API 请求频率限制
        request_timeout: 单次请求超时秒数

    Examples:
        >>> client = QLAPIClient(ql_auth)
        >>> data = await client.get_bill_list(601, page=0, page_size=100)
    """

    def __init__(
        self,
        auth: QLAuthManager,
        max_requests_per_second: float = 0.0,
        request_timeout: float = 60.0,
    ):
        self.auth = auth
        # 请求频率上限（令牌桶，全局生效 —— 并发再高也绕不过它）。
        # 默认值原先**硬编码 2.0**，而调用方从不传参 ⇒ 实际就是"每秒 2 个请求"，
        # 20.9 万条会计凭证要 29 小时，用户以为同步卡死了。
        # 现在缺省跟随**引擎当前速率**（`get_global_rate()`：存档值 / env / 出厂默认 5），
        # 而不是每次重建都回落到 env —— 详见 _CURRENT_RPS 上方那段。显式传参仍然优先。
        if max_requests_per_second and max_requests_per_second > 0:
            rps = max_requests_per_second
        else:
            rps = get_global_rate()
        self.max_requests_per_second = rps
        self.rate_limiter = RateLimiter(max_per_second=rps)
        self.timeout = request_timeout

    async def call(
        self,
        method: str,
        postdata: Optional[Dict[str, Any]] = None,
    ) -> Any:
        """
        调用 QL361 API

        Args:
            method: API 方法名
            postdata: POST 数据（将被 JSON 序列化后放入 __postdata 字段）

        Returns:
            API 返回数据（完整响应体）

        Raises:
            QLAuthError: 认证相关错误
            ReadOnlyViolation: 试图调用写接口（单向只读护栏，见 core/readonly.py）
            httpx.HTTPError: HTTP 请求错误
        """
        # 单向只读护栏：只允许「外部平台 → 本系统」，绝不写回外部平台
        assert_readonly_method(method)

        await self.auth.ensure_logged_in()
        await self.rate_limiter.acquire()

        def build_url() -> str:
            """
            拼 URL：方法 + 固定参数 + **当前**认证参数（tok/sign）。

            ⚠️ 必须在**每次尝试之前**重新拼，不能像原先那样在重试循环之外拼一次。
            原因：认证参数是会话级的，ql361 同一账号「后登录踢前登录」——
            一旦会话被判失效，第 164 行会 `login(force=True)` 换一套新的 tok/sign，
            但重试用的仍是**旧 tok 的 URL** ⇒ 必然再次"用户已退出登录" ⇒ 再登录 ⇒ …
            成了永远收敛不了的重登循环（2026-09-30 实测：补明细时同一秒刷十几条
            "认证错误/开始登录/登录成功"，数据一条没同步进去）。
            """
            url = self.auth.get_api_url(method)
            auth_params = self.auth.get_request_params()
            if auth_params:
                url += "&" + "&".join(f"{k}={v}" for k, v in auth_params.items())
            return url

        headers = {
            "Referer": f"{self.auth.api_base}/",
            "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
            "X-Requested-With": "XMLHttpRequest",
        }

        # POST 数据包装为 __postdata
        body = {
            "__postdata": json.dumps(postdata or {}, ensure_ascii=False),
        }

        logger.debug("API 请求: {} postdata={}", method, _summarize_params(postdata))

        for attempt in range(3):
            try:
                response = await self.auth.client.post(
                    build_url(),
                    data=body,
                    headers=headers,
                    timeout=self.timeout,
                )
                response.raise_for_status()

                result = response.json()

                # 检查业务错误
                if result.get("type") == "error":
                    msg = result.get("msg", "未知错误")
                    # 某些错误需要重新登录
                    if "登录" in msg or "认证" in msg:
                        logger.warning("认证错误，尝试重新登录: {}", msg)
                        await self.auth.login(force=True)
                        # 退避后再试：同一 ql361 账号被多处以「后登录踢前登录」的方式占用
                        # （本机同时跑同步 daemon 与调试脚本时，双方会反复互踢），
                        # 紧跟着立即重试往往还是失败，白耗掉重试次数。
                        await asyncio.sleep(1.5 * (attempt + 1))
                        continue
                    raise QLApiError(f"API 错误 [{method}]: {msg}")

                logger.debug("API 响应: {} type={}", method, result.get("type"))
                return result

            except httpx.HTTPStatusError as e:
                if e.response.status_code == 401:
                    logger.warning("HTTP 401，尝试重新登录")
                    await self.auth.login(force=True)
                    continue
                raise

            except httpx.TimeoutException:
                if attempt < 2:
                    wait = (attempt + 1) * 3
                    logger.warning("API 超时，{}/3 重试 ({}s)", attempt + 1, wait)
                    await asyncio.sleep(wait)
                    continue
                raise

        # ⚠️ 重试耗尽必须抛错，**不能隐式返回 None**：
        #    调用方（`_fetch_all` / `_fetch_category_level`）拿到 None 会当成「这批没有数据」，
        #    整批被静默丢弃。2026-09-30 实测：BFS 展开往来单位分类树时连撞 3 次
        #    「用户已退出登录」（同一账号在别处登录会被踢），该分支整个消失 ——
        #    客户分类因此少 3 个节点（政府单位/企业单位/部队）、11 个客户挂不上分类，
        #    而日志里只有一行 WARNING，没有任何失败痕迹。
        raise QLAuthError(f"API 调用失败（{method}）：3 次重试后仍未通过认证")

    async def get_bill_list(
        self,
        billtype: int,
        page: int = 0,
        page_size: int = 100,
        begindate: Optional[datetime] = None,
        enddate: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        获取单据列表（替代旧的 get_data_list）

        Args:
            billtype: 单据类型代码（如 601）
            page: 页码（0-based）
            page_size: 每页条数
            begindate: 开始时间（增量同步）
            enddate: 结束时间（增量同步）

        Returns:
            {
                "records": [...],    # 数据行
                "total": N,          # 总记录数
                "has_more": bool     # 是否有更多数据
            }
        """
        conditionparam: Dict[str, Any] = {
            "billtype": billtype,
        }

        if begindate:
            conditionparam["begindate"] = begindate.strftime("%Y-%m-%d %H:%M:%S")
        if enddate:
            conditionparam["enddate"] = enddate.strftime("%Y-%m-%d %H:%M:%S")

        postdata = {
            "reportparam": {
                "pagerow": page_size,
                "pagenumber": page,
            },
            "conditionparam": conditionparam,
        }

        result = await self.call(
            "cc.erp.bll.bill.billbllmanager.getdatalist",
            postdata,
        )

        data = result.get("data", {})
        datasource = data.get("datasource", []) or []
        rowcount = int(data.get("rowcount", 0) or 0)

        return {
            "records": datasource,
            "total": rowcount,
            "has_more": (page + 1) * page_size < rowcount,
        }

    async def get_bill_detail(
        self,
        bill_type: int,
        bill_id: int,
    ) -> Optional[Dict[str, Any]]:
        """
        获取单个单据详情

        Args:
            bill_type: 单据类型代码（如 601）
            bill_id: 单据 ID

        Returns:
            单据详情数据，None 表示未找到
        """
        postdata = {
            "billtype": bill_type,
            "billid": bill_id,
        }

        result = await self.call(
            "cc.erp.bll.bill.billbllmanager.getfulldata",
            postdata,
        )

        data = result.get("data")
        if not data:
            return None

        # 解包：header + body0.datasource
        return {
            "header": data.get("header"),
            "body": data.get("body0", {}).get("datasource", []),
            "billtype": data.get("billtype"),
        }

    async def get_bill_subtypes(self) -> List[Dict[str, Any]]:
        """
        获取所有单据子类型列表（用于发现可用单据类型）

        Returns:
            单据子类型列表
        """
        result = await self.call(
            "cc.erp.bll.bas.basebillsubtype.getlist",
        )
        if isinstance(result, dict):
            data = result.get("data", {})
            return data.get("datasource", data.get("rows", []))
        if isinstance(result, list):
            return result
        return []

    async def get_login_status(self) -> Dict[str, Any]:
        """
        获取登录状态信息（含菜单树、用户信息等）
        """
        result = await self.call(
            "CC.ERP.BLL.API.MessageServer.GetLoginStatusForDesktop",
        )
        return result.get("data", {})


class QLApiError(Exception):
    """QL361 API 业务错误"""


def _summarize_params(params: Optional[Dict[str, Any]]) -> str:
    """精简显示参数（避免日志过长）"""
    if not params:
        return "{}"
    keys = list(params.keys())
    return f"{{{', '.join(keys[:5])}}}"
