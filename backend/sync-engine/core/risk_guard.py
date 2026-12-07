"""
风控挑战识别 + 全局 kill switch（Risk Guard）

为什么要有这个模块
------------------
生产事故：源站 ql361 前面挂着腾讯 EdgeOne（WAF）。出口 IP 异常、频繁登录、
高频请求都会触发安全策略 —— 轻则限流，重则弹验证码（挑战页）、锁号。
一旦进了「挑战页/风控提示」状态，**继续请求就是在给风控累积证据**：
每多打一次，锁号的风险就多一分，而且源站那边的判定是滚雪球式的。

所以这里只做一件事：**识别到挑战就立刻全停**，并且必须**人工复位**。

    · 停得越早，等于救账号；晚停一次，可能要多等半天解封；
    · 自动恢复是错的：源站风控有多久的记忆、IP 是否还在名单里，我们一无所知，
      自动放行就是拿账号去试探。默认 `SYNC_RISK_GUARD_COOLDOWN_SECONDS=0`
      = 只能人工 `reset()`。

组成
----
1. **识别（纯函数，无副作用、不抛）**
   `classify_http_response()` —— 看 HTTP 状态/类型/正文；
   `classify_business_error()` —— 看源站 `type=error` 的 msg。
2. **状态（kill switch 本身）**
   进程内 `_STATE` + `threading.Lock`（会被多线程/多协程同时读）；
   `ensure_clear()` 是**所有外发请求前的闸门**，tripped 就抛 `RiskControlError`。
3. **持久化（尽力而为，绝不阻塞 kill switch）**
   `runtime/risk_guard.json`（原子写：先 `.tmp` 再 `os.replace`）+
   表 `sync_engine_guard`（多副本共享：一个副本识别到，别的副本下一个轮询周期也停）。
   两者任一失败都只 warning —— **kill switch 的生效不依赖持久化**。

明确的口径
----------
* **429 不算风控挑战**：限流有另一套（令牌桶 + `Retry-After` 退避 + 熔断，
  见 ql361/client.py），把它也算成 kill switch 会让一次正常限流停掉整个引擎。
* **普通业务错误绝不触发**：`参数错误`/`单据不存在`/`权限不足` 必须返回 False。
  「宁可误停不可漏停」的前提是先把「误停」的范围锁死在真风控短语上，
  误停了没人敢复位，等于引擎永久停摆。
* **不落任何凭据**：文件/表里只存 reason / detail（截断）/ 时间，绝不存
  账号、口令、token —— 这东西是会被拷走排查的。

集成方怎么用
------------
    # 发请求前（每一轮外发请求之前，成本是一次字典查 + 最多 5 秒一次的 DB 轮询）
    await risk_guard.ensure_clear()
    resp = await http.get(url)
    hit, reason = risk_guard.classify_http_response(
        resp.status_code, resp.headers.get("content-type"), (await resp.text())[:4000])
    if hit:
        await risk_guard.trip("global", reason, detail=f"...")

    # 源站 type=error 的分支
    hit, reason = risk_guard.classify_business_error(msg)
    if hit:
        await risk_guard.trip("global", reason, detail=msg)

    # 人工复位（只允许人来做）
    await risk_guard.reset("global", actor="ops@xx")
"""
from __future__ import annotations

import asyncio
import json
import os
import threading
import time
from datetime import datetime
from pathlib import Path
from typing import Any, Dict, Optional, Tuple

from loguru import logger

from config import settings

__all__ = [
    "RiskControlError",
    "classify_http_response",
    "classify_business_error",
    "init_schema",
    "ensure_clear",
    "trip",
    "reset",
    "snapshot",
    "reset_local_state",
    "is_tripped",
    "enabled",
    "state_file_path",
]

# 默认 key：全局 kill switch（按 key 分组只是为了给「只停某个租户/配置」留扩展位）
DEFAULT_KEY = "global"

# 写库/写文件时 detail 的截断长度。风控页正文可能是几 KB HTML，原样入库既占空间
# 也没人看；前 200 字足够定位（HTTP 状态、WAF 关键字都在开头）。
_DETAIL_MAX = 2000

# DB 里的时间戳统一用 UTC（timestamptz），避免多副本跨时区读出来不一致
_TABLE = "sync_engine_guard"

_DDL = f"""
CREATE TABLE IF NOT EXISTS {_TABLE} (
    guard_key  text PRIMARY KEY,
    tripped    boolean NOT NULL DEFAULT false,
    reason     text,
    detail     text,
    tripped_at timestamptz,
    reset_at   timestamptz,
    reset_by   text,
    updated_at timestamptz NOT NULL DEFAULT now()
)
"""

_UPSERT_SQL = f"""
INSERT INTO {_TABLE} AS g
       (guard_key, tripped, reason, detail, tripped_at, reset_at, reset_by, updated_at)
VALUES (:key, :tripped, :reason, :detail, :tripped_at, :reset_at, :reset_by, :now)
ON CONFLICT (guard_key) DO UPDATE
   SET tripped    = EXCLUDED.tripped,
       reason     = EXCLUDED.reason,
       detail     = EXCLUDED.detail,
       tripped_at = CASE WHEN EXCLUDED.tripped THEN EXCLUDED.tripped_at
                         ELSE g.tripped_at END,   -- 复位时保留「当初是什么触发的」
       reset_at   = EXCLUDED.reset_at,
       reset_by   = EXCLUDED.reset_by,
       updated_at = EXCLUDED.updated_at
"""

