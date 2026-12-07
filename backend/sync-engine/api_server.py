"""
同步引擎 HTTP API

供 Java Spring Boot 后端调用的管理接口。
提供健康检查、触发同步、任务状态、来源清单、测试连接等功能。

默认监听 127.0.0.1:9800（可用 SYNC_API_HOST / SYNC_API_PORT 覆盖），
Java 后端通过此端口通信。
"""
from __future__ import annotations

import asyncio
import json
import time
import uuid
from collections import OrderedDict
from datetime import datetime
from typing import Any, Dict, List

from aiohttp import web
from loguru import logger
from sqlalchemy import text

from adapters.mapping import BILL_TYPE_TABLE_MAPPING
from config import settings
from core import risk_guard
from core.db import get_session_factory
from core.job_recorder import TRIGGER_API
# 审计只记「谁清了哪张表、多少行」，不含行内容；redact_text 用于擦掉异常文本里可能带的口令
from core.pii import redact_text

# 回滚清空的确认词：必须由调用方显式带上，防止"少传一个参数就把数据清了"
PURGE_CONFIRM_WORD = "PURGE"

# 删除传播（软删）的确认词：与清库同一个设计——真实删除必须显式带上它。
# 两个词分开是为了让审计日志一眼看出"这次是清库还是按单号软删"。
SOFT_DELETE_CONFIRM_WORD = "SOFT_DELETE"

# 资料（基础资料）软删的确认词：与单据软删**分开**，避免"预览单据却删了客户"这类误用，
# 也让审计日志一眼看出这次动的是资料还是单据。
MASTER_SOFT_DELETE_CONFIRM_WORD = "MASTER_SOFT_DELETE"


def _purgeable_tables(bill_types: list, scope: str = "biz") -> list:
    """回滚清空**允许删的表**。

    <p>`scope` 决定范围（2026-10-15 加，用户要求「开发阶段能一键清掉当前租户同步的数据」）：</p>
    <ul>
      <li>`biz`（默认）= 该批单据类型在引擎映射里登记过的主表 + 明细表 —— 与原行为一致；</li>
      <li>`all` = 业务表 **加上** 基础资料表（`MASTER_SYNC_TABLES` 里登记的商品/客户/
          供应商/仓库/账户/科目…）。</li>
    </ul>

    <p>为什么要能清资料：资料不干净时重跑会继承上一轮的脏数据（比如上一轮把某个商品
    的编码/分类写错了，重跑只是"更新"它，错误一直在）。开发阶段要的是"从零开始"。</p>

    安全边界不变：表名全部来自常量（`BILL_TYPE_TABLE_MAPPING` / `MASTER_SYNC_TABLES`），
    **不接受调用方传表名**；配置表 / `sys_*` / 号段一律不在其中。
    台账（`sync_history`/`sync_records`/`sync_dead_letter`）也不在这里，由调用方单独处理。
    """
    tables: list = []
    if scope == "all":
        # 函数内 import：core.master_sync 依赖较重，放在模块顶层会在引擎启动时
        # 与 adapters 形成循环 import 的风险（api_server 已被 main 反向依赖）。
        from core.master_sync import MASTER_SYNC_TABLES
        for group in MASTER_SYNC_TABLES.values():
            for t in group:
                if t not in tables:
                    tables.append(t)
    for b in bill_types:
        for t in BILL_TYPE_TABLE_MAPPING.get(b, []):
            if t not in tables:
                tables.append(t)
    return tables


# 最近任务的内存登记表（进程内，重启即清空；持久记录请查 sync_history 表）
_JOBS: "OrderedDict[str, Dict[str, Any]]" = OrderedDict()

# job_id → asyncio.Task（**任务取消**用，`POST /api/sync/cancel`）。
#
# 为什么要这张表：job 元数据只说明"有这么一个作业"，真正能把它停下来的只有那个
# asyncio.Task。没有引用就取消不了 —— 用户点了「停止」，后台还在跑，页面上会变成
# "已取消但数据还在涨"，比不提供这个按钮更糟。
#
# 生命周期（与 _JOBS 同步维护，不留悬垂引用）：
#   ① 创建：`asyncio.create_task(...)` 之后立刻 `_TASKS[job_id] = task`；
#   ② 移除：任务收尾时（`_run_job` / 更新 / 资料 的 finally 末尾）`_TASKS.pop(job_id)`；
#   ③ 兜底：`task.add_done_callback` 里再 pop 一次 —— 任务被取消/异常退出时
#      不一定走得到 finally（进程退出、事件循环关闭），回调保证表不会越攒越大。
# ⚠️ 只在**进程内**有效：多副本时别的副本上的 task 取消不了，跨副本取消要靠
#    DB 里的状态标记（本次不做，见报告「后续」）。
_TASKS: Dict[str, "asyncio.Task[Any]"] = {}


def _register_task(job_id: str, task: "asyncio.Task[Any]") -> None:
    """登记后台任务（见 `_TASKS` 的生命周期说明）"""
    _TASKS[job_id] = task

    def _on_done(t: "asyncio.Task[Any]") -> None:
        # 只清理"还指着它自己"的那条：同名 job 理论上不会复用，但这样写能
        # 避免将来的 id 复用把新任务误删。
        if _TASKS.get(job_id) is t:
            _TASKS.pop(job_id, None)

    task.add_done_callback(_on_done)

# 本进程内**最后一次作业结束**的时刻（time.monotonic），供空闲自动停机判定；
# 一次都没跑过时为 None —— 刚被后端拉起来的引擎不能被误停。
_LAST_JOB_FINISHED_AT: float | None = None

# 「引擎正忙」计数：所有长任务（单据同步 / 基础资料同步 / …）进出都要 ±1，
# 见 task_begin / task_end。
_RUNNING_TASKS = 0
_MAX_JOBS = 200

# 远程停止回调（由 main.py 启动时注入）—— 本模块**不反向 import main**，避免循环依赖。
# 用户口径（2026-10-15）：「外链同步不是大部分时间都使用，使用的时候要能启动、
# 使用结束要能停止」⇒ 引擎必须能被后端**优雅停掉**，而不是只能 kill 或 7×24 常驻。
_SHUTDOWN_HOOK = None


def set_shutdown_hook(fn) -> None:
    """注册「优雅停止」回调（main.py 调用）"""
    global _SHUTDOWN_HOOK
    _SHUTDOWN_HOOK = fn


# 最后一次收到**后端心跳**的时刻（0 = 从未收到）。
# 用户口径（2026-10-15）：「外链同步如果系统平台停止了，这个外链同步也停止」——
# 所以后端要定期声明"我还在"，引擎的看门狗据此判断该不该活着。
_LAST_BACKEND_HEARTBEAT: float = 0.0


async def backend_heartbeat(request: web.Request) -> web.Response:
    """后端心跳（`POST /api/sync/heartbeat`）：系统平台还活着。"""
    global _LAST_BACKEND_HEARTBEAT
    _LAST_BACKEND_HEARTBEAT = time.time()
    return web.json_response({"success": True})


def backend_silent_seconds() -> float:
    """
    后端已经沉默多少秒。

    **从未收到过心跳时返回 -1** —— 表示"手动模式、不受管"。
    这个区分是刻意的：手动 `python main.py` 起的引擎没人发心跳，
    若也按超时杀，调试时最需要它活着的时候反而起不住（见 main.py 的看门狗说明）。
    """
    if _LAST_BACKEND_HEARTBEAT <= 0:
        return -1.0
    return time.time() - _LAST_BACKEND_HEARTBEAT


async def shutdown(request: web.Request) -> web.Response:
    """
    优雅停止本引擎（`POST /api/sync/shutdown`）。

    <p>延迟 0.5 秒再回调：让这个 HTTP 响应先发出去 —— 立刻触发停止的话，
    调用方拿到的是"连接被重置"，而不是"引擎正在停止"。</p>
    """
    if _SHUTDOWN_HOOK is None:
        return web.json_response(
            {"success": False, "message": "当前运行模式不支持远程停止（未注册停止回调）"}, status=400)
    logger.warning("收到远程停止请求，引擎将在 0.5s 后开始优雅退出")
    asyncio.get_running_loop().call_later(0.5, _SHUTDOWN_HOOK)
    return web.json_response({"success": True, "message": "引擎正在停止"})


async def health_check(request: web.Request) -> web.Response:
    """
    健康检查（`GET /health`）—— **liveness 为准，readiness 附加**。

    <p>原有字段（`status`/`version`/`mode`/`runningJobs`）**一个都不动**：Java 侧的探活
    代码与部署脚本都在读它们，改签名或改值是破坏性变更。</p>

    <p>追加 `readiness`：告警系统需要区分「进程活着」和「依赖是好的」。
    但它**只做状语，不做闸门** —— DB 查不通时 `readiness.db=false`，HTTP 仍然是 200。
    理由：引擎是常驻旁路服务，数据库短暂不可用（重启/主从切换）不该让 k8s/看门狗把引擎
    反复重启；同步本来就会在下一轮自己重试，而重启会把正在跑的作业连同断点一起打断。</p>
    """
    running_jobs = sum(1 for j in _JOBS.values() if j["status"] == "running")
    readiness = await _readiness_snapshot()
    return web.json_response({
        # ── 原有字段（兼容，勿改）──
        "status": "ok",
        "version": "0.2.0",
        "mode": "daemon",
        "runningJobs": running_jobs,
        # ── 追加：就绪细节（DB 不通也不影响 HTTP 200）──
        "readiness": {
            "db": readiness["db"],
            "pendingDeadLetters": readiness["pendingDeadLetters"],
            "oldestRunningMinutes": readiness["oldestRunningMinutes"],
            # 下面两个是**附加**诊断位，只增不改：DB 不通时它们的结构保持为 -1 / 空列表
            "runningJobsInDb": readiness["runningJobsInDb"],
            "deadLettersByStatus": readiness["deadLettersByStatus"],
            # 风控停机（kill switch）状态：true = 已停止一切外发请求，需人工复位
            # （POST /api/sync/guard/reset）。只读内存、不查库，所以这里不会失败。
            "riskGuardTripped": risk_guard.is_tripped(),
        },
    })


# ══════════════════════════════════════════════════════════════════
# 可观测性快照（/health 的 readiness 与 /metrics 共用同一批查询）
# ══════════════════════════════════════════════════════════════════

# /metrics 里 `sync_last_success_age_seconds{config_id,bill_type}` 最多吐多少个序列。
# 标签基数爆炸是 Prometheus 最经典的踩坑：租户 × 28 类单据 × 多配置很容易上千条，
# 每条一个时间序列，指标端点自己反而先把引擎拖慢。
METRICS_MAX_SERIES = 50

# 失败态死信也计入「待处理」：dead = 自动重投已放弃，等人介入，这恰恰是最该告警的那种
_DL_PENDING_STATUSES = ("pending", "retrying", "dead")


async def _observability_snapshot() -> Dict[str, Any]:
    """
    采集一次可观测性数据（只读 SQL）。

    <p><b>任何失败都不外抛</b>：这三个端点是要被探活/抓取**高频**调用的，
    查库失败时返回一份 `db=False` 的空快照，让端点本身仍然可用 ——
    否则数据库抖一下，监控端看到的是「指标端点 500」，而不是「引擎的库连不上」，
    真正的原因被埋在噪音里。</p>

    Returns:
        {
          "db": bool,                     # 三块查询是否都成功
          "runningJobsInDb": int,         # sync_job.status='running' 的条数
          "oldestRunningMinutes": int,    # 最老的 running 已跑了多少分钟（-1 = 无 running 或查不到）
          "deadLettersByStatus": {status: n},
          "pendingDeadLetters": int,      # pending+retrying+dead 合计
          "lastSuccess": [{configId, billType, ageSeconds}],
        }
    """
    snap: Dict[str, Any] = {
        "db": False,
        "runningJobsInDb": 0,
        "oldestRunningMinutes": -1,
        "deadLettersByStatus": {},
        "pendingDeadLetters": 0,
        "lastSuccess": [],
    }
    try:
        async with get_session_factory()() as session:
            # ── ① 运行中的作业（当前态）──
            # 用 now() - started_at 在库里算：引擎和库可能不在同一台机器/同一时区，
            # 拿 Python 的 datetime 去减库里的 TIMESTAMP 会引入时区误差。
            row = (await session.execute(text(
                """
                SELECT COUNT(*) AS n,
                       COALESCE(MAX(EXTRACT(EPOCH FROM (now() - COALESCE(started_at, now()))) / 60), 0) AS age_min
                  FROM sync_job
                 WHERE status = 'running' AND deleted = 0
                """
            ))).mappings().first()
            running = int((row or {}).get("n") or 0)
            age_min = float((row or {}).get("age_min") or 0)
            snap["runningJobsInDb"] = running
            # 没有 running 时 MAX() 是 NULL/0 —— 报 -1 表示"无"，与"刚跑了 0 分钟"区分开
            snap["oldestRunningMinutes"] = int(age_min) if running > 0 else -1

            # ── ② 死信按状态（错误队列水位）──
            rows = (await session.execute(text(
                "SELECT status, COUNT(*) AS n FROM sync_dead_letter GROUP BY status"
            ))).mappings().all()
            by_status = {str(r["status"]): int(r["n"]) for r in rows}
            snap["deadLettersByStatus"] = by_status
            snap["pendingDeadLetters"] = sum(
                int(by_status.get(s, 0)) for s in _DL_PENDING_STATUSES)

            # ── ③ 每类单据"最后一次成功"距今多久（新鲜度）──
            # 从 `sync_history` 取（Java 侧 Flyway 建表，Python 与 Java 共用同一张），
            # 只取最近成功的一行/类；`master:*` 也算一类（资料同步同样是同步）。
            # 只保留最近 30 天内成功的，避免把"半年前成功过一次"的老配置也算成新鲜。
            rows = (await session.execute(text(
                """
                SELECT config_id, bill_type,
                       EXTRACT(EPOCH FROM (now() - MAX(COALESCE(end_time, start_time)))) AS age_sec
                  FROM sync_history
                 WHERE status = 'success'
                   AND bill_type IS NOT NULL
                   AND COALESCE(end_time, start_time) > now() - interval '30 days'
                 GROUP BY config_id, bill_type
                 ORDER BY age_sec ASC
                 LIMIT :lim
                """
            ), {"lim": METRICS_MAX_SERIES})).mappings().all()
            snap["lastSuccess"] = [
                {
                    "configId": int(r["config_id"]),
                    "billType": str(r["bill_type"]),
                    "ageSeconds": int(float(r["age_sec"] or 0)),
                }
                for r in rows
                if r["config_id"] is not None
            ]
        snap["db"] = True
    except Exception as e:                      # noqa: BLE001 - 观测端点绝不因此挂掉
        logger.warning("采集可观测性数据失败（端点仍返回，db=false）: {}", str(e)[:300])
        snap["db"] = False
    return snap


