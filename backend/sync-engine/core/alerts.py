"""
同步异常自检与告警（零记录 / 水位停滞 / 凭据失效 / DLQ 增长）

引入背景
--------
引擎此前已经有两条「产出信号」的通道：

* 死信告警 webhook —— 但**只有**在「某条死信重投 N 次后转入 dead」时才响；
* `/metrics`（见 api_server）—— 吐出 `sync_running_jobs` /
  `sync_pending_dead_letters` / `sync_oldest_running_minutes` /
  `sync_last_success_age_seconds` 等指标。

问题在于：**没有任何东西在评估这些信号**。指标没人看就只是好看的曲线；
而「一类单据连续几轮同步"成功"却一条都没写进去」「增量水位几小时不动」
「口令解不开了所以所有配置都在登录失败」「死信放弃了一堆没人管」——
这些恰恰是同步静默失败最典型的四种形态，全都不会触发死信告警。

本模块补上这一环：周期（`SYNC_ALERT_CHECK_INTERVAL_MINUTES`，默认 15 分钟）
做 4 类**只读**检查，命中即通过 `send_alert` 推一条到 webhook。

设计口径
--------
* **绝不写库**：只 `SELECT`。告警系统不该有副作用，一次误判的 UPDATE
  比漏报危险得多。
* **单条检查失败不影响其它**：每类检查各自 try/except，某个表不存在
  （老库没跑 V11.755 的 `sync_watermark`）就跳过它，不连累剩下三类。
* **进程内去重 + 跨进程去重**：同一 `(event, key)` 在 `SYNC_ALERT_DEDUP_MINUTES` 内只发一次。
  扫描每 15 分钟一轮，而异常往往持续数小时，不去重就是每 15 分钟刷一条机器人
  消息 —— 刷屏之后人就开始无视它，告警等于失效。每日一次的低频告警（如删除对账）
  还要额外扛住「进程每天重启」：那份去重标记落在临时文件里（见 `_dup_marker`）。
"""
from __future__ import annotations

import hashlib
import os
import time
from typing import Any, Dict, List, Optional, Tuple

import aiohttp
from loguru import logger
from sqlalchemy import text

from config import settings

from .db import get_session_factory

# 引擎标识：写进 webhook payload，便于接收端分辨来源
_SOURCE = "ai-ready-sync-engine"

# 凭据失效的识别文案。这些字符串是**代码里真实会抛出来的**：
#   · core/crypto.py  —— 「外链同步口令解密失败（密钥不匹配或密文损坏）」
#   · adapters/sources/ql361/auth.py —— 「登录失败: ...」
# 它们报出来的位置在「账号密码」，而根因往往在密钥错位/容器重建丢了密钥，
# 靠人翻日志几乎定位不到，所以必须单独成一类告警。
_CRED_ERROR_PATTERNS = ("%口令解密失败%", "%登录失败%", "%认证失败%")

# 去重表：{(event, key): 上次发送的 monotonic 时间}
# 用 monotonic 而不是 wall clock —— 系统时间被 NTP 校正时不会导致去重窗口错乱。
_DEDUP: Dict[Tuple[str, str], float] = {}

# 上一次检查时 `sync_dead_letter` 里 status='dead' 的数量（None = 还没比过）。
# 进程重启后归零：第一轮只判断「>0」，「增长」从第二轮开始生效。
_last_dead_count: Optional[int] = None

# 同一 (event, key) 的告警在**跨进程**窗口内只发一次，见 `_dup_marker`。
# 进程内 `_DEDUP` 只解决「同一进程反复刷」，解决不了「容器每天重启、每日对账
# 每天重新报同一批候选」—— 那种重复不是噪音级别的麻烦，是让人彻底忽略告警。
_DUP_DIR: Optional[str] = None


# ══════════════════════════════════════════════════════════════════
# 告警通道
# ══════════════════════════════════════════════════════════════════