_SELECT_SQL = f"""
SELECT guard_key, tripped, reason, detail, tripped_at, reset_at, reset_by, updated_at
  FROM {_TABLE}
 WHERE guard_key = :key
"""

# 只在「复位」时用：三值逻辑挡 NULL，把行数反馈出来便于确认真的写到了
_RESET_SQL = f"""
UPDATE {_TABLE}
   SET tripped = false, reset_at = :now, reset_by = :actor, updated_at = :now
 WHERE guard_key = :key
   AND tripped IS DISTINCT FROM false
"""


# ══════════════════════════════════════════════════════════════════
# 异常
# ══════════════════════════════════════════════════════════════════


class RiskControlError(Exception):
    """
    风控闸门关着时抛出的异常（**调用方不得重试**）。

    `key` / `reason` / `detail` 三个属性是给日志与上层组装错误信息用的：
    上层要把「这是风控停机、需人工复位」明确告知用户，而不是退化成一条
    「同步失败，请重试」—— 那种提示会让人反复点重试，把账号彻底打没。
    """

    def __init__(self, key: str, reason: str, detail: str = "") -> None:
        self.key = str(key)
        self.reason = str(reason or "")
        self.detail = str(detail or "")
        super().__init__(self._message())

    def _message(self) -> str:
        msg = f"风控停机中（key={self.key}，原因={self.reason or '未记录'}）"
        if self.detail:
            msg += f"；明细={self.detail[:200]}"
        return msg + "。已停止所有外发请求，需人工复位后才能继续同步。"

    def __str__(self) -> str:  # pragma: no cover - 就被 _message 覆盖，这里保证稳定
        return self._message()


# ══════════════════════════════════════════════════════════════════
# 识别规则（纯函数：无 IO、无副作用、绝不抛）
# ══════════════════════════════════════════════════════════════════

# 业务类风控（源站 `type=error` 的 msg）**只认**这些短语。这张表刻意保守：
# 多一个词就多一类误停，而业务错误在同步里每天都会出现（参数不合法、单据被删）。
_BUSINESS_PATTERNS: Tuple[Tuple[str, Tuple[str, ...]], ...] = (
    (
        "验证码/人机验证",
        ("验证码", "人机验证", "安全验证", "滑动验证", "captcha", "verify you are human"),
    ),
    (
        "访问受限/账号异常",
        ("访问受限", "账号异常", "登录异常", "禁止访问", "access denied", "forbidden"),
    ),
    (
        # ⚠️ 这里刻意**不**收「请求过于频繁 / rate limit」这类纯限流短语：
        # 它们对应的是 429/退避，由 quota + Retry-After + 熔断处理；
        # 若也算成 kill switch，一次正常突发就会把整个引擎停到人工复位，
        # 属于把「限流」误判成「封号」。只有源站明确说验证码/账号异常/风控，
        # 才是「继续请求会加重封号」的信号。
        "风控拦截",
        ("风险控制", "风控", "risk control", "风险操作"),
    ),
)

# WAF/安全策略层的短语：EdgeOne 的拦截页、Cloudflare 的 "Just a moment"、
# 通用的 403 页文案都在这。「风险」二字**故意不单独匹配** —— 源站的业务字段里
# 就有「风险等级」「风险提示」，单独匹配会天天误停。
_WAF_PATTERNS: Tuple[Tuple[str, Tuple[str, ...]], ...] = (
    ("WAF/安全策略", (
        "安全策略", "edgeone", "restricted access", "just a moment",
        "access denied", "forbidden", "cloudflare", "web application firewall",
        "禁止访问", "拦截",
    )),
    ("验证码/人机验证", (
        "验证码", "人机验证", "安全验证", "滑动验证", "captcha", "challenge",
        "verify you are human", "verify you are a human", "安全检查",
    )),
    ("访问受限/账号异常", (
        "访问异常", "访问受限", "请求过于频繁", "操作频繁", "操作过于频繁",
        "账号异常", "登录异常", "too many requests", "rate limit",
        "unusual traffic", "ip 已被限制", "ip已被限制",
    )),
    ("风控拦截", ("风险控制", "风控", "risk control")),
)

# 挑战页一定是**网页**：HTML 的痕迹（标签/文档声明/内联脚本）出现才算「HTML 正文」，
# 用来兜住「WAF 拦了但 content-type 给的是 text/plain」这类脏响应。
_HTML_MARKERS = ("<html", "<!doctype", "<head", "<body", "<title", "<script")

# status 命中这些就说明「本该是 API 响应，却回了网页/被拦」：
#   403 权限/拦截、405 拦掉 POST、412 前置条件（部分 WAF 用）、
#   567 腾讯 EdgeOne 的自定义拦截码（见 adapters/sources/ql361/auth.py）。
_BLOCKED_STATUS = (403, 405, 412, 567)

# 限流：**明确不算风控挑战**（有独立的令牌桶/Retry-After/熔断在管）
_RATE_LIMIT_STATUS = 429


def _is_html(content_type: Optional[str], body: Optional[str]) -> bool:
    """这段响应看起来是不是网页（content-type 或正文痕迹任一命中即算）"""
    if content_type and "text/html" in str(content_type).lower():
        return True
    if not body:
        return False
    head = str(body)[:4096].lower()
    return any(marker in head for marker in _HTML_MARKERS)


