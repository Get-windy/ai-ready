"""
同步运行看门狗：把“引擎重启/进程卡死/长时间无活动”留下的 running 台账收口。

背景（2026-12-06 实报）：商品价格同步在写入阶段卡住后，`sync_history` 与 `sync_job`
一直停在 running，页面把 480 分钟前的 start_time 当成“还在同步”，既没有失败记录，
也挡着下一轮同步。业界成熟 iPaaS 的做法不是靠人肉点“重跑”，而是：

  1. 每个运行/步骤有 **last_activity_at**（心跳/最后数据活动）；
  2. 看门狗周期扫描，超过阈值无活动 ⇒ 判定超时；
  3. 台账收口为 failed（写清原因），死信/错误队列可重试；
  4. 引擎启动时先做一次，清掉上一个进程留下的孤儿 running。

阈值默认 30 分钟：比正常翻页/写入间隔大得多，不会误杀慢但仍在落数据的任务。
"""
from __future__ import annotations

from typing import Any, Dict

from loguru import logger
from sqlalchemy import text

from .db import get_session_factory

DEFAULT_STALE_MINUTES = 30


async def reap_stale_runs(stale_minutes: int = DEFAULT_STALE_MINUTES,
                          force_all: bool = False) -> Dict[str, Any]:
    """
    收口超时运行；返回 {histories: [...], jobs: [...], error: str|None}。

    - 默认：只更新「running/queued 且超过阈值没有任何活动」的行；
      仍在推进（update_time / last_activity_at 持续刷新）的任务不受影响。
    - `force_all=True`：引擎**启动时**调用 —— 新进程里不可能还有上一个进程的
      内存作业，所有 running/queued 都是孤儿行，应立刻收口（否则页面会一直显示
      “正在同步”，还会挡住下一次触发，直到 30 分钟阈值到期）。
    """
    mins = max(5, int(stale_minutes or DEFAULT_STALE_MINUTES))
    if force_all:
        hist_cond = "TRUE"
        job_cond = "TRUE"
        msg = "同步引擎已重启，上一进程遗留的运行已收口为失败（可重跑或续传）"
    else:
        hist_cond = ("COALESCE(last_activity_at, start_time) "
                     "< now() - make_interval(mins => :mins)")
        job_cond = ("COALESCE(update_time, started_at, create_time) "
                    "< now() - make_interval(mins => :mins)")
        msg = f"运行超过 {mins} 分钟无活动，已判定超时（引擎看门狗收口）"
    histories = []
    jobs = []
    error = None

    factory = get_session_factory()
    async with factory() as session:
        try:
            # 步骤台账：last_activity_at 在每页/每次写入时刷新；
            # 老库没有该列时用 start_time 兜底（整段 SQL 会失败 → 外层降级）。
            rows = (await session.execute(
                text(f"""
                    UPDATE sync_history
                       SET status = 'failed',
                           end_time = now(),
                           duration_ms = EXTRACT(EPOCH FROM (now() - start_time))::bigint,
                           error_message = :msg,
                           last_activity_at = now()
                     WHERE status = 'running'
                       AND {hist_cond}
                     RETURNING id, tenant_id, config_id, job_id, bill_type
                """),
                {"msg": msg, "mins": mins},
            )).mappings().all()
            histories = [dict(r) for r in rows]

            # 运行汇总：update_time 在 job_recorder.progress/finish 时刷新。
            rows = (await session.execute(
                text(f"""
                    UPDATE sync_job
                       SET status = 'failed',
                           finished_at = now(),
                           duration_ms = EXTRACT(EPOCH FROM (now() - COALESCE(started_at, create_time)))::bigint,
                           error_message = :msg,
                           update_time = now()
                     WHERE status IN ('queued', 'running')
                       AND {job_cond}
                     RETURNING id, tenant_id, job_id
                """),
                {"msg": msg, "mins": mins},
            )).mappings().all()
            jobs = [dict(r) for r in rows]

            await session.commit()
        except Exception as e:                       # noqa: BLE001
            await session.rollback()
            error = str(e)[:200]
            logger.warning("运行看门狗执行失败（不阻断调度）: {}", error)

    if histories or jobs:
        logger.warning(
            "运行看门狗收口：history={} 条, job={} 条（阈值 {} 分钟）",
            len(histories), len(jobs), mins,
        )
    return {"histories": histories, "jobs": jobs, "error": error}
