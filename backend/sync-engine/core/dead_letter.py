"""
同步死信：失败落表、退避重投、超限告警。

引入背景（2026-09-30）：此前 sync-engine 的失败处理只有 `_fetch_page_with_retry`
的 3 次重试加一行 `logger.error` —— 失败的单据既不可查（日志会滚走 / 容器重建即丢），
也不可重投（只能人工重新触发一次全量同步），更没有任何告警。

现在的行为：
- 任何一次「重试耗尽」都落一条 `sync_dead_letter`（同一条失败累加 attempts，不刷屏）；
- 调度器周期扫描到期死信，按 **(config_id, bill_type)** 分组，每组只重投该配置的
  **这一种单据类型**（增量、trigger_type=retry），不再把整个配置的所有单据类型重跑一遍；
- 累计失败达到 `DEAD_LETTER_MAX_ATTEMPTS` 标记为 `dead` 并告警
  （webhook 未配置时只写日志，不静默丢弃）。

人工干预：把某行的 `status` 改回 `pending`、`next_retry_at` 置空，即可让它重新入队。
"""
from __future__ import annotations

import hashlib
from datetime import datetime, timedelta
from typing import Any, Dict, List, Optional

import aiohttp
from loguru import logger
from sqlalchemy import text

from config import settings

from .db import get_session_factory
from .job_recorder import build_payload, classify_error, enrich_failure


def _fingerprint(
    tenant_id: int,
    config_id: Optional[int],
    bill_type: str,
    page_no: Optional[int],
    bill_id: Optional[str],
) -> str:
    """稳定指纹：同一条失败重复上报时用于累加计数，而不是每次插新行。"""
    raw = f"{tenant_id}|{config_id or ''}|{bill_type or ''}|{page_no or ''}|{bill_id or ''}"
    return hashlib.sha1(raw.encode("utf-8")).hexdigest()


async def record_failure(
    *,
    tenant_id: int,
    config_id: Optional[int],
    bill_type: str,
    error: str,
    page_no: Optional[int] = None,
    bill_id: Optional[str] = None,
    error_detail: Optional[str] = None,
    error_type: Optional[str] = None,
    payload: Optional[Dict[str, Any]] = None,
) -> None:
    """
    记录一次失败。

    同一 fingerprint 已存在时累加 attempts 并把状态重新置为 pending；
    attempts 达到上限则置为 dead（不再自动重投，等待人工介入）。

    <p><b>错误队列增强（V11.754.0）</b>：额外写 `job_id`（当前运行，来自
    `job_recorder.job_context` 的 contextvar）、`error_type`（FETCH/WRITE/VALIDATE/UNKNOWN）、
    `payload`（失败页码/单据 id 等可复现信息，**已脱敏**）。</p>

    <p>实现上是**两段**：先按原列清单 INSERT（老库上必须能成功），再用一句 UPDATE
    补新列。这样 V11.754 没执行时死信照样能记，只是少了三个观测字段 ——
    绝不能因为"多记了几个字段"把失败记录本身写丢。</p>
    """
    fp = _fingerprint(tenant_id, config_id, bill_type, page_no, bill_id)
    next_retry = datetime.now() + timedelta(minutes=int(settings.DEAD_LETTER_BACKOFF_MINUTES))

    sql = text(
        """
        INSERT INTO sync_dead_letter
            (fingerprint, tenant_id, config_id, bill_type, page_no, bill_id,
             error_message, error_detail, attempts, status,
             created_at, last_attempt_at, next_retry_at)
        VALUES
            (:fp, :tenant_id, :config_id, :bill_type, :page_no, :bill_id,
             :error, :detail, 1, 'pending',
             now(), now(), :next_retry)
        ON CONFLICT (fingerprint) DO UPDATE SET
            attempts        = sync_dead_letter.attempts + 1,
            error_message   = EXCLUDED.error_message,
            error_detail    = EXCLUDED.error_detail,
            last_attempt_at = now(),
            next_retry_at   = EXCLUDED.next_retry_at,
            resolved_at     = NULL,
            status          = CASE
                                  WHEN sync_dead_letter.attempts + 1 >= :max_attempts THEN 'dead'
                                  ELSE 'pending'
                              END
        """
    )

    factory = get_session_factory()
    async with factory() as session:
        await session.execute(
            sql,
            {
                "fp": fp,
                "tenant_id": tenant_id,
                "config_id": config_id,
                "bill_type": bill_type,
                "page_no": page_no,
                "bill_id": bill_id,
                "error": (error or "")[:2000],
                "detail": (error_detail or "")[:8000],
                "next_retry": next_retry,
                "max_attempts": int(settings.DEAD_LETTER_MAX_ATTEMPTS),
            },
        )
        await session.commit()

    logger.warning(
        "已记录死信: tenant={} config={} bill={} page={} billId={} err={}",
        tenant_id, config_id, bill_type, page_no, bill_id, str(error)[:200],
    )

    # ── 错误队列增强（V11.754.0；旧库自动降级，绝不影响上面的死信落地）──
    try:
        etype = error_type or classify_error(error)
        # payload 至少带上"卡在哪"的定位信息；调用方传的明细优先合并进来
        detail_payload: Dict[str, Any] = {
            "billType": bill_type,
            "pageNo": page_no,
            "billId": bill_id,
            "errorType": etype,
        }
        if payload:
            detail_payload.update(payload)
        await enrich_failure(
            tenant_id=int(tenant_id),
            fingerprint=fp,
            error_type=etype,
            payload=build_payload(detail_payload),
        )
    except Exception as e:  # noqa: BLE001 - 观测字段写失败不影响死信本身
        logger.warning("补写死信增强字段失败（不影响死信记录）: {}", e)