def _match(patterns: Tuple[Tuple[str, Tuple[str, ...]], ...], text: str) -> str:
    """
    在一段文本里找风控短语，返回**分类名**（找不到返回空串）。

    按分类顺序取第一个命中：同一段文本可能同时含「验证码」与「EdgeOne」，
    先命中哪个类别就把 reason 归到哪类 —— 顺序 = 从「最需要人立刻动手」排到「最泛化」。
    """
    low = text.lower()
    for label, words in patterns:
        for word in words:
            if word in low:
                return label
    return ""


def _reason_http(status: int, content_type: Optional[str], body: str) -> str:
    """给 HTTP 命中拼一个可定位的 reason：`分类（HTTP 567 / text/html）`"""
    label = _match(_WAF_PATTERNS, body) or "WAF/安全策略"
    ctype = (content_type or "").split(";")[0].strip()[:40] or "未知类型"
    return f"{label}（HTTP {status} / {ctype}）"


def classify_http_response(
    status: int,
    content_type: Optional[str],
    body: Optional[str],
) -> Tuple[bool, str]:
    """
    判断一次 HTTP 响应是不是**风控挑战页/风控拦截**。

    触发条件（满足任一）：

    1. `status ∈ (403, 405, 412, 567)` 且（content_type 含 text/html **或**
       正文命中挑战关键词）—— 这几个码本身就是「被拦住」，再叠一层网页/关键词证据；
    2. `status` 是 2xx（含 204/206 等）但返回的是 **text/html** 且正文命中挑战关键词
       —— API 本该回 JSON，回了网页说明请求被中间设备接管了。这是误伤面最大的一条，
       所以要求「既是 HTML 又有关键词」双条件，光有 HTML 不放行也不触发。

    明确**不算**风控：
    * `429`：限流由令牌桶 + Retry-After + 熔断处理（见 ql361/client.py），
      把它算成 kill switch 会让一次正常限流停掉整个引擎；
    * 其它状态码即使正文含关键词也不算（避免把业务里提到「风控」二字的
      正常接口返回当成挑战）。

    Args:
        status: HTTP 状态码
        content_type: 响应头 content-type（可为 None）
        body: 响应正文（建议截断到几 KB；本函数内部也只看前 4096 字判断 HTML）

    Returns:
        `(是否风控, reason)`；未命中返回 `(False, "")`。**绝不抛异常** ——
        它是请求链路上的每响应调用，识别器自己出错不能把同步搞挂。
    """
    try:
        code = int(status)
    except (TypeError, ValueError):
        return False, ""
    if code == _RATE_LIMIT_STATUS:
        logger.debug("HTTP 429 属限流（由配额/退避处理），不计风控挑战")
        return False, ""

    text = str(body or "")
    html = _is_html(content_type, text)

    # ── ① 拦截状态码：网页 或 关键词，任一命中 ──
    if code in _BLOCKED_STATUS:
        if html:
            return True, _reason_http(code, content_type, text)
        label = _match(_WAF_PATTERNS, text)
        if label:
            return True, f"{label}（HTTP {code}）"
        return False, ""

    # ── ② 2xx 但回了网页，且正文是挑战文案 ──
    if 200 <= code < 300:
        if html:
            label = _match(_WAF_PATTERNS, text)
            if label:
                return True, f"{label}（HTTP {code} 返回网页而非 API JSON）"
        return False, ""

    return False, ""


def classify_business_error(message: Optional[str]) -> Tuple[bool, str]:
    """
    判断源站 `type=error` 的 msg 是不是**风控提示**。

    只匹配明确的风控短语（见 `_BUSINESS_PATTERNS`）：

        验证码 / 人机验证 / 安全验证 / 滑动验证 / 访问受限 / 账号异常 /
        登录异常 / 禁止访问 / 风险控制 / 风控 / 请求过于频繁 / 操作频繁

    普通业务错误 —— **参数错误、单据不存在、权限不足** —— 一律返回 False。
    这条底线比「宁可误停」更重要：业务错误每天都有，误停一次就是整引擎停摆
    加一次人工复位，久了没人敢相信这个开关。

    Args:
        message: 源站返回的 msg（可为 None）

    Returns:
        `(是否风控, reason)`；未命中返回 `(False, "")`。绝不抛。
    """
    try:
        text = str(message or "").strip()
    except Exception:  # noqa: BLE001 - 兜住奇怪的 __str__
        return False, ""
    if not text:
        return False, ""
    label = _match(_BUSINESS_PATTERNS, text)
    if not label:
        return False, ""
    return True, f"{label}（源站业务错误）"


# ══════════════════════════════════════════════════════════════════
# 配置读取（每次现读环境变量：测试要在同一进程里改它）
# ══════════════════════════════════════════════════════════════════


def _env_float(name: str, default: float) -> float:
    """读一个浮点环境变量；非法值回落默认并 debug（配置错不该让 kill switch 变哑）"""
    raw = os.environ.get(name)
    if raw is None or str(raw).strip() == "":
        return default
    try:
        return float(raw)
    except (TypeError, ValueError):
        logger.debug("环境变量 {} 不是数字（{}），按默认 {} 处理", name, raw, default)
        return default


def enabled() -> bool:
    """
    是否启用风控识别 / 停机（环境变量 ``SYNC_RISK_GUARD``，默认启用）。

    只用于「应急关闭识别」：关闭后 `ensure_clear` 不再拦请求、`classify_*` 的结果
    也不应再被调用方拿来 trip。**不建议关闭** —— 源站风控不会因为我们不识别而停止，
    关闭只是把「停下来等人处理」换成「继续打、直到被锁」。
    """
    raw = (os.environ.get("SYNC_RISK_GUARD") or "1").strip().lower()
    return raw not in ("0", "false", "no", "off")