def _webhook_url() -> str:
    """
    告警 webhook 地址：优先 `SYNC_ALERT_WEBHOOK`，留空回退死信告警通道。

    两者都是同步引擎的运维告警，同一台机器人完全够用；分开配只对
    「异常自检要发给值班群、死信明细要发给数据组」这种场景有意义。
    都为空时返回空串 —— 调用方只写日志，绝不静默丢弃。
    """
    return (
        (getattr(settings, "SYNC_ALERT_WEBHOOK", "") or "").strip()
        or (getattr(settings, "DEAD_LETTER_ALERT_WEBHOOK", "") or "").strip()
    )


def _dedup_seconds() -> float:
    """去重窗口（秒），配置非法时退回默认 60 分钟"""
    try:
        minutes = float(settings.SYNC_ALERT_DEDUP_MINUTES)
    except (TypeError, ValueError):
        minutes = 60.0
    return max(0.0, minutes) * 60.0


def _dup_marker(event: str, key: str) -> Optional[str]:
    """
    跨进程去重：返回一个标记文件的路径；窗口内已发过则返回 None。

    <p>为什么光有进程内 `_DEDUP` 不够：每日删除对账（`deletion_candidates`）一天只有
    一轮，而容器/进程重启是日常操作 —— 进程内表天天清空，于是同一批候选会**每天**
    重新推一次。日报级别的重复不是"多几条消息"，是让人形成"这条我见过"的条件反射，
    以后真的删错数据也不再有人看。</p>

    <p>实现刻意最简（一个 touch 文件，按 event+key 的哈希命名）：</p>
    <ul>
      <li>不用数据库：告警模块的既有约束是"绝不写库"，为了去重去开一张表，等于把
          告警通道变成又一个可能拖垮同步的依赖；</li>
      <li>不用系统时间戳比对：窗口判断仍走进程内 monotonic 语义（mtime 也来自本机），
          NTP 校时不至于把窗口算成负数；</li>
      <li>文件系统不可写时**退回进程内去重**（返回一个假路径），绝不因为去重失败而
          把告警吞掉 —— 宁可多推一条，不可少推一条。</li>
    </ul>
    """
    global _DUP_DIR
    window = _dedup_seconds()
    try:
        if _DUP_DIR is None:
            import tempfile

            _DUP_DIR = os.path.join(tempfile.gettempdir(), "ai-ready-sync-alerts")
            os.makedirs(_DUP_DIR, exist_ok=True)
        digest = hashlib.sha1(f"{event}|{key}".encode("utf-8")).hexdigest()[:20]
        path = os.path.join(_DUP_DIR, f"{digest}.ts")
        if window > 0:
            try:
                age = time.time() - os.path.getmtime(path)
                if 0 <= age < window:
                    return None
            except OSError:
                pass  # 文件还不存在（或已过期被清掉）—— 照常发
        return path
    except Exception:                            # noqa: BLE001 - 去重失败不能吞掉告警
        logger.debug("告警跨进程去重不可用（退回进程内去重）")
        return os.devnull + f".{event}"          # 写不进去也无害的占位


def _touch_marker(path: Optional[str]) -> None:
    """记下"这条已发"（`_dup_marker` 返回的路径）；失败只 debug。"""
    if not path:
        return
    try:
        with open(path, "w", encoding="utf-8") as fp:
            fp.write(str(int(time.time())))
    except Exception:                            # noqa: BLE001
        logger.debug("写入告警去重标记失败（不影响告警本身）: {}", path)


def _is_duplicate(event: str, key: str) -> bool:
    """按 `(event, key)` 判断是否在去重窗口内已发过"""
    window = _dedup_seconds()
    if window <= 0:
        return False
    last = _DEDUP.get((event, key))
    if last is None:
        return False
    return (time.monotonic() - last) < window


def _mark_sent(event: str, key: str) -> None:
    """记录发送时间；顺带清掉早已过期的条目，避免字典无限增长。"""
    now = time.monotonic()
    _DEDUP[(event, key)] = now
    window = _dedup_seconds()
    if len(_DEDUP) > 512:
        for k, ts in list(_DEDUP.items()):
            if now - ts >= window:
                _DEDUP.pop(k, None)