async def _readiness_snapshot() -> Dict[str, Any]:
    """`/health` 用的就绪快照（DB 挂掉时返回一份"全空"的可序列化结果）。"""
    return await _observability_snapshot()


def _prom_escape(value: str) -> str:
    """转义 Prometheus 标签值里的 `\\` `"` 和换行（写出坏格式会让整个抓取失败）。"""
    return (str(value).replace("\\", "\\\\").replace('"', '\\"')
            .replace("\n", "\\n"))


async def metrics(request: web.Request) -> web.Response:
    """
    Prometheus 文本格式指标（`GET /metrics`，`text/plain; version=0.0.4`）。

    <p>为什么要有它（用户口径：iPaaS 成熟系统标准）：引擎跑在独立进程里，Java 侧的
    管理页只看得到"历史里写了什么"，看不到**当前**有没有作业卡住、死信是否在堆积。
    这几个指标正好对应运维最常问的三句话：</p>
    <ul>
      <li>`sync_running_jobs` —— 现在在跑几个？（突然变 0 / 长期不为 0 都是信号）</li>
      <li>`sync_oldest_running_minutes` —— 最老的那个跑了多久？（几小时不动 = 卡死）</li>
      <li>`sync_dead_letters` / `sync_pending_dead_letters` —— 失败队列在涨吗？</li>
      <li>`sync_last_success_age_seconds` —— 哪一类单据已经很久没同步成功了？</li>
    </ul>

    <p>⚠️ **标签基数有上限**（`METRICS_MAX_SERIES`=50）：`{config_id, bill_type}` 是全笛卡尔积
    最容易爆的地方（租户多、单据类型 28 类）。超出的序列不输出，宁可少看几条，
    也不能让指标端点拖垮引擎（Prometheus 抓取超时也算一次故障）。</p>

    <p>标签值全部转义后再拼：`bill_type` 里如果出现引号/反斜杠，未转义会直接写出非法格式，
    整个抓取批次作废 —— 那是"看板全空"，排查起来比指标缺失本身更费时间。</p>
    """
    snap = await _observability_snapshot()
    running_jobs = sum(1 for j in _JOBS.values() if j["status"] == "running")
    # 内存里的 _JOBS 与库里的 sync_job 各有所长：前者是本进程实时（含"更新/资料"这类
    # 不进 _JOBS 的除外），后者跨重启可见。取**较大值**更贴近"现在到底有没有在跑"。
    running = max(running_jobs, int(snap["runningJobsInDb"]))

    lines: List[str] = []

    def _metric(name: str, mtype: str, help_text: str, samples: List[str]) -> None:
        """按 Prometheus 文本格式写一组指标（HELP / TYPE / 样本）。"""
        lines.append(f"# HELP {name} {help_text}")
        lines.append(f"# TYPE {name} {mtype}")
        lines.extend(samples)

    _metric(
        "sync_running_jobs", "gauge",
        "当前正在执行的外链同步作业数（进程内任务与 sync_job 运行中行取较大值）",
        [f"sync_running_jobs {running}"],
    )
    _metric(
        "sync_pending_dead_letters", "gauge",
        "待处理的死信数（status 为 pending/retrying/dead，dead=重投已放弃需人工介入）",
        [f"sync_pending_dead_letters {int(snap['pendingDeadLetters'])}"],
    )
    _metric(
        "sync_dead_letters", "gauge",
        "死信总数（按 status 分标签；status=dead 表示重投超限已放弃）",
        [
            f'sync_dead_letters{{status="{_prom_escape(s)}"}} {n}'
            for s, n in sorted(snap["deadLettersByStatus"].items())
        ] or ["# HELP sync_dead_letters_no_data 暂无死信记录（本行是注释，不计入指标）"],
    )
    _metric(
        "sync_oldest_running_minutes", "gauge",
        "最老的运行中作业已执行的分钟数（-1 表示当前没有运行中的作业）",
        [f"sync_oldest_running_minutes {int(snap['oldestRunningMinutes'])}"],
    )
    _metric(
        "sync_last_success_age_seconds", "gauge",
        "每类单据最后一次同步成功距今的秒数（仅最近 30 天内成功过的；最多 "
        f"{METRICS_MAX_SERIES} 条序列）",
        [
            'sync_last_success_age_seconds{{config_id="{}",bill_type="{}"}} {}'.format(
                _prom_escape(item["configId"]), _prom_escape(item["billType"]),
                int(item["ageSeconds"]))
            for item in snap["lastSuccess"][:METRICS_MAX_SERIES]
        ] or ["# 暂无可用的成功记录（引擎尚未成功同步过，或最近 30 天无成功）"],
    )
    # 数据库可用性也吐一条：抓取端据此告警，不必再打 /health
    _metric(
        "sync_observability_db_up", "gauge",
        "指标采集所用的数据库连接是否可用（1=可用；0 时上面的数值可能不完整）",
        [f"sync_observability_db_up {1 if snap['db'] else 0}"],
    )

    body = "\n".join(lines) + "\n"
    # ── 追加：引擎内部指标（风控/配额/AIMD/登录）与两个实时 gauge ──
    # 这些是 `core.engine_metrics` 里的进程内累计量（请求数、429 数、风控触发数、
    # 登录次数…）。`render_prometheus()` 在没有任何指标时返回空串，拼上去仍是合法文本
    # （Python 字符串的隐式 str，绝不会变成 None 或 "None"）。
    #
    # 两个 gauge 在这里现算：/metrics 是抓取入口，页面不必再打一次 /api/sync/limits。
    from adapters.sources.ql361.client import get_global_rate
    from core.engine_metrics import render_prometheus as render_engine_metrics, set_gauge

    try:
        set_gauge("sync_engine_current_rps", get_global_rate())
        set_gauge("sync_engine_guard_tripped", 1.0 if risk_guard.is_tripped() else 0.0)
        # 熔断器状态：1=open（正在拒绝请求），0=closed/half_open。
        # 加上 failures 便于看"是不是刚刚连续失败到阈值"。
        from core.circuit import snapshot as circuit_snapshot

        for ckey, csnap in circuit_snapshot().items():
            set_gauge("sync_engine_circuit_open",
                      1.0 if csnap.get("state") == "open" else 0.0,
                      {"key": ckey})
            set_gauge("sync_engine_circuit_failures",
                      float(csnap.get("failures", 0) or 0), {"key": ckey})
    except Exception as e:                      # noqa: BLE001 - 指标端点不能因此 500
        logger.debug("写入引擎 gauge 失败（忽略）: {}", str(e)[:160])
    body = body + render_engine_metrics()
    # Content-Type 必须是 `text/plain; version=0.0.4`（Prometheus 文本格式的版本号，
    # 抓取端会据此解析；只写 text/plain 也认，但显式带版本更规范）。
    return web.Response(
        text=body,
        headers={"Content-Type": "text/plain; version=0.0.4; charset=utf-8"},
    )


async def reconcile_deleted_api(request: web.Request) -> web.Response:
    """
    **源端删除对账（dry-run）**：`POST /api/sync/reconcile-deleted`

    Body: `{"config_id": 7, "bill_type": "601", "max_pages": 50, "sample": 50}`
    （`bill_type` / `max_pages` / `sample` 可选）

    <p>拉取式同步看不到源端删除 —— 源端删了单，本地照旧按它算库存和应收应付。
    这里做**低频的单号全集对账**：把源端每类单据的主键全集翻一遍，与本地
    `sync_records.source_id` 求差集，**只报告、绝不删改任何数据**。</p>

    <p><b>差异只告警，人工确认后才处理。</b>——为什么不能自动删：源端"看不见"的原因
    远不止删除（权限收窄 / 红冲 / 报表口径变化 / 我们只翻了几页），
    自动删等于把"看不见"当"不存在"，判断错一次就是不可逆的数据损失。</p>

    <p>返回 200 且 `success=true` 表示对账本身跑通了（**不表示没有差异**）——
    差异看每类的 `missingCount`，且必须先看 `truncated`：
    `truncated=true` 时该类的 missing 只是"没翻完"，不能据此判定删除。</p>
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)
    try:
        config_id = int(config_id)
        max_pages = int(body.get("max_pages") or 50)
        sample = int(body.get("sample") or 50)
    except (TypeError, ValueError):
        return web.json_response(
            {"success": False, "message": "config_id / max_pages / sample 必须是数字"}, status=400)
    if max_pages <= 0:
        return web.json_response(
            {"success": False, "message": "max_pages 必须大于 0（对账页数上限）"}, status=400)

    from core.db import get_config_by_id

    config = await get_config_by_id(config_id)
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    from core.reconcile import reconcile_deleted

    try:
        page_size = int(body.get("page_size") or 200)
    except (TypeError, ValueError):
        return web.json_response(
            {"success": False, "message": "page_size 必须是数字"}, status=400)

    try:
        # 全程 await（源端是 aiohttp、本地是 asyncpg），不阻塞事件循环；
        # 但一个对账可能要翻几百页，前端/Java 侧必须按"慢接口"的超时来调。
        result = await reconcile_deleted(
            config_id=config_id,
            bill_type=body.get("bill_type"),
            max_pages=max_pages,
            page_size=page_size,
            sample=sample,
        )
    except Exception as e:                      # noqa: BLE001 - 兜底：对账不该 500 掉整条链路
        logger.exception("源端删除对账失败: configId={}", config_id)
        return web.json_response(
            {"success": False, "dryRun": True, "message": f"对账失败: {str(e)[:300]}"}, status=500)

    if not result.get("success"):
        # 配置停用 / 登录失败这类前置问题：400 让调用方一眼看出"是我请求的问题"
        return web.json_response(
            {"success": False, "dryRun": True, "message": result.get("error") or "对账未执行",
             "result": result},
            status=400)
    return web.json_response(result)


async def soft_delete_sources_api(request: web.Request) -> web.Response:
    """
    **删除传播（按主键软删）**：`POST /api/sync/deletion/soft-delete`

    Body:
    ```
    {"config_id": 7, "bill_type": "601",
     "source_ids": ["1393425168", "-1755"],   # 必填：源侧 billid（数字字符串）
     "actor": "zhangsan",                      # 可选：审计操作人
     "dry_run": true,                          # 可选，默认 true
     "confirm": "SOFT_DELETE"}                 # 真实执行时必填
    ```

    <p>它是「对账 → 人工确认 → 执行」闭环的最后一步，但**闸门全部在人手上**：</p>
    <ul>
      <li>`source_ids` 必须由调用方**逐个点名的**给出（上限 5000）——
          没有"把该配置所有缺失都删掉"这种入口，最坏情况是"少删"，不可能是"多删"；</li>
      <li>不传 `dry_run` 或传 true ⇒ 只统计命中行数，一行都不改；</li>
      <li>真实删除必须同时满足 `dry_run=false` **且** `confirm=SOFT_DELETE` ——
          两个条件分开写，是为了让"只想预览却写错参数"的调用在第一步就撞墙；</li>
      <li>表名只来自引擎白名单（`BILL_TYPE_TABLE_MAPPING[bill_type][0]`），
          调用方**不能**指定表；删除范围固定带 `tenant_id`（取配置的租户）；</li>
      <li>只更新 `deleted = 0` 的行（幂等，也绝不"复活"已删行）；</li>
      <li>真实执行前先写 `sync_deletion_audit`（V11.761.0），写不进去 ⇒ 中止、返回 500。</li>
    </ul>

    <p>返回 `auditId` / `requested` / `affected` / `dryRun`，可按 `auditId` 去
    `sync_deletion_audit` 核对；`dropped` 里是非数字/重复而被忽略的主键原值。</p>
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)
    if not isinstance(body, dict):
        return web.json_response({"success": False, "message": "请求体必须是 JSON 对象"}, status=400)

    config_id = body.get("config_id")
    bill_type = body.get("bill_type")
    source_ids = body.get("source_ids")

    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)
    if not bill_type:
        return web.json_response({"success": False, "message": "缺少 bill_type"}, status=400)
    if not isinstance(source_ids, list) or not source_ids:
        # 空列表直接拒：它最可能的成因是上游取错了变量，
        # 而"空 source_ids 不做任何事却返回成功"会让人误以为处理过了。
        return web.json_response(
            {"success": False, "message": "source_ids 必须是非空数组（逐个点名的源主键）"},
            status=400)

    dry_run = bool(body.get("dry_run", True))
    confirm = str(body.get("confirm") or "")
    if not dry_run and confirm != SOFT_DELETE_CONFIRM_WORD:
        return web.json_response({
            "success": False,
            "message": ("真实删除需要确认词：先以 dry_run=true 预览命中行数，"
                        "确认后带 dry_run=false 且 confirm=%s" % SOFT_DELETE_CONFIRM_WORD),
            "confirmWord": SOFT_DELETE_CONFIRM_WORD,
        }, status=400)

    from core.deletion import MAX_SOURCE_IDS, soft_delete_sources

    try:
        result = await soft_delete_sources(
            config_id=int(config_id),
            bill_type=str(bill_type),
            source_ids=source_ids,
            actor=str(body.get("actor") or body.get("operator") or ""),
            dry_run=dry_run,
        )
    except Exception as e:                      # noqa: BLE001 - 兜底：删除链路不该 500 掉堆栈
        logger.exception("软删接口异常: configId={} billType={}", config_id, bill_type)
        return web.json_response(
            {"success": False, "dryRun": dry_run,
             "message": f"软删失败: {redact_text(e)[:300]}"}, status=500)

    if not result.get("success"):
        status = int(result.get("status") or 400)
        return web.json_response({
            "success": False, "dryRun": dry_run,
            "message": result.get("error") or "软删未执行",
            "configId": result.get("configId"), "billType": result.get("billType"),
            "table": result.get("table"), "maxSourceIds": MAX_SOURCE_IDS,
        }, status=status)

    return web.json_response({
        "success": True,
        "dryRun": bool(result.get("dryRun")),
        "configId": result.get("configId"),
        "tenantId": result.get("tenantId"),
        "billType": result.get("billType"),
        "table": result.get("table"),
        "requested": int(result.get("requested") or 0),
        "matched": int(result.get("matched") or 0),
        "affected": int(result.get("affected") or 0),
        "dropped": result.get("dropped") or [],
        "auditId": result.get("auditId"),
        "actor": result.get("actor"),
        "message": ("仅预演：未修改任何数据，命中 %d 行" % int(result.get("matched") or 0)
                    if result.get("dryRun")
                    else "已软删 %d 行（deleted=1，可按 source_id 人工撤回）"
                         % int(result.get("affected") or 0)),
    })