def _db_enabled() -> bool:
    """
    是否启用数据库那一路持久化。

    `SYNC_GUARD_DB_ENABLED=0` 时**完全只走本地**（文件 + 内存）—— 单测用，
    也用于「DB 不可用的降级部署」：kill switch 只在单副本内生效，但至少不会哑。
    """
    return os.environ.get("SYNC_GUARD_DB_ENABLED", "1").strip().lower() not in (
        "0", "false", "no", "off",
    )


def _poll_seconds() -> float:
    """DB 轮询间隔（秒）：未 tripped 时最多这么久查一次别的副本状态"""
    return max(0.0, _env_float("SYNC_GUARD_POLL_SECONDS", 5.0))


def _cooldown_seconds() -> float:
    """
    自动复位冷却时间（秒）。**默认 0 = 只能人工复位**。

    为什么默认 0：源站风控记住我们多久、IP 还在不在名单里，我们无从得知；
    自动放行等于拿账号去试探对方的判定，赌错一次就是锁号。
    """
    return max(0.0, _env_float("SYNC_RISK_GUARD_COOLDOWN_SECONDS", 0.0))


def state_file_path() -> Path:
    """
    本地状态文件路径：`<project_root>/runtime/risk_guard.json`，
    `SYNC_GUARD_STATE_FILE` 可覆盖（测试指到临时目录）。

    ⚠️ 每次现算而**不是**模块级常量：测试会在运行中改环境变量。
    """
    override = os.environ.get("SYNC_GUARD_STATE_FILE", "").strip()
    if override:
        return Path(override)
    root = getattr(settings, "project_root", None)
    if root is None:                                    # 理论上不会发生
        root = Path(__file__).resolve().parent.parent
    return Path(root) / "runtime" / "risk_guard.json"


# 时间格式：带时区的 ISO（多副本/跨时区读同一份文件时不会被当成本地时间）
_TS_FORMAT = "%Y-%m-%dT%H:%M:%S%z"


def _now_iso() -> str:
    return datetime.now().astimezone().strftime(_TS_FORMAT)


def _parse_db_ts(value: Any) -> str:
    """DB 时间戳 → 与本地同格式的 ISO 字符串（snapshot 里两种来源格式要一致）"""
    if value is None:
        return ""
    if isinstance(value, datetime):
        try:
            return value.astimezone().strftime(_TS_FORMAT)
        except Exception:  # noqa: BLE001 - 极端值（溢出）不该让 snapshot 抛
            return value.isoformat()
    return str(value)


# ══════════════════════════════════════════════════════════════════
# 进程内状态（kill switch 本体）
# ══════════════════════════════════════════════════════════════════

# {key: {tripped, reason, detail, tripped_at, reset_at, reset_by}}
# ⚠️ 用 threading.Lock 而不是 asyncio.Lock：本模块会被同步函数（如 API 线程、
#    healthz、运维脚本）和协程同时读，asyncio.Lock 在非事件循环线程里根本用不了。
_STATE: Dict[str, Dict[str, Any]] = {}
_LOCK = threading.Lock()

# 上次 DB 轮询的 monotonic 时间（key → 时间）：未 tripped 时按间隔轮询，
# 否则每个请求都要一次 SELECT，把 DB 打成新的瓶颈。
_LAST_POLL: Dict[str, float] = {}

# 最近一次访问 DB 是否成功（只给 snapshot 的 dbAvailable 字段用）
_DB_AVAILABLE: bool = True

# 最近一次「DB 读取失败」告警的 monotonic 时间。ensure_clear 每 5 秒轮询一次，
# DB 长时间不可用时不节流会把日志刷爆，真正有用的那几行反而被埋掉。
_DB_WARN_AT: float = 0.0

# 进程内串行化 DB 轮询：多协程同时进 ensure_clear 时只让一个去查。
# 懒建（模块导入时还没有事件循环），且按 loop 换新 —— Py3.10+ 的 asyncio.Lock
# 绑定创建它的 loop，跨 loop 复用会直接抛 RuntimeError（单测每个用例都是新 loop）。
_DB_IO_LOCK: Optional[asyncio.Lock] = None
_LOOP_TAG: Any = None


def _db_io_lock() -> asyncio.Lock:
    """
    取事件循环内的 DB 轮询锁。

    `asyncio.Lock` 在协程之外（没有 running loop 时）不能直接构造并复用，
    所以这里必须**在协程里**调用；万一没有运行中的循环，返回一把临时锁
    （用一次就丢，等价于不串行化 —— 也比抛异常好）。
    """
    global _DB_IO_LOCK, _LOOP_TAG
    try:
        loop = asyncio.get_running_loop()
    except RuntimeError:                                # 同步上下文：不串行化
        return asyncio.Lock()
    if _DB_IO_LOCK is None or _LOOP_TAG is not loop:
        _DB_IO_LOCK = asyncio.Lock()
        _LOOP_TAG = loop
    return _DB_IO_LOCK


def _blank_entry() -> Dict[str, Any]:
    """一条「未 tripped」的状态记录（字段齐全，便于 snapshot 直接展开）"""
    return {
        "tripped": False,
        "reason": "",
        "detail": "",
        "tripped_at": "",
        "reset_at": "",
        "reset_by": "",
    }