async def send_alert(event: str, title: str, detail: str) -> bool:
    """
    发一条告警到 webhook（企业微信 / 钉钉通用的 text 消息格式）。

    Args:
        event:  事件类型，如 `zero_records` / `watermark_stalled` /
                `cred_invalid` / `dead_letter_growth`。
                另有一类**不来自本模块**的事件也会走这里：`deletion_candidates`
                （见 `core/deletion.py` 的 `scan_and_alert_deletions`）——
                它由调度器的每日 `sync_deletion_scan` 触发，同样按 event+title 去重。
                统一走同一个函数是为了「去重窗口、通道回退、失败只 warning」这三件事
                只有一份实现，不为新事件再造一套告警通道。
        title:  标题（一行说清出了什么事）
        detail: 明细（可多行；超过 1500 字截断，避免被接收端拒收或刷屏）

    Returns:
        是否真的发出去了（去重跳过 / 未配通道 / 发送失败 都返回 False）。

    <p>失败**只 warning**：告警通道故障绝不能影响同步调度本身 ——
    因为发不出告警而把引擎搞挂，是比漏报严重得多的事故。</p>
    """
    content = f"【同步异常】{title}\n{detail}"
    logger.warning("同步异常告警 [{}] {}", event, title)

    # 去重键用 event + title（title 里已经带了配置/单据类型等定位信息），
    # 这样同一类检查的不同对象互不干扰，同一对象在窗口内只响一次。
    key = title
    if _is_duplicate(event, key):
        logger.debug("同步异常告警 [{}] 在去重窗口内已发送，跳过: {}", event, key)
        return False
    # 再挡一道**跨进程**去重：每日对账这类低频告警，进程一重启就会重新推一遍，
    # 见 `_dup_marker`。返回 None 表示窗口内已经发过。
    marker = _dup_marker(event, key)
    if marker is None:
        logger.debug("同步异常告警 [{}] 在跨进程去重窗口内已发送，跳过: {}", event, key)
        _mark_sent(event, key)
        return False

    url = _webhook_url()
    if not url:
        # 没配通道：日志已经写了（上面那条 warning），不重复，也不报错。
        _mark_sent(event, key)
        _touch_marker(marker)
        logger.debug("未配置 SYNC_ALERT_WEBHOOK / DEAD_LETTER_ALERT_WEBHOOK，告警仅落日志")
        return False

    payload = {
        "msgtype": "text",
        "text": {"content": content[:1900]},
        # 同时带上通用字段，便于非企业微信/钉钉的接收端读取
        "source": _SOURCE,
        "type": event,
        "title": title,
        "detail": detail[:1500],
    }
    try:
        timeout = aiohttp.ClientTimeout(total=10)
        async with aiohttp.ClientSession(timeout=timeout) as http:
            async with http.post(url, json=payload) as resp:
                if resp.status >= 300:
                    logger.warning(
                        "同步异常告警 webhook 返回 {}: {}",
                        resp.status, (await resp.text())[:200],
                    )
                    return False
    except Exception as e:  # noqa: BLE001 - 告警通道故障不能影响调度
        logger.warning("同步异常告警发送失败: {}", str(e)[:200])
        return False

    _mark_sent(event, key)
    _touch_marker(marker)
    return True


# ══════════════════════════════════════════════════════════════════
# 检查 ① 零记录异常
# ══════════════════════════════════════════════════════════════════

