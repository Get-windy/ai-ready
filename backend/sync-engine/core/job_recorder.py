"""
同步运行（Job）元数据记录器

把「一次同步运行」作为**可观测的一等公民**落库（迁移 V11.754.0 建的 `sync_job` 表），
并把它与步骤明细（`sync_history.job_id`）、错误队列（`sync_dead_letter.job_id` /
`error_type` / `payload`）串起来。

为什么要它：改造前引擎只有两块东西 —— 进程内的 `_JOBS` 内存字典（重启即丢）和
`sync_history`（每个**单据类型**一行）。于是：
  · 「点了一次同步，究竟跑了哪几类、整体成没成、跑多久」在库里查不到；
  · 同步历史里的 28 行彼此没有归属关系，看不出它们属于同一次运行；
  · 死信只有一条错误文本，分不清是拉取失败、写入失败还是校验失败。
`sync_job` = 运行汇总，`sync_history.job_id` = 该运行下的步骤明细。

════════════════════════════════════════════════════════════════════════
设计要点（都是踩过的坑换来的，改动前请先读）
════════════════════════════════════════════════════════════════════════

① **租户显式传递**：引擎直连数据库，没有 Sa-Token，MyBatis-Plus 的租户拦截器
   根本不存在。所以这里**每一句 SQL 都显式带 `tenant_id`**，包括 UPDATE / DELETE，
   绝不允许"按 job_id 单条件更新"——job_id 虽然理论唯一，但把隔离条件押在
   "理论上唯一"上，是把多租户隔离变成约定而不是约束。

② **绝不抛异常**：所有写库动作（start / progress / finish / 错误队列增强）都被
   吞掉异常只记 WARNING。job 元数据是**旁路观测**，它写失败不该让同步失败
   （与 core/db.analyze_tables 同一立场）。

③ **旧库降级**：V11.754 没执行时 `sync_job` 表 / `sync_history.job_id` /
   `sync_dead_letter` 的新列都不存在。抓 `UndefinedColumn` / `UndefinedTable` /
   `ProgrammingError`（asyncpg 的 `UndefinedColumnError` 也是
   `ProgrammingError` 的子类），记一次 WARNING 并把该能力**在本进程内永久关掉**
   （见 `_Capabilities`），后续不再每次尝试 —— 一个旧库不该每 30 分钟刷一片同一条日志。

④ **job_id 的传递用 contextvar**：pipeline 深处的 `create_sync_log` / `record_failure`
   拿不到 api_server 的 job 对象。用 `job_context()` 上下文管理器把 job_id 挂到
   contextvar 上，pipeline / target / dead_letter 各自读取即可；不改变任何公开签名，
   老调用方（main.py 的 once 模式等）不传上下文时行为与改造前完全一致（job_id 为 None）。

⑤ **主键自己生成**：`sync_job.id` 没有 DB 默认值（迁移里是 `BIGINT PRIMARY KEY`），
   与 Java 侧雪花 ID 同构，来自 `core/ids.next_id()`。
"""
from __future__ import annotations

import contextvars
import json
import uuid
from contextlib import contextmanager
from datetime import datetime
from typing import Any, Dict, Iterable, Iterator, List, Optional
from zoneinfo import ZoneInfo

from loguru import logger
from sqlalchemy import text
from sqlalchemy.exc import ProgrammingError

from config import settings

from .db import get_session_factory
from .ids import next_id

# ══════════════════════════════════════════════════════════════════
# 取值域（与迁移 V11.754.0 的列注释是同一份口径，改一处必须改两处）
# ══════════════════════════════════════════════════════════════════

# 运行状态：queued/running/success/partial/failed/cancelled
STATUS_QUEUED = "queued"
STATUS_RUNNING = "running"
STATUS_SUCCESS = "success"
STATUS_PARTIAL = "partial"
STATUS_FAILED = "failed"
STATUS_CANCELLED = "cancelled"

# 触发方式：manual/cron/api/retry
TRIGGER_MANUAL = "manual"
TRIGGER_CRON = "cron"
TRIGGER_API = "api"
TRIGGER_RETRY = "retry"