def _read_state(key: str) -> Dict[str, Any]:
    """读某个 key 的状态（返回副本，调用方随便改不会污染全局）"""
    with _LOCK:
        entry = _STATE.get(key)
        return dict(entry) if entry else _blank_entry()


def is_tripped(key: str = DEFAULT_KEY) -> bool:
    """
    **纯本地**判断当前是否处于风控停机（不查库、不抛）。

    给「非外发路径」用：日志装饰、状态页、调度器快速跳过某个配置。
    真正决定「能不能发请求」的必须是 `ensure_clear()`（它还会同步 DB 状态）。
    """
    return bool(_read_state(key).get("tripped"))


def _set_local(key: str, **fields: Any) -> None:
    """更新本地状态（加锁；只覆盖给出的字段）"""
    with _LOCK:
        entry = _STATE.setdefault(key, _blank_entry())
        entry.update(fields)


def reset_local_state() -> None:
    """
    清空**进程内**状态（测试用；运维脚本里「认为已经人工处理完」也可用）。

    刻意**不去读文件/DB 重新加载**：这个函数唯一正当的用途是
    「本进程什么都别记得了」。若它顺手把 DB 里别的副本的三次 tripped 灌回来，
    调用方（单测、应急脚本）会看到一个「刚清完又立刻停机」的诡异状态。
    多副本的真状态由 `ensure_clear()` 的轮询负责同步。
    """
    global _DB_AVAILABLE
    with _LOCK:
        _STATE.clear()
        _LAST_POLL.clear()
    _DB_AVAILABLE = True
    logger.debug("风控守卫：进程内状态已清空")


# ══════════════════════════════════════════════════════════════════
# 本地文件持久化
# ══════════════════════════════════════════════════════════════════


def _load_file() -> Dict[str, Any]:
    """
    读状态文件。文件不存在/读坏了都只 debug —— 状态文件是可重建的缓存，
    不是权威状态（权威在内存与 DB）；一个坏 JSON 绝不能挡住引擎启动。
    """
    path = state_file_path()
    try:
        raw = path.read_text(encoding="utf-8")
    except FileNotFoundError:
        return {}
    except Exception as e:  # noqa: BLE001
        logger.debug("风控状态文件读取失败（忽略）: {} {}", path, e)
        return {}
    try:
        data = json.loads(raw)
    except (json.JSONDecodeError, TypeError):
        logger.warning("风控状态文件不是合法 JSON，忽略（{}）", path)
        return {}
    keys = data.get("keys") if isinstance(data, dict) else None
    return keys if isinstance(keys, dict) else {}


def _write_file() -> None:
    """
    把**全部 key 的当前状态**原子写盘。

    原子性：先写 `xxx.tmp` 再 `os.replace`（同分区 rename 是原子的）。
    直接覆写原文件的话，进程在写到一半被杀会留下半截 JSON —— 下次启动读不出来，
    恰好在「刚停机」这种最需要保留状态的时刻丢信息。

    失败**只 warning**：写不了盘不影响内存里的 kill switch 生效。
    """
    path = state_file_path()
    with _LOCK:
        keys = {k: dict(v) for k, v in _STATE.items()}
    payload = {
        "version": 1,
        "updated_at": _now_iso(),
        # 只存原因/时间/明细，**绝不存任何凭据**
        "keys": keys,
    }
    tmp = None
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = f"{path}.tmp"
        with open(tmp, "w", encoding="utf-8") as fp:
            json.dump(payload, fp, ensure_ascii=False, indent=2)
            fp.flush()
            os.fsync(fp.fileno())
        os.replace(tmp, path)
    except Exception as e:  # noqa: BLE001 - 持久化失败不能阻止 kill switch
        logger.warning("风控状态写文件失败（内存状态仍然生效）: {} {}", path, e)
        if tmp:
            try:
                os.unlink(tmp)
            except OSError:
                pass


# ══════════════════════════════════════════════════════════════════
# 数据库持久化（多副本共享，全部失败只 warning）
# ══════════════════════════════════════════════════════════════════


async def init_schema() -> None:
    """
    幂等建表 `sync_engine_guard`（多副本各自启动时都会调，重复执行无害）。

    <p>为什么落库：单副本时状态文件就够了，但引擎发生过「容器重启 / 新旧进程并存」，
    文件在容器里是**每个 pod 一份**。一旦某个副本识别到挑战并自行重启，
    新进程读到的是自己的本地文件（可能是空的），于是又对外发请求 ——
    而源站那边风控的记忆还在。表是唯一跨副本、跨重启都认的地方。</p>

    <p>失败**只 warning**：没建好表时本模块退化成「仅本地 kill switch」，
    仍然能停住当前进程的外发请求 —— 这比因为建表失败而整个引擎起不来好得多。
    调用方（main.py）不必 try，本函数不抛。</p>
    """
    if not _db_enabled():
        logger.debug("风控守卫：SYNC_GUARD_DB_ENABLED=0，跳过建表（仅本地持久化）")
        return
    try:
        from core.db import get_session_factory         # 惰性 import：避免循环依赖
        from sqlalchemy import text as sql_text

        factory = get_session_factory()
        async with factory() as session:
            await session.execute(sql_text(_DDL))
            await session.commit()
        logger.info("风控守卫：表 {} 已就绪", _TABLE)
    except Exception as e:  # noqa: BLE001 - 建表失败不能挡住引擎启动
        logger.warning("风控守卫：建表 {} 失败（退化为仅本地持久化）: {}",
                       _TABLE, str(e)[:200])