async def master_deletion_scan_api(request: web.Request) -> web.Response:
    """
    **资料删除对账（dry-run，只读）**：`POST /api/sync/master-deletion/scan`

    Body: `{"config_id": 7, "kinds": ["goods", "customer"]}`（`kinds` 可选）

    <p>单据侧的删除对账（`/api/sync/reconcile-deleted`）对的是 `sync_records.source_id`，
    而**资料**落的是档案表、幂等键是业务编码，根本不进 `sync_records` ——
    源端删了一个客户/商品，本地档案照旧存在、单据还能继续选到它。
    这里补上资料的差集：翻源端该类资料的**编码全集**，与本地档案表（`deleted = 0`）
    逐编码比对，只报告「本地有、源端这次没看见」，**一行都不写**。</p>

    <p>支持的 kind 与目标表/键列见 `core/master_deletion.supported_kinds()`：
    goods→erp_product.product_code、customer/supplier/logistics→biz_party.party_code
    （带 roles 过滤）、store→erp_warehouse.warehouse_code、
    brand→erp_product_brand.brand_name、unit→erp_product_unit_dict.unit_name、
    region→erp_customer_region.region_code、tag→erp_mall_tag.tag_name（仅供参考）。</p>

    <p><b>差异只告警，人工确认后才处理</b>：`missing` 的原因远不止删除
    （权限收窄 / 分页截断 `truncated` / 源接口口径变化），删错一次不可逆。
    确认后调用 `POST /api/sync/master-deletion/soft-delete`。</p>
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)
    if not isinstance(body, dict):
        return web.json_response({"success": False, "message": "请求体必须是 JSON 对象"}, status=400)

    config_id = body.get("config_id")
    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)
    try:
        config_id = int(config_id)
    except (TypeError, ValueError):
        return web.json_response({"success": False, "message": "config_id 必须是数字"}, status=400)

    kinds = body.get("kinds")
    if kinds is not None and (not isinstance(kinds, list) or not kinds):
        # 空数组 = \"扫什么？\" —— 按全量扫会让人以为\"我指定的那几类\"扫了，语义太危险
        return web.json_response(
            {"success": False, "message": "kinds 必须是非空数组（不传表示按默认顺序扫）"},
            status=400)

    try:
        max_kinds = int(body.get("max_kinds") or 0) or None
    except (TypeError, ValueError):
        max_kinds = None

    from core.db import get_config_by_id

    config = await get_config_by_id(config_id)
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    from core.master_deletion import scan_master_deletions

    try:
        # 全程 await（源端 aiohttp、本地 asyncpg），不阻塞事件循环；
        # 但它会翻源端全集（与一次资料同步等量），调用方要按\"慢接口\"的超时来调。
        result = await scan_master_deletions(
            config_id=config_id,
            kinds=kinds,
            max_kinds=max_kinds or 8,
        )
    except Exception as e:                      # noqa: BLE001 - 兜底：扫描不该 500 掉整条链路
        logger.exception("资料删除对账失败: configId={}", config_id)
        return web.json_response(
            {"success": False, "dryRun": True, "message": f"对账失败: {str(e)[:300]}"}, status=500)

    if not result.get("success"):
        return web.json_response(
            {"success": False, "dryRun": True, "message": result.get("error") or "对账未执行",
             "result": result},
            status=400)
    return web.json_response(result)


async def master_soft_delete_api(request: web.Request) -> web.Response:
    """
    **资料删除传播（按编码软删）**：`POST /api/sync/master-deletion/soft-delete`

    Body:
    ```
    {"config_id": 7, "kind": "customer",
     "codes": ["C001", "C002"],              # 必填：人工点名的资料编码
     "actor": "zhangsan",                    # 可选：审计操作人
     "dry_run": true,                        # 可选，默认 true
     "confirm": "MASTER_SOFT_DELETE"}        # 真实执行时必填
    ```

    <p>闸门全部在人手上：</p>
    <ul>
      <li>`codes` 必须由调用方**逐个点名**（上限 5000）—— 没有\"把该配置所有缺失都删掉\"
          这种入口，最坏情况是\"少删\"，不可能是\"多删\"；</li>
      <li>不传 `dry_run` 或传 true ⇒ 只统计命中行数，一行都不改、不写审计；</li>
      <li>真实删除必须同时 `dry_run=false` **且** `confirm=MASTER_SOFT_DELETE`；</li>
      <li>表名/键列只来自引擎白名单（`master_sync.TARGETS` + 标识符校验），
          调用方**不能**指定表；删除范围固定带 `tenant_id`（取配置的租户），
          客户/供应商/物流额外带 `roles`；</li>
      <li>只更新 `deleted = 0` 的行（幂等，也绝不\"复活\"已删行）；</li>
      <li>真实执行前先写 `sync_master_deletion_audit`（V11.762.0），写不进去 ⇒ 中止、返回 500。</li>
    </ul>

    <p>返回 `auditId` / `requested` / `matched` / `affected` / `dryRun` / `dropped`，
    可按 `auditId` 去 `sync_master_deletion_audit` 核对。</p>
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)
    if not isinstance(body, dict):
        return web.json_response({"success": False, "message": "请求体必须是 JSON 对象"}, status=400)

    config_id = body.get("config_id")
    kind = body.get("kind")
    codes = body.get("codes")

    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)
    if not kind:
        return web.json_response({"success": False, "message": "缺少 kind"}, status=400)
    if not isinstance(codes, list) or not codes:
        # 空列表直接拒：最可能的成因是上游取错了变量，
        # 而\"空 codes 什么也没做却返回成功\"会让人误以为处理过了。
        return web.json_response(
            {"success": False, "message": "codes 必须是非空数组（逐个点名的资料编码）"},
            status=400)

    # 只有显式 false 才是真实执行：`body.get("dry_run", True)` 遇到 null 会返回 None，
    # 沿用 core/master_deletion 的 `is not False` 口径，避免\"传了 null 就真删\"。
    dry_run = body.get("dry_run", True) is not False
    confirm = str(body.get("confirm") or "")
    if not dry_run and confirm != MASTER_SOFT_DELETE_CONFIRM_WORD:
        return web.json_response({
            "success": False,
            "message": ("真实删除需要确认词：先以 dry_run=true 预览命中行数，"
                        "确认后带 dry_run=false 且 confirm=%s"
                        % MASTER_SOFT_DELETE_CONFIRM_WORD),
            "confirmWord": MASTER_SOFT_DELETE_CONFIRM_WORD,
        }, status=400)

    from core.db import get_config_by_id

    config = await get_config_by_id(int(config_id))
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    from core.master_deletion import MAX_CODES, soft_delete_master

    try:
        result = await soft_delete_master(
            config_id=int(config_id),
            kind=str(kind),
            codes=codes,
            actor=str(body.get("actor") or body.get("operator") or ""),
            dry_run=dry_run,
        )
    except Exception as e:                      # noqa: BLE001 - 删除链路不该 500 掉堆栈
        logger.exception("资料软删接口异常: configId={} kind={}", config_id, kind)
        return web.json_response(
            {"success": False, "dryRun": dry_run,
             "message": f"资料软删失败: {redact_text(e)[:300]}"}, status=500)

    if not result.get("success"):
        return web.json_response({
            "success": False, "dryRun": dry_run,
            "message": result.get("error") or "资料软删未执行",
            "configId": result.get("configId"), "kind": result.get("kind"),
            "table": result.get("table"), "keyCol": result.get("keyCol"),
            "maxCodes": MAX_CODES,
        }, status=int(result.get("status") or 400))

    return web.json_response({
        "success": True,
        "dryRun": bool(result.get("dryRun")),
        "configId": result.get("configId"),
        "tenantId": result.get("tenantId"),
        "kind": result.get("kind"),
        "table": result.get("table"),
        "keyCol": result.get("keyCol"),
        "roles": result.get("roles"),
        "requested": int(result.get("requested") or 0),
        "matched": int(result.get("matched") or 0),
        "affected": int(result.get("affected") or 0),
        "dropped": result.get("dropped") or [],
        "auditId": result.get("auditId"),
        "actor": result.get("actor"),
        "message": ("仅预演：未修改任何数据，命中 %d 行" % int(result.get("matched") or 0)
                    if result.get("dryRun")
                    else "已软删 %d 行（deleted=1，可按编码人工撤回）"
                         % int(result.get("affected") or 0)),
    })


async def list_sources(request: web.Request) -> web.Response:
    """
    列出所有已注册的外部平台（单一真源）

    Java 前端「外链同步」的来源下拉与单据类型清单都应取这里，
    避免前端再维护一套与引擎冲突的编码语义。
    """
    from adapters.sources import list_sources as _list

    return web.json_response({"success": True, "sources": _list()})


async def trigger_sync(request: web.Request) -> web.Response:
    """
    手动触发同步（真实执行）

    POST /api/sync/trigger
    Body: {"config_id": 1, "sync_type": "incremental", "wait": false}

    - 默认异步：立即返回 job_id，由后台任务执行（大单据量不会卡住 HTTP）
    - wait=true：等待本次同步结束后返回明细结果（受 timeout 限制）
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    sync_type = body.get("sync_type") or "incremental"
    wait = bool(body.get("wait"))
    # 可选：**只跑这些单据类型**（同步历史里"重跑这一条"用它，避免整批 28 类全重跑）
    bill_types = body.get("bill_types") or None
    # 可选：**强制重拉**。默认 False ⇒ 全量同步跳过"上次已完整同步过"的类型
    # （用户口径 2026-10-15：「前面批次同步过的不能再重复同步」；
    #   报障原文：「停止同步重启系统以后重新同步把前次同步的又跑了一遍」）。
    # 只有同步历史里点「重跑这条」才传 True —— 那时用户要的就是从头再拉一遍。
    force = bool(body.get("force"))

    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)

    try:
        config_id = int(config_id)
    except (TypeError, ValueError):
        return web.json_response({"success": False, "message": "config_id 必须是数字"}, status=400)

    from core.db import get_config_by_id

    config = await get_config_by_id(config_id)
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    # 并发作业会把事件循环卡死（见 orchestrator._SYNC_LOCK），派发前直接拒绝
    from core.orchestrator import sync_busy
    if sync_busy():
        return web.json_response(
            {"success": False, "message": "引擎正在执行其它同步作业，请稍后再试"})

    job_id = uuid.uuid4().hex[:16]
    job = {
        "jobId": job_id,
        "configId": config_id,
        "tenantId": config["tenant_id"],
        "sourceType": config["source_type"],
        "syncType": sync_type,
        "billTypes": bill_types,
        "force": force,
        "status": "running",
        "startedAt": datetime.now().isoformat(timespec="seconds"),
        "finishedAt": None,
        "result": None,
        "error": None,
    }
    _JOBS[job_id] = job
    _prune_jobs()

    task = asyncio.create_task(_run_job(job, sync_type, bill_types, force))
    # 登记到 _TASKS：`POST /api/sync/cancel` 靠它把这次作业真的停下来（见 _TASKS 说明）
    _register_task(job_id, task)
    logger.info("HTTP 触发同步: configId={}, type={}, jobId={}", config_id, sync_type, job_id)

    if wait:
        try:
            await asyncio.wait_for(asyncio.shield(task), timeout=120)
        except asyncio.TimeoutError:
            pass
        return web.json_response({
            "success": job["status"] != "failed",
            "jobId": job_id,
            "status": job["status"],
            "message": _job_message(job),
            "result": job["result"],
            "error": job["error"],
        })

    return web.json_response({
        "success": True,
        "async": True,
        "jobId": job_id,
        "status": "running",
        "message": "同步任务已启动，可在「同步历史」查看结果",
    })


async def trigger_master_sync(request: web.Request) -> web.Response:
    """
    手动触发**基础资料**同步（商品/客户/供应商/仓库/银行账户/分类/标签/等级/价格关联）

    POST /api/sync/master
    Body: {"config_id": 1}   可选 {"kinds": ["goods","customer"], "incremental": true}

    - `kinds`：**只刷指定的资料项**（同步历史里基础资料行的「同步此项」用它）；
    - `incremental`：整档调用时跳过最近已成功同步过的资料项，避免重复拉取。

    与单据同步（/api/sync/trigger）分开：单据只带出"用到的"资料，
    这一步才把源系统的档案全量搬过来。

    <p><b>运行元数据（V11.754.0）</b>：一次资料同步也登记一条 `sync_job`
    （sync_type=master，trigger_type=api），job_id 形如 `master_<config>_<时刻>_<随机>`。
    这样「同步历史」里那批 `master:<kind>` 行能按 job_id 归到同一次运行下。</p>
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)

    from core.db import get_config_by_id

    config = await get_config_by_id(int(config_id))
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    # 与「更新」同一口径：并发作业会把事件循环卡死（见 orchestrator._SYNC_LOCK），
    # 派发前直接拒绝，别让页面提示"已启动"却什么也没跑。
    from core.orchestrator import TenantSyncOrchestrator, sync_busy
    if sync_busy():
        return web.json_response(
            {"success": False, "message": "引擎正在执行其它同步作业，请稍后再试"})

    from core.job_recorder import (finish_job, job_context, new_job_id,
                                  start_job, stats_from_master)

    orchestrator = TenantSyncOrchestrator()
    kinds = body.get("kinds")
    incremental = bool(body.get("incremental"))
    tenant_id = int(config["tenant_id"])
    job_id = new_job_id(f"master_{int(config_id)}")

    async def _run_master_job() -> None:
        # 基础资料同步也走 task_begin/end：它不登记在 _JOBS 里，不标记的话
        # 空闲自动停机会把正在跑的它当成"引擎闲着"掐掉。
        task_begin()
        with job_context(job_id):
            try:
                await start_job(
                    tenant_id=tenant_id, config_id=int(config_id), job_id=job_id,
                    source_type=config.get("source_type"), sync_type="master",
                    trigger_type=TRIGGER_API, bill_types=list(kinds) if kinds else [],
                )
            except Exception as e:                      # noqa: BLE001
                logger.warning("登记同步运行失败（不影响同步）: {}", e)
            result: Dict[str, Any] = {}
            cancelled = False
            try:
                result = await orchestrator.sync_master(int(config_id), kinds,
                                                        trigger_type="manual",
                                                        incremental=incremental)
                if not result.get("success"):
                    logger.warning("基础资料同步存在失败项: {}", result.get("failed"))
            except asyncio.CancelledError:
                logger.warning("基础资料同步被取消: jobId={}", job_id)
                cancelled = True
                raise
            except Exception:                          # noqa: BLE001
                logger.exception("基础资料同步失败")
            finally:
                try:
                    failed = result.get("failed")
                    # 收口用新任务跑：取消流程里原地 await 会立刻再抛一次 CancelledError
                    await _await_uncancelled(finish_job(
                        tenant_id=tenant_id, job_id=job_id,
                        status=("cancelled" if cancelled else
                                "success" if result.get("success") else "failed"),
                        stats=stats_from_master(result),
                        error=("用户取消：本次资料同步已停止" if cancelled else
                               f"失败项: {failed}" if failed else None),
                    ))
                except Exception as e:                  # noqa: BLE001
                    logger.warning("写同步运行汇总失败（不影响同步）: {}", e)
                task_end()

    # 异步模式（页面用）：基础资料整档要几分钟，不能让 HTTP 一直挂着。
    # 结果看「同步历史」里 `master:<kind>` 那些行。
    if bool(body.get("async")):
        _master_task = asyncio.create_task(_run_master_job())
        # 资料同步也能被 /api/sync/cancel 取消（job_id 形如 master_<config>_<时刻>_<随机>）
        _register_task(job_id, _master_task)
        return web.json_response({
            "success": True,
            "async": True,
            "jobId": job_id,
            "message": "基础资料同步已启动，可在「同步历史」查看结果",
        })

    # 同步模式（脚本/工具用）：保留原来的"等它跑完再返回"。
    task_begin()
    with job_context(job_id):
        try:
            await start_job(
                tenant_id=tenant_id, config_id=int(config_id), job_id=job_id,
                source_type=config.get("source_type"), sync_type="master",
                trigger_type=TRIGGER_API, bill_types=list(kinds) if kinds else [],
            )
        except Exception as e:                          # noqa: BLE001
            logger.warning("登记同步运行失败（不影响同步）: {}", e)
        result = {}
        try:
            result = await orchestrator.sync_master(int(config_id), kinds,
                                                    trigger_type="manual",
                                                    incremental=incremental)
        except Exception as e:                            # noqa: BLE001
            logger.exception("基础资料同步失败")
            try:
                await finish_job(tenant_id=tenant_id, job_id=job_id,
                                 status="failed", error=str(e))
            except Exception:                             # noqa: BLE001
                pass
            return web.json_response({"success": False, "message": str(e)}, status=500)
        finally:
            try:
                if result:
                    failed = result.get("failed")
                    await finish_job(
                        tenant_id=tenant_id, job_id=job_id,
                        status="success" if result.get("success") else "failed",
                        stats=stats_from_master(result),
                        error=(f"失败项: {failed}" if failed else None),
                    )
            except Exception as e:                        # noqa: BLE001
                logger.warning("写同步运行汇总失败（不影响同步）: {}", e)
            task_end()

    return web.json_response(result)