# 取每个 (config_id, bill_type) 最近 N 轮的记录，全为 success 且 records_synced=0 的才算异常。
#
# ⚠️ `master:%` 行必须排除：资料同步（商品/客户/仓库/图片…）的台账粒度是
#    「每个 kind 一行」，它的 `records_synced` 由 master_sync 里**用正则从进度行解析**
#    （见 core/master_sync.py 的 `写入 N` 解析），解析不到就留 0 —— 那不是"没同步成功"，
#    而是"计数口径不同"。混进来会天天误报。
#
# ⚠️ 只认 status='success'：partial / failed 的零记录是**失败**，由死信和凭据检查负责，
#    在这里再报一次只是把同一个问题说三遍。
_ZERO_RECORDS_SQL = text(
    """
    WITH recent AS (
        SELECT config_id, bill_type, status, COALESCE(records_synced, 0) AS synced,
               row_number() OVER (
                   PARTITION BY config_id, bill_type
                   ORDER BY COALESCE(end_time, start_time) DESC, id DESC
               ) AS rn
          FROM sync_history
         WHERE bill_type IS NOT NULL
           AND bill_type NOT LIKE 'master:%'
           AND status IN ('success', 'partial', 'failed')
           AND COALESCE(end_time, start_time) > now() - interval '2 days'
    )
    SELECT config_id, bill_type,
           COUNT(*)              AS runs,
           SUM(synced)           AS synced_sum,
           MIN(rn)               AS first_rn,
           MAX(rn)               AS last_rn,
           BOOL_AND(status = 'success') AS all_success,
           MAX(synced)           AS max_synced
      FROM recent
     WHERE rn <= :n
     GROUP BY config_id, bill_type
    HAVING COUNT(*) >= :n
       AND BOOL_AND(status = 'success')
       AND MAX(synced) = 0
     ORDER BY config_id, bill_type
    """
)


async def _check_zero_records(session) -> List[Dict[str, Any]]:
    """检查 ①：连续 N 轮 success 但一条记录都没写入"""
    n = max(1, int(settings.SYNC_ALERT_ZERO_RUNS))
    rows = (await session.execute(_ZERO_RECORDS_SQL, {"n": n})).mappings().all()
    return [dict(r) for r in rows]


# ══════════════════════════════════════════════════════════════════
# 检查 ② 水位停滞
# ══════════════════════════════════════════════════════════════════

# `sync_watermark` 是 Java 侧 V11.755 才建的表，老库/未迁移库上不存在。
# 这里显式判断存在性再查 —— 直接 SELECT 会抛 `UndefinedTable`，虽然外层 try 能兜住，
# 但每 15 分钟刷一条 warning 日志本身就是噪音。
_WATERMARK_EXISTS_SQL = text(
    "SELECT to_regclass('public.sync_watermark') IS NOT NULL AS present"
)

# last_success_at 超过 SLA 的水位行。只对「启用中的配置」告警：
# 停用/删除的配置水位当然不动，那不是故障。
_STALLED_WATERMARK_SQL = text(
    """
    SELECT w.tenant_id, w.config_id, w.bill_type,
           w.last_success_at,
           EXTRACT(EPOCH FROM (now() - w.last_success_at)) / 60 AS stalled_minutes
      FROM sync_watermark w
     WHERE w.last_success_at < now() - make_interval(mins => :sla)
       AND EXISTS (
           SELECT 1 FROM sync_data_source c
            WHERE c.id = w.config_id AND c.status = 1 AND c.deleted = 0
              -- 手动同步配置没有“自动推进”的承诺，拿 SLA 判它停滞只会制造假告警
              AND c.auto_sync_enabled = 1
       )
     ORDER BY w.last_success_at ASC
     LIMIT 20
    """
)


async def _check_watermark_stalled(session) -> List[Dict[str, Any]]:
    """检查 ②：增量水位超过 SLA 没有推进（表不存在则返回空）"""
    present = (await session.execute(_WATERMARK_EXISTS_SQL)).scalar()
    if not present:
        logger.debug("sync_watermark 表不存在（未执行 V11.755），跳过水位停滞检查")
        return []
    sla = max(1, int(settings.SYNC_ALERT_STALL_MINUTES))
    rows = (await session.execute(_STALLED_WATERMARK_SQL, {"sla": sla})).mappings().all()
    return [dict(r) for r in rows]


# ══════════════════════════════════════════════════════════════════
# 检查 ③ 凭据失效
# ══════════════════════════════════════════════════════════════════

_CRED_INVALID_SQL = text(
    """
    SELECT config_id, bill_type, COUNT(*) AS n, MAX(COALESCE(end_time, start_time)) AS last_at,
           (ARRAY_AGG(LEFT(COALESCE(error_message, ''), 160)
                      ORDER BY COALESCE(end_time, start_time) DESC))[1] AS sample
      FROM sync_history
     WHERE status = 'failed'
       AND COALESCE(end_time, start_time) > now() - interval '30 minutes'
       AND (error_message LIKE '%口令解密失败%'
            OR error_message LIKE '%登录失败%'
            OR error_message LIKE '%认证失败%')
     GROUP BY config_id, bill_type
     ORDER BY n DESC
     LIMIT 20
    """
)