async def _db_fetch(key: str) -> Optional[Dict[str, Any]]:
    """
    读一行。返回 None = 「这一行不存在」（或 DB 不可用）。

    ⚠️ 「不存在」与「DB 挂了」在这里合并返回值，但**语义可以合并**：
    两者都意味着「没有证据说明别的副本停了」—— 不能因为查不到就把自己停掉。
    区别只在日志：异常走 `_DB_AVAILABLE=False`，调用方能看到 snapshot 里 dbAvailable。
    """
    global _DB_AVAILABLE, _DB_WARN_AT
    try:
        from core.db import get_session_factory
        from sqlalchemy import text as sql_text

        factory = get_session_factory()
        async with factory() as session:
            row = (await session.execute(sql_text(_SELECT_SQL), {"key": key})).mappings().first()
        _DB_AVAILABLE = True
        return dict(row) if row else None
    except Exception as e:  # noqa: BLE001
        _DB_AVAILABLE = False
        now = time.monotonic()
        if now - _DB_WARN_AT >= 60.0:
            _DB_WARN_AT = now
            logger.warning("风控守卫：读取 DB 状态失败（本次按本地状态处理，60s 内不重复告警）: {}",
                           str(e)[:200])
        else:
            logger.debug("风控守卫：读取 DB 状态失败（已节流）: {}", str(e)[:160])
        return None


async def _db_upsert(
    key: str,
    *,
    tripped: bool,
    reason: str = "",
    detail: str = "",
    reset_by: str = "",
) -> None:
    """写一行（INSERT ... ON CONFLICT）；失败只 warning，绝不上抛"""
    global _DB_AVAILABLE
    if not _db_enabled():
        return
    now = datetime.now().astimezone()
    params = {
        "key": key,
        "tripped": bool(tripped),
        "reason": (reason or "")[:500],
        "detail": (detail or "")[:_DETAIL_MAX],
        "tripped_at": now if tripped else None,
        "reset_at": None if tripped else now,
        "reset_by": (None if tripped else (reset_by or "manual")),
        "now": now,
    }
    try:
        from core.db import get_session_factory
        from sqlalchemy import text as sql_text

        factory = get_session_factory()
        async with factory() as session:
            await session.execute(sql_text(_UPSERT_SQL), params)
            await session.commit()
        _DB_AVAILABLE = True
    except Exception as e:  # noqa: BLE001
        _DB_AVAILABLE = False
        logger.warning("风控守卫：写入 DB 状态失败（本地状态仍然生效）: {}", str(e)[:200])


async def _db_reset(key: str, actor: str) -> bool:
    """复位时写库；返回是否真的改到了行（表不存在/DB 不可用 → False）"""
    global _DB_AVAILABLE
    if not _db_enabled():
        return False
    try:
        from core.db import get_session_factory
        from sqlalchemy import text as sql_text

        now = datetime.now().astimezone()
        factory = get_session_factory()
        async with factory() as session:
            result = await session.execute(
                sql_text(_RESET_SQL), {"key": key, "now": now, "actor": actor or "manual"}
            )
            await session.commit()
        _DB_AVAILABLE = True
        return bool(getattr(result, "rowcount", 0))
    except Exception as e:  # noqa: BLE001
        _DB_AVAILABLE = False
        logger.warning("风控守卫：复位写 DB 失败（本地已复位）: {}", str(e)[:200])
        return False


# ══════════════════════════════════════════════════════════════════
# kill switch：闸门 / 置位 / 复位 / 快照
# ══════════════════════════════════════════════════════════════════


def _raise_for(key: str, entry: Dict[str, Any]) -> None:
    """按本地状态抛 RiskControlError（供 ensure_clear 与别处复用）"""
    raise RiskControlError(
        key, str(entry.get("reason") or ""), str(entry.get("detail") or ""),
    )


async def ensure_clear(key: str = DEFAULT_KEY) -> None:
    """
    **所有外发请求前的闸门**：风控停机中则抛 `RiskControlError`。

    行为：

    1. 本地已 tripped：先看**自动复位冷却**（`SYNC_RISK_GUARD_COOLDOWN_SECONDS`，
       默认 0 = 永不自愈）—— 冷却已过则自动 `reset()` 放行，否则抛；
    2. 本地未 tripped：最多每 `SYNC_GUARD_POLL_SECONDS`（默认 5 秒）查一次 DB，
       把**别的副本**的 tripped 同步到本地（多副本里一个 pod 识别到、其它 pod 立刻跟着停）；
       DB 异常只 warning，**不抛、不放行也不阻止**的语义是「按本地状态决定」；
    3. 查询拿到 tripped 后**复查一次本地**：轮询期间别的协程可能已经 trip 了，
       以本地最新一次为准（trip 的优先级永远高于一次过期的查询结果）。

    Raises:
        RiskControlError: 风控停机中。
    """
    if not key:
        key = DEFAULT_KEY

    entry = _read_state(key)
    if entry.get("tripped"):
        if await _auto_reset_if_cooled_down(key, entry):
            return
        _raise_for(key, entry)

    await _poll_db(key)

    entry = _read_state(key)                            # 复查：以最新本地状态为准
    if entry.get("tripped"):
        _raise_for(key, entry)