# 错误的**类别**（进 `sync_dead_letter.error_type`）—— 只有四类，够定位"卡在哪一段"：
#   FETCH    拉取：登录/翻页/详情接口
#   WRITE    写库：sync_records、业务主表/明细表
#   VALIDATE 校验/映射：数据形状不对、映射缺字段
#   UNKNOWN  归不了类
ERROR_FETCH = "FETCH"
ERROR_WRITE = "WRITE"
ERROR_VALIDATE = "VALIDATE"
ERROR_UNKNOWN = "UNKNOWN"

# 判断「列/表不存在」用的关键字：asyncpg 的原文形如
#   column "job_id" of relation "sync_history" does not exist
#   relation "sync_job" does not exist
# SQLAlchemy 把它包成 ProgrammingError；不同驱动措辞略异，所以按关键字匹配。
_MISSING_SCHEMA_HINTS = (
    "does not exist",
    "undefinedcolumn",
    "undefinedtable",
    "undefined column",
    "undefined table",
    "不存在",
)


class _Capabilities:
    """
    本进程内「V11.754 的哪些能力可用」。

    <p>一旦某一项因为"表/列不存在"失败过，就置 False 并不再尝试 ——
    旧库上每个单据类型、每个错误都会走一遍写路径，不记住的话日志会被同一条 WARNING 刷满。</p>

    <p>⚠️ 只对**结构缺失**（UndefinedColumn/UndefinedTable）记忆化；
    连接超时之类的瞬时故障不记忆，下次照常尝试。</p>
    """

    def __init__(self) -> None:
        self.job_table: bool = True          # sync_job 表存在
        self.history_job_id: bool = True     # sync_history.job_id 列存在
        self.dead_letter_ext: bool = True    # sync_dead_letter 的 job_id/error_type/payload 列存在

    def snapshot(self) -> Dict[str, bool]:
        return {
            "job_table": self.job_table,
            "history_job_id": self.history_job_id,
            "dead_letter_ext": self.dead_letter_ext,
        }


_caps = _Capabilities()


def _is_missing_schema_error(exc: BaseException) -> bool:
    """
    判断异常是不是「表/列不存在」（= V11.754 没执行）。

    <p>⚠️ 必须逐层剥开 `SQLAlchemyError.orig` —— PG 驱动的原文是
    `UndefinedColumnError('column "job_id" ... does not exist')`，
    而 SQLAlchemy 包装后的 `str(exc)` 只有 SQL 语句和 `[parameters: ...]`，
    通常不含那句「does not exist」。而且 `orig` 还可能再包一层
    （`sqlalchemy.dialects.postgresql.asyncpg.AsyncAdapt_*`），所以**逐层递归**找。
    只判异常类型（`isinstance(ProgrammingError)`）也不行：`ProgrammingError`
    也覆盖语法错/类型错，那些不是结构缺失，不该让能力永久降级。</p>
    """
    if not isinstance(exc, ProgrammingError):
        return False
    seen: set = set()
    cur: Any = exc
    while cur is not None and id(cur) not in seen:
        seen.add(id(cur))
        msg = str(cur).lower()
        if any(h.lower() in msg for h in _MISSING_SCHEMA_HINTS):
            return True
        cur = getattr(cur, "orig", None)
    return False


def _degrade(what: str, exc: BaseException) -> None:
    """把某项能力在本进程内关掉（只关一次，日志只打一次）。"""
    flag = {
        "job_table": "job_table",
        "history_job_id": "history_job_id",
        "dead_letter_ext": "dead_letter_ext",
    }[what]
    if getattr(_caps, flag):
        setattr(_caps, flag, False)
        logger.warning(
            "同步运行元数据降级：{} 不可用（迁移 V11.754.0 未执行？）→ 本次及后续跳过该能力，同步照常进行。原因: {}",
            what, str(getattr(exc, "orig", exc))[:200],
        )


async def _safe_execute(what: str, sql: str, params: Dict[str, Any], *,
                        commit: bool = True) -> Optional[int]:
    """
    执行一句写库 SQL，**任何异常都不外抛**。

    Returns:
        受影响/返回的行数（失败为 None）。调用方从不依赖它做判断。
    """
    if getattr(_caps, what) is False:
        return None
    try:
        async with get_session_factory()() as session:
            result = await session.execute(text(sql), params)
            if commit:
                await session.commit()
            return int(result.rowcount or 0)
    except Exception as exc:  # noqa: BLE001 - 观测旁路，绝不外抛
        if _is_missing_schema_error(exc):
            _degrade(what, exc)
        else:
            # 瞬时故障（连接断开/锁超时…）不记忆化，下次照常尝试
            logger.warning("写同步运行元数据失败（不影响同步）[{}]: {}", what, str(exc)[:300])
        return None