async def repair_status(request: web.Request) -> web.Response:
    """
    本地补齐业务表状态（`POST /api/sync/repair`）—— **不访问源系统、不重拉**。

    <p>用 `sync_records` 里保存的原始列表行 JSON（含 status/statusname）重放最新映射，
    只 UPDATE 业务表中不一致的 `status`。用于映射修好后的存量回填
    （用户口径 2026-10-18：「只补上遗漏，避免重复大批量导入」）。</p>

    <p><b>安全闸门（2026-10-19）</b>：只回写「同步后本地没改过」的行 ——
    判定依据是 `sync_records.mapped_status` 与业务表当前 status 是否仍然相等。
    本地审核/审批/作废改过的行一律跳过。老数据没有基线，默认跳过；
    只有上线前的一次性存量补齐才允许传 `"allow_unverified": true`。</p>

    Body: `{"config_id": N}`，可选
    `{"bill_type": "905", "dry_run": true, "allow_unverified": false,
      "columns": ["status", "total_amount"]}`；`columns` 缺省 `["status"]`。
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)

    from core.db import get_config_by_id

    config = await get_config_by_id(int(config_id))
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    from core.repair import repair_status_from_records

    try:
        # 20 万行级别的本地更新，放到线程里跑，别阻塞 aiohttp 事件循环
        result = await asyncio.to_thread(
            repair_status_from_records,
            settings.db_url_sync,
            int(config["tenant_id"]),
            int(config_id),
            body.get("bill_type"),
            bool(body.get("dry_run")),
            allow_unverified=bool(body.get("allow_unverified")),
            # 列白名单：缺省 ["status"]（保持旧行为）；可传数组或逗号分隔字符串。
            # 映射修正后只回填受影响的列，避免把本地已改过的其它字段一起覆盖。
            columns=body.get("columns"),
        )
    except Exception as e:                              # noqa: BLE001
        logger.exception("本地补齐状态失败")
        return web.json_response({"success": False, "message": str(e)}, status=500)

    return web.json_response({"success": True, **result})


async def update_bill_type(request: web.Request) -> web.Response:
    """
    **「更新」**（`POST /api/sync/update`）—— 两步一次完成：

    1. **补本地遗漏**：用 `sync_records` 的原始 JSON 重放最新映射（状态等），
       不访问源系统、不重拉；
    2. **拉新数据**：对同一单据类型跑**增量**同步，只拉水位之后的新增/变更。

    用户口径（2026-10-18）：「更新补本地数据遗漏和新数据」，且「这种应该叫更新，
    不是全量同步」。全量重拉仍走 `/api/sync/trigger` 的 `force`，这里是 update。

    Body: `{"config_id": N, "bill_type": "905"}`
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    bill_type = body.get("bill_type")
    if not config_id or not bill_type:
        return web.json_response({"success": False, "message": "缺少 config_id / bill_type"}, status=400)

    from core.db import get_config_by_id

    config = await get_config_by_id(int(config_id))
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    # 引擎同一时刻只允许一个作业（并发写库会把事件循环卡死，见 orchestrator._SYNC_LOCK）。
    # 在这里就拒绝，前端才能看到"正在执行其它作业"，而不是先提示"已启动"再石沉大海。
    from core.orchestrator import sync_busy
    if sync_busy():
        return web.json_response(
            {"success": False, "message": "引擎正在执行其它同步作业，请稍后再试"})

    # ⚠️ 必须**异步**：20 万行的本地补齐要 1~2 分钟，同步返回会让前端 30s 超时
    #    （2026-10-18 用户实测：POST /update 30011ms 超时）。接口立刻返回 jobId，
    #    后台依次执行「本地补漏 → 增量拉新」，进度可查 /api/sync/job/{jobId}。
    job_id = uuid.uuid4().hex[:16]
    job = {
        "jobId": job_id,
        "configId": int(config_id),
        "tenantId": config["tenant_id"],
        "sourceType": config["source_type"],
        "syncType": "incremental",
        "billTypes": [str(bill_type)],
        "force": False,
        "status": "running",
        "startedAt": datetime.now().isoformat(timespec="seconds"),
        "finishedAt": None,
        "repair": None,
        "result": None,
        "error": None,
    }
    _JOBS[job_id] = job
    _prune_jobs()
    _server_log_task = asyncio.create_task(
        _run_update_job(job, config, int(config_id), str(bill_type)))
    _register_task(job_id, _server_log_task)

    return web.json_response({
        "success": True,
        "async": True,
        "jobId": job_id,
        "message": "更新已启动：正在补本地遗漏，随后增量拉取新数据",
    })