async def _auto_reset_if_cooled_down(key: str, entry: Dict[str, Any]) -> bool:
    """
    （可选）冷却到期自动复位。返回 True = 已放行。

    默认冷却为 0 ⇒ 返回 False ⇒ **只能人工复位**。这条路是留给「已确认源站风控
    只是短暂误判」的部署；开着它也不改变「宁可误停」的口径 —— 若源站还没解封，
    下一轮请求就会立刻重新 trip。

    走的是**完整的** `reset()`（本地 + 文件 + DB），绝不做「只清本地」的半吊子：
    本地放行、DB 还写着 tripped=true 的话，下一次 `ensure_clear` 的轮询
    会把它又同步回来，表现成「自动复位时灵时不灵」。
    """
    cooldown = _cooldown_seconds()
    if cooldown <= 0:
        return False
    try:
        when = datetime.strptime(str(entry.get("tripped_at") or ""), _TS_FORMAT)
        age = time.time() - when.timestamp()
    except (ValueError, OSError):
        return False                                   # 时间戳读不出来：不当冷却到期
    if age < cooldown:
        return False

    logger.warning(
        "风控守卫：key={} 已停机 {:.0f}s，超过冷却 {}s，自动复位放行"
        "（若源站仍未解封会立刻再次停机）",
        key, age, cooldown,
    )
    await reset(key, actor="auto_cooldown")
    return True


async def _poll_db(key: str) -> None:
    """
    按间隔轮询 DB，把其它副本的 tripped 同步到本地。

    轮询失败/超时都不抛：DB 抖动不能让同步全停（同 distributed_lock 的降级口径 ——
    「锁服务抖动不能把同步全停」；这里连的是状态表，不是锁，语义更弱）。
    """
    if not _db_enabled():
        return
    interval = _poll_seconds()
    now = time.monotonic()
    last = _LAST_POLL.get(key, 0.0)
    if interval > 0 and (now - last) < interval:
        return
    _LAST_POLL[key] = now

    async with _db_io_lock():
        row = await _db_fetch(key)
        if not row or not row.get("tripped"):
            return
        # 别的副本已经停机：同步到本地（原因/时间沿用对方记录的，便于告警定位）
        if _read_state(key).get("tripped"):
            return
        _set_local(
            key,
            tripped=True,
            reason=str(row.get("reason") or "其它副本触发风控"),
            detail=str(row.get("detail") or "")[:_DETAIL_MAX],
            tripped_at=_parse_db_ts(row.get("tripped_at")) or _now_iso(),
            reset_at="",
            reset_by="",
        )
        # 本地文件也写一份：本进程重启后不会因为「忘了」而重新外发
        _write_file()
        logger.error(
            "风控守卫：从数据库同步到停机状态（另一副本已触发），key={}，原因={}。"
            "已停止所有外发请求，需人工复位",
            key, row.get("reason"),
        )


async def trip(key: str, reason: str, detail: str = "") -> None:
    """
    置位（幂等）：**本进程立刻停止一切外发请求**，再尽力广播出去。

    `ensure_clear()` 之后的下一个请求就会抛 `RiskControlError`，所以置位的
    第一步必须是「改内存」—— 后面的写文件/写库/告警全是尽力而为：

        · 写文件失败 → warning，内存仍然生效（崩溃重启后靠 DB 兜）；
        · 写库失败   → warning，本副本仍然生效（其它副本靠轮询，会晚一点）。
          注意这里**不因此退回**，风控停机丢一次就是被锁号；
        · 告警失败   → warning（`send_alert` 自己已经失败安全）。

    Args:
        key: 停机键（默认全局 `global`）
        reason: 分类原因（来自 `classify_*`，如「WAF/安全策略（HTTP 567 / text/html）」）
        detail: 明细（正文片段/URL/方法名），写库时截断；**不要放凭据**
    """
    if not key:
        key = DEFAULT_KEY
    reason = (reason or "未指明原因")[:500]
    detail = str(detail or "")[:_DETAIL_MAX]

    already = _read_state(key).get("tripped")
    now = _now_iso()
    # ① 先把内存置位（这一步之后外发就停了）
    _set_local(
        key,
        tripped=True,
        reason=reason,
        detail=detail,
        # 幂等：已 tripped 时保留**最初**的触发时间 —— 那是「什么时候开始停的」，
        # 反复 trip 把它刷成最新时间，会让人误判已经停了多久
        tripped_at=(_read_state(key).get("tripped_at") or now),
        reset_at="",
        reset_by="",
    )

    if already:
        logger.debug("风控守卫：key={} 已处于停机状态，重复触发不重复告警（原因={}）", key, reason)
    else:
        logger.error(
            "⛔ 风控守卫触发：key={} 原因={} 明细={} —— 已停止所有外发请求，需人工复位"
            "（risk_guard.reset），复用同一出口 IP 继续请求会加重源站风控直至锁号",
            key, reason, detail[:200],
        )

    # ② 写文件（崩溃重启后靠它立刻恢复停机状态）
    _write_file()
    # ③ 写库（多副本 / 跨重启）+ ④ 告警
    await _db_upsert(key, tripped=True, reason=reason, detail=detail)
    if not already:
        await _send_trip_alert(key, reason, detail)


