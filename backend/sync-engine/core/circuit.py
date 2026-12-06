"""
按 `(source_type, host)` 维度的熔断器

为什么要它：重试能扛住"偶发抖动"，但扛不住"对方整体挂了" —— 源站持续 5xx / 超时时，
每次重试都是白白打过去一次请求，指数退避只是把"打"的节奏放慢，请求本身一点没少。
对方恢复得越慢，我们越应该**停止发请求**，而不是继续排着队等。这就是熔断器：

    closed ──连续失败 N 次──▶ open ──冷却 5 分钟──▶ half_open
      ▲                                                 │
      └──────────── 探测成功（关闭）◀───────────────────┤
                        open ◀───────── 探测失败（重开）

状态语义（与业界一致，这里刻意从简）：

- **closed**：正常放行。只有"连续失败"计数，成功一次就清零 —— 偶发失败不该攒着，
  否则一天的零星抖动加起来也能把熔断打开（那就成了"限流"而不是"熔断"）。
- **open**：一个请求都不发，直接抛 `CircuitOpenError`（带剩余秒数），调用方据此
  快速失败、把这一轮同步收口为 failed（落死信 / 统计口径都不变，见 pipeline）。
- **half_open**：冷却到点后进入，**只放一个**探测请求过去（并发下的其余请求仍然
  按 open 拒绝）。探测成功即 closed 并清零；探测失败立刻重开（重新计 5 分钟）。

哪些失败才算"对方挂了"：5xx、超时、连接类错误（判定见 `_default_is_failure`）。
业务 4xx、认证失败、我们自己代码的 ValueError 都**不**计入 —— 那不是对方不健康，
把熔断打开只会掩盖真实故障。

并发模型：一个事件循环内使用，`check-and-set` 之间没有 `await`（单线程事件循环不会
在中间切走），因此不加锁。真要跨线程用，给它套一把 `threading.Lock` 即可。

⚠️ 进程内状态：熔断状态在内存里，进程重启即清空（与 pause 注册表同口径）。
   跨副本不共享 —— 多副本各自的熔断互不影响，这是可接受的（最坏情况是多打几个请求）。
"""
from __future__ import annotations

import time
from typing import Any, Callable, Dict, Optional, Tuple

import httpx
from loguru import logger


# ── 默认参数（按任务口径固定，调用方可覆盖）──

#: 连续失败多少次判定"对方挂了"
FAILURE_THRESHOLD = 5

#: 打开后冷却多久再放探测请求（秒）：5 分钟
OPEN_SECONDS = 300.0


class CircuitOpenError(Exception):
    """
    熔断打开期间拒绝请求。

    属性 `remaining_seconds` = 距下次允许探测还有多久（half_open 时恒为 0）。
    调用方应当**直接向上抛**，不要重试、不要吞掉 —— 熔断的意义就是快速失败。
    """

    def __init__(self, key: str, remaining_seconds: float, last_error: Optional[str] = None):
        self.key = key
        self.remaining_seconds = max(0.0, float(remaining_seconds))
        self.last_error = last_error
        msg = f"熔断打开 [{key}]：还需等待 {self.remaining_seconds:.0f}s 才会放探测请求"
        if last_error:
            msg += f"（最近错误: {last_error[:160]}）"
        super().__init__(msg)


def _default_is_failure(exc: BaseException) -> bool:
    """
    判断一个异常是否属于"对方不健康"。

    计入：HTTP 5xx、超时、连接错误（httpx 的 ConnectError/ReadError 等传输层异常）。
    不计入：其它 HTTP 状态码（业务 4xx、401 认证问题）、以及所有非 HTTP 异常。
    """
    if isinstance(exc, httpx.HTTPStatusError):
        return 500 <= int(exc.response.status_code) <= 599
    # TimeoutException 是 TransportError 的子类，ConnectError/ReadError 同理，
    # 统一按传输层错误处理（连接被拒、对端复位、读超时都是"对方不可用"）
    return isinstance(exc, httpx.TransportError)