# ══════════════════════════════════════════════════════════════════
# job_id 上下文（contextvar）
# ══════════════════════════════════════════════════════════════════

# 当前正在执行的 job_id（None = 不在运行的 job 里，例如单跑脚本 / once 模式）
_JOB_ID: contextvars.ContextVar[Optional[str]] = contextvars.ContextVar(
    "sync_job_id", default=None)


def current_job_id() -> Optional[str]:
    """取当前上下文里的 job_id（pipeline / target / dead_letter 用它给明细行挂归属）。"""
    return _JOB_ID.get()


@contextmanager
def job_context(job_id: Optional[str]) -> Iterator[Optional[str]]:
    """
    在 `with` 块内把 job_id 挂到上下文上 —— 块内写出的 `sync_history` / 错误队列
    都会带上它，退出即恢复（支持嵌套，例如 job 里再起/复用子作业）。

    Usage:
        >>> with job_context("cron_7_1712345678"):
        ...     await orchestrator.sync_config(config_id=7)
    """
    token = _JOB_ID.set(job_id or None)
    try:
        yield _JOB_ID.get()
    finally:
        _JOB_ID.reset(token)


def new_job_id(prefix: str = "") -> str:
    """
    生成一个 job_id（VARCHAR(64)）。

    形如 `cron_7_20260101120000_ab12cd34`：**人能读**（谁是触发方、哪条配置、什么时候）
    + 后缀随机防同秒撞车。定时任务没有现成 jobId，用它生成。

    ⚠️ 时间戳用**业务时区**（`SCHEDULE_TIMEZONE`，默认 Asia/Shanghai），与页面展示的
    开始/结束时间一致。数据库里的 `started_at/finished_at` 仍是 UTC（前端负责转本地），
    这里只影响「人能读的 jobId」——否则用户会看到 jobId 是 01:53、开始时间却是 09:53。
    """
    try:
        stamp = datetime.now(ZoneInfo(settings.SCHEDULE_TIMEZONE)).strftime("%Y%m%d%H%M%S")
    except Exception:  # noqa: BLE001 - 时区配置异常时退回本机时间，不阻断 jobId 生成
        stamp = datetime.now().strftime("%Y%m%d%H%M%S")
    suffix = uuid.uuid4().hex[:8]
    head = f"{prefix}_" if prefix else ""
    return f"{head}{stamp}_{suffix}"[:64]


# ══════════════════════════════════════════════════════════════════
# 运行汇总（sync_job）
# ══════════════════════════════════════════════════════════════════

_START_SQL = """
INSERT INTO sync_job
    (id, tenant_id, config_id, job_id, source_type, sync_type, trigger_type,
     status, bill_types, total_steps, finished_steps,
     started_at, create_time, update_time, deleted, version)
VALUES
    (:id, :tenant_id, :config_id, :job_id, :source_type, :sync_type, :trigger_type,
     'running', CAST(:bill_types AS jsonb), :total_steps, 0,
     now(), now(), now(), 0, 0)
ON CONFLICT (tenant_id, job_id) WHERE deleted = 0 DO UPDATE SET
    config_id    = EXCLUDED.config_id,
    source_type  = COALESCE(EXCLUDED.source_type, sync_job.source_type),
    sync_type    = EXCLUDED.sync_type,
    trigger_type = EXCLUDED.trigger_type,
    status       = 'running',
    bill_types   = EXCLUDED.bill_types,
    total_steps  = EXCLUDED.total_steps,
    started_at   = COALESCE(sync_job.started_at, now()),
    finished_at  = NULL,
    duration_ms  = NULL,
    error_message= NULL,
    update_time  = now()
"""

_FINISH_SQL = """
UPDATE sync_job SET
    status          = :status,
    finished_at     = now(),
    duration_ms     = CAST(GREATEST(
                          CAST(EXTRACT(EPOCH FROM (now() - COALESCE(started_at, now()))) * 1000 AS BIGINT),
                          0) AS BIGINT),
    records_total   = COALESCE(:records_total, records_total),
    records_synced  = COALESCE(:records_synced, records_synced),
    records_created = COALESCE(:records_created, records_created),
    records_updated = COALESCE(:records_updated, records_updated),
    records_skipped = COALESCE(:records_skipped, records_skipped),
    records_failed  = COALESCE(:records_failed, records_failed),
    finished_steps  = COALESCE(:finished_steps, finished_steps),
    error_message   = :error_message,
    update_time     = now()
WHERE tenant_id = :tenant_id AND job_id = :job_id AND deleted = 0
"""