async def update_all_bill_types(request: web.Request) -> web.Response:
    """
    **页面级「更新全部」**（`POST /api/sync/update-all`）—— 一键更新该配置下
    **所有已启用的单据类型**：

    对每一类依次执行「本地补漏（sync_records 重放）+ 增量拉新」，最后再跑一次
    基础资料增量（TTL 内已成功的会跳过）。

    <p>不是全量重拉：不 `force`、不重灌历史。全量只能由人手动点「重跑」。
    用户口径（2026-10-18）：「页面级加个更新按钮，用户手动执行一次全量更新」。</p>

    Body: `{"config_id": N}`
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)

    from core.db import get_config_by_id

    config = await get_config_by_id(int(config_id))
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    from core.orchestrator import sync_busy
    if sync_busy():
        return web.json_response(
            {"success": False, "message": "引擎正在执行其它同步作业，请稍后再试"})

    raw_types = config.get("bill_types") or []
    if isinstance(raw_types, str):
        import json
        try:
            raw_types = json.loads(raw_types)
        except (json.JSONDecodeError, TypeError):
            raw_types = []
    bill_types = [str(x) for x in raw_types]
    if not bill_types:
        return web.json_response({"success": False, "message": "该配置没有启用任何单据类型"}, status=400)

    job_id = uuid.uuid4().hex[:16]
    job = {
        "jobId": job_id,
        "configId": int(config_id),
        "tenantId": config["tenant_id"],
        "sourceType": config["source_type"],
        "syncType": "update-all",
        "billTypes": bill_types,
        "force": False,
        "status": "running",
        "startedAt": datetime.now().isoformat(timespec="seconds"),
        "finishedAt": None,
        "progress": {},
        "result": None,
        "error": None,
    }
    _JOBS[job_id] = job
    _prune_jobs()
    _job_task = asyncio.create_task(
        _run_update_all_job(job, config, int(config_id), bill_types))
    _register_task(job_id, _job_task)

    return web.json_response({
        "success": True,
        "async": True,
        "jobId": job_id,
        "totalTypes": len(bill_types),
        "message": f"更新已启动：共 {len(bill_types)} 类单据，先补本地遗漏再增量拉新",
    })


async def _run_update_all_job(job: Dict[str, Any], config: Dict[str, Any],
                              config_id: int, bill_types: List[str]) -> None:
    """「更新全部」后台执行：逐类型补漏 + 增量，最后基础资料增量。

    运行元数据：登记的 `sync_job` 的 total_steps = 单据类型数 + 1（末尾那步基础资料），
    每跑完一类推进 finished_steps。
    """
    from core.job_recorder import (finish_job, job_context, start_job,
                                  stats_from_master,
                                  update_job_progress)
    from core.orchestrator import TenantSyncOrchestrator
    from core.repair import repair_status_from_records

    tenant_id = int(config["tenant_id"])
    orchestrator = TenantSyncOrchestrator(
        page_size=settings.PAGE_SIZE,
        page_delay=settings.PAGE_DELAY,
        max_retries=settings.MAX_RETRIES,
        retry_delay=settings.RETRY_DELAY,
    )
    task_begin()
    with job_context(job["jobId"]):
        try:
            await start_job(
                tenant_id=tenant_id, config_id=config_id, job_id=job["jobId"],
                source_type=job.get("sourceType"), sync_type="update",
                trigger_type=TRIGGER_API, bill_types=list(bill_types) + ["master"],
            )
        except Exception as e:                          # noqa: BLE001
            logger.warning("登记同步运行失败（不影响同步）: {}", e)

        synced = failed_cnt = total_cnt = 0
        finished_steps = 0
        try:
            for bt in bill_types:
                job["currentBillType"] = bt
                try:
                    # ① 本地补漏（不访问源系统）
                    repair = await asyncio.to_thread(
                        repair_status_from_records,
                        settings.db_url_sync,
                        tenant_id,
                        config_id,
                        bt,
                        False,
                    )
                    repair_info = (repair.get("results") or {}).get(bt, {})
                    # ② 增量拉新
                    result = await orchestrator.sync_config(
                        config_id=config_id,
                        sync_type="incremental",
                        trigger_type="manual",
                        bill_types=[bt],
                    )
                    job["progress"][bt] = {
                        "repair": repair_info,
                        "syncSuccess": result.get("success"),
                    }
                    # 累加计数供 sync_job 汇总（run 级 stats）
                    for r in (result.get("results") or {}).values():
                        total_cnt += int(r.get("total_records") or 0)
                        synced += int(r.get("success_count") or 0)
                        failed_cnt += (int(r.get("failed_count") or 0)
                                       + int(r.get("biz_failed") or 0))
                    logger.info("更新全部 [{}]: 补漏更新 {} 条；增量 {}", bt,
                                repair_info.get("updated", 0), result.get("success"))
                except Exception as e:                      # noqa: BLE001
                    # 单类失败不阻断其余类型
                    job["progress"][bt] = {"error": str(e)[:200]}
                    logger.exception("更新全部 [{}] 失败", bt)
                finished_steps += 1
                try:
                    await update_job_progress(
                        tenant_id=tenant_id, job_id=job["jobId"],
                        finished_steps=finished_steps,
                        records={"records_synced": synced, "records_total": total_cnt},
                    )
                except Exception:                           # noqa: BLE001
                    pass

            # ③ 基础资料增量（最近 24h 成功过的项会自动跳过）
            job["currentBillType"] = None
            master = await orchestrator.sync_master(config_id, trigger_type="manual",
                                                    incremental=True)
            job["master"] = {"success": master.get("success")}
            ms = stats_from_master(master)
            total_cnt += ms["records_total"]
            synced += ms["records_synced"]
            failed_cnt += ms["records_failed"]
            # 单类失败不阻断其余类型，但整轮不能还报 success —— 否则前端无法区分
            # 「全部成功」和「跑完了，但有几类失败」。
            has_failure = any(
                ("error" in info) or info.get("syncSuccess") is False
                for info in job["progress"].values()
            )
            job["status"] = "partial" if has_failure else "success"
        except asyncio.CancelledError:
            # 取消：循环里每个 await 都会抛 CancelledError（它不会被 except Exception 吞掉）
            logger.warning("更新全部被取消: jobId={}", job["jobId"])
            job["status"] = "cancelled"
            job["error"] = "用户取消：本次更新已停止"
            raise
        except Exception as e:                              # noqa: BLE001
            logger.exception("更新全部失败")
            job["status"] = "failed"
            job["error"] = str(e)
        finally:
            job["finishedAt"] = datetime.now().isoformat(timespec="seconds")
            try:
                # 收口用新任务跑：取消流程里原地 await 会立刻再抛一次 CancelledError
                await _await_uncancelled(finish_job(
                    tenant_id=tenant_id, job_id=job["jobId"],
                    status=("failed" if job["status"] == "failed"
                            else "cancelled" if job["status"] == "cancelled"
                            else job["status"]),
                    stats={"records_total": total_cnt, "records_synced": synced,
                           "records_failed": failed_cnt},
                    error=job.get("error"),
                    finished_steps=finished_steps + 1,
                ))
            except Exception as e:                          # noqa: BLE001
                logger.warning("写同步运行汇总失败（不影响同步）: {}", e)
            task_end()


async def _run_update_job(job: Dict[str, Any], config: Dict[str, Any],
                          config_id: int, bill_type: str) -> None:
    """「更新」的后台执行：① 本地补漏（sync_records 重放）② 增量拉新。

    运行元数据：登记 `sync_job`（sync_type=update、trigger_type=api），
    期间写出的 `sync_history`（含 master:* 台账）都带同一个 job_id。
    """
    from core.job_recorder import (finish_job, job_context, start_job,
                                  stats_from_master, summarize_results)
    from core.orchestrator import TenantSyncOrchestrator
    from core.repair import repair_status_from_records

    tenant_id = int(config["tenant_id"])
    task_begin()
    with job_context(job["jobId"]):
        try:
            await start_job(
                tenant_id=tenant_id, config_id=config_id, job_id=job["jobId"],
                source_type=job.get("sourceType"), sync_type="update",
                trigger_type=TRIGGER_API, bill_types=[bill_type],
            )
        except Exception as e:                          # noqa: BLE001
            logger.warning("登记同步运行失败（不影响同步）: {}", e)

        job["currentBillType"] = bill_type
        try:
            # ① 本地补齐：不改源系统，只 UPDATE 不一致的 status；
            #    走安全闸门，本地审核/审批改过的行不会被回退（见 core/repair.py）
            repair = await asyncio.to_thread(
                repair_status_from_records,
                settings.db_url_sync,
                tenant_id,
                config_id,
                bill_type,
                False,
            )
            job["repair"] = (repair.get("results") or {}).get(bill_type, {})
            logger.info("更新：本地补漏完成 [{}] {}", bill_type, job["repair"])

            # ② 增量拉新：只拉水位之后的新增/变更
            orchestrator = TenantSyncOrchestrator(
                page_size=settings.PAGE_SIZE,
                page_delay=settings.PAGE_DELAY,
                max_retries=settings.MAX_RETRIES,
                retry_delay=settings.RETRY_DELAY,
            )
            result = await orchestrator.sync_config(
                config_id=config_id,
                sync_type="incremental",
                trigger_type="manual",
                bill_types=[bill_type],
            )
            job["result"] = result
            if result.get("success"):
                job["status"] = "success"
            elif result.get("paused"):
                # 被暂停挡住（orchestrator / sync_master 的暂停闸门）：不执行，不算失败
                job["status"] = "skipped"
            elif not result.get("results"):
                # 压根没跑起来（配置停用/不存在/正被另一轮占用），不是"部分失败"
                job["status"] = "skipped"
            else:
                job["status"] = "partial"
        except asyncio.CancelledError:
            logger.warning("同步任务被取消: jobId={}", job["jobId"])
            job["status"] = "cancelled"
            job["error"] = "用户取消：本次同步已停止"
            raise
        except Exception as e:                              # noqa: BLE001
            logger.exception("更新失败: bill_type={}", bill_type)
            job["status"] = "failed"
            job["error"] = str(e)
        finally:
            job["currentBillType"] = None
            job["finishedAt"] = datetime.now().isoformat(timespec="seconds")
            try:
                summary = summarize_results((job.get("result") or {}).get("results"))
                stats = {**summary["stats"],
                         **stats_from_master((job.get("result") or {}).get("master"))}
                status = summary["status"]
                error_text = job.get("error") or summary["error"]
                if job["status"] == "cancelled":
                    status = "cancelled"
                    error_text = job.get("error") or "用户取消：本次同步已停止"
                elif job["status"] == "skipped":
                    status = "cancelled"
                    error_text = (job.get("result") or {}).get("message") or "本次未执行同步"
                elif job["status"] == "failed":
                    status = "failed"
                    error_text = job.get("error") or error_text
                # 收口用新任务跑：取消流程里原地 await 会立刻再抛一次 CancelledError
                await _await_uncancelled(finish_job(
                    tenant_id=tenant_id, job_id=job["jobId"],
                    status="failed" if job["status"] == "failed" else status,
                    stats=stats, error=error_text,
                ))
            except Exception as e:                          # noqa: BLE001
                logger.warning("写同步运行汇总失败（不影响同步）: {}", e)
            task_end()


async def _run_job(job: Dict[str, Any], sync_type: str,
                   bill_types: list | None = None,
                   force: bool = False) -> None:
    """后台执行一次同步

    <p><b>运行元数据（V11.754.0）</b>：开始前把这次运行登记进 `sync_job`
    （tenant_id / config_id / job_id / trigger_type=manual / 单据类型清单），
    并在整个执行期间把 job_id 挂到 contextvar 上 —— 期间写出的每一行
    `sync_history` 与死信都会带上它，从而「一次运行 → 多个步骤」可归组。
    结束时按 success / partial / failed 写汇总。</p>

    <p>登记失败一律只记日志：job 元数据是旁路观测，绝不能让它把同步挡住
    （旧库没跑 V11.754 时 job_recorder 会自动降级）。</p>

    <p><b>取消（`POST /api/sync/cancel`）</b>：任务被 `Task.cancel()` 后，
    `await` 点会抛 `asyncio.CancelledError`（它是 BaseException，**不会**被
    `except Exception` 吞掉）。这里的处理顺序是刻意的：</p>
    <ol>
      <li>先把 job 标成 `cancelled` 并写好原因，再**重新抛出** CancelledError ——
          不重抛的话 asyncio 会认为任务"正常完成"，而它其实是被取消的；</li>
      <li>`finally` 里照常收口 `sync_job` / `sync_history`：被取消时那些 running 行
          必须落到 `cancelled`，否则页面会一直显示"正在同步"（下一次触发还会被挡）；</li>
      <li>收口用的 DB 调用改成开新任务跑（`_await_uncancelled`）—— 在原任务里直接
          await 的话，只要取消标志还在，第一个 await 就又抛一次，收口语句根本执行不到。</li>
    </ol>
    """
    from core.job_recorder import (finish_job, job_context, start_job,
                                  summarize_results)
    from core.orchestrator import TenantSyncOrchestrator

    orchestrator = TenantSyncOrchestrator(
        page_size=settings.PAGE_SIZE,
        page_delay=settings.PAGE_DELAY,
        max_retries=settings.MAX_RETRIES,
        retry_delay=settings.RETRY_DELAY,
    )
    task_begin()
    with job_context(job["jobId"]):
        try:
            await start_job(
                tenant_id=int(job["tenantId"]),
                config_id=int(job["configId"]),
                job_id=job["jobId"],
                source_type=job.get("sourceType"),
                sync_type=sync_type,
                trigger_type=TRIGGER_API,
                bill_types=bill_types or job.get("billTypes") or [],
            )
        except Exception as e:                          # noqa: BLE001
            logger.warning("登记同步运行失败（不影响同步）: {}", e)

        try:
            result = await orchestrator.sync_config(
                config_id=job["configId"],
                sync_type=sync_type,
                trigger_type="manual",
                bill_types=bill_types,
                force=force,
            )
            job["result"] = result
            if result.get("success"):
                job["status"] = "success"
            elif result.get("paused"):
                # 被暂停挡住（orchestrator 的暂停闸门）：不是失败，也不是"部分失败"
                job["status"] = "skipped"
            elif not result.get("results"):
                # 压根没跑起来（配置停用/不存在/正被另一轮占用），不是"部分失败"
                job["status"] = "skipped"
            else:
                job["status"] = "partial"
        except asyncio.CancelledError:
            # 用户点了「停止」：标状态 + 记原因，然后**必须重新抛出**（见 docstring）
            logger.warning("同步任务被取消: jobId={}（已完成页的断点已落库）", job["jobId"])
            job["status"] = "cancelled"
            job["error"] = "用户取消：本次同步已停止（已完成页的断点已保留）"
            raise
        except Exception as e:
            logger.exception("同步任务失败: jobId={}", job["jobId"])
            job["status"] = "failed"
            job["error"] = str(e)
        finally:
            job["finishedAt"] = datetime.now().isoformat(timespec="seconds")
            # ── 收尾汇总 ──
            # skipped（一件都没跑）按 cancelled 记：既不谎报成功，也不谎报失败。
            try:
                summary = summarize_results((job.get("result") or {}).get("results"))
                status = summary["status"]
                error_text = summary["error"]
                if job["status"] == "cancelled":
                    status = "cancelled"
                    error_text = job.get("error") or "用户取消：本次同步已停止"
                elif job["status"] == "skipped":
                    status = "cancelled"
                    error_text = (job.get("result") or {}).get("message") or "本次未执行同步"
                elif job["status"] == "failed":
                    status = "failed"
                    error_text = job.get("error") or error_text
                await _await_uncancelled(finish_job(
                    tenant_id=int(job["tenantId"]),
                    job_id=job["jobId"],
                    status=status,
                    stats=summary["stats"],
                    error=error_text,
                ))
            except Exception as e:                      # noqa: BLE001
                logger.warning("写同步运行汇总失败（不影响同步）: {}", e)
            # 清忙标记 + 刷新"最后一次结束时刻"（空闲自动停机据此计时，见 main.idle_autostop）。
            # 用 time.monotonic 而不是 wall clock：系统时间被调整时不该让"空闲多久"算错。
            task_end()


async def _await_uncancelled(coro):
    """
    在一个**新任务**里 await 协程，并把结果/异常带回来。

    <p>为什么需要它（取消的收口必须跑完）：任务被 `task.cancel()` 之后，
    当前任务身上带着"待取消"的标记 —— 它在下一个 await 点会**立刻**再抛一次
    `CancelledError`。所以收口语句（把 `sync_history` / `sync_job` 从 running 改成
    cancelled）如果在被取消的那个任务里直接 `await`，**根本执行不到**，
    数据库里就留下永远 running 的行（页面显示"正在同步"，下一次触发还被它挡）。

    <p>新任务不继承取消标记，能正常跑完；取消发生在收口之前时，用 `shield` 保证
    收口不会被中途打断。</p>

    <p>⚠️ 已经在取消流程里时，`await` 新任务本身也可能再抛一次 CancelledError ——
    那是正常的（外层本来就要重抛），只是收口语句已经发出去了。</p>
    """
    helper = asyncio.ensure_future(coro)
    try:
        return await asyncio.shield(helper)
    except asyncio.CancelledError:
        # 又被打断：先让收口任务跑完（它最多几毫秒），再把取消继续往上抛
        if not helper.done():
            try:
                await asyncio.wait_for(asyncio.shield(helper), timeout=10)
            except Exception:                        # noqa: BLE001 - 收口失败不掩盖原始取消
                pass
        raise


def task_begin() -> None:
    """标记一段"引擎正忙"的长任务开始。**所有**长任务都必须包它 —— 只认 `_JOBS` 的话，
    基础资料这种不走任务表的同步会在跑的过程中被空闲自动停机掐掉。"""
    global _RUNNING_TASKS
    _RUNNING_TASKS += 1


def task_end() -> None:
    """长任务结束：清忙标记 + 刷新"最后一次结束时刻"（空闲自动停机据此计时）"""
    global _RUNNING_TASKS, _LAST_JOB_FINISHED_AT
    _RUNNING_TASKS = max(0, _RUNNING_TASKS - 1)
    _LAST_JOB_FINISHED_AT = time.monotonic()


def has_running_jobs() -> bool:
    """当前是否有正在跑的同步（空闲自动停机的闸门之一）"""
    if _RUNNING_TASKS > 0:
        return True
    return any(j.get("status") == "running" for j in _JOBS.values())


def seconds_since_last_job() -> float | None:
    """距上一次任务结束过了多少秒；**本进程一次都没跑过**时返回 None"""
    if _LAST_JOB_FINISHED_AT is None:
        return None
    return time.monotonic() - _LAST_JOB_FINISHED_AT


async def get_job(request: web.Request) -> web.Response:
    """查询任务状态: GET /api/sync/job/{job_id}"""
    job_id = request.match_info.get("job_id", "")
    job = _JOBS.get(job_id)
    if job is None:
        return web.json_response({"success": False, "message": "任务不存在"}, status=404)
    return web.json_response({"success": True, "job": job, "message": _job_message(job)})


async def list_jobs(request: web.Request) -> web.Response:
    """最近的任务列表（最新在前）"""
    jobs = list(_JOBS.values())[::-1][:50]
    return web.json_response({"success": True, "jobs": jobs})


def _job_message(job: Dict[str, Any]) -> str:
    status = job["status"]
    if status == "running":
        return "同步进行中"
    if status == "success":
        return "同步完成"
    if status == "partial":
        return "同步完成，但存在失败记录（详见同步历史）"
    if status == "skipped":
        result = job.get("result") or {}
        return result.get("message") or "本次未执行同步"
    return f"同步失败: {job.get('error') or '未知错误'}"


def _prune_jobs() -> None:
    while len(_JOBS) > _MAX_JOBS:
        _, old = _JOBS.popitem(last=False)
        if old["status"] == "running":
            # 仍在跑的任务放回去（不能丢引用），只清已结束的
            _JOBS[old["jobId"]] = old
            break


async def test_connection(request: web.Request) -> web.Response:
    """
    测试外部系统连接

    POST /api/sync/test-connection
    Body: {"source_type": "ql361", "username": "...", "password": "...", "base_url": "..."}
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    source_type = body.get("source_type", "ql361")
    username = body.get("username", "")
    password = body.get("password", "")
    base_url = body.get("base_url", "")

    if not username or not password:
        return web.json_response({"success": False, "message": "缺少 username 或 password"}, status=400)

    import time
    start = time.monotonic()

    try:
        if source_type == "ql361":
            from adapters.sources.ql361.auth import QLAuthManager
            from adapters.sources.ql361.client import QLAPIClient

            auth = QLAuthManager(
                username=username,
                password=password,
                base_url=base_url or "https://www.ql361.com",
                timeout=15.0,
            )
            await auth.login()

            client = QLAPIClient(auth)
            try:
                status = await client.get_login_status()
                api_ok = bool(status.get("user"))
                company = status.get("user", {}).get("companyname", "")
            except Exception as api_e:
                api_ok = False
                company = str(api_e)

            latency = int((time.monotonic() - start) * 1000)
            subdomain = auth.subdomain

            await auth.close()

            return web.json_response({
                "connected": api_ok,
                "message": f"连接成功（子域名: {subdomain}，公司: {company}）" if api_ok else f"登录成功但 API 访问异常: {company}",
                "latency": latency,
                "subdomain": subdomain,
            })
        else:
            from adapters.sources import get_source_spec

            try:
                spec = get_source_spec(source_type)
            except ValueError as e:
                return web.json_response({"connected": False, "message": str(e)})
            return web.json_response({
                "connected": False,
                "message": f"{spec.display_name} 适配器尚未实现连接探测，请稍后再试",
            })

    except Exception as e:
        latency = int((time.monotonic() - start) * 1000)
        logger.warning("测试连接失败: {}", e)
        return web.json_response({
            "connected": False,
            "message": f"连接失败: {e}",
            "latency": latency,
        })