class CircuitBreaker:
    """
    单个 `(source_type, host)` 的熔断器。

    Args:
        source_type: 数据源类型（如 "ql361"），与 host 一起构成熔断维度
        host: 目标主机（不带端口之外的路径），如 "sub.ql361.com"
        failure_threshold: 连续失败阈值（默认 5）
        open_seconds: 打开后的冷却时长（默认 300s = 5 分钟）
        is_failure: 判定"该计入失败"的谓词（默认见 `_default_is_failure`）
        clock: 取当前时间（单调秒）；测试可注入

    Examples:
        >>> cb = CircuitBreaker("ql361", "sub.ql361.com")
        >>> await cb.before_request()
        >>> try:
        ...     ...
        ... except Exception as e:
        ...     cb.record_failure(e)
        ...     raise
        ... else:
        ...     cb.record_success()
    """

    def __init__(
        self,
        source_type: str,
        host: str,
        *,
        failure_threshold: int = FAILURE_THRESHOLD,
        open_seconds: float = OPEN_SECONDS,
        is_failure: Optional[Callable[[BaseException], bool]] = None,
        clock: Optional[Callable[[], float]] = None,
    ):
        self.source_type = source_type or "?"
        self.host = host or "?"
        self.key = f"{self.source_type}@{self.host}"
        self.failure_threshold = max(1, int(failure_threshold))
        self.open_seconds = max(1.0, float(open_seconds))
        self._is_failure = is_failure or _default_is_failure
        self._clock = clock or time.monotonic

        self._state = "closed"          # closed | open | half_open
        self._failures = 0
        self._opened_until: Optional[float] = None
        self._last_error: Optional[str] = None
        # half_open 期间唯一那个探测请求是否已经发出（发出后其余请求一律拒绝）
        self._probe_in_flight = False

    # ── 对外：请求前置检查 ──

    async def before_request(self) -> None:
        """
        请求前调用。

        - closed：直接放行；
        - open 且未到点：抛 `CircuitOpenError`（带剩余秒数）；
        - open 但已到点：切 half_open，**本请求**成为唯一的探测请求；
        - half_open 且已有探测在飞：抛 `CircuitOpenError`（remaining=0）。

        Raises:
            CircuitOpenError: 当前不允许发请求
        """
        now = self._clock()

        if self._state == "open":
            remaining = (self._opened_until or now) - now
            if remaining > 0:
                logger.warning(
                    "熔断打开 [{}]：剩余 {:.0f}s，本次请求直接拒绝（不发往源站）",
                    self.key, remaining,
                )
                raise CircuitOpenError(self.key, remaining, self._last_error)
            # 冷却到点 ⇒ 半开，放行这一个探测请求
            self._state = "half_open"
            self._probe_in_flight = True
            logger.info("熔断半开 [{}]：放行 1 个探测请求", self.key)
            return

        if self._state == "half_open":
            if self._probe_in_flight:
                logger.warning("熔断半开 [{}]：探测请求仍在飞，拒绝并发请求", self.key)
                raise CircuitOpenError(self.key, 0.0, self._last_error)
            self._probe_in_flight = True
            return

        # closed
        self._probe_in_flight = False

    # ── 对外：结果上报 ──

    def record_success(self) -> None:
        """
        请求成功。

        closed 下清零失败计数（"连续"语义）；half_open 下探测成功即关闭熔断；
        open 下迟到的成功（并发旧请求）不改状态。
        """
        if self._state == "half_open":
            logger.info("熔断关闭 [{}]：探测请求成功，恢复正常放行", self.key)
            self._reset("closed")
            return
        if self._state == "closed":
            self._failures = 0

    def record_failure(self, exc: Optional[BaseException] = None) -> None:
        """
        请求失败。只有 `is_failure(exc)` 为真的失败才计入（5xx / 超时 / 连接错误）。

        - half_open 下失败 ⇒ **立刻重开**（重新计满 5 分钟）；
        - closed 下累计，达到阈值 ⇒ 打开。
        """
        if exc is None:
            # 调用方明确说"这是一次失败"：按计入处理
            counted = True
        else:
            try:
                counted = bool(self._is_failure(exc))
            except Exception:                                  # noqa: BLE001
                counted = False
        if not counted:
            return

        self._last_error = str(exc) if exc is not None else self._last_error

        if self._state == "half_open":
            logger.warning(
                "熔断重新打开 [{}]：探测请求失败，再冷却 {:.0f}s: {}",
                self.key, self.open_seconds, self._last_error,
            )
            self._open()
            return

        if self._state == "open":
            # 已打开期间的失败（并发旧请求迟到）不重复计数
            return

        self._failures += 1
        if self._failures >= self.failure_threshold:
            logger.error(
                "熔断打开 [{}]：连续失败 {} 次（阈值 {}），冷却 {:.0f}s 不再发请求。最近错误: {}",
                self.key, self._failures, self.failure_threshold,
                self.open_seconds, (self._last_error or "")[:200],
            )
            self._open()

    # ── 对外：状态快照 ──

    def snapshot(self) -> Dict[str, Any]:
        """
        当前状态快照，供上层（如 api_server 的健康接口）展示。

        Returns:
            {"state": str, "failures": int, "openedUntil": float|None,
             "lastError": str|None, ...}
            `openedUntil` 是**单调时钟**读数（不是墙钟时间戳），
            另附 `remainingSeconds` 给人看"还要等多久"。
        """
        now = self._clock()
        remaining = 0.0
        if self._state == "open" and self._opened_until is not None:
            remaining = max(0.0, self._opened_until - now)
        elif self._state == "half_open":
            remaining = 0.0
        return {
            "key": self.key,
            "sourceType": self.source_type,
            "host": self.host,
            "state": self._state,
            "failures": self._failures,
            "failureThreshold": self.failure_threshold,
            "openedUntil": self._opened_until,
            "openSeconds": self.open_seconds,
            "remainingSeconds": round(remaining, 1),
            "lastError": self._last_error,
        }

    @property
    def state(self) -> str:
        return self._state

    # ── 内部 ──

    def _open(self) -> None:
        self._state = "open"
        self._opened_until = self._clock() + self.open_seconds
        self._probe_in_flight = False

    def _reset(self, state: str) -> None:
        self._state = state
        self._failures = 0
        self._opened_until = None
        self._probe_in_flight = False


