"""
跨副本配额 / 每日预算 / 429 自适应降速（AIMD）

为什么需要这一层
----------------
`adapters/sources/ql361/client.py` 里已有 `RateLimiter`（令牌桶）与 429 重试，但在多副本
部署下它有两处**天然失效**：

  ① **桶在进程内存里**。引擎跑成多副本（k8s 多 pod、容器重启时新旧进程并存）时，
     每个副本各有一个桶 —— N 个副本就是 N 倍速率打到同一个源站账号上。
     源站看到的是"我们"的整体行为，我们却在各自为政。
  ② **进程是按需起停的**（`main.py` 的 idle_autostop，空闲 120s 自行退出），
     进程一退，攒下的令牌、学到的降速速率全部清零 ⇒ 每轮同步都从默认速率重新"撞"一次，
     永远学不会"对方吃不下这么快"。

所以配额落库，按 **(source_type, host, username)** 维度共享：同一源站账号无论几个副本、
无论重启多少次，都共用同一个令牌桶与同一份降速速率。

三条相互独立的机制，各有各的失败面：

  · **令牌桶**（`acquire`）：控制"每秒最多几个请求"。单条 SQL 原子扣减，跨副本正确。
  · **每日预算**（`consume_daily`）：控制"一天最多多少个请求"。按数据库 `CURRENT_DATE`
    计数，多机时钟差不影响"算哪一天"。
  · **每小时预算**（`consume_hourly`）：控制"一小时最多多少个请求"。外链同步按小时限损用 ——
    日预算粒度太粗（上午就打满、剩下的时间全停）时，按小时切一刀能把额度摊到全天。
  · **AIMD**（`on_rate_limited` / `on_success` / `effective_rate`）：被 429 就乘性下降、
    持续成功就加性回升 —— 用户口径是"适应人家的节奏"，而不是我们定一个速率死扛到底。

⚠️ **失败安全是本模块的第一原则**：配额层是"锦上添花"的保护，绝不能成为同步的新故障点。
   数据库不可达 / 语句报错 / 返回值畸形，一律降级到进程内本地状态（语义一致，只是不再
   跨副本共享），且**不向上抛**。只有两个例外 —— 它们本身就是配额层的语义输出：
   `QuotaUnavailable`（等太久，调用方回落本地桶）、`DailyBudgetExceeded`（今日额度用完）。
   这与 `core/circuit.py` 里"失败必须诚实上报"的取舍相反：熔断器是状态机，状态错了会
   掩盖真实故障；配额是保护性设施，它自己坏掉时正确的动作是**隐身**。
"""
from __future__ import annotations

import asyncio
import hashlib
import math
import os
import random
import time
from typing import Any, Dict, Optional, Tuple

from loguru import logger

# ── 固定常量 ──

#: 单次 sleep 的上限（秒）。分段等而不是一次睡到底：等待期间额度可能已经恢复，
#: 分段能让"醒得更早"成为可能，也避免一次睡过头拖慢同步。
_MAX_SLEEP_SLICE = 2.0

#: 抖动上界（秒）。并发调用被同一个桶挡住时，醒来时刻必须有差异，否则它们同时打过去
#: （惊群），把平滑的令牌桶变成"每 N 秒一波脉冲"—— 对源站来说后者更难受。
_JITTER_SECONDS = 0.05

#: 同一 bucket_key 的数据库告警最小间隔（秒）。DB 挂掉时每次请求都会失败，
#: 不节流的告警会把日志刷爆，真正有用的那几行反而看不见。
_DB_WARN_INTERVAL = 60.0

#: `on_success` 里 AIMD 速率写库的最小间隔（秒）。每次请求都写库毫无意义，
#: 还会给配额表加写压力；15s 已足够让升速在几十秒内体现出来。
_AIMD_WRITE_INTERVAL = 15.0

# ── 建表语句（幂等；每次启动都会跑一遍）──
#
# 四张表都是**引擎内部状态表**，不存任何业务数据：
#   · sync_engine_quota        —— 跨副本令牌桶（tokens / capacity / rate / last_refill）
#   · sync_engine_quota_daily  —— 每日预算计数，主键含 `day`（按日分区语义，删历史只按 day 删）
#   · sync_engine_quota_hourly —— 每小时预算计数，主键含 `hour_start`（同理由按 hour_start 删）
#   · sync_engine_rate_state   —— AIMD 状态（rate / ceiling / min_rate / last_429_at）
#
# `last_refill` / `updated_at` 带 now() 默认值：手工插行也立刻可用，
# 不会因为 NULL 让补充公式算出异常令牌数。
_SCHEMA_STATEMENTS: Tuple[str, ...] = (
    """
    CREATE TABLE IF NOT EXISTS sync_engine_quota (
        bucket_key   text PRIMARY KEY,
        tokens       double precision NOT NULL,
        capacity     double precision NOT NULL,
        rate         double precision NOT NULL,
        last_refill  timestamptz NOT NULL DEFAULT now(),
        updated_at   timestamptz NOT NULL DEFAULT now()
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS sync_engine_quota_daily (
        bucket_key  text NOT NULL,
        day         date NOT NULL,
        used        bigint NOT NULL DEFAULT 0,
        PRIMARY KEY (bucket_key, day)
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS sync_engine_rate_state (
        bucket_key  text PRIMARY KEY,
        rate        double precision NOT NULL,
        ceiling     double precision NOT NULL,
        min_rate    double precision NOT NULL DEFAULT 0.5,
        last_429_at timestamptz,
        updated_at  timestamptz NOT NULL DEFAULT now()
    )
    """,
    # 每小时预算：`hour_start` 存的是**按小时截断后的整点**（写入侧用 date_trunc('hour', now())），
    # 所以同一小时内的并发 upsert 一定落到同一主键上，冲突即累加 —— 不需要额外锁。
    # 主键 (bucket_key, hour_start) 同时是查询索引：清理历史只按 hour_start 删。
    """
    CREATE TABLE IF NOT EXISTS sync_engine_quota_hourly (
        bucket_key text NOT NULL,
        hour_start timestamptz NOT NULL,
        used       bigint NOT NULL DEFAULT 0,
        PRIMARY KEY (bucket_key, hour_start)
    )
    """,
)