async def get_report_names(request: web.Request) -> web.Response:
    """
    探测各单据类型的 API 可访问性

    POST /api/sync/report-names
    Body: {"source_type": "ql361", "username": "...", "password": "..."}
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    username = body.get("username", "")
    password = body.get("password", "")

    if not username or not password:
        return web.json_response({"success": False, "message": "缺少 username 或 password"}, status=400)

    try:
        from adapters.sources import get_source_spec

        spec = get_source_spec(body.get("source_type", "ql361"))

        from adapters.sources.ql361.auth import QLAuthManager
        from adapters.sources.ql361.client import QLAPIClient

        auth = QLAuthManager(username=username, password=password, timeout=15.0)
        await auth.login()

        client = QLAPIClient(auth)

        results = {}
        for bt, name in spec.bill_types.items():
            try:
                data = await client.get_bill_list(int(bt), page=0, page_size=1)
                results[name] = {
                    "billtype": int(bt),
                    "accessible": True,
                    "total_rows": data.get("total", 0),
                }
            except Exception as e:
                results[name] = {
                    "billtype": int(bt),
                    "accessible": False,
                    "error": str(e),
                }

        login_status = await client.get_login_status()
        user = login_status.get("user", {})
        server_time = login_status.get("server_time", "")

        await auth.close()

        return web.json_response({
            "success": True,
            "bill_types": results,
            "user_info": {
                "company": user.get("companyname"),
                "username": user.get("username"),
                "version": user.get("productversion"),
                "expire_days": user.get("expireday"),
            },
            "server_time": server_time,
        })

    except Exception as e:
        logger.warning("探测单据类型失败: {}", e)
        return web.json_response({"success": False, "message": f"探测失败: {e}"})


async def list_active(request: web.Request) -> web.Response:
    """
    当前**正在同步**的配置（`GET /api/sync/active`）。

    <p>用途：多个租户可能选**同一个外链平台**。各租户账号不同、本身可以并行，
    但它们**从同一个出口 IP 出去** —— 平台一旦按 IP 限流，后起的那个就会被前面那个
    拖慢甚至打挂。所以后起的租户在开跑前该被告知"这个平台现在有别人在跑"
    （用户口径 2026-10-15：「同一时段多个租户跑同一个外链平台要给后起的租户提示」）。</p>

    <p>只报"正在跑"的，不报历史 —— 它是给"要不要现在开跑"这个决策用的。</p>
    """
    from core.db import get_tenant_configs
    from core.orchestrator import active_config_ids

    running = set(active_config_ids())
    # 「更新」任务在**本地补漏阶段**还没拿到 orchestrator 的 _config_locks，
    # 但作业确实已经在跑；只看锁会让前端在这 1~2 分钟里误判为空闲、允许再点。
    # 把 _JOBS 里 running 的配置一并算进来。
    for job in _JOBS.values():
        if job.get("status") == "running":
            try:
                running.add(int(job.get("configId")))
            except (TypeError, ValueError):
                pass
    configs = await get_tenant_configs()
    active = [
        {
            "configId": c["id"],
            "tenantId": c["tenant_id"],
            "sourceType": c["source_type"],
        }
        for c in configs
        if c["id"] in running
    ]
    return web.json_response({"success": True, "active": active})


async def pause_sync(request: web.Request) -> web.Response:
    """
    **暂停**同步（`POST /api/sync/pause`）—— 在**页边界**平滑停车，不打断进程。

    <p>用户口径（2026-10-15）：「能不能有暂停同步功能！比如当前新开发的功能不重启应用不上，
    重启会不会丢失或者损坏当前的同步节奏」。</p>

    <p><b>语义（用户 2026-10-15，两句话合起来才完整）</b>：</p>
    <ol>
      <li>「把当前正在同步的单据**完整同步并走完所有流程**，但**剩下的记录以后就不再同步**」
          ⇒ 停点在**页边界**：一页里所有单据（含明细、图片、业务表写入）都处理完才停，
          不会撂下一个处理到一半的单据；本次到此为止。</li>
      <li>「要**记录暂停点信息**…**保证重启以后续传**」
          ⇒ 进度（pages_fetched）落库，<b>重启后点「立即同步」从暂停点接着跑</b>。</li>
    </ol>
    <p>合起来：暂停 = **优雅停车 + 记断点**。所以"重启应用加载新代码"是安全的 ——
    不留假的"执行中"，重启后一条「立即同步」就接着来。</p>

    <p><b>作用域（本次改造）</b>：body 可选给 {@code {"config_id": N}}。
    给了 ⇒ <b>只暂停这一条配置</b>；不给 ⇒ 暂停全部（兼容原有的全局语义）。
    原来"暂停一个租户等于暂停所有租户"的问题由此修掉，见 {@code core/pause.py}。
    响应字段（{@code success} / {@code paused} / {@code message}）**保持不变**，
    只按需追加 {@code scope} / {@code configId} 两个说明位 —— Java 侧 {@code setPaused}
    读的是 {@code success}，新加字段不影响它。</p>
    """
    from core import pause as pause_registry

    # body 是可选的：老的调用方（Java SyncEngineLauncher.setPaused）发的是**空体**，
    # 读 JSON 会抛 ⇒ 一律按"没指定 config_id"处理，退回全局语义。
    body: Dict[str, Any] = {}
    try:
        raw = await request.text()
        if raw and raw.strip():
            body = await request.json() or {}
            if not isinstance(body, dict):
                body = {}
    except Exception:                              # noqa: BLE001 - 兼容空体/非 JSON
        body = {}

    config_id = body.get("config_id") or body.get("configId")
    result = pause_registry.pause(config_id)

    if result["scope"] == "config":
        logger.warning(
            "收到暂停请求（configId={}）：当前页完整处理完后停下（断点已记，重启后点同步续传）",
            result["config_id"],
        )
        message = "已请求暂停该配置；当前页完整处理完后停下，断点会保留"
    else:
        logger.warning("收到暂停请求（全部配置）：当前页完整处理完后停下（断点已记，重启后点同步续传）")
        message = "已请求暂停；当前页完整处理完后停下，断点会保留"

    return web.json_response({
        "success": True,
        "paused": True,
        "message": message,
        # ── 追加（只增不改）──
        "scope": result["scope"],
        "configId": result["config_id"],
        "pausedConfigs": pause_registry.paused_config_ids(),
    })


async def resume_sync(request: web.Request) -> web.Response:
    """
    **继续**（`POST /api/sync/resume`）：清掉暂停标志，后续同步照常进行。

    <p>body 可选 {@code {"config_id": N}}：给了只继续这一条配置；不给 = 全局继续
    （同时清掉按配置的暂停，符合"全部继续"的按钮语义）。响应结构保持不变。</p>
    """
    from core import pause as pause_registry

    body: Dict[str, Any] = {}
    try:
        raw = await request.text()
        if raw and raw.strip():
            body = await request.json() or {}
            if not isinstance(body, dict):
                body = {}
    except Exception:                              # noqa: BLE001 - 兼容空体/非 JSON
        body = {}

    config_id = body.get("config_id") or body.get("configId")
    result = pause_registry.resume(config_id)

    if result["scope"] == "config":
        logger.warning("收到继续请求（configId={}）：该配置的暂停标志已清除", result["config_id"])
        message = "该配置已继续"
    else:
        logger.warning("收到继续请求：全部暂停标志已清除")
        message = "已继续"

    return web.json_response({
        "success": True,
        "paused": False,
        "message": message,
        # ── 追加（只增不改）──
        "scope": result["scope"],
        "configId": result["config_id"],
        "pausedConfigs": pause_registry.paused_config_ids(),
    })


async def verify_counts(request: web.Request) -> web.Response:
    """
    **核对总数**（`POST /api/sync/verify`，body `{"config_id": N, "bill_types": [...可选]}`）。

    <p>用户口径（2026-10-15）：「肯定可以核查的，比如日期间隔是多久、加载多少页等，
    你想想你是专家爬取数据这是你的基本功」—— 这就是爬虫核实完整性的标准手法落地。</p>

    <p>对每个单据类型同时给出**三个独立来源的数**，让它们互相对账：</p>
    <ol>
      <li>{@code sourceTotal} —— 一次全量抓时源系统报的总数</li>
      <li>{@code segmentedTotal} —— **按年切片**分别抓、各段总数**累加**（最强的证伪手段：
          一次说 51、按年累加得 5000 ⇒ 51 当场被证伪）</li>
      <li>{@code localRows} —— 本地业务表**实际落库行数</b></li>
    </ol>
    <p>三者对不上就说明有问题；全部一致也只能说明"这一趟没丢"，不能证明"源就这些"。</p>

    <p>⚠️ 这个动作会**逐类型 × 逐年**打源系统（比一次同步还多），所以：走同一个令牌桶限速、
    单线程串行、并在返回里给出实际请求次数，让调用方知道"这有多贵"。</p>
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    config_id = body.get("config_id")
    if not config_id:
        return web.json_response({"success": False, "message": "缺少 config_id"}, status=400)

    from core.db import get_config_by_id
    from adapters.sources import create_source
    from adapters.mapping.ql361_mapping import BILL_TYPE_TABLE_MAPPING

    config = await get_config_by_id(int(config_id))
    if config is None:
        return web.json_response({"success": False, "message": "同步配置不存在"}, status=404)

    wanted = [str(b) for b in (body.get("bill_types") or config.get("bill_types") or [])]
    wanted = [b for b in wanted if b in BILL_TYPE_TABLE_MAPPING]
    if not wanted:
        return web.json_response({"success": False, "message": "没有可核对的单据类型"}, status=400)

    # 切片范围：留足回溯空间（源系统的历史数据可能很久远），到当下为止
    current_year = datetime.now().year
    start_year = int(body.get("start_year") or (current_year - 12))

    source = create_source(
        config["source_type"],
        username=config["source_username"],
        password=config["source_password"],
        base_url=config["base_url"],
    )
    requests_made = 0
    rows: List[Dict[str, Any]] = []
    try:
        await source.authenticate()
        # 适配器把 QLAPIClient 暴露成 `client` property；用 getattr 兜一层，
        # 免得日后换适配器实现时这里直接 AttributeError。
        client = getattr(source, "client", None)
        if client is None:
            return web.json_response(
                {"success": False, "message": "该数据源适配器不支持核对（没有 client）"}, status=400)
        for bt in wanted:
            table = BILL_TYPE_TABLE_MAPPING[bt][0]
            item: Dict[str, Any] = {"billType": bt, "table": table}

            # ① 一次全量口径
            try:
                whole = await client.get_bill_list(int(bt), page=0, page_size=1)
                requests_made += 1
                item["sourceTotal"] = int(whole.get("total") or 0)
            except Exception as e:                      # noqa: BLE001
                item["sourceTotal"] = None
                item["error"] = f"取全量总数失败: {str(e)[:120]}"

            # ② 按年切片累加 —— 与①对照，不一致就说明①不可信
            segmented = 0
            seg_errors = 0
            for year in range(start_year, current_year + 1):
                try:
                    seg = await client.get_bill_list(
                        int(bt), page=0, page_size=1,
                        begindate=datetime(year, 1, 1),
                        enddate=datetime(year, 12, 31, 23, 59, 59),
                    )
                    requests_made += 1
                    segmented += int(seg.get("total") or 0)
                except Exception:                        # noqa: BLE001
                    seg_errors += 1
            item["segmentedTotal"] = segmented
            item["segmentedYears"] = f"{start_year}~{current_year}"
            if seg_errors:
                item["segmentedErrors"] = seg_errors

            # ③ 本地实际落库行数
            try:
                async with get_session_factory()() as session:
                    cnt = (await session.execute(
                        text(f"SELECT COUNT(*) FROM {table} WHERE tenant_id = :tid"),
                        {"tid": config["tenant_id"]},
                    )).scalar()
                item["localRows"] = int(cnt or 0)
            except Exception as e:                       # noqa: BLE001
                item["localRows"] = None
                item["localError"] = str(e)[:120]

            # 结论：三者是否对得上
            st, seg, loc = item.get("sourceTotal"), item.get("segmentedTotal"), item.get("localRows")
            if st is None or loc is None:
                item["verdict"] = "无法判定（有指标取不到）"
            elif seg > st:
                item["verdict"] = f"⚠️ 分片累加({seg}) > 全量总数({st}) ⇒ 全量总数不可信，可能漏抓"
            elif loc < st:
                item["verdict"] = f"⚠️ 本地({loc}) < 源总数({st}) ⇒ 有数据没落库"
            elif loc == st:
                item["verdict"] = f"一致（{loc}）；注意这只能证明本轮没丢，不能证明源就这些"
            else:
                item["verdict"] = f"本地({loc}) > 源总数({st}) ⇒ 本地有源侧已不可见的历史数据（正常）"

            rows.append(item)
    finally:
        try:
            await source.close()
        except Exception:                                # noqa: BLE001
            pass

    return web.json_response({
        "success": True,
        "tenantId": config["tenant_id"],
        "billTypes": wanted,
        "requestsMade": requests_made,
        "results": rows,
    })


