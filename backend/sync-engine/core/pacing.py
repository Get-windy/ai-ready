"""流量整形（与具体源平台无关的「合法限速 + 抖动」）

为什么要有这个模块
------------------
外部平台接入时，最容易做错的两件事是：

1. **匀速猛打**：翻页之间零间隔，短时间内把对方接口打满，触发限流甚至封禁；
2. **写死参数**：延迟/并发散落在各 adapter 里，一台机器上要临时降速只能改代码重启。

本模块只做**合法的礼貌性限速**：微抖动、突发休息、翻页间隔抖动、以及 429 后的
详情并发退让。**不做** UA / 指纹 / 代理轮换这类规避识别的手段 —— 那些不属于
"限速"，也不该由同步引擎负责。

三个档位（conservative / balanced / fast）
------------------------------------------
| profile      | 微抖动 ms | 每 N 次休息 | 休息秒 | 翻页倍数  | 详情并发上限 |
|--------------|-----------|-------------|--------|-----------|--------------|
| conservative | 0~300     | 200         | 5~20   | 0.8~1.6   | 6            |
| balanced     | 0~150     | 400         | 3~10   | 0.9~1.3   | 8            |
| fast         | 0~80      | 800         | 1~5    | 1.0~1.2   | 12           |

环境变量在**每次调用时读取**（不缓存），这样单测热调、线上临时降速都不需要重启：

    SYNC_TRAFFIC_PROFILE          档位，默认 conservative
    SYNC_PACING_ENABLED           1/0，默认 1
    SYNC_MICRO_JITTER_MS_MAX      覆盖微抖动上限
    SYNC_BURST_EVERY              覆盖「每 N 次休息」
    SYNC_BURST_PAUSE_MIN/MAX      覆盖休息秒区间
    SYNC_PAGE_FACTOR_MIN/MAX      覆盖翻页倍数区间
    SYNC_DETAIL_CONCURRENCY_MAX   覆盖详情并发上限

非法值一律回落档位默认并记一条 warning；同一个「变量 + 值」60 秒内不重复告警
（避免每页都刷一行日志把日志淹掉）。

并发模型
--------
只有**单事件循环**在用：不存在多线程写同一份状态，`before_request` 里的
计数是 `count += 1` 这种不可被打断的操作（没有 await 夹在中间），所以不加锁。
唯一要小心的 `await asyncio.sleep` 都在状态更新之后，不会把中间态暴露出去。
"""
from __future__ import annotations

import asyncio
import os
import random
import time
from typing import Dict, Tuple

from loguru import logger

# ---------------------------------------------------------------------------
# 档位常量
# ---------------------------------------------------------------------------

PROFILE_ENV = "SYNC_TRAFFIC_PROFILE"
ENABLED_ENV = "SYNC_PACING_ENABLED"

MICRO_JITTER_ENV = "SYNC_MICRO_JITTER_MS_MAX"
BURST_EVERY_ENV = "SYNC_BURST_EVERY"
BURST_PAUSE_MIN_ENV = "SYNC_BURST_PAUSE_MIN"
BURST_PAUSE_MAX_ENV = "SYNC_BURST_PAUSE_MAX"
PAGE_FACTOR_MIN_ENV = "SYNC_PAGE_FACTOR_MIN"
PAGE_FACTOR_MAX_ENV = "SYNC_PAGE_FACTOR_MAX"
DETAIL_CONCURRENCY_ENV = "SYNC_DETAIL_CONCURRENCY_MAX"

DEFAULT_PROFILE = "conservative"
FALLBACK_PROFILE = "conservative"