class QuotaUnavailable(Exception):
    """
    在 `max_wait_seconds` 之内都等不到令牌。

    调用方应把它当作"配额层暂时给不了许可"，**回落本地令牌桶**继续跑，而不是让同步失败 ——
    配额的目的只是"别打太快"，不是"拦住同步"。
    """


class DailyBudgetExceeded(Exception):
    """
    当日预算已用完。

    `key` / `limit` / `used` 三个属性直接供日志与告警消费：`used = limit + 1` 说明
    这条请求就是"超出的那一个"，正确动作是推迟到明天（或由人调大 `SYNC_DAILY_BUDGET`）。
    """

    def __init__(self, key: str, limit: int, used: int):
        self.key = str(key)
        self.limit = int(limit)
        self.used = int(used)
        super().__init__(f"每日预算已用完 [{self.key}]：limit={self.limit} used={self.used}")


class HourlyBudgetExceeded(Exception):
    """
    每小时预算已用完（供外链同步按小时限损）。

    属性与 `DailyBudgetExceeded` 一致（`key` / `limit` / `used`），消息格式也一致，
    调用方可以只换异常类型、不改日志与告警的消费方式。`used = limit + 1` 同样表示
    "这条请求就是超出的那一个"，正确动作是推迟到下一个整点小时窗口。
    """

    def __init__(self, key: str, limit: int, used: int):
        self.key = str(key)
        self.limit = int(limit)
        self.used = int(used)
        super().__init__(f"每小时预算已用完 [{self.key}]：limit={self.limit} used={self.used}")


# ==================== 环境变量（调用时读，不在 import 时固化）====================
#
# 为什么坚持"每次调用都读"：单测要在同一进程里切 SYNC_QUOTA_DB_ENABLED；运维调参
# 也不该为一个数字重启引擎（引擎重启会中断正在跑的同步）。代价是每请求几次
# os.environ 查找 —— 相对一次 HTTP 往返可以忽略。


def _env_float(name: str, default: float) -> float:
    """读浮点环境变量；缺失或非法都回落默认值（非法值只告警，不抛）"""
    raw = os.environ.get(name)
    if raw is None or str(raw).strip() == "":
        return default
    try:
        return float(raw)
    except (TypeError, ValueError):
        logger.warning("环境变量 {}={!r} 不是数字，回落默认值 {}", name, raw, default)
        return default


def _env_flag(name: str, default: bool = True) -> bool:
    """
    读布尔开关。

    接受 `0/false/no/off` 为假、`1/true/yes/on` 为真（大小写不敏感）；其它值按**默认值**
    处理并告警 —— 配置写错不该让开关行为神秘地反转（那会是最难查的一类问题）。
    """
    raw = os.environ.get(name)
    if raw is None or str(raw).strip() == "":
        return default
    text = str(raw).strip().lower()
    if text in ("0", "false", "no", "off"):
        return False
    if text in ("1", "true", "yes", "on"):
        return True
    logger.warning("环境变量 {}={!r} 不是合法布尔值，按默认值 {} 处理", name, raw, default)
    return default


def _aimd_enabled() -> bool:
    return _env_flag("SYNC_AIMD_ENABLED", True)


def _aimd_min_rps() -> float:
    """降速下限：再怎么被 429 也不低于它（否则等于把同步停掉）"""
    return max(0.01, _env_float("SYNC_AIMD_MIN_RPS", 0.5))


def _aimd_decrease() -> float:
    """乘性下降系数，必须落在 (0,1)；越界就夹回 0.8 —— 否则"降速"会变成"加速" """
    value = _env_float("SYNC_AIMD_DECREASE", 0.8)
    if not 0.0 < value < 1.0:
        logger.warning("SYNC_AIMD_DECREASE={} 不在 (0,1) 内，按 0.8 处理", value)
        return 0.8
    return value


def _aimd_increase() -> float:
    """加性回升系数，必须 >1；<=1 会让速率永远爬不回来"""
    value = _env_float("SYNC_AIMD_INCREASE", 1.05)
    if not value > 1.0:
        logger.warning("SYNC_AIMD_INCREASE={} 必须大于 1，按 1.05 处理", value)
        return 1.05
    return value


def _aimd_recover_seconds() -> float:
    """距上次 429 至少安静多久才允许回升（默认 60s）"""
    return max(0.0, _env_float("SYNC_AIMD_RECOVER_SECONDS", 60.0))


def _daily_budget() -> int:
    """全局每日预算（默认 0 = 不启用）；`consume_daily` 收到显式 limit 时以显式值为准"""
    return max(0, int(_env_float("SYNC_DAILY_BUDGET", 0.0)))


def _db_enabled() -> bool:
    """
    是否使用数据库共享配额。

    `SYNC_QUOTA_DB_ENABLED=0` 时**只用进程内状态**：单测不必连库，
    运维也多了一个"怀疑配额层有问题就切本地"的应急开关。
    """
    return _env_flag("SYNC_QUOTA_DB_ENABLED", True)


# ==================== 进程内本地状态（降级用）====================
#
# 本地状态**不是**玩具：DB 不可用时它就是唯一的配额，所以语义必须与 DB 版本一致
# （同样的补充公式、同样的上下限、同样的降速逻辑），差别只在"不跨副本共享"。
#
# 结构：bucket_key -> {"tokens": float, "last_refill": monotonic 秒, ...}
_LOCAL_BUCKETS: Dict[str, Dict[str, float]] = {}
#: bucket_key -> {"rate": float, "ceiling": float, "min_rate": float, "last_429": monotonic|null}
_LOCAL_AIMD: Dict[str, Dict[str, Any]] = {}
#: bucket_key -> {"day": date, "used": int}
_LOCAL_DAILY: Dict[str, Dict[str, Any]] = {}
#: bucket_key -> {"hour": "YYYY-MM-DD HH", "used": int}（每小时预算的本地降级计数）
_LOCAL_HOURLY: Dict[str, Dict[str, Any]] = {}
#: bucket_key -> 最近一次 AIMD 写库时间（monotonic 秒）
_LAST_AIMD_WRITE: Dict[str, float] = {}
#: bucket_key -> 最近一次 DB 告警时间（monotonic 秒）
_LAST_DB_WARN: Dict[str, float] = {}