async def set_rate(request: web.Request) -> web.Response:
    """
    **运行时**调整对外请求速率（`POST /api/sync/rate`，body `{"rps": 5}`）。

    <p>用户口径（2026-10-15）：「可以动态么！」—— 速率是**看对方脸色**调的：
    对方吃力就慢一点、嫌久就快一点。而这条反馈只能来自**跑的过程中**，
    要求重启引擎才生效，等于逼人"为了调速中断同步"。</p>

    <p>立刻作用于**所有活着的令牌桶**（正在跑的同步下一个请求就按新速率走）。</p>
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    try:
        rps = float(body.get("rps", 0))
    except (TypeError, ValueError):
        return web.json_response({"success": False, "message": "rps 必须是数字"}, status=400)
    if rps <= 0:
        return web.json_response({"success": False, "message": "rps 必须大于 0"}, status=400)
    if rps > 50:
        # 上限是**护栏**不是限制：50/秒已经远超"客气"的量级，再往上不是为了同步，
        # 更像在对人家压测 —— 真要那么快，得先想清楚对方的承受力。
        return web.json_response({"success": False, "message": "rps 上限 50（再快就不是同步而是压测了）"}, status=400)

    from adapters.sources.ql361.client import set_global_rate

    applied = set_global_rate(rps)
    # 日志里同时打印 AIMD 上限（`get_global_rate()` 是上限 ceiling，AIMD 只在上限之下回调）：
    # 排查"我设了 10 怎么实际只有 4"时，一眼能看出是自适应在让路，还是设错了。
    from adapters.sources.ql361.client import get_global_rate

    logger.warning(
        "运行时调整请求速率: {} 请求/秒（作用于 {} 个令牌桶；AIMD ceiling={:.2f}，"
        "被 429 时会自适应降到 ceiling 以下）",
        rps, applied, get_global_rate(),
    )
    return web.json_response({"success": True, "rps": rps, "appliedTo": applied})


async def cancel_sync(request: web.Request) -> web.Response:
    """
    **取消任务**（`POST /api/sync/cancel`，body `{"job_id": "..."}`）。

    <p>与「暂停」的区别要分清：</p>
    <ul>
      <li><b>暂停</b>（`/api/sync/pause`）：在**页边界**优雅停车，断点保留，之后点「继续」
          或再点「立即同步」就接着跑 —— 用于"临时让路"。</li>
      <li><b>取消</b>（本端点）：直接把这次 `asyncio.Task` 停掉，作业记为 `cancelled`；
          已完成页的数据与断点仍然在库里（同一套页边界落库逻辑），下次同步照常续传。</li>
    </ul>

    <p>返回：</p>
    <ul>
      <li>200 `{"success": true, "jobId", "status": "cancelled", "message"}` —— 已发出取消；</li>
      <li>404 —— job 既不在 `_TASKS` 也不在 `_JOBS`（从来没跑过，或引擎重启后清空了内存表）；</li>
      <li>400 —— 作业已经结束（`success/partial/failed/cancelled/skipped`），没有可取消的任务。</li>
    </ul>

    <p>⚠️ **只在进程内有效**：多副本部署时，取消请求必须打到**跑着该作业的那个副本**上；
    跨副本取消需要 DB 状态标记 + 作业端轮询，属于**后续**的并发调度改造（本次不做）。</p>
    """
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"success": False, "message": "请求体必须是 JSON"}, status=400)

    job_id = str(body.get("job_id") or body.get("jobId") or "").strip()
    if not job_id:
        return web.json_response({"success": False, "message": "缺少 job_id"}, status=400)

    task = _TASKS.get(job_id)
    job = _JOBS.get(job_id)

    if task is None:
        # 没有 task 引用：要么作业已结束（job 表里能查到终态），要么这个进程根本不认识它
        if job is None:
            return web.json_response(
                {"success": False, "jobId": job_id,
                 "message": "任务不存在（可能已结束，或引擎重启后内存任务表已清空）"},
                status=404)
        return web.json_response(
            {"success": False, "jobId": job_id, "status": job.get("status"),
             "message": "该任务已结束，无需取消"},
            status=400)

    if task.done():
        return web.json_response(
            {"success": False, "jobId": job_id,
             "status": (job or {}).get("status"),
             "message": "该任务已结束，无需取消"},
            status=400)

    # 先标记"取消中"：让调用方立刻从 /api/sync/job/{id} 看到状态变化，
    # 真正的收口（sync_job / sync_history 落 cancelled）在任务自己的 finally 里做。
    if job is not None:
        job["status"] = "cancelling"
    task.cancel()
    logger.warning("收到取消请求: jobId={}（任务已收到取消信号）", job_id)

    return web.json_response({
        "success": True,
        "jobId": job_id,
        "status": "cancelling",
        "message": "取消请求已发出；当前页处理完即停止，已完成页的断点会保留",
    })


async def get_state(request: web.Request) -> web.Response:
    """
    回读引擎的**运行期状态**（`GET /api/sync/state`）：当前速率 + 是否已暂停。

    <p>为什么必须有它：页面上"速率"和"暂停"两处原先都是**前端写死的初值、从不回读**
    （`syncRps = ref(5)` / `syncPaused = ref(false)`），页面一刷新就显示回默认值。
    用户的观感是"我设的东西没了"（2026-10-16 实报：「修改以后应用，重新加载还是
    原来的硬编码速率」）；暂停那处更糟 —— 按钮文案由它决定，刷新后恒显示「暂停同步」，
    **用户再也点不到「继续」**。引擎里其实一直是对的，只是没人回读。</p>

    <p>一个接口取全、而不是按字段拆两个：它挂在页面高频调用的「引擎状态」上，
    每多一次往返就多一次拖慢页面的机会。</p>

    <p>速率部分：`appliedTo` 是当前活着的令牌桶数（= 正在跑的同步数），
    0 表示速率已存档、下次同步按它走 —— 别把它读成"失败"。</p>
    """
    from adapters.sources.ql361.client import get_global_rate, live_limiter_count
    from core import pause as pause_registry

    pstate = pause_registry.status()
    return web.json_response({
        "success": True,
        "rps": get_global_rate(),
        # `paused` 语义不变：全局暂停 **或** 任一条配置被暂停 ⇒ true（页面据此决定按钮文案）
        "paused": pstate["paused"],
        "appliedTo": live_limiter_count(),
        # ── 追加（只增不改）：按配置的暂停明细，见 core/pause.py ──
        "globalPaused": pstate["globalPaused"],
        "pausedConfigs": pstate["pausedConfigs"],
    })


# ══════════════════════════════════════════════════════════════════
# 风控停机（kill switch）与限速状态：运维读 + 人工复位
# ══════════════════════════════════════════════════════════════════
#
# 为什么单独给这三个端点，而不是塞进 /api/sync/state：
#   · state 是**页面高频轮询**的（按钮文案用它），而 guard 的快照会查库（看别的副本）；
#     混在一起等于每次轮询都多一次 SELECT。
#   · 复位是**不可逆的放宽动作**（放行所有外发请求），必须是个显式的 POST，
#     而且要能带 actor 留痕 —— 塞进 state 里既不安全也不可审计。

async def get_guard(request: web.Request) -> web.Response:
    """
    风控停机状态（`GET /api/sync/guard?key=global`）。

    <p>返回 `local` 与 `db` 两个视角：多副本时\"本进程还在停、DB 已被复位\"（或反过来）
    都是可疑状态，合成一个字段就看不出来了。见 `core/risk_guard.snapshot`。</p>

    <p>**永不 500**：`snapshot()` 自己已经把异常全兜住了（出问题时恰恰最需要看状态）。</p>
    """
    key = str(request.query.get("key") or risk_guard.DEFAULT_KEY)
    snap = await risk_guard.snapshot(key)
    return web.json_response({"success": True, **snap})


async def reset_guard(request: web.Request) -> web.Response:
    """
    人工复位风控停机（`POST /api/sync/guard/reset`，body 可空）。

    Body: `{"key": "global", "actor": "ops@xx"}`（两者都可选，默认 `global` / `manual`）。

    <p><b>这是唯一能解除停机的手段</b>（`SYNC_RISK_GUARD_COOLDOWN_SECONDS` 默认 0 = 永不自动
    复位）。放行前必须确认源站那边已经解封、出口 IP 已处理干净 —— 否则下一轮请求会立刻
    再次触发停机，反而把\"到底解没解封\"这个信息搅浑。</p>

    `wasTripped` 表示复位**之前**是否处于停机（false = 本来就没停，属正常情况）。
    """
    body: Dict[str, Any] = {}
    try:
        raw = await request.text()
        if raw and raw.strip():
            body = await request.json() or {}
            if not isinstance(body, dict):
                body = {}
    except Exception:                              # noqa: BLE001 - 兼容空体/非 JSON
        body = {}

    key = str(body.get("key") or risk_guard.DEFAULT_KEY)
    actor = str(body.get("actor") or "manual")
    was = await risk_guard.reset(key, actor)
    logger.warning("收到风控复位请求：key={} actor={} 复位前状态={}", key, actor,
                   "停机" if was else "未停机")
    return web.json_response({
        "success": True,
        "wasTripped": was,
        "snapshot": await risk_guard.snapshot(key),
    })


async def get_limits(request: web.Request) -> web.Response:
    """
    当前对外请求的**限速/保护配置与实时状态**（`GET /api/sync/limits`）。

    <p>给运维页与排障用：一眼看清\"现在按多快打、今天还剩多少额度、抖动多大、
    风控有没有停\"。除 `dailyUsage` 会读一次今日配额表（失败时回落进程内计数、绝不抛）
    外，其余都是读内存/读配置；整体不访问源站。</p>

    <ul>
      <li>`rps` —— 运维设定的上限（ceiling）；实际速率可能因 AIMD 降得更低，
          看 `/api/sync/guard` 或配额快照里的 `aimdRate`；</li>
      <li>`liveLimiters` —— 当前活着的令牌桶数（= 正在跑的同步数），0 是正常状态；</li>
      <li>`dailyBudget` —— 每账号每日请求上限，0 = 不启用；</li>
      <li>`guardTripped` —— 风控是否停机（停机时所有外发请求都会被拒绝）。</li>
    </ul>
    """
    import os

    from adapters.sources.ql361.client import get_global_rate, live_limiter_count
    from core import pacing, quota

    return web.json_response({
        "success": True,
        "rps": get_global_rate(),
        "liveLimiters": live_limiter_count(),
        "dailyBudget": settings.SYNC_DAILY_BUDGET,
        "hourlyBudget": settings.SYNC_HOURLY_BUDGET,
        "trafficProfile": pacing.profile(),
        "pacingEnabled": pacing.enabled(),
        "detailConcurrency": pacing.detail_concurrency(
            max(1, int(os.environ.get("DETAIL_CONCURRENCY", "8")))
        ),
        "pacing": pacing.snapshot(),
        "cronJitterSeconds": settings.SYNC_CRON_JITTER_SECONDS,
        "sessionPersist": settings.SYNC_SESSION_PERSIST,
        "guardTripped": risk_guard.is_tripped(),
        # 今日各账号桶的已用额度（DB 不可用时回落进程内计数；绝不抛）
        "dailyUsage": await quota.list_daily_usage(20),
    })


async def reload_mapping_cache(request: web.Request) -> web.Response:
    """
    让引擎立即失效字段映射缓存。

    <p>映射缓存 TTL 是 300 秒；发布/回滚后在等 5 分钟会让用户以为“发布没生效”。
    Java 侧发布成功后调用本端点（best-effort）。</p>
    """
    try:
        from adapters.mapping.ql361_mapping import clear_mapping_cache
        clear_mapping_cache()
        logger.info("收到映射重载请求：字段映射缓存已清空")
        return web.json_response({"success": True})
    except Exception as e:                          # noqa: BLE001
        logger.warning("清理映射缓存失败: {}", str(e)[:160])
        return web.json_response({"success": False, "message": str(e)[:200]}, status=500)


def create_app() -> web.Application:
    """创建 aiohttp 应用"""
    app = web.Application()
    app.router.add_get("/health", health_check)
    # 可观测性：Prometheus 抓取端点（文本格式，非 JSON）
    app.router.add_get("/metrics", metrics)
    # 源端删除对账（dry-run，只读；差异只告警，绝不自动删数据）
    app.router.add_post("/api/sync/reconcile-deleted", reconcile_deleted_api)
    # 删除传播（按人工点名的 source_id 软删；真实执行需 dry_run=false + confirm=SOFT_DELETE）
    app.router.add_post("/api/sync/deletion/soft-delete", soft_delete_sources_api)
    # 资料（基础资料）删除对账（只读）+ 按人工点名编码软删（需 dry_run=false +
    # confirm=MASTER_SOFT_DELETE）。见 core/master_deletion.py
    app.router.add_post("/api/sync/master-deletion/scan", master_deletion_scan_api)
    app.router.add_post("/api/sync/master-deletion/soft-delete", master_soft_delete_api)
    app.router.add_get("/api/sync/sources", list_sources)
    app.router.add_post("/api/sync/trigger", trigger_sync)
    app.router.add_post("/api/sync/master", trigger_master_sync)
    app.router.add_get("/api/sync/job/{job_id}", get_job)
    app.router.add_get("/api/sync/jobs", list_jobs)
    app.router.add_post("/api/sync/test-connection", test_connection)
    app.router.add_post("/api/sync/report-names", get_report_names)
    app.router.add_post("/api/sync/purge", purge_business_data)
    app.router.add_post("/api/sync/shutdown", shutdown)
    app.router.add_get("/api/sync/active", list_active)
    app.router.add_post("/api/sync/heartbeat", backend_heartbeat)
    app.router.add_post("/api/sync/rate", set_rate)
    app.router.add_post("/api/sync/repair", repair_status)
    app.router.add_post("/api/sync/update", update_bill_type)
    app.router.add_post("/api/sync/update-all", update_all_bill_types)
    app.router.add_get("/api/sync/state", get_state)
    app.router.add_post("/api/sync/verify", verify_counts)
    app.router.add_post("/api/sync/mapping/reload", reload_mapping_cache)
    app.router.add_post("/api/sync/pause", pause_sync)
    app.router.add_post("/api/sync/resume", resume_sync)
    # 任务取消（按 job_id 直接停掉 asyncio.Task，见 cancel_sync 的说明）
    app.router.add_post("/api/sync/cancel", cancel_sync)
    # 风控停机（kill switch）：读状态 + 人工复位（唯一能解除停机的手段，见 core/risk_guard.py）
    app.router.add_get("/api/sync/guard", get_guard)
    app.router.add_post("/api/sync/guard/reset", reset_guard)
    # 限速/保护配置与实时状态（rps、活着的桶数、日预算、cron 抖动、风控是否停机）
    app.router.add_get("/api/sync/limits", get_limits)
    return app


async def _purge_audit_begin(
    *,
    tenant_ids: List[int],
    actor: str,
    scope: str,
    tables: List[str],
    row_counts: Dict[str, int],
    request_summary: Dict[str, Any],
) -> int:
    """
    （内部）在**执行删除之前**写一条 purge 审计行，返回 auditId。

    <p><b>为什么必须在删除之前写</b>：审计的用途是回答"这次不可逆的删除是谁做的、
    动了多少行"。如果等删除成功再写，进程在删除中途崩溃/被 kill 时就什么都不剩 ——
    恰恰是最需要留痕的那种情况没有痕迹。所以先落一行"意图"，再删，最后回填结果。</p>

    <p><b>调用方必须"写不进去就不删"</b>：本函数把异常向上抛，由 handler 转成 500。
    合规优先：宁可这次清不了库，也不能清了库却没有审计。</p>

    <p>`tenant_id` 列取第一个租户（purge 一般按当前租户调用）；多租户时完整列表在
    `request_summary.tenantIds` 里。</p>
    """
    async with get_session_factory()() as session:
        audit_id = (await session.execute(
            text("""
                INSERT INTO sync_purge_audit
                    (tenant_id, actor, scope, tables, row_counts, dry_run, request_summary)
                VALUES
                    (:tenant_id, :actor, :scope, :tables, CAST(:row_counts AS jsonb),
                     FALSE, CAST(:summary AS jsonb))
                RETURNING id
            """),
            {
                "tenant_id": tenant_ids[0] if tenant_ids else None,
                "actor": (actor or "unknown")[:128],
                "scope": (scope or "")[:32],
                "tables": ",".join(tables),
                "row_counts": json.dumps(row_counts, ensure_ascii=False, default=str),
                "summary": json.dumps(request_summary, ensure_ascii=False, default=str),
            },
        )).scalar_one()
        await session.commit()
    return int(audit_id)


async def _purge_audit_finish(
    audit_id: int,
    *,
    row_counts: Dict[str, int],
    request_summary: Dict[str, Any],
) -> None:
    """
    （内部）删除完成后**回填同一行**审计（实际删除行数 + 结果摘要）。

    <p>选择"更新同一行"而不是"再插一条结果行"：一次操作 = 一条审计记录。
    拆两行的话，中途崩溃会留下一条孤零零的"意图行"，读的人还得自己判断到底删没删；
    更新同一行时，`request_summary` 里缺 `finished` 就明确表示"这次清空没走完"。
    这样既不会漏记，也不会因为两行去重而看不清关联。</p>

    <p>回填失败**不影响响应**（数据已经删了，不能因为补记账失败就说删除失败），
    但必须 ERROR 留痕：审计行仍是"未完成"状态，它本身就是一个待人工核对的红旗。</p>
    """
    merged = {**request_summary, "finished": True}
    try:
        async with get_session_factory()() as session:
            await session.execute(
                text("""
                    UPDATE sync_purge_audit
                       SET row_counts = CAST(:row_counts AS jsonb),
                           request_summary = CAST(:summary AS jsonb)
                     WHERE id = :id
                """),
                {
                    "id": audit_id,
                    "row_counts": json.dumps(row_counts, ensure_ascii=False, default=str),
                    "summary": json.dumps(merged, ensure_ascii=False, default=str),
                },
            )
            await session.commit()
    except Exception as e:  # noqa: BLE001 - 数据已删，补记账失败只能告警
        logger.error("purge 审计回填失败（auditId={}，数据已删除，审计行仍是「未完成」状态）: {}",
                     audit_id, redact_text(e))


async def purge_business_data(request: web.Request) -> web.Response:
    """回滚清空：删除**外链同步导入的业务数据**（2026-10-03，平台开发期回滚测试脏数据用）。

    两段式，防误删：
      ① 预览：`{"dry_run": true}`（默认）→ 返回每张表"将删多少行"，**不删任何东西**；
      ② 执行：`{"dry_run": false, "confirm": "PURGE", "bill_types": [...可选], "tenant_ids": [...可选]}`。

    边界（都是刻意的）：
      · 只删引擎单据映射里登记过的**主表 + 明细表**（表名来自常量，调用方不能指定）；
      · **不删**同步台账 `sync_history` / `sync_records` —— 那是"同步过什么"的记录，
        回滚数据不该把事故现场也一起抹掉；
      · 不删配置表 / `sys_*` / 号段；
      · 单表出错（表不存在、没有 tenant_id 列）只记入 skipped，不阻断其余表。

    审计（`sync_purge_audit`，V11.760.0）：
      · 计数 dry-run 阶段已经算出每张表"将删多少行"（也就是 `plan`），正式删除**复用这份计数**
        作为审计的 `row_counts`，不为了审计再扫一遍表；
      · **删除前**写一行审计（含 actor / scope / tables / row_counts / request_summary），
        写不进去就 **不删**，直接返回 500（合规优先）；删除成功后**回填同一行**。
      · 响应里返回 `auditId`，出问题可按它去 `sync_purge_audit` 核对。
    """
    try:
        body = await request.json()
    except Exception:
        body = {}

    wanted = [str(b) for b in (body.get("bill_types") or [])] or list(BILL_TYPE_TABLE_MAPPING.keys())
    unknown = [b for b in wanted if b not in BILL_TYPE_TABLE_MAPPING]
    if unknown:
        return web.json_response(
            {"success": False, "message": "未知单据类型（不在引擎映射里）: %s" % unknown}, status=400)

    dry_run = bool(body.get("dry_run", True))
    confirm = str(body.get("confirm") or "")
    # `scope=all` 时连**基础资料表**一起清（开发阶段"从零重跑"要用），见 _purgeable_tables
    scope = str(body.get("scope") or "biz").lower()
    tenant_ids = [int(x) for x in (body.get("tenant_ids") or [])]
    # 审计操作人：取自请求体（引擎无登录会话，调用方 Java 侧负责传真实操作人）
    actor = str(body.get("actor") or body.get("operator") or "").strip()

    # ⚠️ **租户必填**（2026-10-15 改）：原先不传就"清全部租户"，而这是一次不可逆的删除 ——
    # 多租户环境下一次误点会把别人的数据一起抹掉。前端「清空同步数据」永远带当前租户，
    # "能清别的租户"不该是个功能。
    if not tenant_ids:
        return web.json_response(
            {"success": False,
             "message": "必须指定 tenant_ids（清库按租户隔离，避免误清其它租户的数据）"},
            status=400)

    tables = _purgeable_tables(wanted, scope)
    if scope == "all":
        # 台账与图片记录一起清：不清的话重跑后 sync_records 与业务表对不上，
        # 进度/断点/核对全部失真（这几张表不在 _purgeable_tables 的白名单里，故在此追加）
        for t in ("sync_records", "sync_history", "sync_dead_letter", "erp_product_image"):
            if t not in tables:
                tables.append(t)
    tenant_clause = " AND tenant_id = ANY(:tids)" if tenant_ids else ""
    params: Dict[str, Any] = {"tids": tenant_ids} if tenant_ids else {}

    plan = []
    errors = []
    async with get_session_factory()() as session:
        for t in tables:
            # ⚠️ **每张表一个 SAVEPOINT**（`begin_nested`）：PG 里一条语句报错会让**整个事务**
            # 进入 aborted 状态，后续每条语句都只报「当前事务被终止…查询被忽略」—— except 能吞掉
            # 异常，吞不掉事务状态。这正是 2026-10-16 用户实报「点了清空、共删 0 行」的直接原因：
            # 清单里混进一张不存在的表（源端 pageid，已修，见 core/master_sync.py），它一报错，
            # **后面每张表的 COUNT 与 DELETE 全部连坐失败**，而这些失败只进了 skipped、界面不显示
            # ⇒ 看起来像「执行了，但没数据可删」。有保存点后，坏表只影响它自己。
            try:
                async with session.begin_nested():
                    cnt = (await session.execute(
                        text("SELECT COUNT(*) FROM %s WHERE 1=1%s" % (t, tenant_clause)), params)).scalar() or 0
                plan.append({"table": t, "rows": int(cnt)})
            except Exception as e:
                errors.append({"table": t, "error": str(e)[:200]})

        if dry_run:
            return web.json_response({
                "success": True, "dryRun": True, "billTypes": wanted,
                "tables": plan, "totalRows": sum(p["rows"] for p in plan),
                "skipped": errors, "confirmWord": PURGE_CONFIRM_WORD,
            })

        if confirm != PURGE_CONFIRM_WORD:
            return web.json_response({
                "success": False,
                "message": "缺少确认词：先 dry_run 预览，确认后带 confirm=%s" % PURGE_CONFIRM_WORD,
            }, status=400)

        # ── 审计①：删除**之前**先落一行意图（合规优先，写不进去就不删）──
        # 复用上面算好的 plan（= 计数 dry-run 的结果）作为 row_counts，
        # 不再为了审计重扫一遍表：几十张表各 COUNT 一次的成本没理由付两遍。
        planned_counts = {p["table"]: int(p["rows"]) for p in plan}
        audit_summary: Dict[str, Any] = {
            "billTypes": wanted,
            "tenantIds": tenant_ids,
            "plannedRowCounts": planned_counts,
            "plannedTotalRows": sum(planned_counts.values()),
            # 计数阶段就被跳过的表（不存在/无 tenant_id 列）—— 一并留痕，别让异常悄悄消失
            "countSkipped": errors,
            "engine": "sync-engine",
        }
        try:
            audit_id = await _purge_audit_begin(
                tenant_ids=tenant_ids,
                actor=actor,
                scope=scope,
                tables=tables,
                row_counts=planned_counts,
                request_summary=audit_summary,
            )
        except Exception as e:                          # noqa: BLE001
            # ⚠️ 审计写不进去 ⇒ **中止删除**。清库是不可逆的，没有痕迹的删除不能发生。
            logger.error("purge 审计写入失败，已中止清空（未删除任何数据）: {}", redact_text(e))
            return web.json_response({
                "success": False,
                "message": ("审计写入失败，已中止清空（未删除任何数据）。"
                            "请确认已执行 V11.760.0 迁移且 sync_purge_audit 可写: %s"
                            % str(e)[:200]),
            }, status=500)

        deleted = []
        for p in plan:
            t = p["table"]
            try:
                async with session.begin_nested():
                    res = await session.execute(text("DELETE FROM %s WHERE 1=1%s" % (t, tenant_clause)), params)
                    rowcount = int(res.rowcount or 0)
                deleted.append({"table": t, "deleted": rowcount})
            except Exception as e:
                errors.append({"table": t, "error": str(e)[:200]})
        await session.commit()

    # scope=all：把**磁盘上的图片文件**也删掉（表里的记录上面已删）。
    # 不删文件的话重跑会重新下一遍、1.6G 白占盘，而且新旧文件混在一起分不出哪些是这轮的。
    # 按租户目录删 —— 别的租户的文件一个都不能碰。
    img_files = 0
    if scope == "all":
        import pathlib
        import shutil
        base = pathlib.Path(settings.STORAGE_LOCAL_BASE_PATH) / "product-image"
        for tid in tenant_ids:
            d = base / str(tid)
            if not d.exists():
                continue
            try:
                img_files += sum(1 for _ in d.rglob("*") if _.is_file())
                shutil.rmtree(d, ignore_errors=True)
            except Exception as e:  # noqa: BLE001
                errors.append({"table": "product-image-files", "error": str(e)[:200]})

    total = sum(d["deleted"] for d in deleted)
    # 有表失败就**不许报成功**：清库是"要么清干净、要么说清哪里没清"，不能出现
    # 「提示清空完成、实际还有表没动」这种形态（2026-10-16 的 0 行事故就是被 skipped 藏住的）。
    failed = len(errors)
    logger.warning("回滚清空已执行: scope={} billTypes={} tenants={} 共删 {} 行（{} 表）+ {} 个图片文件，跳过 {} 项",
                   scope, wanted, tenant_ids, total, len(deleted), img_files, failed)

    # ── 审计②：回填**同一行**（实际删除行数 + 结果摘要 + finished 标记）──
    # 计划行数与实际行数可能不同（期间有新数据进来/并发删除），两者都留在审计里便于核对。
    actual_counts = {d["table"]: int(d["deleted"]) for d in deleted}
    await _purge_audit_finish(
        audit_id,
        row_counts=actual_counts,
        request_summary={
            **audit_summary,
            "deleted": deleted,
            "totalDeleted": total,
            "imagesDeleted": img_files,
            "skipped": errors,
            "partial": failed > 0 and total > 0,
            "actor": actor or "unknown",
        },
    )

    body = {
        "success": failed == 0, "dryRun": False, "scope": scope, "billTypes": wanted,
        "tenants": tenant_ids,
        "deleted": deleted, "totalDeleted": total, "imagesDeleted": img_files,
        "skipped": errors,
        # 部分成功：有表清了、也有表没清 —— 界面要能分别说清，别只说"失败"
        "partial": failed > 0 and total > 0,
        # 审计行 id：本次清空的留痕，可按它回查 sync_purge_audit
        "auditId": audit_id,
    }
    if failed:
        body["message"] = ("有 %d 张表未能清理（已清理 %d 行）；逐表原因见 skipped"
                           % (failed, total))
    return web.json_response(body)


async def run_api_server(
    host: str = "",
    port: int = 0,
) -> None:
    """启动 HTTP API 服务器（默认取 SYNC_API_HOST / SYNC_API_PORT）"""
    host = host or settings.SYNC_API_HOST
    port = port or settings.SYNC_API_PORT

    app = create_app()
    runner = web.AppRunner(app)
    await runner.setup()
    site = web.TCPSite(runner, host, port)
    await site.start()
    logger.info("HTTP API 服务器已启动: http://{}:{}/health", host, port)