_PROGRESS_SQL = """
UPDATE sync_job SET
    finished_steps = COALESCE(:finished_steps, finished_steps),
    records_synced = COALESCE(:records_synced, records_synced),
    records_total  = COALESCE(:records_total, records_total),
    update_time    = now()
WHERE tenant_id = :tenant_id AND job_id = :job_id AND deleted = 0
"""


def _json_list(values: Iterable[Any] | None) -> str:
    """把单据类型列表转成 JSONB 字面量（asyncpg 不接受把 list 直接绑到 jsonb 参数）。"""
    return json.dumps([str(v) for v in (values or [])], ensure_ascii=False)


async def start_job(
    *,
    tenant_id: int,
    config_id: Optional[int],
    job_id: str,
    source_type: Optional[str] = None,
    sync_type: str = "incremental",
    trigger_type: str = TRIGGER_MANUAL,
    bill_types: Optional[Iterable[Any]] = None,
    created_by: Optional[int] = None,
) -> bool:
    """
    登记一次同步运行开始（`status=running`）。

    <p>幂等：同一 `(tenant_id, job_id)` 重复调用只会把状态**重置回 running** 并刷新
    `started_at`（首次才写入 started_at，重入不覆盖），所以「先建 job 再分派、
    分派失败又重试」不会插出两条。</p>

    <p>`bill_types` 会**去重后**写入 `total_steps` —— 一次运行要跑几个单据类型，
    这是「步骤总数」，与 `finished_steps` 一起回答"跑到第几步了"。</p>

    Returns:
        True 写入成功；False 失败（已降级/已记录日志，调用方无需处理）
    """
    types: List[str] = []
    for v in (bill_types or []):
        s = str(v)
        if s and s not in types:
            types.append(s)

    params = {
        "id": next_id(),
        "tenant_id": int(tenant_id),
        "config_id": int(config_id) if config_id else None,
        "job_id": str(job_id)[:64],
        "source_type": (str(source_type)[:64] if source_type else None),
        "sync_type": (str(sync_type)[:20] if sync_type else "incremental"),
        "trigger_type": (str(trigger_type)[:20] if trigger_type else TRIGGER_MANUAL),
        "bill_types": _json_list(types),
        "total_steps": len(types),
    }
    rowcount = await _safe_execute("job_table", _START_SQL, params)
    if rowcount is None:
        return False
    logger.info(
        "同步运行已登记: jobId={} tenant={} config={} trigger={} type={} steps={} created_by={}",
        params["job_id"], params["tenant_id"], params["config_id"],
        params["trigger_type"], params["sync_type"], params["total_steps"],
        created_by,
    )
    return True


def _stat(stats: Optional[Dict[str, Any]], *names: str) -> Optional[int]:
    """从统计字典里取第一个存在的计数字段（兼容 records_synced / success 等叫法）。"""
    if not stats:
        return None
    for n in names:
        v = stats.get(n)
        if v is None:
            continue
        try:
            return int(v)
        except (TypeError, ValueError):
            continue
    return None