def reset_local_state() -> None:
    """
    清空全部进程内状态（测试/运维用）。

    生产路径不要调：它会把降级状态与"最近告警时间"一起清掉，等于让告警重新开始刷屏。
    """
    _LOCAL_BUCKETS.clear()
    _LOCAL_AIMD.clear()
    _LOCAL_DAILY.clear()
    _LOCAL_HOURLY.clear()
    _LAST_AIMD_WRITE.clear()
    _LAST_DB_WARN.clear()


def _warn_db(key: str, action: str, exc: BaseException) -> None:
    """
    DB 失败告警（同一 key 每 `_DB_WARN_INTERVAL` 秒最多一条）。

    降级是"设计内行为"，所以用 warning 而不是 error；但**必须留下痕迹**，
    否则"配额一直在本地跑"这种状态没人会发现。
    """
    now = time.monotonic()
    last = _LAST_DB_WARN.get(key)
    if last is not None and now - last < _DB_WARN_INTERVAL:
        return
    _LAST_DB_WARN[key] = now
    logger.warning(
        "配额[{}] {} 失败，降级为进程内本地状态（{}s 内同一 key 不再重复告警）: {}",
        key, action, int(_DB_WARN_INTERVAL), exc,
    )


# ==================== 键 ====================


def account_bucket_key(source_type: str, host: str, username: str) -> str:
    """
    生成源站账号维度的 bucket key：`ql361|<host>|<username_hash>`。

    为什么用户名要哈希：这张表会被 DBA 直接查、key 会出现在日志里，明文账号就多了一处
    不必要的散播面。取 sha256 前 12 位（48 bit）—— 账号量级是百级，碰撞可忽略，
    而 12 位足够在日志里肉眼区分。

    为什么维度里有 username：ql361 的限流是**按账号**的。只按 host 结算会把多个账号的
    额度错误地合并成一个，等于把每个账号的额度按账号数除了一遍 —— 明明没超限却被限速。

    Args:
        source_type: 数据源类型（如 "ql361"）；空值记为 "?"
        host: 目标主机（不带协议与路径）；空值记为 "?"
        username: 源站账号（只在这里被哈希，不会外泄）

    Returns:
        形如 `ql361|22stable.ql361.com|a1b2c3d4e5f6`
    """
    stype = str(source_type or "").strip() or "?"
    host_text = str(host or "").strip() or "?"
    digest = hashlib.sha256(str(username or "").encode("utf-8")).hexdigest()[:12]
    return f"{stype}|{host_text}|{digest}"


# ==================== 建表 ====================


async def init_schema() -> None:
    """
    幂等创建三张配额状态表。

    **任何失败只 warning，绝不抛**：表建不出来（库不可达、权限不足、只读副本…）
    只让配额降级到进程内，同步本身照跑 —— 启动阶段因为一张保护性表而失败，
    是本末倒置（配额层不该有能力拦住同步）。

    调用方式：`await init_schema()`，放在启动流程里与其它引擎表一起初始化。
    """
    if not _db_enabled():
        logger.info("配额：SYNC_QUOTA_DB_ENABLED=0，跳过建表（仅用进程内状态）")
        return
    try:
        from sqlalchemy import text

        from core.db import get_session_factory

        factory = get_session_factory()
        async with factory() as session:
            for stmt in _SCHEMA_STATEMENTS:
                await session.execute(text(stmt))
            await session.commit()
        logger.info(
            "配额：配额状态表已就绪（sync_engine_quota / _quota_daily / _quota_hourly / _rate_state）"
        )
    except Exception as e:  # noqa: BLE001 - 失败安全：建表失败即降级本地
        logger.warning("配额：建表失败，配额将降级为进程内本地状态（不影响同步）: {}", e)


# ==================== 令牌桶 ====================


def _local_take(key: str, *, rate: float, capacity: float) -> float:
    """
    进程内令牌桶扣一个令牌，返回**还需等待的秒数**（0 = 已拿到）。

    与 DB 版本同一公式：`tokens = min(capacity, tokens + elapsed * rate)`，
    差别只是 elapsed 取自单调时钟（本地没有跨机时钟问题，且免疫系统改时间）。
    rate / capacity 每次覆盖写：运行时调速对下一个请求立即生效。
    """
    now = time.monotonic()
    bucket = _LOCAL_BUCKETS.get(key)
    if bucket is None:
        # 新建即满桶，与 DB 侧"首次插入 capacity-1 后立刻扣 1"等价 ⇒ 第一次必然立即成功
        bucket = {"tokens": capacity, "last_refill": now}
        _LOCAL_BUCKETS[key] = bucket
    elapsed = max(0.0, now - float(bucket.get("last_refill", now)))
    tokens = min(capacity, float(bucket.get("tokens", 0.0)) + elapsed * rate)
    bucket["last_refill"] = now
    bucket["rate"] = rate
    bucket["capacity"] = capacity
    if tokens >= 1.0:
        bucket["tokens"] = tokens - 1.0
        return 0.0
    bucket["tokens"] = tokens
    return (1.0 - tokens) / rate