async def _check_cred_invalid(session) -> List[Dict[str, Any]]:
    """检查 ③：近 30 分钟出现凭据类失败（解密失败 / 登录失败 / 认证失败）"""
    rows = (await session.execute(_CRED_INVALID_SQL)).mappings().all()
    return [dict(r) for r in rows]


# ══════════════════════════════════════════════════════════════════
# 检查 ④ DLQ 增长
# ══════════════════════════════════════════════════════════════════

_DEAD_COUNT_SQL = text("SELECT COUNT(*) AS n FROM sync_dead_letter WHERE status = 'dead'")

_DEAD_RECENT_SQL = text(
    """
    SELECT config_id, bill_type, COUNT(*) AS n
      FROM sync_dead_letter
     WHERE status = 'dead'
       AND COALESCE(last_attempt_at, created_at) > now() - interval '24 hours'
     GROUP BY config_id, bill_type
     ORDER BY n DESC
     LIMIT 10
    """
)


async def _check_dead_letter_growth(session) -> Dict[str, Any]:
    """检查 ④：status='dead' 的数量 >0 或比上次检查增长"""
    global _last_dead_count

    total = int((await session.execute(_DEAD_COUNT_SQL)).scalar() or 0)
    previous = _last_dead_count
    _last_dead_count = total

    grew = previous is not None and total > previous
    recent = []
    if total > 0:
        rows = (await session.execute(_DEAD_RECENT_SQL)).mappings().all()
        recent = [dict(r) for r in rows]

    return {
        "total": total,
        "previous": previous,
        "grew": grew,
        # 首轮没有基线，此时「>0」本身就足够告警（说明有东西被放弃了）
        "alert": total > 0 and (previous is None or grew),
        "recent": recent,
    }


# ══════════════════════════════════════════════════════════════════
# 汇总入口
# ══════════════════════════════════════════════════════════════════