async def finish_job(
    *,
    tenant_id: int,
    job_id: str,
    status: str,
    stats: Optional[Dict[str, Any]] = None,
    error: Optional[str] = None,
    finished_steps: Optional[int] = None,
) -> bool:
    """
    收尾一次同步运行：状态 / 结束时间 / 耗时 / 计数 / 错误消息。

    Args:
        tenant_id: **必传**（隔离条件，见模块头 ①）
        job_id:    运行 id
        status:    success / partial / failed / cancelled
        stats:     计数汇总，认这些键（也可直接用 sync_history 的列名）：
                   records_total / records_synced / records_created /
                   records_updated / records_skipped / records_failed
        error:     失败原因（≤4000 字符截断；成功时传 None）
        finished_steps: 已完成步骤数；不传则沿用库里的值

    `status` 与 `error` 的搭配是刻意的：`partial` 也要带原因 ——
    "完成但有一部分失败"恰恰是最需要知道为什么的那种结果。
    """
    st = (status or STATUS_SUCCESS).lower()
    if st not in (STATUS_SUCCESS, STATUS_PARTIAL, STATUS_FAILED, STATUS_CANCELLED):
        # 兜底：RUNNING/SKIPPED 之类不是"收尾"语义，一律按 failed 记（宁可显示失败也别显示成功）
        st = STATUS_FAILED if st not in (STATUS_QUEUED,) else STATUS_CANCELLED

    stats = stats or {}
    params = {
        "tenant_id": int(tenant_id),
        "job_id": str(job_id)[:64],
        "status": st,
        "records_total": _stat(stats, "records_total", "total", "total_records"),
        "records_synced": _stat(stats, "records_synced", "success", "success_count"),
        "records_created": _stat(stats, "records_created", "created"),
        "records_updated": _stat(stats, "records_updated", "updated"),
        "records_skipped": _stat(stats, "records_skipped", "skipped"),
        "records_failed": _stat(stats, "records_failed", "failed", "failed_count"),
        "finished_steps": finished_steps,
        "error_message": (str(error)[:4000] if error else None),
    }
    rowcount = await _safe_execute("job_table", _FINISH_SQL, params)
    if rowcount is None:
        return False
    if not rowcount:
        # 行不存在（例如 job 登记时表还不可用、之后才恢复）—— 补一条终态记录，
        # 否则这次运行在库里彻底查不到（内存 _JOBS 重启即丢）。
        logger.warning(
            "同步运行汇总没有匹配行，补登记终态: jobId={} tenant={} status={}",
            params["job_id"], params["tenant_id"], st,
        )
        await start_job(
            tenant_id=params["tenant_id"],
            config_id=stats.get("config_id"),
            job_id=params["job_id"],
            source_type=stats.get("source_type"),
            sync_type=stats.get("sync_type") or "incremental",
            trigger_type=stats.get("trigger_type") or TRIGGER_MANUAL,
            bill_types=stats.get("bill_types") or [],
        )
        await _safe_execute("job_table", _FINISH_SQL, params)

    logger.info(
        "同步运行已收尾: jobId={} status={} 成功={} 失败={}{}",
        params["job_id"], st, params["records_synced"], params["records_failed"],
        ("；原因: " + params["error_message"][:200]) if params["error_message"] else "",
    )
    return True


async def update_job_progress(
    *,
    tenant_id: int,
    job_id: str,
    finished_steps: Optional[int] = None,
    records: Optional[Dict[str, int]] = None,
) -> bool:
    """
    更新运行进度（可选，按单据类型跑完一类调一次）。

    Args:
        finished_steps: 已完成步骤数
        records:        `{"records_synced": n, "records_total": n}` 之类的部分更新
    """
    records = records or {}
    params = {
        "tenant_id": int(tenant_id),
        "job_id": str(job_id)[:64],
        "finished_steps": (int(finished_steps) if finished_steps is not None else None),
        "records_synced": _stat(records, "records_synced", "success"),
        "records_total": _stat(records, "records_total", "total"),
    }
    return await _safe_execute("job_table", _PROGRESS_SQL, params) is not None


# ══════════════════════════════════════════════════════════════════
# 步骤明细归属：给 sync_history 写 job_id
# ══════════════════════════════════════════════════════════════════

async def attach_history_job_id(*, tenant_id: int, log_id: int) -> bool:
    """
    给一条刚插入的 `sync_history` 行补 `job_id`（取当前上下文里的 job_id）。

    <p>**为什么是"补"而不是直接写进 INSERT**：`create_sync_log` 的列清单一旦带上
    `job_id`，在没执行 V11.754 的旧库上就会直接报「列不存在」——
    而这是同步主路径，绝不能因为观测列把同步打挂。所以保持原 INSERT 不动，
    插入成功后再补一句带降级的 UPDATE。</p>

    <p>没有 job 上下文（`current_job_id()` 为 None）时**一句 SQL 都不发** ——
    once 模式等老路径不该为此付一次多余的往返。</p>
    """
    job_id = current_job_id()
    if not job_id:
        return False
    if not _caps.history_job_id:
        return False
    sql = ("UPDATE sync_history SET job_id = :job_id "
           "WHERE id = :log_id AND tenant_id = :tenant_id")
    rowcount = await _safe_execute(
        "history_job_id", sql,
        {"job_id": str(job_id)[:64], "log_id": int(log_id), "tenant_id": int(tenant_id)},
    )
    return bool(rowcount)