# 原子「按经过时间补充 → 若 >=1 则扣 1」。
#
# ⚠️ 为什么不用单条 `UPDATE ... RETURNING` 直接判断 got：
#    PostgreSQL 的 RETURNING 看到的是**更新后**的行。用新 tokens 再算一次 ">=1"，
#    会把「扣成功后余额落到 1 以下」误判成「没扣到」—— 表现是低水位时速率被无端减半。
#    这里用同一事务内的三步：
#      ① INSERT ... ON CONFLICT DO NOTHING RETURNING：
#         首次插入即已扣 1（tokens = capacity - 1），直接返回 got=True；
#      ② SELECT ... FOR UPDATE：把同一 bucket 的并发请求串行化；
#      ③ 基于**更新前**的 tokens 计算 avail/got，再 UPDATE 回库。
#    补充量全在数据库侧用 now() - last_refill 算，绕开多机时钟差。
_INSERT_BUCKET_SQL = """
INSERT INTO sync_engine_quota
       (bucket_key, tokens, capacity, rate, last_refill, updated_at)
VALUES (:key, GREATEST(:capacity - 1.0, 0.0), :capacity, :rate, now(), now())
ON CONFLICT (bucket_key) DO NOTHING
RETURNING tokens
"""

_SELECT_BUCKET_FOR_UPDATE_SQL = """
SELECT tokens,
       capacity,
       GREATEST(0.0, EXTRACT(EPOCH FROM (now() - last_refill))) AS elapsed
  FROM sync_engine_quota
 WHERE bucket_key = :key
   FOR UPDATE
"""

_UPDATE_BUCKET_TOKENS_SQL = """
UPDATE sync_engine_quota
   SET tokens      = :tokens,
       capacity    = :capacity,
       rate        = :rate,
       last_refill = now(),
       updated_at  = now()
 WHERE bucket_key = :key
"""


async def _db_take(key: str, *, rate: float, capacity: float) -> Tuple[bool, float]:
    """
    在数据库里原子地补+扣一个令牌。

    Returns:
        `(是否拿到令牌, 扣减后的余额)`

    Raises:
        任何异常原样上抛，由 `acquire` 集中降级 —— 这里不吞异常，是为了让失败处理只有一处。
    """
    from sqlalchemy import text

    from core.db import get_session_factory

    factory = get_session_factory()
    async with factory() as session:
        # ① 首次插入：令牌数 = capacity - 1（本次已扣），直接就是"拿到了"。
        inserted = (await session.execute(
            text(_INSERT_BUCKET_SQL),
            {"key": key, "rate": float(rate), "capacity": float(capacity)},
        )).fetchone()
        if inserted is not None:
            await session.commit()
            return True, max(0.0, float(inserted[0] or 0.0))

        # ② 行已存在：锁住它，读**更新前**的令牌数与经过时间。
        row = (await session.execute(
            text(_SELECT_BUCKET_FOR_UPDATE_SQL), {"key": key},
        )).fetchone()
        if row is None:
            # 极端情况：INSERT 判冲突后行又被删掉（正常路径不会发生）。
            # 不要在这里死循环：回滚后让 acquire 走等待/降级。
            await session.rollback()
            raise RuntimeError("配额行不存在（INSERT ... DO NOTHING 后仍查不到）")

        tokens = float(row[0] or 0.0)
        old_capacity = float(row[1] or capacity)
        elapsed = float(row[2] or 0.0)
        if not math.isfinite(tokens):
            raise RuntimeError(f"配额余额非法: {tokens!r}")

        # ③ 补充 → 判定 → 扣减。capacity 用旧值算补充上限（它才是这个桶的物理容量），
        #    随后再覆盖为调用方本次给的值（支持运行时调速）。
        avail = min(old_capacity, tokens + max(0.0, elapsed) * float(rate))
        got = avail >= 1.0
        new_tokens = avail - 1.0 if got else avail

        await session.execute(
            text(_UPDATE_BUCKET_TOKENS_SQL),
            {
                "key": key,
                "tokens": new_tokens,
                "capacity": float(capacity),
                "rate": float(rate),
            },
        )
        await session.commit()
    return bool(got), float(new_tokens)


async def acquire(
    bucket_key: str,
    *,
    rate: float,
    capacity: float | None = None,
    max_wait_seconds: float = 30.0,
) -> float:
    """
    从跨副本令牌桶取一个请求许可。

    Args:
        bucket_key: `account_bucket_key()` 生成的键（同一个键 = 同一个配额桶）
        rate: 令牌/秒，允许小数（0.5 = 每 2 秒一个）；非正数按 0.01 处理并告警
        capacity: 桶容量。None 时取 `max(1.0, rate)`；显式给值也至少夹到 1.0。
            **至少 1 个令牌**是硬要求：capacity < 1 时桶永远攒不满一个令牌，
            `(1 - avail) / rate` 会永远算不出可达的等待，表现为同步"卡死"。
        max_wait_seconds: 最多等多久（**总**等待，不是单次 sleep）。到点抛 `QuotaUnavailable`，
            让调用方回落本地桶 —— 卡在配额上比降速更糟。

    Returns:
        本次实际等待的秒数（0 = 立刻拿到），供调用方做观测。

    Raises:
        QuotaUnavailable: 在 max_wait_seconds 内拿不到令牌（含 rate 非法导致等不到的情况）。

    行为要点：
        · 每轮先试扣；没扣到就按 `(1 - avail) / rate` 睡一小段（≤2s + 0~50ms 抖动），
          再试。抖动是防惊群：多个并发调用被同一个桶挡住时，没有抖动它们会在同一时刻
          醒来再一起撞上去。
        · DB 出任何异常 ⇒ 本轮起切进程内本地桶，**下一轮重新尝试 DB**（不记忆失败）：
          库恢复后自动回到共享桶，无需人工干预。
    """
    key = str(bucket_key or "").strip() or "?"
    rps = float(rate) if isinstance(rate, (int, float)) else 0.01
    if not (rps > 0) or not math.isfinite(rps):
        logger.warning("配额[{}] 收到非法速率 {!r}，按 0.01 处理", key, rate)
        rps = 0.01
    cap = max(1.0, rps) if capacity is None else max(1.0, float(capacity))

    deadline = time.monotonic() + max(0.0, float(max_wait_seconds))
    waited_total = 0.0
    use_db = _db_enabled()

    while True:
        got: Optional[bool] = None
        avail: float = 0.0

        if use_db:
            try:
                got, avail = await _db_take(key, rate=rps, capacity=cap)
            except Exception as e:  # noqa: BLE001 - 失败安全：DB 故障即降级本地
                _warn_db(key, "令牌扣减", e)
                use_db = False
                got = None
                # 立刻用本地桶试一次，而不是先按 avail=0 白睡 1/rate 秒。
                # DB 故障本身就是"这一轮降级"，没必要再额外拖慢一个请求间隔。
                wait = _local_take(key, rate=rps, capacity=cap)
                if wait <= 0:
                    return waited_total
                avail = max(0.0, 1.0 - wait * rps)
            else:
                if got:
                    return waited_total
        else:
            # 本地桶：返回 0 表示拿到
            wait = _local_take(key, rate=rps, capacity=cap)
            if wait <= 0:
                return waited_total
            avail = max(0.0, 1.0 - wait * rps)

        # ── 没拿到：算该等多久，分段睡 ──
        wait = max(0.0, (1.0 - avail) / rps)
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            logger.warning(
                "配额[{}] 等待 {:.1f}s 仍无令牌（rate={:.2f}/s），交由调用方回落本地桶",
                key, waited_total, rps,
            )
            raise QuotaUnavailable(
                f"配额不足 [{key}]：等待 {waited_total:.1f}s 后仍无令牌（rate={rps:.2f}/s）"
            )

        sleep_for = min(_MAX_SLEEP_SLICE, max(wait, 0.01), remaining)
        sleep_for += random.uniform(0.0, _JITTER_SECONDS)
        await asyncio.sleep(sleep_for)
        waited_total += sleep_for