async def check_anomalies() -> Dict[str, Any]:
    """
    跑一轮 4 类异常检查并告警（**只读**，绝不改业务数据）。

    Returns:
        {
          "ok": bool,                 # 本轮是否有检查抛异常
          "alerts": int,              # 实际发出去的告警条数（去重跳过的不算）
          "findings": {event: 命中数},
          "errors": [{"check": ..., "error": ...}],   # 单项失败明细
        }
    """
    findings: Dict[str, int] = {}
    errors: List[Dict[str, str]] = []
    sent = 0

    # 复用同一个会话：4 类查询共 4~6 次 SELECT，没必要各开一次连接。
    # 会话本身出错（DB 连不上）时下面的每个 check 都会失败，各自记一条 —— 这正是要的。
    try:
        session_factory = get_session_factory()
    except Exception as e:  # noqa: BLE001
        logger.warning("同步异常自检无法建立数据库会话: {}", str(e)[:200])
        return {"ok": False, "alerts": 0, "findings": {},
                "errors": [{"check": "session", "error": str(e)[:200]}]}

    async with session_factory() as session:
        # ── ① 零记录 ──
        try:
            rows = await _check_zero_records(session)
            findings["zero_records"] = len(rows)
            for r in rows:
                cfg, bill = r.get("config_id"), r.get("bill_type")
                runs = int(r.get("runs") or 0)
                title = f"零记录异常：配置 {cfg} / 单据类型 {bill} 连续 {runs} 轮成功但写入 0 条"
                detail = (
                    f"config_id={cfg} bill_type={bill}\n"
                    f"最近 {runs} 轮 status 全部为 success，records_synced 全为 0。\n"
                    "可能原因：字段映射错位、源端该单据为空、筛选条件/权限收窄。\n"
                    "排查：对比「同步历史」的源端总数（source_total）与写入数。"
                )
                if await send_alert("zero_records", title, detail):
                    sent += 1
        except Exception as e:  # noqa: BLE001 - 单条检查失败不影响其它
            errors.append({"check": "zero_records", "error": str(e)[:200]})
            logger.warning("零记录检查失败: {}", str(e)[:200])

        # ── ② 水位停滞 ──
        try:
            rows = await _check_watermark_stalled(session)
            findings["watermark_stalled"] = len(rows)
            for r in rows:
                cfg, bill = r.get("config_id"), r.get("bill_type")
                mins = int(float(r.get("stalled_minutes") or 0))
                title = f"水位停滞：配置 {cfg} / 单据类型 {bill} 已 {mins} 分钟未推进"
                detail = (
                    f"config_id={cfg} bill_type={bill}\n"
                    f"sync_watermark.last_success_at={r.get('last_success_at')}，"
                    f"已停滞 {mins} 分钟（SLA {settings.SYNC_ALERT_STALL_MINUTES} 分钟）。\n"
                    "增量水位只在「整类零失败」时推进；长期不动说明该类同步一直没成功。\n"
                    "排查：看「同步历史」该类最近的 status / error_message，以及死信队列。"
                )
                if await send_alert("watermark_stalled", title, detail):
                    sent += 1
        except Exception as e:  # noqa: BLE001
            errors.append({"check": "watermark_stalled", "error": str(e)[:200]})
            logger.warning("水位停滞检查失败: {}", str(e)[:200])

        # ── ③ 凭据失效 ──
        try:
            rows = await _check_cred_invalid(session)
            findings["cred_invalid"] = len(rows)
            for r in rows:
                cfg = r.get("config_id")
                title = f"凭据失效：配置 {cfg} 近 30 分钟登录/解密失败 {int(r.get('n') or 0)} 次"
                detail = (
                    f"config_id={cfg} bill_type={r.get('bill_type')}\n"
                    f"最近一次：{r.get('last_at')}\n"
                    f"错误样例：{str(r.get('sample') or '')[:200]}\n"
                    "注意：报错指向账号密码，但根因常见于 SYNC_CRED_KEY 不一致或容器重建后密钥丢失。\n"
                    "排查：「口令解密失败」→ 核对 backend 与 sync-engine 的 SYNC_CRED_KEY；"
                    "「登录失败」→ 核对源端账号是否被改密码/锁定。"
                )
                if await send_alert("cred_invalid", title, detail):
                    sent += 1
        except Exception as e:  # noqa: BLE001
            errors.append({"check": "cred_invalid", "error": str(e)[:200]})
            logger.warning("凭据失效检查失败: {}", str(e)[:200])

        # ── ④ DLQ 增长 ──
        try:
            info = await _check_dead_letter_growth(session)
            findings["dead_letter_growth"] = int(info["total"])
            if info["alert"]:
                recent = "；".join(
                    f"配置 {x.get('config_id')}/{x.get('bill_type')} {int(x.get('n') or 0)} 条"
                    for x in (info.get("recent") or [])[:5]
                ) or "（近 24 小时无新增）"
                prev = info.get("previous")
                title = (
                    f"死信积压：status=dead 共 {info['total']} 条"
                    + (f"（上次 {prev} 条，增长中）" if info["grew"]
                       else "（已放弃自动重投，需人工介入）")
                )
                detail = (
                    f"dead={info['total']}，上次检查={prev if prev is not None else '无基线'}。\n"
                    f"近 24 小时新增分布：{recent}\n"
                    "死信表示重投已达上限、不再自动重试；需人工修数据或改映射后重跑。\n"
                    "查询：SELECT * FROM sync_dead_letter WHERE status='dead' ORDER BY last_attempt_at DESC;"
                )
                if await send_alert("dead_letter_growth", title, detail):
                    sent += 1
        except Exception as e:  # noqa: BLE001
            errors.append({"check": "dead_letter_growth", "error": str(e)[:200]})
            logger.warning("死信积压检查失败: {}", str(e)[:200])

    result = {
        "ok": not errors,
        "alerts": sent,
        "findings": findings,
        "errors": errors,
    }
    if sent or not result["ok"]:
        logger.info(
            "同步异常自检：告警 {} 条，命中 {}，失败检查 {}",
            sent, findings, len(errors),
        )
    else:
        logger.debug("同步异常自检：未发现异常（{}）", findings)
    return result
