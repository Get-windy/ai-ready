"""
同步台账保留策略：清理过期的「同步历史」与「源端原始报文」。

为什么需要
----------
`sync_history` 每次定时/手动同步都会新增若干行（每个租户 × 每条配置 × 每类单据），
只增不减；`sync_records` 则保存源端**全字段 JSONB**（`data`），一条源单一行，
增长比历史快得多，还会连带撑大索引与备份体积。两者都没有保留期的结果是：
历史列表越查越慢、库越备越大，而绝大多数旧台账早已没人看。

清理口径
--------
- **保留期可配**（`SYNC_HISTORY_RETENTION_DAYS` / `SYNC_RECORDS_RETENTION_DAYS`），
  排查与对账要回看多久就留多久；改配置即生效，不用改代码。
- **分批删除**（每批 `SYNC_RETENTION_BATCH` 行）：一次性 `DELETE` 几十万行会开出
  长事务 —— 持有大量行锁、阻塞同步写入、让 vacuum 收拾不动。分批删能让锁在批与批
  之间释放，同步任务的写入插得进来。配合 V11.756.0 的时间列索引，
  `WHERE <时间列> < now() - interval` 走索引而不扫全表。
- **保留中的运行不删**：`sync_history` 里 `status='running'` 的行可能正在被写入，
  只按时间删会碰到「刚写了一半」的行，这里显式排除（由看门狗收口，见 run_reaper）。
- 单批失败只回滚该批并记日志，不中断整体清理 —— 清理是运维性任务，
  失败一次不该让别的表也留着不清。

删除用 `ctid` 定位而不是 `id IN (...)`：`ctid` 是物理行地址，子查询只扫索引，
不需要第二趟主键回查，对大表更省。
"""
from __future__ import annotations

from typing import Any, Dict

from loguru import logger
from sqlalchemy import text

from config import settings

from .db import get_session_factory

# 单次任务最多删多少批（40 × 5000 = 20 万行/表/天）：
# 存量积压靠多天摊销清完，避免某天清理本身跑成一个大任务。
MAX_BATCHES = 40


async def _purge_table(
    session: Any,
    *,
    table: str,
    time_column: str,
    retention_days: int,
    batch: int,
    extra_where: str = "",
) -> int:
    """
    分批删除单张表的过期行，返回删除总行数。

    <p>每批一个事务：删完即 `commit`，让行锁尽快释放。单批失败 `rollback`
    后停止本表的清理（大多意味着库不可用或表结构变更，继续重试也没意义）。</p>
    """
    # 表名/列名来自本模块常量（不来自外部输入），这里只做白名单式校验以防误改。
    if table not in ("sync_history", "sync_records"):
        raise ValueError(f"不支持的清理表: {table}")
    if time_column not in ("create_time", "created_at"):
        raise ValueError(f"不支持的时间列: {time_column}")

    where = f"{time_column} < now() - make_interval(days => :days)"
    if extra_where:
        where += f" AND {extra_where}"

    # ctid 子查询只按索引取过期行的物理位置，LIMIT 控制单批规模
    sql = text(
        f"DELETE FROM {table} "
        f" WHERE ctid IN ("
        f"       SELECT ctid FROM {table}"
        f"        WHERE {where}"
        f"        LIMIT :limit)"
    )

    deleted = 0
    for batch_no in range(1, MAX_BATCHES + 1):
        try:
            result = await session.execute(
                sql, {"days": retention_days, "limit": batch}
            )
            affected = int(result.rowcount or 0)
            await session.commit()
        except Exception as e:                              # noqa: BLE001
            await session.rollback()
            logger.warning(
                "清理 {} 第 {} 批失败（已删除 {} 行），中止本表清理: {}",
                table, batch_no, deleted, str(e)[:200],
            )
            break

        deleted += affected
        if affected < batch:
            # 不足一批 = 已经删到底，不必再发下一批空查询
            break

    if deleted:
        logger.info(
            "清理 {}：删除 {} 行（保留 {} 天，时间列 {}）",
            table, deleted, retention_days, time_column,
        )
    return deleted


async def purge_expired() -> Dict[str, Any]:
    """
    清理超过保留期的同步历史与原始报文。

    Returns:
        {"history": int, "records": int, "error": str | None}
        —— 分别为两张表实际删除的行数；`error` 仅在整体初始化失败时非空
        （单批失败已在内部记录并中止该表）。

    Examples:
        >>> import asyncio, core.retention as retention
        >>> asyncio.run(retention.purge_expired())
        {'history': 0, 'records': 0, 'error': None}
    """
    history_days = max(1, int(settings.SYNC_HISTORY_RETENTION_DAYS))
    records_days = max(1, int(settings.SYNC_RECORDS_RETENTION_DAYS))
    # 批大小兜底：太小会把任务拖成几千次往返，太大又回到长事务
    batch = max(100, min(50000, int(settings.SYNC_RETENTION_BATCH)))

    history_deleted = 0
    records_deleted = 0
    error = None

    try:
        factory = get_session_factory()
        async with factory() as session:
            # 同步历史：只删已结束的运行，running 行交给看门狗收口
            history_deleted = await _purge_table(
                session,
                table="sync_history",
                time_column="create_time",
                retention_days=history_days,
                batch=batch,
                extra_where="status <> 'running'",
            )
            # 原始报文：sync_records 的时间列是 created_at（见 V11.732.0 建表）
            records_deleted = await _purge_table(
                session,
                table="sync_records",
                time_column="created_at",
                retention_days=records_days,
                batch=batch,
            )
    except Exception as e:                                  # noqa: BLE001
        error = str(e)[:200]
        logger.warning("台账保留清理失败（不影响调度）: {}", error)

    return {"history": history_deleted, "records": records_deleted, "error": error}