# ==================== 每日预算 ====================

# 原子计数：`LEAST(used + 1, limit + 1)` —— 超出部分**不再累加**（否则跨天清理前
# 数字会无限长），但又把 limit+1 返回出去，让调用方能明确知道"就是这一次超的"。
# 用数据库 CURRENT_DATE 而不是 Python 的 date.today()：多副本/多机时区不一致时，
# 由库统一裁定"今天"，不会出现一个副本还算昨天、另一个已算今天导致额度翻倍。
_CONSUME_DAILY_SQL = """
INSERT INTO sync_engine_quota_daily (bucket_key, day, used)
VALUES (:key, CURRENT_DATE, 1)
ON CONFLICT (bucket_key, day)
DO UPDATE SET used = LEAST(sync_engine_quota_daily.used + 1, :limit + 1)
RETURNING used
"""


def _local_consume_daily(key: str, limit: int) -> int:
    """进程内按日计数（降级用）。日期取本机日期 —— 单进程内的一致性够用"""
    today = time.strftime("%Y-%m-%d")
    entry = _LOCAL_DAILY.get(key)
    if entry is None or entry.get("day") != today:
        entry = {"day": today, "used": 0}
        _LOCAL_DAILY[key] = entry
    used = min(int(entry["used"]) + 1, limit + 1)
    entry["used"] = used
    return used


async def consume_daily(bucket_key: str, *, limit: int) -> int:
    """
    消耗一次当日额度，返回**消耗后**的已用次数。

    Args:
        bucket_key: 配额桶键
        limit: 当日上限；`<= 0` 表示**不启用预算**，直接返回 0 且不写库
            （不写库很重要：不启用时不该在配额表里留一堆无意义的行，
            更不该为了"数一下"而对每个请求加一次写）。

    Returns:
        当日已用次数（含本次）。DB 不可用时返回进程内计数，语义一致。

    Raises:
        DailyBudgetExceeded: 本次已超出 limit（`used > limit`）。
            注意是**先计数再判定**：超出的那次也计入 used，这样"到底超了多少次"是可观测的
            （`used` 停在 limit+1，不会无限增长）。
    """
    key = str(bucket_key or "").strip() or "?"
    lim = int(limit) if isinstance(limit, (int, float)) else 0
    if lim <= 0:
        return 0

    used: Optional[int] = None
    if _db_enabled():
        try:
            from sqlalchemy import text

            from core.db import get_session_factory

            factory = get_session_factory()
            async with factory() as session:
                result = await session.execute(
                    text(_CONSUME_DAILY_SQL), {"key": key, "limit": lim}
                )
                row = result.fetchone()
                await session.commit()
            if row is None:
                raise RuntimeError("每日预算语句未返回计数")
            used = int(row[0])
        except Exception as e:  # noqa: BLE001 - 失败安全：DB 故障降级本地计数
            _warn_db(key, "每日预算计数", e)
            used = None

    if used is None:
        used = _local_consume_daily(key, lim)

    if used > lim:
        logger.warning("配额[{}] 触发每日预算上限：limit={} used={}", key, lim, used)
        raise DailyBudgetExceeded(key, lim, used)
    return used


# ==================== 每小时预算 ====================
#
# 每日预算管的是"一天总量"，粒度太粗：外链同步一上午就打满日额度后，剩下半天全停。
# 每小时预算是给外链同步按小时"限损"用的第二道闸门 —— 把额度摊到每个小时窗口里。
#
# 窗口由**数据库**算（`date_trunc('hour', now())`），与每日预算用 CURRENT_DATE 同理：
# 多副本/多机时钟不一致时由库统一裁定"现在是哪个小时"，否则跨副本会各记各的窗口，
# 等于把上限乘以副本数。写入值是截断后的整点，所以并发 upsert 一定撞主键、累加无锁安全。
_CONSUME_HOURLY_SQL = """
INSERT INTO sync_engine_quota_hourly (bucket_key, hour_start, used)
VALUES (:key, date_trunc('hour', now()), 1)
ON CONFLICT (bucket_key, hour_start)
DO UPDATE SET used = LEAST(sync_engine_quota_hourly.used + 1, :limit + 1)
RETURNING used
"""


def _local_hour_label() -> str:
    """本地降级用的小时窗口标签（`YYYY-MM-DD HH`），与库侧 date_trunc('hour') 同粒度"""
    return time.strftime("%Y-%m-%d %H")