def history_job_id_column() -> str:
    """
    给**同步连接**（psycopg2，见 core/master_sync.py）拼列名用。

    <p>基础资料的台账走裸 psycopg2 游标，没法用 async 的降级包装。这里给一个
    可用的列片段：老库（能力已降级）返回 `"NULL"`，于是同一条 INSERT 在新老库上
    都成立 —— `NULL` 是合法字面量，`job_id` 是合法列名，避免了为老库写第二条 SQL。</p>

    <p>调用方还应把值放在参数元组的**对应位置**（`current_job_id()` 或 None）。</p>
    """
    return "job_id" if _caps.history_job_id else "NULL"


def mark_history_job_id_missing() -> None:
    """同步连接那边撞到「job_id 列不存在」时调用，让本进程剩余部分也走降级。"""
    if _caps.history_job_id:
        _caps.history_job_id = False
        logger.warning(
            "同步运行元数据降级：sync_history.job_id 不可用（迁移 V11.754.0 未执行？）"
            "→ 后续步骤明细不再挂 job_id，同步照常进行。"
        )


# ══════════════════════════════════════════════════════════════════
# 错误队列增强：error_type / payload 的组装与补写
# ══════════════════════════════════════════════════════════════════

# payload 里**绝不写**的键：口令类字段一律不落库（错误队列是给人看的，
# 不是给攻击者存的）。按小写后缀匹配，覆盖 passwd / password / token / secret / key…
_SECRET_HINTS = ("password", "passwd", "pwd", "secret", "token", "credential", "authorization")

# payload 的 JSONB 大小上限（字符）：失败页码/单据 id 这类信息很小，
# 超了只会是误传了大对象，截断丢弃比写进去更有价值。
_PAYLOAD_LIMIT = 4000


def classify_error(error: Any) -> str:
    """
    把异常/错误文本归到四类之一（FETCH/WRITE/VALIDATE/UNKNOWN）。

    判据是**错误消息里的关键词**，因为上游抛的都是自由文本（RuntimeError、
    aiohttp 的 ClientResponseError、psycopg2 的 IntegrityError…），没有稳定的类型可依。
    归类只为"让人一眼知道卡在哪一段"，归错也只影响展示，不影响同步。
    """
    msg = str(getattr(error, "orig", error) or "").lower()
    if not msg:
        return ERROR_UNKNOWN

    validate = ("validate", "validation", "映射", "字段", "校验", "not null constraint",
                "invalid input", "valueerror", "jsondecode")
    write = ("写业务表", "写入", "insert", "update ", "upsert", "deadlock",
             "integrityerror", "foreign key", "violates", "duplicate key")
    fetch = ("拉取", "fetch", "timeout", "timed out", "connection", "connect",
             "登录", "login", "auth", "401", "403", "502", "503", "504",
             "clientresponse", "aiohttp", "ssl", "重试")

    if any(k in msg for k in validate):
        return ERROR_VALIDATE
    if any(k in msg for k in write):
        return ERROR_WRITE
    if any(k in msg for k in fetch):
        return ERROR_FETCH
    return ERROR_UNKNOWN


def build_payload(details: Optional[Dict[str, Any]] = None) -> Optional[str]:
    """
    组装错误队列的 `payload`（JSON 字符串，写库前已脱敏）。

    <p>典型内容：失败页码、单据 id/单号、接口名、错误分类 —— 足以复现"卡在哪一张单"。
    <b>凡是键名带 password/passwd/pwd/secret/token/credential/authorization 的一律丢弃</b>，
    口令、令牌、签名不进错误队列。</p>

    Returns:
        JSON 文本；没有任何有效内容时返回 None（不写空对象）
    """
    if not details:
        return None
    clean: Dict[str, Any] = {}
    for k, v in details.items():
        key = str(k)
        low = key.lower()
        if any(h in low for h in _SECRET_HINTS):
            continue                       # 密钥类字段：概不落库
        if v is None:
            continue
        # 只允许 JSON 友好的小标量（dict/list 也放行，但要能序列化）
        if isinstance(v, (str, int, float, bool, list, dict)):
            clean[key] = v
        else:
            clean[key] = str(v)[:200]
    if not clean:
        return None
    try:
        raw = json.dumps(clean, ensure_ascii=False, default=str)
    except (TypeError, ValueError):
        return None
    return raw[:_PAYLOAD_LIMIT]