#: 档位 -> 参数。键名与下方环境变量一一对应，方便统一覆盖。
PROFILES: Dict[str, Dict[str, float]] = {
    "conservative": {
        "micro_jitter_ms_max": 300.0,
        "burst_every": 200.0,
        "burst_pause_min": 5.0,
        "burst_pause_max": 20.0,
        "page_factor_min": 0.8,
        "page_factor_max": 1.6,
        "detail_concurrency_max": 6.0,
    },
    "balanced": {
        "micro_jitter_ms_max": 150.0,
        "burst_every": 400.0,
        "burst_pause_min": 3.0,
        "burst_pause_max": 10.0,
        "page_factor_min": 0.9,
        "page_factor_max": 1.3,
        "detail_concurrency_max": 8.0,
    },
    "fast": {
        "micro_jitter_ms_max": 80.0,
        "burst_every": 800.0,
        "burst_pause_min": 1.0,
        "burst_pause_max": 5.0,
        "page_factor_min": 1.0,
        "page_factor_max": 1.2,
        "detail_concurrency_max": 12.0,
    },
}

#: 环境变量 -> 参数键
_ENV_TO_KEY: Tuple[Tuple[str, str], ...] = (
    (MICRO_JITTER_ENV, "micro_jitter_ms_max"),
    (BURST_EVERY_ENV, "burst_every"),
    (BURST_PAUSE_MIN_ENV, "burst_pause_min"),
    (BURST_PAUSE_MAX_ENV, "burst_pause_max"),
    (PAGE_FACTOR_MIN_ENV, "page_factor_min"),
    (PAGE_FACTOR_MAX_ENV, "page_factor_max"),
    (DETAIL_CONCURRENCY_ENV, "detail_concurrency_max"),
)

#: 各参数的合法下界（含）：微抖动可以为 0，其余必须为正。
_MIN_VALUE: Dict[str, float] = {
    "micro_jitter_ms_max": 0.0,
    "burst_every": 1.0,
    "burst_pause_min": 0.0,
    "burst_pause_max": 0.0,
    "page_factor_min": 0.0,
    "page_factor_max": 0.0,
    "detail_concurrency_max": 1.0,
}

#: 详情并发的硬下限：429 之后再怎么退也让 2 个详情请求在飞，
#: 退到 1 会让长尾请求把整轮同步拖成串行。
MIN_CONCURRENCY = 2

#: 连续成功多少次恢复 1 个并发
SUCCESS_STREAK_STEP = 20

#: 同一「变量 + 值」的告警去重窗口（秒）
_WARN_DEDUP_SECONDS = 60.0

# ---------------------------------------------------------------------------
# 内部状态（单事件循环，无锁）
# ---------------------------------------------------------------------------

_burst_count: int = 0          # before_request 的累计次数
_success_streak: int = 0       # 连续成功次数
_concurrency_limit: int | None = None  # 详情并发当前上限；None 表示尚未初始化
_profile_max_seen: int = 0     # 首次初始化时记住的档位上限（避免热改 env 后越界）

#: (env 名, 原值) -> 上次告警的 monotonic 时间
_warned_at: Dict[Tuple[str, str], float] = {}


def reset_for_tests() -> None:
    """把模块内状态清空（仅供单测；线上不需要调用）。"""
    global _burst_count, _success_streak, _concurrency_limit, _profile_max_seen
    _burst_count = 0
    _success_streak = 0
    _concurrency_limit = None
    _profile_max_seen = 0
    _warned_at.clear()


# ---------------------------------------------------------------------------
# 环境变量解析
# ---------------------------------------------------------------------------

def _warn_once(env_name: str, raw: str, message: str) -> None:
    """同一个「变量 + 值」60 秒内只告警一次。"""
    key = (env_name, raw)
    now = time.monotonic()
    last = _warned_at.get(key)
    if last is not None and now - last < _WARN_DEDUP_SECONDS:
        return
    _warned_at[key] = now
    # 清理过期的 key，避免长期运行后字典无限增长
    if len(_warned_at) > 64:
        for k in [k for k, ts in _warned_at.items() if now - ts >= _WARN_DEDUP_SECONDS]:
            _warned_at.pop(k, None)
    logger.warning(message)