def _local_consume_hourly(key: str, limit: int) -> int:
    """进程内按小时计数（降级用）。跨到新的一小时就自动从 0 重新计"""
    hour = _local_hour_label()
    entry = _LOCAL_HOURLY.get(key)
    if entry is None or entry.get("hour") != hour:
        entry = {"hour": hour, "used": 0}
        _LOCAL_HOURLY[key] = entry
    # 与库侧同一条公式：超出部分停在 limit+1，不再无限增长
    used = min(int(entry["used"]) + 1, limit + 1)
    entry["used"] = used
    return used


async def consume_hourly(bucket_key: str, *, limit: int) -> int:
    """
    消耗一次本小时额度，返回**消耗后**的已用次数。

    Args:
        bucket_key: 配额桶键
        limit: 每小时上限；`<= 0` 表示**不启用**，直接返回 0 且不写库
            （不启用时不该在配额表里留一堆无意义的行，更不该为每个请求加一次写）。

    Returns:
        本小时已用次数（含本次）。DB 不可用时返回进程内计数，语义一致。

    Raises:
        HourlyBudgetExceeded: 本次已超出 limit（`used > limit`）。
            与每日预算一样**先计数再判定**：超出的那次也计入 used（停在 limit+1），
            这样"到底超了多少次"可观测。调用方的正确动作是推迟到下一个整点窗口。
    """
    key = str(bucket_key or "").strip() or "?"
    lim = int(limit) if isinstance(limit, (int, float)) else 0
    if lim <= 0:
        return 0

    used: Optional[int] = None
    if _db_enabled():
        try:
            from sqlalchemy import text

            from core.db import get_session_factory

            factory = get_session_factory()
            async with factory() as session:
                result = await session.execute(
                    text(_CONSUME_HOURLY_SQL), {"key": key, "limit": lim}
                )
                row = result.fetchone()
                await session.commit()
            if row is None:
                raise RuntimeError("每小时预算语句未返回计数")
            used = int(row[0])
        except Exception as e:  # noqa: BLE001 - 失败安全：DB 故障降级本地计数
            _warn_db(key, "每小时预算计数", e)
            used = None

    if used is None:
        used = _local_consume_hourly(key, lim)

    if used > lim:
        logger.warning("配额[{}] 触发每小时预算上限：limit={} used={}", key, lim, used)
        raise HourlyBudgetExceeded(key, lim, used)
    return used


async def list_daily_usage(limit: int = 20) -> list[dict]:
    """
    今日各账号桶的已用额度（运维页展示用；**绝不抛**）。

    Returns:
        `[{"bucketKey": str, "dailyUsed": int, "dailyLimit": int}, ...]`，
        按已用次数降序，最多 ``limit`` 条。DB 不可用时回落到进程内计数。
    """
    lim = max(1, min(200, int(limit)))
    daily_limit = _daily_budget()
    rows: list[dict] = []

    if _db_enabled():
        try:
            from sqlalchemy import text

            from core.db import get_session_factory

            factory = get_session_factory()
            async with factory() as session:
                result = await session.execute(
                    text(
                        "SELECT bucket_key, used FROM sync_engine_quota_daily "
                        "WHERE day = CURRENT_DATE ORDER BY used DESC LIMIT :lim"
                    ),
                    {"lim": lim},
                )
                rows = [
                    {
                        "bucketKey": str(r[0]),
                        "dailyUsed": int(r[1] or 0),
                        "dailyLimit": daily_limit,
                    }
                    for r in result.fetchall()
                ]
            if rows:
                return rows
        except Exception as e:  # noqa: BLE001 - 展示接口绝不抛
            _warn_db("daily-usage", "每日预算列表", e)

    today = time.strftime("%Y-%m-%d")
    local = [
        {
            "bucketKey": key,
            "dailyUsed": int(state.get("used", 0)),
            "dailyLimit": daily_limit,
        }
        for key, state in _LOCAL_DAILY.items()
        if state.get("day") == today
    ]
    local.sort(key=lambda x: x["dailyUsed"], reverse=True)
    return local[:lim]


# ==================== AIMD ====================

# 乘性下降。`GREATEST(:min_rate, rate * :decrease)`：下限保证"被限流"不等于"停摆"。
# 同时把 min_rate 与 ceiling 一并刷成调用方给的值 —— ceiling 是运维可调的（源站套餐变了），
# 每次都覆盖才不会出现"速率被老 ceiling 卡住"的假故障。
_AIMD_DECREASE_SQL = """
INSERT INTO sync_engine_rate_state (bucket_key, rate, ceiling, min_rate, last_429_at, updated_at)
VALUES (:key, GREATEST(:min_rate, :ceiling * :decrease), :ceiling, :min_rate, now(), now())
ON CONFLICT (bucket_key)
DO UPDATE SET rate = GREATEST(:min_rate, sync_engine_rate_state.rate * :decrease),
              ceiling   = :ceiling,
              min_rate  = :min_rate,
              last_429_at = now(),
              updated_at  = now()
RETURNING rate
"""

# 加性回升。**回升的条件写在 SQL 里**而不只是 Python 里：
#   · `last_429_at IS NULL` 或距上次 429 已过 recover_seconds —— 刚落过限流就升速，
#     等于把刚学到的教训立刻忘掉，会稳定地形成 429 震荡；
#   · `rate < ceiling` —— ceiling 是运维给的上限，不能被自适应突破。
# 首次插入不写 last_429_at（NULL），表示"这个桶还没被限流过"，可以直接从 ceiling 起算。
_AIMD_INCREASE_SQL = """
INSERT INTO sync_engine_rate_state (bucket_key, rate, ceiling, min_rate, last_429_at, updated_at)
VALUES (:key, :ceiling, :ceiling, :min_rate, NULL, now())
ON CONFLICT (bucket_key)
DO UPDATE SET rate = CASE
                         WHEN sync_engine_rate_state.last_429_at IS NOT NULL
                          AND now() - sync_engine_rate_state.last_429_at
                              < make_interval(secs => :recover)
                         THEN sync_engine_rate_state.rate
                         ELSE LEAST(:ceiling, sync_engine_rate_state.rate * :increase)
                     END,
              ceiling  = :ceiling,
              min_rate = :min_rate,
              updated_at = now()
RETURNING rate
"""

