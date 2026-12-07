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
import random
import time
import weakref
from datetime import datetime
from email.utils import parsedate_to_datetime
from typing import Any, Dict, List, Optional, Tuple

import httpx
from loguru import logger

from config import settings
from core import pacing, quota, risk_guard
from core.circuit import CircuitOpenError, get_breaker, host_of
from core.engine_metrics import increment
from core.readonly import assert_readonly_method

from .auth import QLAuthManager, QLAuthError


# ── 重试退避参数 ──
#
# 原先的退避是**线性**的（`1.5 * (attempt + 1)`、`3 * (attempt + 1)`）：前几次等待太短，
# 源站正在抖的时候几乎等于连打；而次数一多又平得离谱，没有\"越等越久\"的收敛压力。
# 现在统一成**指数退避 + 抖动**（见 `backoff_delay`）：
#     delay = min(cap, base * 2**attempt) * (0.5 + random())
#   · base=1s、cap=60s：第 0 次 0.5~1s、第 1 次 1~2s、第 2 次 2~4s…第 5 次起封顶 30~60s；
#   · 乘 `0.5 + random()` 是**抖动**：同一时刻有多个 client/任务在重试时，
#     不抖的话它们会整齐地一起打到源站（惊群），抖动把尖峰摊平。
# 上限 cap 保证\"不能无限等\"：哪怕源站要求等一小时，我们最多等 60s 再决定（见 Retry-After 处理）。
BACKOFF_BASE_SECONDS = 1.0
BACKOFF_CAP_SECONDS = 60.0

#: 需要优先读 `Retry-After` 的状态码（限流 / 暂时不可用）
RETRY_AFTER_STATUS = (429, 503)


def backoff_delay(attempt: int, base: float = BACKOFF_BASE_SECONDS,
                  cap: float = BACKOFF_CAP_SECONDS) -> float:
    """
    指数退避 + 抖动：`min(cap, base * 2**attempt) * (0.5 + random())`。

    Args:
        attempt: 第几次重试（0 起）
        base: 基数秒（默认 1s）
        cap: 单次等待上限秒（默认 60s）

    Returns:
        本次应等待的秒数：指数部分封顶在 `cap`，抖动系数取 `0.5 + random()` ∈ [0.5, 1.5)，
        因此结果落在 `[min(cap, ...)*0.5, cap*1.5)` 之内（封顶后上界是 1.5×cap）。
        **已过指数增长阶段的第 2 次之后（attempt≥6）仍然不会无界**：上界恒为 1.5×cap。

    Examples:
        >>> 0.5 <= backoff_delay(0) <= 1.0
        True
        >>> backoff_delay(99) <= 60.0
        True
    """
    exponent = min(cap, base * (2 ** max(0, int(attempt))))
    return max(0.0, exponent * (0.5 + random.random()))


def parse_retry_after(value: Optional[str]) -> Optional[float]:
    """
    解析 `Retry-After` 响应头，返回秒数；解析不出来返回 None（由调用方回落退避）。

    支持两种格式（RFC 9110）：
      · 秒数：`"120"`；
      · HTTP-date：`"Wed, 21 Oct 2015 07:28:00 GMT"` ⇒ 用 `email.utils.parsedate_to_datetime`
        转成绝对时间后减去当前时间。

    ⚠️ 日期格式的时间**可能是过去**（时钟偏差 / 源站回了个旧头），此时直接返回 0 秒，
       不要返回负数 —— 负的等待时间会让 `asyncio.sleep` 立刻返回，等于没等。
    """
    if value is None:
        return None
    text = str(value).strip()
    if not text:
        return None
    try:
        seconds = float(text)
    except ValueError:
        seconds = None
    if seconds is not None:
        if seconds < 0:
            return 0.0
        return seconds
    try:
        when = parsedate_to_datetime(text)
    except (TypeError, ValueError):
        return None
    if when is None:
        return None
    try:
        now = datetime.now(tz=when.tzinfo) if when.tzinfo else datetime.now()
        delta = (when - now).total_seconds()
    except (TypeError, ValueError, OverflowError):
        return None
    return max(0.0, delta)