def _read_float(env_name: str, default: float, min_value: float) -> float:
    """读一个浮点环境变量；未设置/空白 → default；非法/越界 → default + warning。"""
    raw = os.environ.get(env_name)
    if raw is None or not raw.strip():
        return default
    text = raw.strip()
    try:
        value = float(text)
    except (TypeError, ValueError):
        _warn_once(
            env_name, text,
            f"[pacing] {env_name}={text!r} 不是合法数字，回落默认值 {default}",
        )
        return default
    # nan / inf 不可用于 random.uniform，也一律当非法
    if value != value or value in (float("inf"), float("-inf")):
        _warn_once(
            env_name, text,
            f"[pacing] {env_name}={text!r} 不是有限数，回落默认值 {default}",
        )
        return default
    if value < min_value:
        _warn_once(
            env_name, text,
            f"[pacing] {env_name}={text!r} 小于下限 {min_value}，回落默认值 {default}",
        )
        return default
    return value


def profile() -> str:
    """当前档位名；非法/未设置 → conservative（非法值额外 warning）。"""
    raw = os.environ.get(PROFILE_ENV)
    if raw is None or not raw.strip():
        return DEFAULT_PROFILE
    name = raw.strip().lower()
    if name in PROFILES:
        return name
    _warn_once(
        PROFILE_ENV, raw.strip(),
        f"[pacing] {PROFILE_ENV}={raw.strip()!r} 不是已知档位 "
        f"({', '.join(PROFILES)})，回落 {FALLBACK_PROFILE}",
    )
    return FALLBACK_PROFILE


def enabled() -> bool:
    """是否启用限速。默认 1；0/false/no/off 都当关闭，其余非空值当开启。"""
    raw = os.environ.get(ENABLED_ENV)
    if raw is None or not raw.strip():
        return True
    text = raw.strip().lower()
    if text in ("0", "false", "no", "off"):
        return False
    return True


def _settings() -> Dict[str, float]:
    """取当前档位参数并应用环境变量覆盖，同时做区间自洽修正。"""
    base = dict(PROFILES[profile()])
    for env_name, key in _ENV_TO_KEY:
        base[key] = _read_float(env_name, base[key], _MIN_VALUE[key])

    # 区间自洽：min > max 时把两端对调（比起整组回默认，对调更贴近调用方意图）
    for lo_key, hi_key in (
        ("burst_pause_min", "burst_pause_max"),
        ("page_factor_min", "page_factor_max"),
    ):
        if base[lo_key] > base[hi_key]:
            _warn_once(
                f"{lo_key}|{hi_key}",
                f"{base[lo_key]}|{base[hi_key]}",
                f"[pacing] {lo_key}({base[lo_key]}) > {hi_key}({base[hi_key]})，已自动对调",
            )
            base[lo_key], base[hi_key] = base[hi_key], base[lo_key]

    # int 化的几个参数
    base["burst_every"] = max(1, int(base["burst_every"]))
    base["detail_concurrency_max"] = max(1, int(base["detail_concurrency_max"]))
    return base


# ---------------------------------------------------------------------------
# 对外接口
# ---------------------------------------------------------------------------

def page_delay(base: float) -> float:
    """翻页间隔：base 乘一个 [min_factor, max_factor] 的抖动倍数。

    base <= 0 直接返回 0（调用方本意就是不等待，别再抖出一个正延迟）。
    """
    try:
        base_value = float(base)
    except (TypeError, ValueError):
        return 0.0
    if base_value != base_value or base_value <= 0:
        return 0.0
    if not enabled():
        return base_value
    cfg = _settings()
    factor = random.uniform(cfg["page_factor_min"], cfg["page_factor_max"])
    delay = base_value * factor
    return delay if delay > 0 else 0.0