# 只读当前生效速率。无行 ⇒ 视为"还没学过"，返回 ceiling（调用方给的上限即起点）。
_AIMD_READ_SQL = """
SELECT rate, ceiling FROM sync_engine_rate_state WHERE bucket_key = :key
"""


def _local_aimd_state(key: str, *, ceiling: float) -> Dict[str, Any]:
    """取（必要时创建）进程内 AIMD 状态；ceiling / min_rate 每次按当前配置刷新"""
    state = _LOCAL_AIMD.get(key)
    if state is None:
        state = {
            "rate": max(0.0, float(ceiling)),
            "ceiling": float(ceiling),
            # 还没被 429 过 ⇒ 允许立刻回升
            "last_429": None,
        }
        _LOCAL_AIMD[key] = state
    state["ceiling"] = float(ceiling)
    state["min_rate"] = _aimd_min_rps()
    return state


def _clamp_rate(value: float, *, ceiling: float, min_rate: float) -> float:
    """把速率夹进 [min_rate, ceiling]；ceiling 比 min_rate 还小时以 ceiling 为准（上界优先）"""
    low = min(min_rate, ceiling)
    return max(low, min(float(ceiling), float(value)))


async def effective_rate(bucket_key: str, *, ceiling: float) -> float:
    """
    当前生效速率（请求/秒）。

    无行（还没被限流过）或 DB 不可用 ⇒ 返回 `ceiling` —— 也就是说 AIMD 的起点是
    "运维配置的上限"，只有真的被 429 过才往下走。这是刻意的：没证据就别自己降速，
    否则默认配置会被无端打折，同步变慢而没人知道为什么。

    Args:
        bucket_key: 配额桶键
        ceiling: 速率上限（同时用于兜住从库里读出的脏值）

    Returns:
        已夹进 `[min_rate, ceiling]` 的速率；任何异常都不外抛。
    """
    key = str(bucket_key or "").strip() or "?"
    top = max(0.01, float(ceiling))
    min_rate = _aimd_min_rps()

    if _db_enabled():
        try:
            from sqlalchemy import text

            from core.db import get_session_factory

            factory = get_session_factory()
            async with factory() as session:
                result = await session.execute(text(_AIMD_READ_SQL), {"key": key})
                row = result.fetchone()
            if row is None:
                return _clamp_rate(top, ceiling=top, min_rate=min_rate)
            rate = float(row[0])
            if not math.isfinite(rate):
                raise RuntimeError(f"AIMD 速率非法: {rate!r}")
            return _clamp_rate(rate, ceiling=top, min_rate=min_rate)
        except Exception as e:  # noqa: BLE001 - 失败安全：读不到就按上限算
            _warn_db(key, "AIMD 速率读取", e)

    state = _LOCAL_AIMD.get(key)
    if state is None:
        return _clamp_rate(top, ceiling=top, min_rate=min_rate)
    return _clamp_rate(float(state.get("rate", top)), ceiling=top, min_rate=min_rate)


async def on_rate_limited(bucket_key: str, *, ceiling: float) -> float:
    """
    上报一次 429（限流）：速率**乘性下降**，返回降速后的新速率。

    `rate = max(min_rate, current * SYNC_AIMD_DECREASE)`，同时记 `last_429_at = now()`。
    记时间是回升的前提：没有它就无法判断"安静了多久"。

    Args:
        bucket_key: 配额桶键
        ceiling: 速率上限（夹值用）

    Returns:
        降速后的速率；DB 不可用时改本地状态，返回值语义一致。
    """
    key = str(bucket_key or "").strip() or "?"
    top = max(0.01, float(ceiling))
    min_rate = _aimd_min_rps()

    if not _aimd_enabled():
        return _clamp_rate(top, ceiling=top, min_rate=min_rate)

    decrease = _aimd_decrease()

    if _db_enabled():
        try:
            from sqlalchemy import text

            from core.db import get_session_factory

            factory = get_session_factory()
            async with factory() as session:
                result = await session.execute(
                    text(_AIMD_DECREASE_SQL),
                    {
                        "key": key,
                        "ceiling": top,
                        "min_rate": min_rate,
                        "decrease": decrease,
                    },
                )
                row = result.fetchone()
                await session.commit()
            if row is None:
                raise RuntimeError("AIMD 降速语句未返回速率")
            new_rate = _clamp_rate(float(row[0]), ceiling=top, min_rate=min_rate)
            logger.info(
                "配额[{}] 收到 429：速率乘性下降 ×{:.2f} ⇒ {:.2f}/s", key, decrease, new_rate
            )
            return new_rate
        except Exception as e:  # noqa: BLE001 - 失败安全：改本地状态
            _warn_db(key, "AIMD 降速写入", e)

    state = _local_aimd_state(key, ceiling=top)
    new_rate = _clamp_rate(float(state["rate"]) * decrease, ceiling=top, min_rate=min_rate)
    state["rate"] = new_rate
    state["last_429"] = time.monotonic()
    logger.info("配额[{}] 收到 429（本地）：速率 ×{:.2f} ⇒ {:.2f}/s", key, decrease, new_rate)
    return new_rate