def wait_from_response(
    response: Optional[httpx.Response],
    attempt: int,
    cap: float = BACKOFF_CAP_SECONDS,
) -> Tuple[float, str]:
    """
    计算下次重试前的等待时间：429/503 优先 `Retry-After`，否则指数退避。

    Returns:
        `(秒数, 来源说明)` —— 说明只用于日志（"Retry-After" / "指数退避"）。

    等待时长**一律受 cap 约束**：源站说 `Retry-After: 3600` 也不会让我们真的睡一小时，
    最多 cap 秒后再试一次（届时若还 429，会被新一轮重试/熔断再次挡住）。
    """
    if response is not None and int(response.status_code) in RETRY_AFTER_STATUS:
        retry_after = parse_retry_after(response.headers.get("Retry-After"))
        if retry_after is not None:
            return min(cap, max(0.0, retry_after)), "Retry-After"
    return backoff_delay(attempt, cap=cap), "指数退避"


def is_rate_limited(exc: BaseException) -> bool:
    """是不是限流/暂时不可用（429 / 503）—— 这类要读 Retry-After 并继续重试"""
    if isinstance(exc, httpx.HTTPStatusError):
        return int(exc.response.status_code) in RETRY_AFTER_STATUS
    return False


def is_retryable_error(exc: BaseException) -> bool:
    """
    这个异常值不值得重试。

    · 熔断打开（`CircuitOpenError`）**绝不重试** —— 唯一正确的动作是往上抛；
    · 风控停机（`RiskControlError`）**绝不重试** —— 停机期间继续请求就是在给源站风控
      累积证据，重试等于帮着锁自己的账号；正确动作是让整轮同步失败、等人复位；
    · 每日预算耗尽（`DailyBudgetExceeded`）**绝不重试** —— 重试不会凭空多出额度，
      只会把今天的计数继续往前推（`used` 停在 limit+1，但同步会白转一圈）；
    · 每小时预算耗尽（`HourlyBudgetExceeded`）**同样绝不重试** —— 小时窗口不会因为
      重试而提前刷新，重试只是在同一个已满的窗口里继续推计数，正确动作是等下一个整点；
    · 429 / 503 ⇒ 可重试（并且优先按 Retry-After 等）；
    · 其它 5xx、超时、连接类错误 ⇒ 可重试；
    · 业务 4xx（400/403/404/422…）与认证错误 ⇒ **不重试**，重试只会重复同一个错误。
    """
    # 三种情况一一列出（而不是用名字拼 getattr）：任一类型还没落盘时 import 期就报错，
    # 比运行期静默漏判要好排查。
    if isinstance(exc, (
        CircuitOpenError,
        risk_guard.RiskControlError,
        quota.DailyBudgetExceeded,
        quota.HourlyBudgetExceeded,
    )):
        return False
    if isinstance(exc, httpx.HTTPStatusError):
        status = int(exc.response.status_code)
        return status in RETRY_AFTER_STATUS or 500 <= status <= 599
    return isinstance(exc, httpx.TransportError)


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


def _apply_bucket_rate(bucket_key: str, rate: float) -> int:
    """
    把 AIMD 算出的速率套到**同一源站账号**的所有活着的令牌桶上，返回改动的桶数。

    为什么要按 `bucket_key` 过滤而不是无脑全改：一个进程里可能同时登着**多个源站账号**
    （多租户配置各用各的账号）。账号 A 被 429 降速，不能顺手把账号 B 也压慢 ——
    那等于让一个账号的限流惩罚所有租户。`set_global_rate()` 才是"改全部"，两者语义不同。

    ⚠️ 只改进程内**桶**，不写 `_CURRENT_RPS` 速率存档：AIMD 是"临时让路"，
    不是运维给的长期配置；把它写盘会让下次重启从一个被 429 教训过的低速率起步。
    """
    applied = 0
    for limiter in list(_LIVE_LIMITERS):
        if getattr(limiter, "bucket_key", None) != bucket_key:
            continue
        try:
            limiter.set_rate(rate)
            applied += 1
        except Exception as e:                              # noqa: BLE001 - 失败安全
            logger.debug("应用 AIMD 速率失败（忽略）: {}", str(e)[:160])
    return applied