class CircuitRegistry:
    """
    `(source_type, host)` → `CircuitBreaker` 的注册表（进程内单例）。

    为什么要注册表而不是"每个 client 一个熔断器"：`orchestrator._sync_tenant`
    每轮同步都会重建 `QLAPIClient`（见 client.py 里 `_CURRENT_RPS` 的说明），
    若熔断器跟着 client 走，那它每轮都被清零 —— 等于没有熔断。
    稳定状态必须在 client 之外，所以按 key 共享。
    """

    def __init__(
        self,
        *,
        failure_threshold: int = FAILURE_THRESHOLD,
        open_seconds: float = OPEN_SECONDS,
        is_failure: Optional[Callable[[BaseException], bool]] = None,
        clock: Optional[Callable[[], float]] = None,
    ):
        self.failure_threshold = failure_threshold
        self.open_seconds = open_seconds
        self._is_failure = is_failure
        self._clock = clock
        self._breakers: Dict[Tuple[str, str], CircuitBreaker] = {}

    def get(self, source_type: str, host: str) -> CircuitBreaker:
        """取（必要时创建）对应维度的熔断器。创建是幂等的。"""
        key = (source_type or "?", host or "?")
        cb = self._breakers.get(key)
        if cb is None:
            cb = CircuitBreaker(
                key[0], key[1],
                failure_threshold=self.failure_threshold,
                open_seconds=self.open_seconds,
                is_failure=self._is_failure,
                clock=self._clock,
            )
            self._breakers[key] = cb
        return cb

    def snapshot(self) -> Dict[str, Dict[str, Any]]:
        """全部熔断器的状态快照（key → snapshot）"""
        return {cb.key: cb.snapshot() for cb in self._breakers.values()}

    def reset(self) -> None:
        """清空注册表（测试/运维用；生产路径不要调）"""
        self._breakers.clear()


#: 进程内默认注册表（按 (source_type, host) 维度）
DEFAULT_REGISTRY = CircuitRegistry()


def host_of(url: str) -> str:
    """
    从 URL 取出 host:port（取不到就返回原串）。

    ⚠️ 必须用 httpx.URL 而不是 urllib.parse：两者对 IPv6 / 用户信息的处理一致，
    但这里只想拿一个稳定的键，任何解析异常都退化成原串（宁可熔断粒度粗一点，
    也不能因为解析失败把整次请求挡住）。
    """
    try:
        u = httpx.URL(url)
        if u.host:
            return f"{u.host}:{u.port}" if u.port else u.host
    except Exception:                                          # noqa: BLE001
        pass
    return url or "?"


def get_breaker(source_type: str, host: str) -> CircuitBreaker:
    """取默认注册表里的熔断器（供 client.py 使用）"""
    return DEFAULT_REGISTRY.get(source_type, host)


def snapshot() -> Dict[str, Dict[str, Any]]:
    """默认注册表的全量快照（供上层接健康检查用）"""
    return DEFAULT_REGISTRY.snapshot()