async def due_dead_letters(limit: Optional[int] = None) -> List[Dict[str, Any]]:
    """取到期待重投的死信（status=pending 且已过 next_retry_at）。"""
    sql = text(
        """
        SELECT id, tenant_id, config_id, bill_type, attempts
        FROM sync_dead_letter
        WHERE status = 'pending'
          AND (next_retry_at IS NULL OR next_retry_at <= now())
        ORDER BY next_retry_at ASC NULLS FIRST
        LIMIT :limit
        """
    )
    factory = get_session_factory()
    async with factory() as session:
        rows = (await session.execute(
            sql, {"limit": limit or int(settings.DEAD_LETTER_BATCH_SIZE)}
        )).mappings().all()
    return [dict(r) for r in rows]


async def new_dead_letters_since(cutoff: datetime) -> List[Dict[str, Any]]:
    """取某时刻之后新转入 dead 的记录（用于告警，避免重复通知）。"""
    sql = text(
        """
        SELECT id, tenant_id, config_id, bill_type, page_no, bill_id,
               attempts, error_message, last_attempt_at
        FROM sync_dead_letter
        WHERE status = 'dead'
          AND last_attempt_at >= :cutoff
        ORDER BY last_attempt_at DESC
        """
    )
    factory = get_session_factory()
    async with factory() as session:
        rows = (await session.execute(sql, {"cutoff": cutoff})).mappings().all()
    return [dict(r) for r in rows]


async def mark_attempted(ids: List[int]) -> None:
    """标记为「已重投一次」：推后下次重投时间，状态保持 pending。"""
    if not ids:
        return
    sql = text(
        """
        UPDATE sync_dead_letter
        SET status = 'pending',
            next_retry_at = now() + make_interval(mins => :delay)
        WHERE id = ANY(:ids)
        """
    )
    factory = get_session_factory()
    async with factory() as session:
        await session.execute(
            sql, {"ids": ids, "delay": int(settings.DEAD_LETTER_BACKOFF_MINUTES)}
        )
        await session.commit()


async def rollback_attempted(ids: List[int]) -> None:
    """
    回滚「已重投一次」的标记（派发**抛异常**时用）。

    `mark_attempted` 把 `next_retry_at` 推后了一个退避窗口；如果这次派发压根没跑起来
    （orchestrator 抛异常、引擎锁被占用等），不该让这条死信白等一个窗口 ——
    把 `next_retry_at` 拉回当前时间，下一轮扫描立刻能再试。

    说明：不做 attempts 扣减 —— attempts 由 `record_failure` 维护，
    这里只是把「时间闸门」打开，避免出现 attempts 与重投次数对不上的假象。
    """
    if not ids:
        return
    sql = text(
        """
        UPDATE sync_dead_letter
        SET status = 'pending',
            next_retry_at = now()
        WHERE id = ANY(:ids)
        """
    )
    factory = get_session_factory()
    async with factory() as session:
        await session.execute(sql, {"ids": ids})
        await session.commit()


async def mark_resolved(ids: List[int]) -> None:
    """标记为已恢复（重投后该配置同步成功）。"""
    if not ids:
        return
    sql = text(
        """
        UPDATE sync_dead_letter
        SET status = 'resolved', resolved_at = now(), next_retry_at = NULL
        WHERE id = ANY(:ids)
        """
    )
    factory = get_session_factory()
    async with factory() as session:
        await session.execute(sql, {"ids": ids})
        await session.commit()


async def stats() -> Dict[str, int]:
    """按状态统计（供 /health 或运维查询）。"""
    sql = text("SELECT status, COUNT(*) AS n FROM sync_dead_letter GROUP BY status")
    factory = get_session_factory()
    async with factory() as session:
        rows = (await session.execute(sql)).mappings().all()
    return {r["status"]: int(r["n"]) for r in rows}


async def alert_dead_letters(records: List[Dict[str, Any]]) -> None:
    """
    对已放弃的死信发告警。

    webhook 未配置时只写 ERROR 日志 —— 不静默丢弃，但也绝不阻断主流程。
    """
    if not records:
        return

    summary = "同步死信告警：{} 条记录重投 {} 次后仍失败\n".format(
        len(records), settings.DEAD_LETTER_MAX_ATTEMPTS
    ) + "\n".join(
        "- tenant={} bill={} billId={} err={}".format(
            r.get("tenant_id"), r.get("bill_type"), r.get("bill_id"),
            str(r.get("error_message"))[:120],
        )
        for r in records[:20]
    )
    logger.error(summary)

    url = (settings.DEAD_LETTER_ALERT_WEBHOOK or "").strip()
    if not url:
        return

    payload = {
        "msgtype": "text",
        "text": {"content": summary[:2000]},
        # 同时带上通用字段，便于非企业微信的接收端读取
        "source": "ai-ready-sync-engine",
        "count": len(records),
    }
    try:
        timeout = aiohttp.ClientTimeout(total=10)
        async with aiohttp.ClientSession(timeout=timeout) as http:
            async with http.post(url, json=payload) as resp:
                if resp.status >= 300:
                    logger.error("死信告警 webhook 返回 {}: {}", resp.status, await resp.text())
                else:
                    logger.info("死信告警已发送（{} 条）", len(records))
    except Exception as e:
        # 告警通道故障不能影响重投流程本身
        logger.error("死信告警发送失败: {}", e)