async def on_success(bucket_key: str, *, ceiling: float) -> float:
    """
    上报一次成功：**满足条件时**加性回升，返回当前速率。

    回升条件（缺一不可）：
      · 距上次 429 已过 `SYNC_AIMD_RECOVER_SECONDS`（默认 60s）—— 刚落过限流就升速，
        等于立刻把教训忘掉，会稳定形成 429 震荡；
      · `rate < ceiling` —— 运维给的上限不能被自适应突破。

    写库节流：每个 key 最多每 15s 一次。同步是每秒数个请求的节奏，每次都写库既无意义
    又会给配额表加写压力；15s 足够让升速在几十秒内体现。**返回值始终是当前速率**
    （被节流时从库/本地读一次当前值），所以调用方拿到的一定是真值，不是过期的缓存。

    Args:
        bucket_key: 配额桶键
        ceiling: 速率上限

    Returns:
        当前速率；任何异常都不外抛（返回夹过的 ceiling 兜底）。
    """
    key = str(bucket_key or "").strip() or "?"
    top = max(0.01, float(ceiling))
    min_rate = _aimd_min_rps()

    if not _aimd_enabled():
        return _clamp_rate(top, ceiling=top, min_rate=min_rate)

    now = time.monotonic()
    last_write = _LAST_AIMD_WRITE.get(key)
    if last_write is not None and now - last_write < _AIMD_WRITE_INTERVAL:
        # 节流窗口内：不写库，返回真值（不能返回本地缓存 —— 别的副本可能刚降过速）
        return await effective_rate(key, ceiling=top)

    increase = _aimd_increase()
    recover = _aimd_recover_seconds()

    if _db_enabled():
        try:
            from sqlalchemy import text

            from core.db import get_session_factory

            factory = get_session_factory()
            async with factory() as session:
                result = await session.execute(
                    text(_AIMD_INCREASE_SQL),
                    {
                        "key": key,
                        "ceiling": top,
                        "min_rate": min_rate,
                        "increase": increase,
                        "recover": recover,
                    },
                )
                row = result.fetchone()
                await session.commit()
            if row is None:
                raise RuntimeError("AIMD 回升语句未返回速率")
            _LAST_AIMD_WRITE[key] = now
            return _clamp_rate(float(row[0]), ceiling=top, min_rate=min_rate)
        except Exception as e:  # noqa: BLE001 - 失败安全：改本地状态
            _warn_db(key, "AIMD 回升写入", e)

    state = _local_aimd_state(key, ceiling=top)
    last_429 = state.get("last_429")
    current = float(state.get("rate", top))
    quiet_enough = last_429 is None or (now - float(last_429)) >= recover
    if quiet_enough and current < top:
        current = _clamp_rate(current * increase, ceiling=top, min_rate=min_rate)
        state["rate"] = current
    _LAST_AIMD_WRITE[key] = now
    return _clamp_rate(current, ceiling=top, min_rate=min_rate)


# ==================== 快照 ====================


async def snapshot(bucket_key: str) -> Dict[str, Any]:
    """
    该桶的状态快照，供健康检查 / 运维接口展示。

    **绝不抛异常**（这是它存在的意义之一：出问题时恰恰最需要看状态，
    而那时最容易查到空行、连不上库）。任何一项取不到就给保守值。

    Returns:
        {
          "bucketKey": str,
          "tokens": float | None,      # 当前令牌余量（读不到为 None，不编造 0）
          "capacity": float | None,    # 桶容量
          "rate": float | None,        # 桶配置速率
          "dailyUsed": int,            # 今日已用（不启用预算/读不到 ⇒ 0）
          "dailyLimit": int,           # 今日上限（SYNC_DAILY_BUDGET；0 = 不启用）
          "aimdRate": float | None,    # AIMD 当前速率（无行 ⇒ ceiling）
          "ceiling": float,            # 生效上限（配置值 / 本地记录 / 0.0）
          "dbAvailable": bool,         # 本次快照是否真的从库里读到了数据
        }
    """
    key = str(bucket_key or "").strip() or "?"
    result: Dict[str, Any] = {
        "bucketKey": key,
        "tokens": None,
        "capacity": None,
        "rate": None,
        "dailyUsed": 0,
        "dailyLimit": _daily_budget(),
        "aimdRate": None,
        "ceiling": 0.0,
        "dbAvailable": False,
    }

    if _db_enabled():
        try:
            from sqlalchemy import text

            from core.db import get_session_factory

            factory = get_session_factory()
            async with factory() as session:
                quota_row = (
                    await session.execute(
                        text(
                            "SELECT tokens, capacity, rate FROM sync_engine_quota "
                            "WHERE bucket_key = :key"
                        ),
                        {"key": key},
                    )
                ).fetchone()
                daily_row = (
                    await session.execute(
                        text(
                            "SELECT used FROM sync_engine_quota_daily "
                            "WHERE bucket_key = :key AND day = CURRENT_DATE"
                        ),
                        {"key": key},
                    )
                ).fetchone()
                rate_row = (
                    await session.execute(
                        text("SELECT rate, ceiling FROM sync_engine_rate_state WHERE bucket_key = :key"),
                        {"key": key},
                    )
                ).fetchone()

            result["dbAvailable"] = True
            if quota_row is not None:
                result["tokens"] = float(quota_row[0])
                result["capacity"] = float(quota_row[1])
                result["rate"] = float(quota_row[2])
            if daily_row is not None:
                result["dailyUsed"] = int(daily_row[0])
            if rate_row is not None:
                result["ceiling"] = float(rate_row[1])
                result["aimdRate"] = float(rate_row[0])
        except Exception as e:  # noqa: BLE001 - 快照绝不抛
            _warn_db(key, "快照读取", e)

    # 库读不到（或本就没启用）时用进程内状态补齐，让快照仍然可读
    local_bucket = _LOCAL_BUCKETS.get(key)
    if local_bucket is not None:
        if result["tokens"] is None:
            result["tokens"] = float(local_bucket.get("tokens", 0.0))
        if result["capacity"] is None:
            result["capacity"] = float(local_bucket.get("capacity", 0.0))
        if result["rate"] is None:
            result["rate"] = float(local_bucket.get("rate", 0.0))

    local_daily = _LOCAL_DAILY.get(key)
    if result["dailyUsed"] == 0 and local_daily is not None:
        if local_daily.get("day") == time.strftime("%Y-%m-%d"):
            result["dailyUsed"] = int(local_daily.get("used", 0))

    local_aimd = _LOCAL_AIMD.get(key)
    if local_aimd is not None:
        if result["ceiling"] <= 0:
            result["ceiling"] = float(local_aimd.get("ceiling", 0.0))
        if result["aimdRate"] is None:
            result["aimdRate"] = float(local_aimd.get("rate", result["ceiling"]))

    # aimdRate 仍然缺失 ⇒ 说明"这个桶还没被限流过"，语义上等于上限（见 effective_rate）
    if result["aimdRate"] is None:
        result["aimdRate"] = result["ceiling"]

    return result