_DEAD_LETTER_ENRICH_SQL = """
UPDATE sync_dead_letter SET
    job_id     = COALESCE(:job_id, job_id),
    error_type = COALESCE(:error_type, error_type),
    payload    = COALESCE(CAST(:payload AS jsonb), payload)
WHERE fingerprint = :fp AND tenant_id = :tenant_id
"""


async def enrich_failure(
    *,
    tenant_id: int,
    fingerprint: str,
    error_type: Optional[str] = None,
    payload: Optional[str] = None,
) -> bool:
    """
    给刚写入的死信行补 `job_id` / `error_type` / `payload`。

    <p>**为什么是补而不是直接插**：原因同 `attach_history_job_id` ——
    `record_failure` 的 INSERT 列清单不能带上新列，否则老库上写死信直接报错。
    原 INSERT 照旧成功（fail-open），这里再补一次；补失败只记 WARNING。</p>
    """
    job_id = current_job_id()
    if not (job_id or error_type or payload):
        return False
    if not _caps.dead_letter_ext:
        return False
    rowcount = await _safe_execute(
        "dead_letter_ext", _DEAD_LETTER_ENRICH_SQL,
        {
            "tenant_id": int(tenant_id),
            "fp": fingerprint,
            "job_id": (str(job_id)[:64] if job_id else None),
            "error_type": (str(error_type)[:32] if error_type else None),
            "payload": payload,
        },
    )
    return bool(rowcount)


# ══════════════════════════════════════════════════════════════════
# 小工具
# ══════════════════════════════════════════════════════════════════

def summarize_results(results: Optional[Dict[str, Any]]) -> Dict[str, Any]:
    """
    把一次运行的 `{bill_type: SyncResult.to_dict()}` 汇总成 `finish_job(stats=...)` 的入参。

    语义与 orchestrator.sync_config 的 `success` 判定**同一口径**：
    只有全部类型都 `success` 才算成功；有 `partial` 就是 partial；有 `failed` 就是 failed。
    `skipped`/`paused` 单独归 partial（它们既不是"成功同步"也不是"报错"）。

    Returns:
        `{"status": ..., "stats": {...}, "error": ...}`
    """
    results = results or {}
    records_total = records_synced = records_failed = 0
    failed_types: List[str] = []
    partial_types: List[str] = []
    errors: List[str] = []

    for bt, r in results.items():
        if not isinstance(r, dict):
            continue
        records_total += int(r.get("total_records") or 0)
        records_synced += int(r.get("success_count") or 0)
        records_failed += int(r.get("failed_count") or 0) + int(r.get("biz_failed") or 0)
        st = str(r.get("status") or "")
        if st == "failed":
            failed_types.append(str(bt))
        elif st in ("partial", "paused", "skipped"):
            partial_types.append(str(bt))
        for msg in (r.get("error_messages") or [])[:2]:
            if msg:
                errors.append(f"[{bt}] {msg}")

    if not results:
        status = STATUS_PARTIAL          # 一件都没跑（配置停用/被占用）——不是成功
    elif failed_types:
        status = STATUS_FAILED
    elif partial_types:
        status = STATUS_PARTIAL
    else:
        status = STATUS_SUCCESS

    error_text = None
    if status != STATUS_SUCCESS:
        head = []
        if failed_types:
            head.append("失败单据类型: " + ",".join(failed_types[:20]))
        if partial_types:
            head.append("部分/跳过: " + ",".join(partial_types[:20]))
        error_text = "；".join(head + errors[:10]) or None

    return {
        "status": status,
        "stats": {
            "records_total": records_total,
            "records_synced": records_synced,
            "records_failed": records_failed,
        },
        "error": error_text,
    }


def stats_from_master(master: Optional[Dict[str, Any]]) -> Dict[str, int]:
    """把 `sync_master` 的返回值折算成计数（基础资料的结果描述只有中文句子，取不到就是 0）。"""
    import re

    results = (master or {}).get("results") or {}
    total = synced = failed = 0
    for msg in results.values():
        s = str(msg)
        m = re.search(r"源\s*(\d+)", s)
        if m:
            total += int(m.group(1))
        m = re.search(r"写入\s*(\d+)", s)
        if m:
            synced += int(m.group(1))
        if s.startswith("失败"):
            failed += 1
    return {"records_total": total, "records_synced": synced, "records_failed": failed}