async def before_request() -> None:
    """每次对外请求前调用：先微抖动；每 burst_every 次再额外休息一次。

    顺序是「先计数再判断」，所以第 burst_every 次（默认第 200 次）才会休息，
    第一次请求只承担微抖动。
    """
    global _burst_count
    if not enabled():
        return
    cfg = _settings()
    _burst_count += 1
    count = _burst_count

    micro_ms = random.uniform(0.0, cfg["micro_jitter_ms_max"])
    await asyncio.sleep(micro_ms / 1000.0)

    if count % cfg["burst_every"] == 0:
        pause = random.uniform(cfg["burst_pause_min"], cfg["burst_pause_max"])
        logger.debug(
            f"[pacing] 已发出 {count} 次请求，休息 {pause:.1f}s（档位 {profile()}）"
        )
        await asyncio.sleep(pause)


def on_rate_limited() -> None:
    """收到 429：详情并发减半（不低于 MIN_CONCURRENCY），成功计数清零。"""
    global _concurrency_limit, _success_streak
    if not enabled():
        return
    cfg = _settings()
    ceiling = _profile_max_seen or cfg["detail_concurrency_max"]
    current = _concurrency_limit if _concurrency_limit is not None else ceiling
    new_limit = max(MIN_CONCURRENCY, current // 2)
    _concurrency_limit = new_limit
    _success_streak = 0
    logger.warning(
        f"[pacing] 命中限流，详情并发降到 {new_limit}（上限 {ceiling}）" if new_limit < current
        else f"[pacing] 命中限流，详情并发已在硬下限 {new_limit}（上限 {ceiling}）"
    )


def on_success() -> None:
    """连续成功后缓慢恢复并发：每 SUCCESS_STREAK_STEP 次 +1，到上限后清零计数。"""
    global _concurrency_limit, _success_streak, _profile_max_seen
    if not enabled():
        return
    cfg = _settings()
    ceiling = _profile_max_seen or cfg["detail_concurrency_max"]
    if _concurrency_limit is None:
        # 还没初始化过就按档位上限起步（这本身不算一次「成功恢复」）
        _profile_max_seen = ceiling
        _concurrency_limit = ceiling
        _success_streak = 0
        return

    _success_streak += 1
    if _success_streak < SUCCESS_STREAK_STEP:
        return
    _success_streak = 0
    if _concurrency_limit < ceiling:
        _concurrency_limit += 1
        logger.info(f"[pacing] 连续成功，详情并发恢复到 {_concurrency_limit}（上限 {ceiling}）")


def detail_concurrency(default: int = 0) -> int:
    """详情阶段允许的并发：min(default, 当前自适应上限)。

    首次调用时把上限初始化为 min(default, 档位上限)；之后由 on_rate_limited /
    on_success 调整。
    """
    global _concurrency_limit, _profile_max_seen
    try:
        default_value = int(default)
    except (TypeError, ValueError):
        default_value = 0

    if not enabled():
        return default_value

    cfg = _settings()
    ceiling = int(cfg["detail_concurrency_max"])

    if _concurrency_limit is None:
        # 首次初始化：上限取 min(调用方默认, 档位上限)
        _profile_max_seen = ceiling
        wanted = default_value if default_value > 0 else ceiling
        _concurrency_limit = max(1, min(wanted, ceiling))
    else:
        # 档位上限被热调高了：允许天花板上移（但不主动提升当前并发）
        if ceiling > _profile_max_seen:
            _profile_max_seen = ceiling

    result = min(default_value, _concurrency_limit) if default_value > 0 else _concurrency_limit
    return max(1, result)


def snapshot() -> dict:
    """当前整形状态快照（打点/排查用）。**绝不抛异常**。"""
    try:
        cfg = _settings()
        return {
            "profile": profile(),
            "enabled": enabled(),
            "concurrency_limit": (
                _concurrency_limit if _concurrency_limit is not None
                else int(cfg["detail_concurrency_max"])
            ),
            "burst_count": _burst_count,
            "success_streak": _success_streak,
        }
    except Exception as exc:  # noqa: BLE001 —— 快照用于可观测，绝不打断主流程
        return {
            "profile": DEFAULT_PROFILE,
            "enabled": False,
            "concurrency_limit": 0,
            "burst_count": 0,
            "success_streak": 0,
            "error": str(exc)[:200],
        }