async def _send_trip_alert(key: str, reason: str, detail: str) -> None:
    """
    风控告警。惰性 import + 全包 try/except：告警通道出问题不能让置位失败。

    `send_alert` 本身已经失败安全（webhook 未配置/超时只 warning），
    这里再兜一层是因为**导入**也可能失败（比如 playbook 环境里缺 aiohttp）。
    """
    title = f"风控停机：源站触发安全策略/验证码（key={key}，{reason}）"
    body = (
        f"key={key}\n原因：{reason}\n明细：{detail[:600]}\n"
        "已停止所有外发请求（全局 kill switch），不会自动恢复。\n"
        "处置：确认出口 IP 是否被 WAF 限制/账号是否被锁 → 解封或换出口 → "
        "人工调用 risk_guard.reset() 复位；切忌反复重试，重试会加重风控。"
    )
    try:
        from core.alerts import send_alert

        await send_alert("risk_control", title, body)
    except Exception as e:  # noqa: BLE001 - 告警失败不影响置位
        logger.warning("风控告警发送失败（停机状态已生效）: {}", str(e)[:200])


async def reset(key: str = DEFAULT_KEY, actor: str = "manual") -> bool:
    """
    人工复位（**唯一**能解除停机的常规途径）。

    Args:
        key: 停机键
        actor: 操作人（写日志与 reset_by；便于事后追责「谁在源站还没解封时放行了」）

    Returns:
        复位**之前**是否处于 tripped 状态（False = 本来就没停，属正常情况）。

    顺序刻意是「先清本地再写库/写文件」：复位是**放宽**限制的动作，本地先放行
    才符合人的预期；万一 DB 写失败，本副本已经恢复，别的副本会在轮询到旧的
    tripped=true 后再次停机 —— 那种情况会立刻在下一次请求时暴露出来（抛异常），
    不会静默放行一整天。
    """
    if not key:
        key = DEFAULT_KEY
    actor = (actor or "manual")[:100]

    entry = _read_state(key)
    was = bool(entry.get("tripped"))
    now = _now_iso()
    _set_local(key, tripped=False, reset_at=now, reset_by=actor)
    with _LOCK:
        _LAST_POLL.pop(key, None)                       # 下一次 ensure_clear 立刻重查 DB

    logger.warning(
        "风控守卫复位：key={} 由 {} 复位（复位前状态={}，原原因={}）",
        key, actor, "停机" if was else "未停机", entry.get("reason") or "-",
    )

    wrote_db = await _db_reset(key, actor)
    if _db_enabled() and not wrote_db and was:
        # 表里没有行/写失败：补一次 upsert，确保别的副本能看到「已复位」
        await _db_upsert(key, tripped=False, reason="", detail="", reset_by=actor)
    _write_file()
    return was


async def snapshot(key: str = DEFAULT_KEY) -> Dict[str, Any]:
    """
    当前状态快照（供 `/api/sync/state`、健康检查、运维页回读）。**绝不抛**。

    Returns:
        {
          "key", "tripped", "reason", "detail",
          "trippedAt", "resetAt", "resetBy",   # 本地视角
          "local": {同上本地字段, 已停机多久},   # 本进程的值
          "dbAvailable": bool,                 # 最近一次访问 DB 是否成功
          "db": {…} | None,                     # DB 里的值（别的副本看到的）
          "cooldownSeconds", "pollSeconds",
        }

    `local` 与 `db` 分开给是有意的：多副本时「本进程还在停、DB 已被复位」或
    反过来都是可疑状态，合成一个字段就看不出来了。
    """
    key = key or DEFAULT_KEY
    result: Dict[str, Any] = {
        "key": key,
        "tripped": False,
        "reason": "",
        "detail": "",
        "trippedAt": "",
        "resetAt": "",
        "resetBy": "",
        "local": {},
        "dbAvailable": False,
        "db": None,
        "cooldownSeconds": 0.0,
        "pollSeconds": 0.0,
    }
    try:
        local = _read_state(key)
        result.update(local)
        result["local"] = {
            **local,
            "trippedSeconds": _tripped_seconds(local),
        }
        result["cooldownSeconds"] = _cooldown_seconds()
        result["pollSeconds"] = _poll_seconds()
    except Exception as e:  # noqa: BLE001
        logger.debug("风控快照：本地状态读取异常 {}", str(e)[:200])

    try:
        if _db_enabled():
            row = await _db_fetch(key)
            result["dbAvailable"] = bool(_DB_AVAILABLE)
            result["db"] = _db_row_to_dict(row) if row else None
        else:
            result["dbAvailable"] = False
    except Exception as e:  # noqa: BLE001 - 快照永不抛
        logger.debug("风控快照：DB 状态读取异常 {}", str(e)[:200])
        result["dbAvailable"] = False
    return result


def _db_row_to_dict(row: Dict[str, Any]) -> Dict[str, Any]:
    """DB 行 → 与本地同名的字典（字段统一成 camelCase，两个视角可对比）"""
    return {
        "tripped": bool(row.get("tripped")),
        "reason": row.get("reason") or "",
        "detail": row.get("detail") or "",
        "trippedAt": _parse_db_ts(row.get("tripped_at")),
        "resetAt": _parse_db_ts(row.get("reset_at")),
        "resetBy": row.get("reset_by") or "",
        "updatedAt": _parse_db_ts(row.get("updated_at")),
    }


def _tripped_seconds(entry: Dict[str, Any]) -> int:
    """已停机多少秒（时间戳读不出来返回 0，不抛）"""
    try:
        when = datetime.strptime(str(entry.get("tripped_at") or ""), _TS_FORMAT)
        return max(0, int(time.time() - when.timestamp()))
    except (ValueError, OSError):
        return 0