class RateLimiter:
    """
    简单令牌桶速率限制器

    限制每秒最大请求数，防止 API 被封。

    <p>**两层桶**：</p>
    <ul>
      <li><b>跨副本共享桶</b>（`core/quota.py`，按源站账号维度落库）—— 绑定了
          `bucket_key` 之后优先走它。多副本/重启后共享同一份额度，这是本地桶做不到的；</li>
      <li><b>进程内本地桶</b>（下面这段）—— 配额层不可用/等太久时的回落。
          它永远都在，所以配额层整个坏掉也只是"回到改造前的行为"，不会把同步卡死。</li>
    </ul>

    Args:
        max_per_second: 每秒最大请求数
    """

    #: 跨副本桶最多等多久（秒）。等不到就回落本地桶 —— 卡在配额上比降速更糟。
    QUOTA_MAX_WAIT_SECONDS = 30.0
    #: 向配额层刷新"当前生效速率"的最小间隔（秒）：每次请求都查一次库毫无意义
    RATE_REFRESH_INTERVAL = 5.0
    #: 上报"成功"（AIMD 回升）的最小间隔（秒）
    SUCCESS_REPORT_INTERVAL = 10.0

    def __init__(self, max_per_second: float = 5.0):
        self.max_per_second = max_per_second
        self._tokens = max_per_second
        self._last_refill = time.monotonic()
        self._lock = asyncio.Lock()
        #: 该桶对应的**源站账号**键（`ql361|host|<账号哈希>`）；None = 只用本地桶。
        #: 由 `QLAPIClient.call()` 在登录后设置 —— 登录前拿不到 host / username。
        self.bucket_key: str | None = None
        self._last_rate_refresh: float = 0.0
        self._last_success_report: float = 0.0
        _LIVE_LIMITERS.add(self)

    def set_bucket_key(self, bucket_key: str | None) -> None:
        """绑定配额桶键（幂等；同一个桶键重复设置不会有副作用）"""
        self.bucket_key = bucket_key or None

    def set_rate(self, max_per_second: float) -> None:
        """
        运行时改速率（**立即生效**，不用重启）。

        只改上限、不动已积累的令牌数：`acquire` 每次都会读 `self.max_per_second`，
        所以下一个请求就按新速率走；调快时不必等"攒够令牌"，调慢时也不会因为
        手上还有库存而继续猛发（下一次 refill 就被新上限压住了）。
        """
        self.max_per_second = max(0.1, float(max_per_second))

    async def acquire(self) -> None:
        """
        获取一个令牌：**先问跨副本桶，再回落本地桶**。

        <p>为什么跨副本桶的失败一律吞掉：配额层（`core/quota.py`）存在的意义是
        "多副本别各自猛打源站"，它自己坏掉（库不可达、等太久）时正确的动作是**隐身** ——
        退回改造前的本地桶，同步照跑。唯一例外是 `DailyBudgetExceeded`，那个在
        `QLAPIClient.call()` 里单独处理（它不属于这里，且必须上抛）。</p>
        """
        bucket_key = self.bucket_key
        if bucket_key:
            try:
                await quota.acquire(
                    bucket_key,
                    rate=self.max_per_second,
                    capacity=max(1.0, self.max_per_second),
                    max_wait_seconds=self.QUOTA_MAX_WAIT_SECONDS,
                )
                return
            except quota.QuotaUnavailable as e:
                logger.debug("配额桶不可用，回落本地令牌桶: {}", str(e)[:160])
            except Exception as e:                          # noqa: BLE001 - 配额层失败一律降级
                logger.debug("配额扣减异常，回落本地令牌桶: {}", str(e)[:160])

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

    # ── AIMD（自适应速率）：被 429 就降、持续成功就升 ──────────────────
    #
    # 用户口径是"适应人家的节奏"，而不是我们定一个速率死扛到底。三个入口都**失败安全**：
    # 配额层出问题时只 debug，绝不把速率调整的问题变成请求失败。

    async def refresh_effective_rate(self, ceiling: float) -> None:
        """
        从配额层取"当前生效速率"（可能是别的副本被 429 后降下来的），套到本地桶。

        Args:
            ceiling: 速率上限（运维配置值 `get_global_rate()`）—— AIMD 只在该上限之下回调，
                不能让自适应把速率抬到运维设定之上。

        节流 5 秒：每请求查一次库既浪费又给配额表加读压力；5 秒已足够让"别的副本刚降速"
        在一个同步周期内传导过来。
        """
        if not self.bucket_key:
            return
        now = time.monotonic()
        if now - self._last_rate_refresh < self.RATE_REFRESH_INTERVAL:
            return
        self._last_rate_refresh = now
        try:
            eff = await quota.effective_rate(self.bucket_key, ceiling=float(ceiling))
            if eff and eff > 0:
                self.set_rate(eff)
        except Exception as e:                              # noqa: BLE001 - 失败安全
            logger.debug("刷新生效速率失败（沿用当前速率）: {}", str(e)[:160])

    async def note_rate_limited(self, ceiling: float) -> Optional[float]:
        """
        上报一次 429：AIMD 乘性下降，返回降速后的速率（配额层不可用时返回 None）。

        降速要套到**同账号的所有活着的桶**上（`_apply_bucket_rate`）：同一账号可能有
        多个并发 client（每个配置一个），只改自己这个桶等于让其它 client 继续按老速率打。
        """
        if not self.bucket_key:
            return None
        try:
            new_rate = await quota.on_rate_limited(self.bucket_key, ceiling=float(ceiling))
        except Exception as e:                              # noqa: BLE001 - 失败安全
            logger.debug("AIMD 降速失败（沿用当前速率）: {}", str(e)[:160])
            return None
        if new_rate and new_rate > 0:
            applied = _apply_bucket_rate(self.bucket_key, new_rate)
            logger.info("AIMD 降速生效: {:.2f}/s（作用于 {} 个令牌桶）", new_rate, applied)
        return new_rate

    async def note_success(self, ceiling: float) -> None:
        """
        上报一次成功：满足条件时 AIMD 加性回升（距上次 429 已安静够久、且未超上限）。

        节流 10 秒：同步是每秒数个请求的节奏，每次成功都上报毫无意义。
        """
        if not self.bucket_key:
            return
        now = time.monotonic()
        if now - self._last_success_report < self.SUCCESS_REPORT_INTERVAL:
            return
        self._last_success_report = now
        try:
            new_rate = await quota.on_success(self.bucket_key, ceiling=float(ceiling))
        except Exception as e:                              # noqa: BLE001 - 失败安全
            logger.debug("AIMD 回升上报失败（沿用当前速率）: {}", str(e)[:160])
            return
        if new_rate and new_rate > 0:
            _apply_bucket_rate(self.bucket_key, new_rate)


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
            CircuitOpenError: 熔断打开（见 core/circuit.py）—— **不经重试**，直接上抛
            RiskControlError: 风控停机中（见 core/risk_guard.py）—— **不经重试**，需人工复位
            DailyBudgetExceeded: 当日请求预算耗尽（见 core/quota.py）—— **不经重试**
            HourlyBudgetExceeded: 每小时请求预算耗尽（见 core/quota.py）—— **不经重试**，
                等下一个整点窗口即可继续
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

        # 熔断器：维度 = (source_type="ql361", host)。**在重试循环之外**取一次 ——
        # 它是按 (source_type, host) 共享的稳定状态（见 core/circuit.py），
        # 不随这个 client 实例生灭，否则每轮同步重建 client 就把熔断清零了。
        try:
            breaker = get_breaker("ql361", host_of(self.auth.api_base))
        except Exception:                                   # noqa: BLE001
            # 还没登录时 api_base 会抛 QLAuthError —— 那本来就该由 ensure_logged_in 处理；
            # 这里绝不能因为"取不到 host"就把请求挡住，退化成固定 key。
            breaker = get_breaker("ql361", "?")

        last_error: Optional[BaseException] = None

        for attempt in range(3):
            # ── 熔断前置检查：打开期间**一个请求都不发** ──
            # CircuitOpenError 直接往上抛（本函数的调用方 pipeline 也不重试它）：
            # 熔断的意义就是快速失败，任何一层若把它当普通异常退避重试，熔断就等于没做。
            await breaker.before_request()

            # ── 风控闸门：放在 `ensure_logged_in` **之前** ──
            # 顺序刻意如此：登录接口本身也在 WAF 后面，停机期间去登录同样是在加重风控
            # （实测 567 就是登录接口先被拦）。所以风控一 tripped，连登录请求都不能发。
            if risk_guard.enabled():
                await risk_guard.ensure_clear("global")

            # ── 会话（必要时登录）+ 四道闸：账号桶键 → 每日预算 → 节奏 → 小时预算 → 限速 ──
            # 必须在 `ensure_logged_in` 之后：bucket_key 里的 host 与 username 都来自登录结果，
            # 登录前 `auth.api_base` 会直接抛 QLAuthError。
            await self.auth.ensure_logged_in()
            bucket_key = quota.account_bucket_key(
                "ql361", host_of(self.auth.api_base), self.auth.username,
            )
            self.rate_limiter.set_bucket_key(bucket_key)
            # 把"别的副本被 429 后降下来的速率"同步过来（内部 5s 节流，失败安全）
            await self.rate_limiter.refresh_effective_rate(get_global_rate())
            try:
                await quota.consume_daily(
                    bucket_key,
                    limit=int(getattr(settings, "SYNC_DAILY_BUDGET", 0) or 0),
                )
            except quota.QuotaUnavailable:
                # 只有"配额层自己不可用"才放过；DailyBudgetExceeded **必须上抛**
                pass
            # ── 流量整形（`core/pacing.py`）：按 SYNC_TRAFFIC_PROFILE 档位主动"喘口气" ──
            # 放在日预算之后、令牌桶之前：令牌桶管的是"平均速率"，它管的是"别贴着对方打"
            # 的间歇节奏（微突发、连续翻页、详情并发）。内部按档位/开关自行决定是否真的等。
            await pacing.before_request()
            # ── 小时预算（`core/quota.consume_hourly`）：把日额度摊到每小时 ──
            try:
                await quota.consume_hourly(
                    bucket_key,
                    limit=int(getattr(settings, "SYNC_HOURLY_BUDGET", 0) or 0),
                )
            except quota.QuotaUnavailable:
                # 配额层自己不可用时隐身（与日预算同一口径）
                pass
            # HourlyBudgetExceeded **不在这里吞掉**：它是"本小时不该再发请求了"的语义，
            # 由上面的 `except (..., quota.HourlyBudgetExceeded)` 原样上抛（不重试）。
            await self.rate_limiter.acquire()

            increment("sync_engine_requests_total")

            try:
                response = await self.auth.client.post(
                    build_url(),
                    data=body,
                    headers=headers,
                    timeout=self.timeout,
                )

                # ── 风控识别：必须在 `raise_for_status()` 之前 ──
                # 挑战页常常是 200 + HTML、或 403/567 + HTML：先 raise 就只剩一条
                # "HTTP 567"，看不出这是 WAF 拦截，更不会停下来 —— 而继续打就是在给风控
                # 累积证据。429 已被 risk_guard 明确排除（限流有自己的一套）。
                if risk_guard.enabled():
                    ctype = response.headers.get("content-type") or ""
                    ctype_low = ctype.lower()
                    # 只有可能出挑战页的响应才解码正文：正常 JSON（尤其大批量单据）
                    # 为了识别再 `text()` 一次，等于把响应体解码两遍。
                    need_body = (
                        "text/html" in ctype_low
                        or ctype_low.startswith("text/")
                        or response.status_code in (403, 405, 412, 567)
                    )
                    text_body = response.text if need_body else ""
                    hit, reason = risk_guard.classify_http_response(
                        response.status_code, ctype, text_body[:4096],
                    )
                    if hit:
                        increment("sync_engine_risk_trips_total")
                        await risk_guard.trip("global", reason, detail=text_body[:500])
                        raise risk_guard.RiskControlError("global", reason, text_body[:200])

                response.raise_for_status()

                result = response.json()

                # 检查业务错误
                if result.get("type") == "error":
                    msg = result.get("msg", "未知错误")
                    # 风控提示（验证码/账号异常/风控）优先于"需要重新登录"判定：
                    # 这类 msg 里常带"登录"二字，若先走重登分支就会变成"风控中反复重登"，
                    # 正是最伤账号的行为。
                    if risk_guard.enabled():
                        hit, reason = risk_guard.classify_business_error(msg)
                        if hit:
                            increment("sync_engine_risk_trips_total")
                            await risk_guard.trip("global", reason, msg[:500])
                            raise risk_guard.RiskControlError("global", reason, msg[:200])
                    # 某些错误需要重新登录
                    if "登录" in msg or "认证" in msg:
                        logger.warning("认证错误，尝试重新登录: {}", msg)
                        await self.auth.login(force=True)
                        # 退避后再试：同一 ql361 账号被多处以「后登录踢前登录」的方式占用
                        # （本机同时跑同步 daemon 与调试脚本时，双方会反复互踢），
                        # 紧跟着立即重试往往还是失败，白耗掉重试次数。
                        # 认证失败**不计入熔断**（不是"对方挂了"，是我们自己的会话问题），
                        # 这里记为成功只为了让连续失败计数不被认证抖动污染。
                        breaker.record_success()
                        await asyncio.sleep(backoff_delay(attempt))
                        continue
                    # 业务错误（源站明确答复"这个请求不合法"）：不是对方不健康，
                    # 计入熔断只会掩盖真实故障 ⇒ 不上报失败，直接抛给调用方。
                    breaker.record_success()
                    raise QLApiError(f"API 错误 [{method}]: {msg}")

                breaker.record_success()
                logger.debug("API 响应: {} type={}", method, result.get("type"))
                # AIMD 加性回升（内部 10s 节流，失败安全）：持续成功说明对方吃得下
                await self.rate_limiter.note_success(get_global_rate())
                # 流量整形：告诉 pacing "这次成功了"。连续成功可以缩短退让间隔，
                # 连续 429 则会加长 —— 与 AIMD 是两套互补的旋钮（速率 vs 节奏）。
                pacing.on_success()
                return result

            except CircuitOpenError:
                # 理论上到不了这里（before_request 在 try 之外），保险起见原样上抛
                raise

            except (risk_guard.RiskControlError, quota.DailyBudgetExceeded,
                    quota.HourlyBudgetExceeded):
                # 语义异常：**不重试、不计熔断、不上报"请求失败"** ——
                # 它们说的不是"这次请求失败了"，而是"现在根本不该再发请求了"。
                # 重试/计数只会把噪音塞进指标，把真正需要人动手的信号埋掉。
                # 小时预算同理：额度已满，重试只是在同一个小时窗口里继续推计数。
                raise

            except httpx.HTTPStatusError as e:
                status = int(e.response.status_code)
                last_error = e
                increment("sync_engine_requests_failed_total")
                if status == 401:
                    # 会话过期：先重登再一次（认证问题不计熔断）
                    logger.warning("HTTP 401，尝试重新登录")
                    breaker.record_success()
                    await self.auth.login(force=True)
                    continue

                breaker.record_failure(e)

                if status == 429:
                    # 限流：先让 AIMD 降速（同账号所有桶一起降），再按 Retry-After 等。
                    # 顺序不能反 —— 等完重试时用的是新速率，否则等完还按老速率打。
                    increment("sync_engine_rate_limited_total")
                    await self.rate_limiter.note_rate_limited(get_global_rate())
                    # 再通知流量整形层（与 AIMD 互补：AIMD 降"速率"，pacing 拉长"节奏"）。
                    # 必须在 `note_rate_limited` 之后、等待之前 —— 顺序反过来会让本次
                    # 退让用的是旧档位，等于被 429 了还按原节奏排下一次。
                    pacing.on_rate_limited()
                    wait, source = wait_from_response(e.response, attempt)
                    if attempt < 2:
                        logger.warning(
                            "API 限流 429，{}/3 重试：按 {} 等待 {:.1f}s",
                            attempt + 1, source, wait,
                        )
                        await asyncio.sleep(wait)
                        continue
                elif status == 503:
                    wait, source = wait_from_response(e.response, attempt)
                    if attempt < 2:
                        logger.warning(
                            "API 暂时不可用 503，{}/3 重试：按 {} 等待 {:.1f}s",
                            attempt + 1, source, wait,
                        )
                        await asyncio.sleep(wait)
                        continue
                elif 500 <= status <= 599 and attempt < 2:
                    wait = backoff_delay(attempt)
                    logger.warning(
                        "API 服务端错误 {}，{}/3 重试：指数退避等待 {:.1f}s",
                        status, attempt + 1, wait,
                    )
                    await asyncio.sleep(wait)
                    continue
                # 其它 4xx（业务拒绝，如 400/403/404/422）：**不重试**，重试只会重复同一个错
                raise

            except (httpx.TimeoutException, httpx.TransportError) as e:
                # 超时 / 连接类错误（连接被拒、对端复位、读超时）都算"对方不可用"
                last_error = e
                increment("sync_engine_requests_failed_total")
                breaker.record_failure(e)
                if attempt < 2:
                    wait = backoff_delay(attempt)
                    logger.warning(
                        "API 请求失败（{}），{}/3 重试：指数退避等待 {:.1f}s",
                        type(e).__name__, attempt + 1, wait,
                    )
                    await asyncio.sleep(wait)
                    continue
                raise

        # ⚠️ 重试耗尽必须抛错，**不能隐式返回 None**：
        #    调用方（`_fetch_all` / `_fetch_category_level`）拿到 None 会当成「这批没有数据」，
        #    整批被静默丢弃。2026-09-30 实测：BFS 展开往来单位分类树时连撞 3 次
        #    「用户已退出登录」（同一账号在别处登录会被踢），该分支整个消失 ——
        #    客户分类因此少 3 个节点（政府单位/企业单位/部队）、11 个客户挂不上分类，
        #    而日志里只有一行 WARNING，没有任何失败痕迹。
        #
        # 附带 `from last_error`：重试耗尽的真实原因（超时/503/…）必须能顺着异常链查到，
        # 否则只看到"仍未通过认证"会把人往认证问题上带（实际可能是对方 5xx）。
        raise QLAuthError(f"API 调用失败（{method}）：3 次重试后仍未通过认证") from last_error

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
