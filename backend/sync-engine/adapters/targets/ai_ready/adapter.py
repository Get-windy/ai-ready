"""
AiReady 目标适配器

把源系统的数据写入 AI-Ready 系统的 PostgreSQL 数据库。

两条硬约束（用户 2026-09-27 明确）：
1. **租户隔离**：同步过来的每一条数据都属于「配置了这条数据源的那个租户」。
   所有写入的 tenant_id 一律来自 `sync_data_source.tenant_id`，本文件内**没有**默认租户。
2. **单向只读**：只向本系统写入，绝不回写源系统（见 core/readonly.py）。

写入目标：
- `sync_records`：原始行 JSONB（幂等，按 tenant_id+source+source_id）
- `sync_history`：同步执行日志（与 Java 端 SyncHistory 实体共用同一张表）
- `erp_*`：业务主表 + 明细表（按业务唯一键 upsert / 明细先删后插）
"""
from __future__ import annotations

import hashlib
import json
import os
from datetime import date, datetime
from typing import Any, Dict, List, Optional, Set, Tuple

from loguru import logger
from sqlalchemy import select, text, update
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from config import settings
from core.ids import next_id
from core.pii import mask_payload, redact_text
from core.target import TargetAdapter

from .models import SyncBase, SyncHistory, SyncRecord

# ── 应收/应付「调整单」的口径修正（2026-09-29） ──────────────────────────
# 背景：ql361 的 803 应收增加/804 应收减少/805 应付增加/806 应付减少 是同一套"往来调整"。
# 实测两条不合我们口径的行为：
#   ① **红冲单与原单共用单据号**（804 的 YSKJS-20250420-001 有两行，billid
#      1393425168/-1755 与 1393424730/+1755）。所以分组与详情索引都改用 **billid**，
#      否则两张单会被并成一张（金额相抵、或只剩一张）。
#   ② 「减少单」(804/806) 金额在源端是**正数**，而我们只有一张余额表、没有方向列 ⇒
#      按管家婆口径用**负金额**表达减少方向（调增记正、调减记负）。
# 依据（五家 ERP 口径一致）：客户多付记预收(2203)、供应商多付记预付(1123)，
# 收付超额**不得改写业务性质**；金蝶/用友/SAP 的重分类**只发生在报表层，不动明细账**。
_AMOUNT_SOURCE_FIELDS = ("totalmoney", "discountmoney1", "discountamount")
_NEGATIVE_AMOUNT_BILL_TYPES = {"804", "806"}


# 常量：本模块只做入站同步
DIRECTION_INBOUND = "inbound"

# 已做过「源端字段漂移巡检」的单据类型（进程级，见 import_to_business_tables 里的调用点）。
#
# 为什么需要：pipeline 是**按页**调用 import_to_business_tables 的，一类单据几百页，
# 每页都扫一遍源字段集合等于白烧几百次目录查询；而同一类单据的字段集合是稳定的，
# 首屏（第一批记录、尚未进入映射）就能看全。
# 为什么出问题也不影响同步：巡检本身吞掉所有异常；这里只决定"要不要再扫一次"——
# 进集合之后不再扫，也不会有任何数据被跳过（漏检只是少一条告警，不是少一条数据）。
# 周期同步长期运行时该集合不会无限增长（受 sync_data_source.bill_types 的取值域约束）。
_SCHEMA_DRIFT_DONE: set = set()


class AiReadyTargetAdapter(TargetAdapter):
    """
    AI-Ready 目标适配器

    Args:
        db_url: PostgreSQL 异步连接串
        echo_sql: 是否打印 SQL 日志

    Examples:
        >>> target = AiReadyTargetAdapter("postgresql+asyncpg://user:pass@localhost/devdb")
        >>> await target.init_storage()
        >>> await target.upsert_records(tenant_id=2, config_id=1, bill_type="604", ...)
    """

    def __init__(self, db_url: str, echo_sql: bool = False):
        self._engine = create_async_engine(db_url, echo=echo_sql, pool_size=5, max_overflow=10)
        self._session_factory = async_sessionmaker(
            self._engine, class_=AsyncSession, expire_on_commit=False,
        )

    @property
    def name(self) -> str:
        return "ai_ready"

    async def init_storage(self) -> None:
        """创建同步引擎自有的表（sync_history 由 Java Flyway 建表，此处只建 sync_records）"""
        async with self._engine.begin() as conn:
            await conn.run_sync(SyncBase.metadata.create_all)
            # create_all 不会给**已存在**的表补列：老库在这里补 mapped_status。
            # 它是 repair 的安全基线（见 core/repair.py），缺列时 repair 无法判断
            # 本地状态是否已被审核改过，只能按“未验证”跳过。
            await conn.execute(text(
                "ALTER TABLE sync_records ADD COLUMN IF NOT EXISTS mapped_status INTEGER"
            ))
        logger.info("同步存储初始化完成")

    def _get_session(self) -> AsyncSession:
        return self._session_factory()

    # ==================== 原始数据落库（幂等） ====================

    async def upsert_records(
        self,
        *,
        tenant_id: int,
        config_id: int,
        bill_type: str,
        records: List[Dict[str, Any]],
        source_name: str,
        sync_id: int,
    ) -> Tuple[int, int, List[str]]:
        """
        批量写入/更新原始数据到 sync_records（幂等）

        唯一键 = (tenant_id, source_name, source_id)：同一租户重跑同一批数据不会翻倍。
        """
        if not records:
            return 0, 0, []

        success = 0
        failed = 0
        error_messages: List[str] = []

        # 记下“本次同步会把 status 映射成什么”。repair 之后拿它做安全基线：
        # 业务表 status 仍等于这个值 ⇒ 同步后没人动过，可以回写；
        # 已被本地审核改过 ⇒ 不等，repair 跳过（见 core/repair.py）。
        from adapters.mapping.ql361_mapping import BILL_TYPE_TABLE_MAPPING, translate_status
        mapped_tables = BILL_TYPE_TABLE_MAPPING.get(bill_type)
        main_table = mapped_tables[0] if mapped_tables else None

        async with self._get_session() as session:
            for record in records:
                source_id = self._extract_source_id(record)
                if not source_id:
                    failed += 1
                    error_messages.append(f"记录缺少标识字段（id/billid/...）: {_short(record)}")
                    continue

                mapped_status: Optional[int] = None
                if main_table:
                    probe = dict(record)   # translate_status 会就地改写，别污染原始行
                    translate_status(main_table, probe)
                    value = probe.get("status")
                    if isinstance(value, int) and not isinstance(value, bool):
                        mapped_status = value

                try:
                    await session.execute(
                        text("""
                            INSERT INTO sync_records
                                (tenant_id, config_id, source_name, source_id, bill_type, sync_id,
                                 data, mapped_status, list_fingerprint, created_at, updated_at)
                            VALUES
                                (:tenant_id, :config_id, :source_name, :source_id, :bill_type, :sync_id,
                                 :data, :mapped_status, :list_fingerprint, NOW(), NOW())
                            ON CONFLICT (tenant_id, source_name, source_id)
                            DO UPDATE SET
                                data = EXCLUDED.data,
                                mapped_status = EXCLUDED.mapped_status,
                                bill_type = EXCLUDED.bill_type,
                                config_id = EXCLUDED.config_id,
                                sync_id = EXCLUDED.sync_id,
                                list_fingerprint = EXCLUDED.list_fingerprint,
                                updated_at = NOW()
                        """),
                        {
                            "tenant_id": tenant_id,
                            "config_id": config_id,
                            "source_name": source_name,
                            "source_id": source_id,
                            "bill_type": bill_type,
                            "sync_id": sync_id,
                            # ⚠️ 入库副本先掩码（core/pii.py），**只作用于这条 JSONB 副本**：
                            # 上面的 mapped_status 与 pipeline 的业务映射用的都是内存里的原
                            # `record`，掩码返回新对象、不就地修改，业务表写入不受影响。
                            # 为什么掩：台账是全库备份/运维也能看的地方，明文口令等于交出源账号。
                            "data": json.dumps(self._to_json(_masked_for_storage(record)), ensure_ascii=False),
                            "mapped_status": mapped_status,
                            "list_fingerprint": _list_fingerprint(record),
                        },
                    )
                    success += 1
                except Exception as e:
                    failed += 1
                    # 错误摘要会进日志/前端，先把报文里的口令之类擦掉（见 core/pii.py）
                    error_messages.append(f"写入失败 {source_id}: {redact_text(e)}")

            await session.commit()

        return success, failed, error_messages

    # ==================== 同步日志（与 Java 端共用 sync_history） ====================

    async def get_last_sync_time(
        self,
        *,
        tenant_id: int,
        config_id: int,
        source_name: str,
        bill_type: str,
    ) -> Optional[str]:
        """
        查询「本租户 + 本配置 + 本单据类型」的增量水位（ISO 时间字符串，无则 None）。

        取数顺序（**新表优先，旧逻辑兜底**）：
        1. `sync_watermark.watermark_at`（V11.755.0 建表，见 record_watermark）——
           它是「已确认零失败同步过的数据里源端更新时间的最大值」，
           重跑某一类也会推进它，因此比 sync_history 的 start_time 更贴近真实进度；
           还能避免用「开始时间」当水位而漏掉同步过程中新增的数据。
           先按 tenant+config+bill_type+source_name 精确匹配；同一配置下换过源名时，
           退回只按 tenant+config+bill_type 匹配（水位按单据类型记账，不按源名拆行）。
        2. 老逻辑：`sync_history` 里该类型最近一行的 start_time（status in success/partial）。
           保留它有两个用处：老库没跑新迁移、或该类还没写过水位（首次/刚上线）时仍能增量。

        ⚠️ 必须带 tenant_id + config_id：
        - 漏 tenant_id → 拿到别的租户的进度（本租户增量同步跳数据）
        - 漏 config_id → 同一租户换了外部账号后沿用旧进度

        ⚠️ 查水位表**失败不抛**（表不存在/权限问题时只记 debug），直接退回 sync_history：
        取水位的唯一职责是「别漏数据」，不能因为新表不可用就把增量同步整条挡住。
        """
        watermark_at: Optional[datetime] = None
        try:
            async with self._get_session() as session:
                row = (await session.execute(
                    text("""
                        SELECT watermark_at FROM sync_watermark
                        WHERE tenant_id = :tenant_id
                          AND config_id = :config_id
                          AND bill_type = :bill_type
                          AND source_name = :source_name
                        LIMIT 1
                    """),
                    {
                        "tenant_id": tenant_id, "config_id": config_id,
                        "bill_type": bill_type, "source_name": source_name,
                    },
                )).scalar_one_or_none()
                if row is None:
                    # 源名不匹配（换过账号/源实现）时兜底：水位按单据类型记账，
                    # 唯一键里没有 source_name，这里也不该因为源名不同就丢掉水位。
                    row = (await session.execute(
                        text("""
                            SELECT watermark_at FROM sync_watermark
                            WHERE tenant_id = :tenant_id
                              AND config_id = :config_id
                              AND bill_type = :bill_type
                            ORDER BY watermark_at DESC
                            LIMIT 1
                        """),
                        {
                            "tenant_id": tenant_id, "config_id": config_id,
                            "bill_type": bill_type,
                        },
                    )).scalar_one_or_none()
            if isinstance(row, datetime):
                watermark_at = row
            elif row is not None:
                watermark_at = _parse_timestamp(row)
        except Exception as e:  # noqa: BLE001 - 新表不可用就退回旧逻辑，绝不挡住同步
            watermark_at = None
            logger.debug("读取增量水位表失败（退回 sync_history 判定）: {}", e)

        if watermark_at is not None:
            logger.debug(
                "增量水位 [tenant={} config={} type={}]: {}（sync_watermark）",
                tenant_id, config_id, bill_type, watermark_at,
            )
            return watermark_at.isoformat()

        legacy_row: Optional[datetime] = None
        async with self._get_session() as session:
            result = await session.execute(
                text("""
                    SELECT start_time FROM sync_history
                    WHERE tenant_id = :tenant_id
                      AND config_id = :config_id
                      AND bill_type = :bill_type
                      AND status IN ('success', 'partial')
                      -- 验证同步（sync_type='verify'，每类只跑 N 条）**不推进水位**：
                      -- 拿它当上次同步时间，正式增量同步会从那一刻往后拉，
                      -- 中间的数据被静默跳过。
                      AND sync_type <> 'verify'
                    ORDER BY start_time DESC
                    LIMIT 1
                """),
                {"tenant_id": tenant_id, "config_id": config_id, "bill_type": bill_type},
            )
            row = result.scalar_one_or_none()
            if row is None:
                return None
            legacy_row = row if isinstance(row, datetime) else None
            return legacy_row.isoformat() if legacy_row is not None else str(row)

    # ==================== 增量水位（sync_watermark） ====================

    async def record_watermark(
        self,
        *,
        tenant_id: int,
        config_id: int,
        bill_type: str,
        source_name: str,
        watermark_at: datetime,
    ) -> None:
        """
        推进「本租户 + 本配置 + 本单据类型」的增量水位（`sync_watermark`，V11.755.0）。

        只有管道在「**整类零失败**（status=success）」时才会调到这里：
        partial / skipped / failed 一律不推进 —— 水位只对已被完整搬过来的数据负责，
        提前推进等于把没搬成功的行永久划到增量窗口之外（静默丢数据）。

        Args:
            watermark_at: 本批记录里**源端更新时间**（modifytime/lastmodifytime/updatetime）
                          的最大值；取不到时由调用方传 `datetime.utcnow()`。

        写入语义：
        * `ON CONFLICT (tenant_id, config_id, bill_type)` —— 与迁移建的唯一索引对齐，
          一行一个水位，重跑覆盖同一行而不是追加；
        * `watermark_at = GREATEST(已有, 本次)` —— 水位**只前进不后退**：
          重跑老数据、并发两批同时收尾、时钟抖动都不会让水位倒退（倒退 = 下次重复拉一大段）；
        * `last_success_at` / `update_time` 一律刷新为 `now()`（表示「这个水位刚被确认」），
          即使 watermark_at 没变也刷新，便于判断水位是否还在被推进。

        ⚠️ **任何异常只记 warning，绝不向上抛**：水位记账是优化项，写不进去最多下次多拉一段
        （源侧还有 15 分钟回看重叠兜底），不能因为它让一次成功的同步被标成失败。
        """
        if not isinstance(watermark_at, datetime):
            logger.warning(
                "水位记录被跳过 [tenant={} config={} type={}]: watermark_at 类型非法（{}）",
                tenant_id, config_id, bill_type, type(watermark_at).__name__,
            )
            return
        try:
            async with self._get_session() as session:
                await session.execute(
                    text("""
                        INSERT INTO sync_watermark
                            (tenant_id, config_id, bill_type, source_name,
                             watermark_at, last_success_at, create_time, update_time)
                        VALUES
                            (:tenant_id, :config_id, :bill_type, :source_name,
                             :watermark_at, NOW(), NOW(), NOW())
                        ON CONFLICT (tenant_id, config_id, bill_type)
                        DO UPDATE SET
                            source_name = EXCLUDED.source_name,
                            watermark_at = GREATEST(sync_watermark.watermark_at,
                                                    EXCLUDED.watermark_at),
                            last_success_at = NOW(),
                            update_time = NOW()
                    """),
                    {
                        "tenant_id": tenant_id,
                        "config_id": config_id,
                        "bill_type": bill_type,
                        "source_name": source_name,
                        "watermark_at": watermark_at,
                    },
                )
                await session.commit()
            logger.info(
                "增量水位推进 [tenant={} config={} type={}]: {}（源={}）",
                tenant_id, config_id, bill_type, watermark_at, source_name,
            )
        except Exception as e:  # noqa: BLE001 - 水位记账失败绝不影响同步结果
            logger.warning(
                "增量水位写入失败（不影响同步，下次会多拉一段）[tenant={} config={} type={}]: {}",
                tenant_id, config_id, bill_type, e,
            )

    async def mark_interrupted_running_logs(self, engine_started_at: datetime) -> int:
        """
        把上次进程遗留的「进行中」同步日志标记为失败 —— 诚实留痕，别让它一直谎报"执行中"。

        场景（2026-10-15 实际发生）：一次同步卡在 905 上翻了 20 小时没结束，`sync_history`
        里那条 `status='running'` 就一直显示"执行中"；用户在前端既看不出它跑了多久，
        也看不出它其实早就不正常了 —— 进程重启后那条记录还会一直挂着。

        判据用 `start_time < engine_started_at`（本进程启动时刻）：本进程刚起来，
        不可能有"它正在跑"的记录，所以早于这个时刻的 running 一定是上一轮遗留的。

        Returns: 被标记的行数
        """
        async with self._get_session() as session:
            result = await session.execute(
                text("""
                    UPDATE sync_history
                       SET status = 'failed',
                           end_time = COALESCE(end_time, NOW()),
                           error_message = COALESCE(NULLIF(error_message, ''),
                                                    '同步引擎重启，本次同步被中断（未正常结束）')
                     WHERE status = 'running'
                       AND start_time < :engine_started_at
                    RETURNING id
                """),
                {"engine_started_at": engine_started_at},
            )
            ids = result.fetchall()
            await session.commit()
            return len(ids)

    async def create_sync_log(
        self,
        *,
        tenant_id: int,
        config_id: int,
        config_name: Optional[str],
        source_type: str,
        sync_direction: str,
        sync_type: str,
        bill_type: str,
        bill_type_name: str,
        trigger_type: str,
        sync_from: Optional[datetime] = None,
        sync_to: Optional[datetime] = None,
    ) -> int:
        """
        创建同步日志（写入 Java 端读的 sync_history 表），返回日志 ID。

        `sync_from` / `sync_to` = 本次**抓取的时间窗**（用户口径 2026-10-15：
        「日期间隔是多久」）。全量时为 None = 不限窗口；增量时 from = 上次成功时间。
        记下它才能回答"这次到底覆盖了哪段"，也才能做分片累加核实。

        `job_id`（V11.754.0）**不在 INSERT 的列清单里**：先按原样插入，成功后再用一句
        UPDATE 补上 —— 这样在没执行迁移的旧库上同步依然能跑（补那句会降级并跳过）。
        见 core/job_recorder.attach_history_job_id。
        """
        async with self._get_session() as session:
            result = await session.execute(
                text("""
                    INSERT INTO sync_history
                        (tenant_id, config_id, config_name, source_type, sync_direction,
                         sync_type, bill_type, status, start_time, last_activity_at,
                         trigger_type, create_time, sync_from, sync_to)
                    VALUES
                        (:tenant_id, :config_id, :config_name, :source_type, :sync_direction,
                         :sync_type, :bill_type, 'running', NOW(), NOW(),
                         :trigger_type, NOW(), :sync_from, :sync_to)
                    RETURNING id
                """),
                {
                    "tenant_id": tenant_id,
                    "config_id": config_id,
                    "config_name": config_name or bill_type_name,
                    "source_type": source_type,
                    "sync_direction": sync_direction,
                    "sync_type": sync_type,
                    "bill_type": bill_type,
                    "trigger_type": trigger_type,
                    "sync_from": sync_from,
                    "sync_to": sync_to,
                },
            )
            log_id = result.scalar_one()
            await session.commit()
            log_id = int(log_id)

            # ── 运行归属（V11.754.0）──
            # 新库：补一句 UPDATE 把这条历史挂到当前 job 上；
            # 旧库：那句会报「列不存在」→ 降级跳过（同步不受影响）。
            # 没有 job 上下文（once 模式 / 单跑脚本）时这里一句 SQL 都不发。
            try:
                from core.job_recorder import attach_history_job_id

                await attach_history_job_id(tenant_id=tenant_id, log_id=log_id)
            except Exception as e:  # noqa: BLE001 - 观测列绝不阻断同步
                logger.debug("补写 sync_history.job_id 失败（不影响同步）: {}", e)

            return log_id

    async def get_last_full_progress(
        self,
        *,
        tenant_id: int,
        config_id: int,
        bill_type: str,
    ) -> tuple[Optional[str], int, int, Optional[int]]:
        """
        查本配置 + 本单据类型**最近一次全量同步的下场**，供"这一趟该怎么跑"决策。

        <p>返回 `(status, pages_fetched, records_synced, source_total)`；
        没有任何全量记录时 `status=None`。</p>

        <p><b>为什么要看"最近一次"而不是"最近一次失败"</b>（用户 2026-10-15 报障）：</p>
        <p>原实现（`get_resume_point`）只查 `status IN ('failed','paused')`，症状是
        **已经成功全量同步过的类型**下次再点「立即同步」时查不到断点，于是**从第 0 页整批重拉**。
        用户的实证：销售退货单 18:25 成功 3021 条 / 31 页，20:07 又「同步中 0 / 3021」从头来过。
        这正是用户口径里要消灭的那句「前面批次同步过的不能再重复同步 —— 大数据量的同步是一个缓慢的过程」。</p>

        <p>三种下场对应三种跑法（见 pipeline._sync_one）：</p>
        <ul>
          <li>`success` ⇒ **上次已完整拉完**，本次跳过（调用方显式 `force` 时才重拉）；</li>
          <li>`failed` / `paused` ⇒ 有有效断点（`failed` = 异常中断，`paused` = 用户主动暂停），
              **从断点续传** —— 用户口径「点击暂停以后要记录暂停点信息…保证重启以后续传」；</li>
          <li>`partial` / 无记录 ⇒ 从头跑（`partial` 是"已拉到底但有失败行"，续传没有意义）。</li>
        </ul>

        <p>{@code status='skipped'} 的行是"本次跳过了"的留痕，**不参与本判定** ——
        否则第二次点同步时会把"上次也是跳过"错当成"上次已同步"，链式误判下去。</p>
        """
        async with self._get_session() as session:
            result = await session.execute(
                text("""
                    SELECT status, pages_fetched, records_synced, source_total
                      FROM sync_history
                     WHERE tenant_id = :tenant_id
                       AND config_id = :config_id
                       AND bill_type = :bill_type
                       -- 只看**全量**的历史：增量只拉水位之后的新数据，它的断点与本趟无关
                       -- （增量同步时 last_sync 已由 get_last_sync_time 单独取，不走这里）。
                       AND sync_type = 'full'
                       AND status <> 'skipped'
                     ORDER BY start_time DESC
                     LIMIT 1
                """),
                {"tenant_id": tenant_id, "config_id": config_id, "bill_type": bill_type},
            )
            row = result.fetchone()
        if row is None:
            return None, 0, 0, None
        return (
            str(row.status),
            int(row.pages_fetched or 0),
            int(row.records_synced or 0),
            int(row.source_total) if row.source_total is not None else None,
        )

    async def count_synced_records(
        self,
        *,
        tenant_id: int,
        config_id: int,
        bill_type: str,
    ) -> Optional[int]:
        """
        **已经从源侧拉下来并落库**的单据条数（`sync_records`，按租户 + 配置 + 类型隔离）。

        <p>与源侧报的总数对账用 —— 用户口径（2026-10-15）：
        「以前同步过的应该是**先核对这个类型的单据总数对不对**，对了就跳过，不对就增量更新」。</p>

        <p><b>为什么数 `sync_records` 而不是业务主表</b>（2026-10-15 实测的教训）：
        拿业务主表 `COUNT(*)` 去对源侧总数，**永远对不上**，而且对不上是正常的 ——
        业务主表按**单号**做 UPSERT，而 ql361 的**红冲单与原单共用单据号**
        （见 `_fetch_details` 里同一个 billcode 对应两个 billid 的说明），
        两张单在业务表里合法地合并成一行。实测差得最狠的是 602 销售退货单：
        源报 3021、业务主表只有 2339 行，看着像丢了 682 条，其实一条没丢。</p>

        <p>而 `sync_records` 按 `(tenant_id, source_name, source_id)` 幂等落库，
        `source_id` 取的是 **billid**（红冲单与原单各不相同），所以它的条数
        **一比一对应源侧单据数**。实测 16 个类型里 15 个与源报总数完全相同，
        唯一的例外正是"还没拉完"的那个（801 收款单，中断在 169 页）。</p>

        <p>查询失败返回 None（无从对账，调用方回落"按历史状态判定"）——
        核对是"要不要省一次整批重拉"的优化，**不该成为同步的失败原因**。</p>
        """
        try:
            async with self._get_session() as session:
                cnt = (await session.execute(
                    text("""
                        -- 唯一键是 (tenant_id, source_name, source_id)；按 config_id 数会因
                        -- 配置切换/更新把历史行算丢，导致“核对永远不一致”。跨类型同 source_id
                        -- 也要按 (source_name, source_id) 去重，不能裸 COUNT(*)。
                        SELECT COUNT(DISTINCT (source_name, source_id)) FROM sync_records
                         WHERE tenant_id = :tid AND bill_type = :bt
                    """),
                    {"tid": tenant_id, "bt": bill_type},
                )).scalar()
            return int(cnt or 0)
        except Exception as e:  # noqa: BLE001 - 核对失败不中断同步
            logger.warning("统计已落库条数失败 [{}]: {}", bill_type, e)
            return None

    async def touch_sync_activity(
        self,
        log_id: int,
        *,
        pages_fetched: Optional[int] = None,
        source_total: Optional[int] = None,
        records_synced: Optional[int] = None,
    ) -> None:
        """
        盖一次「还有数据在动」的时间戳，**顺带把进度写下去**（每拉完一页调用一次）。

        一次调用回填四件事，都服务于同一组问题：

        * `last_activity_at` —— 判断"卡住"**不能只看跑了多久**（全量拉 20 万条本来就要跑
          几小时，按时间判会把正常同步误报成卡住；2026-10-15 的实际教训）。唯一判据是
          **还有没有数据在动**，所以这里每次盖新时间戳。
        * `pages_fetched` —— 拉到第几页了（**绝对页号**，见 pipeline 里的说明）。
        * `source_total` —— 源系统报告的总条数（第一页即可取得）。
        * `records_synced` —— 本趟到此刻已同步多少条。

        后两者合起来回答用户口径里的「**是全量同步了，还是同步了一部分**」：
        进度 (`pages_fetched` / `records_synced`) 对 `source_total`，才谈得上"接着上次继续"。

        <p><b>`records_synced` 为什么必须每页写</b>（2026-10-15 实测的误导）：
        原先只有"同步正常结束"那条路径（`complete_sync_log`）会写它，**中途被打断的记录
        就永远停在 0** —— 收款单那条 169 页、源报 43910 条的记录，界面上显示"成功 0 条"，
        看着像一条都没同步，其实已经拉了 169 页。它还会连带毁掉续传：
        续传要把"上次已同步的条数"计入总数（否则最终 `records_synced` 永远小于 `source_total`，
        进度判定卡在"部分同步"），而那个数就是从这一列读的。</p>
        """
        sets = ["last_activity_at = NOW()"]
        params: Dict[str, Any] = {"log_id": log_id}
        if pages_fetched is not None:
            sets.append("pages_fetched = :pages")
            params["pages"] = int(pages_fetched)
        if source_total is not None:
            sets.append("source_total = :total")
            params["total"] = int(source_total)
        if records_synced is not None:
            sets.append("records_synced = :synced")
            params["synced"] = int(records_synced)
        async with self._get_session() as session:
            await session.execute(
                text("UPDATE sync_history SET " + ", ".join(sets) + " WHERE id = :log_id"),
                params,
            )
            await session.commit()

    async def complete_sync_log(
        self,
        *,
        log_id: int,
        status: str,
        total: int = 0,
        success: int = 0,
        created: int = 0,
        updated: int = 0,
        skipped: int = 0,
        failed: int = 0,
        error: str = "",
        error_detail: str = "",
    ) -> None:
        """完成同步日志"""
        async with self._get_session() as session:
            await session.execute(
                text("""
                    UPDATE sync_history SET
                        status = :status,
                        end_time = NOW(),
                        duration_ms = CAST(EXTRACT(EPOCH FROM (NOW() - start_time)) * 1000 AS BIGINT),
                        records_total = :total,
                        records_synced = :success,
                        records_created = :created,
                        records_updated = :updated,
                        records_skipped = :skipped,
                        records_failed = :failed,
                        error_message = :error,
                        error_detail = :error_detail
                    WHERE id = :log_id
                """),
                {
                    "log_id": log_id,
                    "status": status,
                    "total": total,
                    "success": success,
                    "created": created,
                    "updated": updated,
                    "skipped": skipped,
                    "failed": failed,
                    "error": error or None,
                    "error_detail": error_detail or None,
                },
            )
            await session.commit()

        logger.info(
            "同步日志完成 [{}]: {} (总={}, 成功={}, 失败={})",
            log_id, status, total, success, failed,
        )

    # ==================== 业务表导入 ====================

    async def import_to_business_tables(
        self,
        *,
        tenant_id: int,
        bill_type: str,
        records: List[Dict[str, Any]],
        source_name: str,
        details: Optional[Dict[str, Dict[str, Any]]] = None,
        config_id: Optional[int] = None,
        mapping_profile: str = "default",
    ) -> Tuple[int, int, List[str]]:
        """
        把源系统数据导入到 AI-Ready ERP 业务表（erp_*）

        主表按业务唯一键 UPSERT；明细表按「同租户+同单号」先删后插，保证重跑不产生重复明细。

        Args:
            tenant_id: 目标租户（**必传**，写入的每行都盖这个租户）
            bill_type: 单据类型
            records:   源系统**列表接口**返回的单据头行
            source_name: 数据源类型
            details:   `{单号: {"header": 详情头, "body": [明细行]}}`，来自 `getfulldata`。
                       · `header`（**435 字段**，列表行只有 97）用于**补全主表** —— 只取列表行会
                         丢掉结算方式/配送方式/审核人/金额细分等 300+ 个字段。
                       · `body`（**每行 327 字段**）写明细表。列表行**不是**明细，
                         拿它当明细会写出「商品/数量/单价全空、整单金额错位进 discount_amount」。
                       缺省 None ⇒ 主表退回列表行、明细表不写（宁可不写也不写错）。
        """
        from adapters.mapping.ql361_mapping import (
            BILL_TYPE_TABLE_MAPPING,
            map_ql361_to_ai_ready,
            map_with_db_rules,
            translate_status,
        )

        tables = BILL_TYPE_TABLE_MAPPING.get(bill_type)
        if not tables:
            logger.debug("单据类型 {} 无业务表映射，跳过导入", bill_type)
            return 0, 0, []

        main_table = tables[0]
        detail_tables = tables[1:]
        detail_map: Dict[str, Dict[str, Any]] = details or {}

        # 按单据号分组：同组多行 = 一张单的单据头 + 明细行
        groups: Dict[str, List[Dict[str, Any]]] = {}
        for record in records:
            bc = str(record.get("billcode") or record.get("billCode") or record.get("billno") or "")
            # ⚠️ 分组键用 **billid** 而不是单据号：ql361 的**红冲单与原单共用单据号**
            #（实测 804 的 YSKJS-20250420-001 两行：billid 1393425168/-1755 与
            # 1393424730/+1755 是两张不同的单）。按单据号分组会把两张单并成一张，
            # 金额一正一负相抵、或只留一行，两种都是错的。
            # 无 billid 时退回单据号（老数据/其他源），保持原行为。
            key = str(record.get("billid") or record.get("billId") or bc)
            groups.setdefault(key, []).append(record)

        if not groups:
            return 0, 0, []

        # ── 源端字段漂移巡检（**每类单据只扫一次**）──
        # 放在这里的原因：本函数是「源记录 → 业务表映射」的唯一入口，且是第一页的
        # 第一批记录刚拿到、**尚未进入映射**的位置 —— 源端如果新增了字段，此刻
        # 它一定还在 `record` 里（映射之后就被裁掉了）。
        # 为什么用标记位而不是每次调用都扫：pipeline 是**按页**调用本函数的
        # （见 core/pipeline.py 的 while has_more 循环），4 万条出库单有几百页，
        # 每页都扫一遍等于白烧几百次目录查询；而同一类单据的字段集合是稳定的，
        # 首屏就能看全。标记位在「本批没有可用字段集合」时也会置上 —— 这类情况
        # （首条记录异常/无头行）再扫也是空，不必每页重试。
        # 失败绝不影响同步：record_source_fields 自身吞掉全部异常并返回 0，
        # 这里再加一层 try 只为防「导入这个模块本身出错」（老镜像/裁剪包里没有它）。
        drift_tenant = tenant_id
        if drift_tenant and bill_type not in _SCHEMA_DRIFT_DONE:
            _SCHEMA_DRIFT_DONE.add(bill_type)
            try:
                from core.schema_drift import record_source_fields
                from adapters.mapping.ql361_mapping import detail_source_fields
                # 详情 header 也是表头字段（比列表多 300+），明细 body 是商品行字段。
                # 两者分开传：header 并入表头并集，body 用来避免把明细字段误判成“表头字段消失”。
                extra_header_records: List[Dict[str, Any]] = []
                detail_records: List[Dict[str, Any]] = []
                for detail in (details or {}).values():
                    if not isinstance(detail, dict):
                        continue
                    head = detail.get("header")
                    if isinstance(head, dict) and head:
                        extra_header_records.append(head)
                    body = detail.get("body") or []
                    detail_records.extend(r for r in body if isinstance(r, dict))
                # 只有“本批每一单都拿到了详情”才允许做 removed 判定：
                # 详情缺失时 detail body 不完整，会把明细字段误判成表头字段消失。
                detail_complete = bool(details) and len(details) >= len(records)
                added = await record_source_fields(
                    drift_tenant, source_name, bill_type, records, scope="HEADER",
                    extra_header_records=extra_header_records,
                    detail_records=detail_records if detail_complete else [],
                    detail_mapping_fields=detail_source_fields(bill_type),
                )
                if added:
                    logger.warning(
                        "单据 {} 源端字段漂移 {} 个：已写入 sync_schema_drift 并补进字段目录，"
                        "请到「外链同步 → 字段映射」确认是否需要补映射", bill_type, added,
                    )
            except Exception as e:  # noqa: BLE001 - 巡检绝不能挡住同步
                logger.debug("源端字段漂移巡检跳过（不影响同步）: {}", e)
            # ⚠️ added 只代表「源端多了字段」；removed / type_changed 由
            # `record_source_fields` 内部一并检出并写 sync_schema_drift（各自的 WARNING
            # 也在那里打，见 core/schema_drift.py）。返回值刻意保持"新增字段数"，
            # 不把"字段被删了 3 个"混进这条日志 —— 那是两种完全不同的事故形态：
            #   · added   → 数据会**静默丢掉**（映射没接），要尽快补映射；
            #   · removed → 映射还在、但源端不再给这个字段 ⇒ 业务表那一列会变空/变旧。
            # 只认 bill_type 一个标记位的理由不变（见 _SCHEMA_DRIFT_DONE 的说明）：
            # 字段集合首批就能看全，每页都扫等于白烧几百次目录查询。

        # 本批开始前先拍一张快照：结束时只报**本批**新丢的列（见 _filter_by_columns）
        dropped_before = dict(_DROPPED_COLUMNS)

        success = 0
        failed = 0
        error_messages: List[str] = []
        amount_diffs: List[str] = []

        async with self._get_session() as session:
            from adapters.targets.ai_ready.resolver import NameResolver
            from config import settings
            from core.image_localizer import ImageLocalizer

            main_cols = await _load_columns(session, main_table)
            detail_cols_list = [await _load_columns(session, t) for t in detail_tables]

            # 映射以 **sync_field_mapping 表为准**（可在「设置 → 外链同步 → 字段映射」
            # 页里动态维护，改完不用改代码）；表里没有该 (config, 单据类型) 的记录时，
            # 回退到 ql361_mapping.py 里的硬编码映射。这里只查一次、覆盖本批全部记录。
            from adapters.mapping.ql361_mapping import load_db_mappings
            # 映射模型 v2：只读 mapping_status='PUBLISHED'，scope 区分表头/明细；
            # transform_config 与 value_map_code 由加载器编译进「转换表达式」第三元，
            # 本函数的返回结构与改造前一致（三元组），这里无需额外处理。
            # tenant_id 只用于值字典 `sync_value_mapping` 的取值口径（平台通用 0 优先）。
            db_map = load_db_mappings(bill_type, source_name, mapping_profile,
                                      tenant_id=tenant_id)
            if db_map:
                logger.info("单据 {} 使用**数据表里**的字段映射（表头 {} 条 / 明细 {} 条）",
                            bill_type, len(db_map.get("header") or []), len(db_map.get("detail") or []))
            else:
                # 用 warning 而不是 debug：一条 debug 在默认级别下看不见，
                # 会让"映射没生效"这种问题完全静默（本次排查就卡在这）
                logger.warning("单据 {} 表里无映射（sync_field_mapping 里 config_id=0 的记录），回退代码默认", bill_type)
            # 名称→ID 解析必须限定在目标租户内，否则会把别租户的客户/仓库挂到本租户单据上
            resolver = NameResolver(session, tenant_id=tenant_id)
            # 外链图片搬进本地图片空间（源站关停后图片不能裂）
            localizer = ImageLocalizer(
                session,
                tenant_id=tenant_id,
                base_path=settings.STORAGE_LOCAL_BASE_PATH,
                enabled=settings.LOCALIZE_IMAGES,
                timeout=settings.IMAGE_DOWNLOAD_TIMEOUT,
                max_bytes=settings.IMAGE_MAX_BYTES,
            )
            synced_product_images: set = set()

            for group_key, group_records in groups.items():
                # 分组键现在是 billid（见上面 groups 的构造），详情也按同一键索引
                detail_info = detail_map.get(group_key) or {}
                billcode = str(group_records[0].get("billcode") or group_key)
                head_extra: Dict[str, Any] = detail_info.get("header") or {}
                detail_rows: List[Dict[str, Any]] = detail_info.get("body") or []

                # 详情 header（435 字段）**补全**列表行（97 字段）——列表行优先。
                # 为什么不让 header 优先：两边的同名字段**语义未必相同**
                # （实测 `paytype` 在列表行是名称 '其他'、在 header 是编码 0；
                #   header 优先会把付款方式写成 "0"）。header 只用来补列表行没有的
                # 300+ 个字段（结算方式名/配送方式/审核人/金额细分…）。
                source_record: Dict[str, Any] = {**head_extra, **group_records[0]}

                # ql361 的状态编码（10草稿/11审核中/20已记账）与我们无关，
                # 必须先按**目标表自己的状态机**翻译，否则 4 万条出库单会全写成 20
                translate_status(main_table, source_record)

                # 费用单的「往来单位费用 / 内部费用」是**派生**出来的，源里没有这个字段：
                # ql361 新增页上那两个 radio（`selectedType` 0=往来单位费用 / 1=内部费用）
                # 是按**有没有往来单位**反推的 —— FeeBill.js 的 setReadonly 里
                # `d = !!header.dfullname`，然后 `value==0 ? checked=d : checked=!d`。
                # 我们表里的 `expense_type` 与它同口径（0=往来单位费用 / 1=内部费用）。
                # 不派生的话该列会一直吃建表默认值 0，所有内部费用都被标成往来单位费用。
                if bill_type == "903":
                    has_partner = bool(str(source_record.get("dfullname") or "").strip())
                    source_record["expense_type"] = 0 if has_partner else 1

                # 应收/应付的「减少单」（804 应收减少 / 806 应付减少）在 ql361 里金额是**正数**
                # （实测 804 的 totalmoney 全为正），但我们只有一张余额表、没有方向列 ⇒
                # 按管家婆口径用**负金额**表示减少方向（调增记正、调减记负）。
                if bill_type in _NEGATIVE_AMOUNT_BILL_TYPES:
                    for f in _AMOUNT_SOURCE_FIELDS:
                        if isinstance(source_record.get(f), (int, float)):
                            source_record[f] = -source_record[f]
                        # 明细必须同步取负 —— 只翻主表会让「单据头 vs 明细合计」对不上
                        # （实测 804：头 -133 / 明细 +133，差额 -266 被对账拦下）
                        for d in detail_rows:
                            if isinstance(d.get(f), (int, float)):
                                d[f] = -d[f]

                # 数据表映射是**增量覆盖**，不是整份替换：
                # 先跑代码里的完整默认映射，再用 DB 映射覆盖同名目标列。
                # 否则只补几条 DB 映射就会把默认映射里的其它字段整段丢掉。
                default_mapped = map_ql361_to_ai_ready(bill_type, source_record)
                if db_map and db_map.get("header"):
                    db_mapped = map_with_db_rules(source_record, db_map["header"], main_table)
                    mapped = {
                        "table": main_table,
                        "data": {
                            **(default_mapped or {}).get("data", {}),
                            **db_mapped.get("data", {}),
                        },
                    }
                else:
                    mapped = default_mapped
                if not mapped:
                    continue

                # 未进业务列的源字段 → ext_info（JSON），保证「源有什么我们留什么」
                _attach_ext_info(
                    mapped["data"], source_record, detail_rows, bill_type, source_name,
                    main_cols, detail_cols_list[0] if detail_cols_list else {},
                )

                # 金额对账：只**记录**差异，绝不改写 —— 见 _reconcile_amounts 的说明
                issue = _reconcile_amounts(source_record, detail_rows)
                if issue:
                    amount_diffs.append(f"{billcode}: {issue}")

                try:
                    # ⚠️ 每条单据一个 SAVEPOINT：PG 里一条语句报错会把**整个事务**打成
                    #    aborted 状态，后续所有语句一律报 InFailedSQLTransactionError ——
                    #    没有保存点时，一条脏数据能让整批单据全灭（2026-09-27 实测：
                    #    一条 id 为 null 就导致后续 60 条全部「当前事务已终止」）。
                    async with session.begin_nested():
                        main_id = await self._upsert_main(
                            session, main_table, main_cols, mapped["data"],
                            tenant_id=tenant_id, resolver=resolver,
                        )
                        if main_id is None:
                            raise RuntimeError(f"无有效字段可写入 {main_table}")

                        # 红冲关联：ql361 的红冲单与原单**共用单据号**，靠 source_id 才各占一行；
                        # 但"两张同号单"本身不说明关系 —— 这里把「谁冲销了谁」补上。
                        await self._link_reversal(
                            session, main_table, main_cols, mapped["data"], tenant_id, main_id,
                        )

                        # 明细表：同租户同单号先删后插（幂等重写）
                        for detail_table, detail_cols in zip(detail_tables, detail_cols_list):
                            await self._write_details(
                                session, detail_table, detail_cols, bill_type, billcode,
                                detail_rows, main_table, main_id,
                                tenant_id, resolver, localizer, synced_product_images,
                                (db_map or {}).get("detail"),
                            )
                    success += 1
                except Exception as e:
                    failed += 1
                    error_messages.append(f"{billcode}: {_brief_error(e)}")

            await session.commit()
            await localizer.close()

            # ── 807/808/809 中的「账户互转」改挂到提存转账（2026-10-20）──
            # 源系统把账户之间的资金互转记成预收/预付单（表头金额 0、明细一正一负），
            # 这类单没有往来单位，落在预收/预付表既污染列表、又让凭证没有对方科目。
            # 必须在业务表提交**之后**做：此时预收/预付主表与明细都已可见，识别才可靠。
            # 幂等 + 逐单 SAVEPOINT（见方法内说明），失败只影响当前单、不拖垮整批。
            if bill_type in ("807", "808", "809"):
                try:
                    moved, skipped = await self._reclassify_account_transfers(
                        session, tenant_id, bill_type,
                    )
                    await session.commit()
                    if moved:
                        logger.info(
                            "账户互转识别 [{}]: 转出 {} 张（其中 {} 张已存在提存单、仅隐藏预收/预付单）",
                            bill_type, moved, skipped,
                        )
                except Exception as e:  # noqa: BLE001 - 后处理失败不能影响已提交的业务数据
                    await session.rollback()
                    logger.warning("账户互转识别失败 [{}]: {}", bill_type, _brief_error(e))

        if amount_diffs:
            logger.warning(
                "金额对账差异 [{}]: {} 单（明细合计与单据头不一致；"
                "**已按源系统值落库**，差异清单见同步历史）",
                bill_type, len(amount_diffs),
            )
            error_messages.extend(f"[金额对账] {d}" for d in amount_diffs[:20])

        st = localizer.stats
        if st["downloaded"] or st["failed"] or st["skipped"]:
            logger.info(
                "图片本地化 [{}]: 新下载 {} 张 / 复用 {} 张 / 失败 {} 张 / 跳过 {} 张",
                bill_type, st["downloaded"], st["reused"], st["failed"], st["skipped"],
            )

        # 「映射了但目标表没有这一列」的汇总告警 —— 这类问题原先完全静默，
        # 表现是「同步日志成功、页面某列永远为空」（详见 _filter_by_columns 的注释）。
        dropped = sorted(
            ((t, c, n - dropped_before.get((t, c), 0))
             for (t, c), n in _DROPPED_COLUMNS.items()
             if n > dropped_before.get((t, c), 0)),
            key=lambda x: -x[2],
        )
        if dropped and bill_type not in _DROPPED_WARNED:
            _DROPPED_WARNED.add(bill_type)
            logger.warning(
                "单据 {} 有 {} 处映射的**目标列在目标表里不存在**（有值却被裁掉、不会落库）: {}"
                " —— 多为映射写错列名或目标表缺列，可用 tools/seed-sync-field-mappings.py --dry 复核"
                "（同一单据类型只告警一次，后续不再刷屏）",
                bill_type, len(dropped),
                "; ".join(f"{t}.{c}×{n}" for t, c, n in dropped[:12]),
            )

        if failed:
            logger.warning("业务表导入完成 [{}]: {} 成功, {} 失败", bill_type, success, failed)
        else:
            logger.debug("业务表导入完成 [{}]: {} 条", bill_type, success)

        # 订单 ↔ 出入库的关联回填（2026-10-19）。
        # 源端 601/501 只给 order_no（甚至只给源单号），不给本地自增 id；不补这一步，
        # order_id/order_item_id 永远是 0 关联，履约回写/部分发货/取消回退全部失效。
        # 601 在 MASTER_ORDER 里排在 604 之前，第一轮可能找不到订单 —— 下一轮会再补，
        # 因为这里更新的是**所有仍为 NULL 的行**，不只本次新写的行。
        if bill_type in ("601", "501"):
            try:
                await self._link_order_refs(session, bill_type, tenant_id)
                await session.commit()
            except Exception as e:  # noqa: BLE001
                await session.rollback()
                logger.warning("订单关联回填失败 [{}]: {}", bill_type, _brief_error(e))

        return success, failed, error_messages

    async def _link_order_refs(self, session: AsyncSession, bill_type: str, tenant_id: int) -> None:
        """把已同步的出库/入库单按单号补上 order_id，再按商品+行号补 order_item_id。"""
        if bill_type == "601":
            header_sql = (
                "UPDATE erp_sale_outbound o SET order_id = so.id "
                "FROM erp_sale_order so "
                "WHERE o.tenant_id = :tid AND so.tenant_id = :tid "
                "  AND o.deleted = 0 AND so.deleted = 0 "
                "  AND o.order_id IS NULL AND o.order_no IS NOT NULL AND o.order_no = so.order_no"
            )
            # ⚠️ 不能在 FROM 的 JOIN ON 里引用 UPDATE 目标别名（oi）——
            #    PostgreSQL 会报 "对于表 oi 的 FROM 子句项的引用无效"。
            #    商品/行号的匹配条件必须放到 WHERE（那里才允许引用目标表）。
            item_sql = (
                "UPDATE erp_sale_outbound_item oi SET order_item_id = soi.id "
                "FROM erp_sale_outbound o "
                "JOIN erp_sale_order so ON so.tenant_id = o.tenant_id "
                "  AND so.order_no = o.order_no AND so.deleted = 0 "
                "JOIN erp_sale_order_item soi ON soi.order_id = so.id "
                "WHERE oi.tenant_id = :tid AND oi.deleted = 0 AND oi.order_item_id IS NULL "
                "  AND oi.outbound_id = o.id AND o.deleted = 0 "
                "  AND soi.product_id = oi.product_id AND soi.line_no = oi.line_no"
            )
        else:  # 501
            header_sql = (
                "UPDATE erp_purchase_inbound p SET order_id = po.id "
                "FROM erp_purchase_order po "
                "WHERE p.tenant_id = :tid AND po.tenant_id = :tid "
                "  AND p.deleted = 0 AND po.deleted = 0 "
                "  AND p.order_id IS NULL AND p.order_no IS NOT NULL AND p.order_no = po.order_no"
            )
            # 同 601：目标别名 pi 不能出现在 FROM 的 JOIN ON 里，匹配条件移到 WHERE。
            item_sql = (
                "UPDATE erp_purchase_inbound_item pi SET order_item_id = poi.id "
                "FROM erp_purchase_inbound p "
                "JOIN erp_purchase_order po ON po.tenant_id = p.tenant_id "
                "  AND po.order_no = p.order_no AND po.deleted = 0 "
                "JOIN erp_purchase_order_item poi ON poi.order_id = po.id "
                "WHERE pi.tenant_id = :tid AND pi.deleted = 0 AND pi.order_item_id IS NULL "
                "  AND pi.inbound_id = p.id AND p.deleted = 0 "
                "  AND poi.product_id = pi.product_id AND poi.line_no = pi.line_no"
            )
        h = await session.execute(text(header_sql), {"tid": tenant_id})
        i = await session.execute(text(item_sql), {"tid": tenant_id})
        if (h.rowcount or 0) + (i.rowcount or 0) > 0:
            logger.info("订单关联回填 [{}]: 表头 {} 行, 明细 {} 行", bill_type, h.rowcount, i.rowcount)

    async def _reclassify_account_transfers(
        self,
        session: AsyncSession,
        tenant_id: int,
        bill_type: str,
    ) -> Tuple[int, int]:
        """
        把源系统记成「预收/预付」的**账户互转**单改挂到 `erp_cash_transfer`。

        <p>ql361 把账户之间的资金移动（如「微信 → 现金」）记成 807/809 预收款单
        或 808 预付款单：<b>表头金额为 0</b>，明细 body 一正一负
        （示例：+5.00 微信账户 / -5.00 现金账户，`account_no` 是科目编码、
        `account_name` 是账户名），净额为 0。这类单没有往来单位，既不是预收也不是预付，
        继续留在预收/预付表会污染列表，凭证也找不到转出/转入科目。</p>

        <p>识别条件（三者同时成立）：</p>
        <ol>
          <li>表头 `pre_receipt_amount` / `pre_payment_amount` = 0；</li>
          <li>明细同时存在 `amount > 0` 与 `amount < 0` 的行；</li>
          <li>明细净额约为 0（容差 {@link AMOUNT_TOLERANCE}，即 1 分）。</li>
        </ol>

        <p><b>落库口径</b>：负数行 = 转出方（account_name/account_no →
        from_account_name/from_subject_code，金额绝对值合计 → from_amount），
        每个正数行 = 一条转入明细（→ erp_cash_transfer_item）。fee 固定 0
        （源 807/808/809 没有手续费字段），to_amount = 正数合计，total_amount = to_amount。</p>

        <p><b>幂等</b>：以 doc_no 判重（与 `uk_cash_transfer_docno` 唯一索引同口径），
        已存在则**只**把原预收/预付单 `deleted` 置 1，不再插提存单；重复执行不会多插。
        原明细行保留，便于追溯。</p>

        <p><b>隔离</b>：每张单一个 SAVEPOINT，单张失败只回滚该单，不影响整批；
        调用方在业务表已提交之后执行，失败也不影响已提交的数据。</p>

        Returns:
            `(成功转出的单据数, 因提存单已存在而跳过创建的个数)`
        """
        spec = {
            "807": ("erp_pre_receipt", "erp_pre_receipt_item", "pre_receipt_id",
                    "pre_receipt_no", "receipt_date", "pre_receipt_amount"),
            "809": ("erp_pre_receipt", "erp_pre_receipt_item", "pre_receipt_id",
                    "pre_receipt_no", "receipt_date", "pre_receipt_amount"),
            "808": ("erp_pre_payment", "erp_pre_payment_item", "pre_payment_id",
                    "pre_payment_no", "payment_date", "pre_payment_amount"),
        }.get(bill_type)
        if spec is None:
            return 0, 0

        head_table, item_table, fk_col, no_col, date_col, amount_col = spec

        # 候选：表头金额为 0 + 明细有正有负 + 净额约 0。
        # 用 EXISTS 而非 JOIN，避免同一张单的明细行让表头重复出现。
        candidates = (await session.execute(
            text(f"""
                SELECT h.id, h.{no_col} AS doc_no, h.{date_col} AS doc_date,
                       h.summary, h.source_id
                  FROM {head_table} h
                 WHERE h.tenant_id = :tid
                   AND COALESCE(h.deleted, 0) = 0
                   AND COALESCE(h.{amount_col}, 0) = 0
                   AND EXISTS (SELECT 1 FROM {item_table} p
                                WHERE p.{fk_col} = h.id AND p.tenant_id = h.tenant_id
                                  AND COALESCE(p.deleted, 0) = 0 AND p.amount > 0)
                   AND EXISTS (SELECT 1 FROM {item_table} n
                                WHERE n.{fk_col} = h.id AND n.tenant_id = h.tenant_id
                                  AND COALESCE(n.deleted, 0) = 0 AND n.amount < 0)
                   AND ABS((SELECT COALESCE(SUM(i.amount), 0) FROM {item_table} i
                             WHERE i.{fk_col} = h.id AND i.tenant_id = h.tenant_id
                               AND COALESCE(i.deleted, 0) = 0)) < :tol
                   AND h.{no_col} IS NOT NULL AND h.{no_col} <> ''
                 ORDER BY h.id
            """),
            {"tid": tenant_id, "tol": AMOUNT_TOLERANCE},
        )).fetchall()

        moved = 0
        skipped = 0
        for head in candidates:
            head_id = int(head.id)
            # 与目标列 VARCHAR(100) 对齐：判重与写入必须用同一个值，否则超长单号永远判不重
            doc_no = str(head.doc_no)[:100]
            created = False
            try:
                # 逐单 SAVEPOINT：一张单的数据异常不会把整批打成失败
                async with session.begin_nested():
                    rows = (await session.execute(
                        text(f"""
                            SELECT account_no, account_name, amount
                              FROM {item_table}
                             WHERE {fk_col} = :hid AND tenant_id = :tid
                               AND COALESCE(deleted, 0) = 0
                             ORDER BY line_no NULLS LAST, id
                        """),
                        {"hid": head_id, "tid": tenant_id},
                    )).fetchall()

                    neg = [r for r in rows if r.amount is not None and float(r.amount) < 0]
                    pos = [r for r in rows if r.amount is not None and float(r.amount) > 0]
                    if not neg or not pos:
                        continue

                    from_amount = sum(abs(float(r.amount)) for r in neg)
                    to_amount = sum(float(r.amount) for r in pos)
                    # 再校一次净额（聚合查询已过滤，这里是防浮点/脏数据的第二道闸）
                    if abs(to_amount - from_amount) > AMOUNT_TOLERANCE:
                        logger.debug(
                            "账户互转跳过 [{} {}]: 正负金额不等（转入 {:.2f} / 转出 {:.2f}）",
                            bill_type, doc_no, to_amount, from_amount,
                        )
                        continue

                    # 幂等判据与 erp_cash_transfer 上的唯一索引 uk_cash_transfer_docno 同口径
                    exists = (await session.execute(
                        text("SELECT 1 FROM erp_cash_transfer WHERE doc_no = :no LIMIT 1"),
                        {"no": doc_no},
                    )).first() is not None

                    if not exists:
                        transfer_id = next_id()
                        # 负数行是转出方；多行负数时取第一行的账户，金额取绝对值合计
                        out_row = neg[0]
                        await session.execute(
                            text("""
                                INSERT INTO erp_cash_transfer
                                    (id, tenant_id, doc_no, doc_date,
                                     from_account_name, from_subject_code,
                                     from_amount, fee, to_amount, total_amount,
                                     status, summary, source_id, deleted)
                                VALUES
                                    (:id, :tid, :doc_no, :doc_date,
                                     :from_name, :from_code,
                                     :from_amount, 0, :to_amount, :to_amount,
                                     1, :summary, :source_id, 0)
                            """),
                            {
                                "id": transfer_id,
                                "tid": tenant_id,
                                "doc_no": doc_no,
                                "doc_date": head.doc_date,
                                "from_name": (str(out_row.account_name)[:200]
                                              if out_row.account_name else None),
                                "from_code": (str(out_row.account_no)[:50]
                                              if out_row.account_no else None),
                                "from_amount": from_amount,
                                "to_amount": to_amount,
                                "summary": (str(head.summary)[:500]
                                            if head.summary else None),
                                "source_id": head.source_id,
                            },
                        )
                        for line_no, row in enumerate(pos, start=1):
                            await session.execute(
                                text("""
                                    INSERT INTO erp_cash_transfer_item
                                        (id, tenant_id, transfer_id, line_no,
                                         to_account_no, to_account_name, amount, deleted)
                                    VALUES
                                        (:id, :tid, :transfer_id, :line_no,
                                         :to_no, :to_name, :amount, 0)
                                """),
                                {
                                    "id": next_id(),
                                    "tid": tenant_id,
                                    "transfer_id": transfer_id,
                                    "line_no": line_no,
                                    "to_no": (str(row.account_no)[:100]
                                              if row.account_no else None),
                                    "to_name": (str(row.account_name)[:200]
                                                if row.account_name else None),
                                    "amount": float(row.amount),
                                },
                            )
                        created = True

                    # 原预收/预付单软删除（明细保留）：不再出现在预收/预付列表；
                    # 已存在提存单时也执行，保证「上轮插了提存、但没来得及隐藏」能自愈。
                    await session.execute(
                        text(f"""
                            UPDATE {head_table}
                               SET deleted = 1, update_time = NOW()
                             WHERE id = :hid AND tenant_id = :tid
                        """),
                        {"hid": head_id, "tid": tenant_id},
                    )

                moved += 1
                if not created:
                    skipped += 1
            except Exception as e:  # noqa: BLE001 - 单张失败不影响整批
                logger.warning(
                    "账户互转转出失败 [{} {}]: {}", bill_type, doc_no, _brief_error(e),
                )

        return moved, skipped

    async def _upsert_main(
        self,
        session: AsyncSession,
        table: str,
        existing_cols: Dict[str, str],
        data: Dict[str, Any],
        *,
        tenant_id: int,
        resolver: Any,
    ) -> Optional[int]:
        """写入主表并回传主键 id（无有效列时返回 None）"""
        from adapters.mapping.ql361_mapping import BILL_TYPE_TABLE_MAPPING  # noqa: F401

        # ⚠️ **先补默认值、再做列裁剪与类型转换**。
        #    反过来的话，默认值是在类型转换之后塞进去的 —— 它们**绕过转换**直接进 SQL：
        #    `settlement_status: 0` 落到 varchar 列就变成 "expected str, got int"，
        #    整条单据写入失败（2026-09-28 实测：加了默认值后 601/602/603/605 从成功变失败）。
        data = _fill_defaults(data, existing_cols, tenant_id=tenant_id)
        default_create_by = await _resolve_default_create_by(session, tenant_id)
        filtered = _filter_by_columns(data, existing_cols, tenant_id=tenant_id, table=table,
                                      default_create_by=default_create_by)

        from adapters.targets.ai_ready.resolver import resolve_record_fks
        filtered = await resolve_record_fks(filtered, resolver, set(existing_cols.keys()))
        # FK 解析也是**在类型转换之后**写回的，同样会绕过转换 —— 而且这里踩得更狠：
        # `finance_receivable.customer_id` 这一列竟是 **varchar**（不是 bigint），
        # 把雪花 ID（int）写进去直接 `expected str, got int`，整单失败。
        # 所以凡是"转换后再赋值"的步骤，都要再归一一次。
        filtered = _filter_by_columns(filtered, existing_cols, tenant_id=tenant_id, table=table,
                                      default_create_by=default_create_by)
        filtered = _fill_primary_key(filtered, existing_cols)

        if not filtered:
            return None

        unique_cols = MAIN_UNIQUE_KEYS.get(table)
        existing_id: Optional[int] = None
        # 既有行的「来源标记」快照。
        # 同步写入时会往 ext_info 里打 {"_source":{system,billType,label}}（见 _attach_ext_info），
        # 这是**目前唯一**能区分"这行是同步建的"与"这行是本系统自己录的"的东西。
        # 取不到（目标表没有 ext_info 列，或行上没这个标记）⇒ None = 不知道来源。
        existing_source: Optional[str] = None
        key_cols: list = []
        # 本次是靠"业务号 + 次级键为空"回退匹配到历史行的。这类行只写了业务号
        # （source_id 还是 NULL，改造前同步的数据），UPDATE 时必须把次级键补回去，
        # 否则下一次同步仍然匹配不上、又一次退化成 INSERT。
        legacy_key_missing = False

        # 幂等键 = (tenant_id, 业务单号, source_id)：先查后写，不依赖目标表上是否建了唯一索引
        # （直接 ON CONFLICT 会因缺少对应唯一约束而整条失败，本仓业务表的唯一索引并不统一）。
        #
        # ⚠️ **第二个键 `source_id`（源侧 billid）不能省**：ql361 的红冲单与原单
        # **共用单据号**，只按单据号匹配会让后写的覆盖先写的 —— 实测 602 的
        # XSTHD-20230130-001 原单 +12 被红冲单 -12 顶掉后，业务表仍以 +12 的样子留着，
        # 一笔已冲销的退货照旧计入金额。带上 billid 后两张单各占一行，重跑仍幂等。
        #
        # 向后兼容：目标表若还没有 `source_id` 列（迁移未跑），`key_cols` 自然只剩业务号一列，
        # 行为退回改造前 —— 不会因为少一列就写不进去。
        if unique_cols:
            key_cols = [c for c in unique_cols if c in filtered]
            # 业务号列（键的第一列）必须有值，否则不匹配 → 直接 INSERT
            if key_cols and filtered.get(key_cols[0]):
                conds: list = []
                uk_params: Dict[str, Any] = {"tid": tenant_id}
                for i, c in enumerate(key_cols):
                    v = filtered.get(c)
                    if v is None:
                        # source_id 可能为空（源侧没给 billid）⇒ 按 IS NULL 匹配，
                        # 与 PostgreSQL 唯一索引「不把 NULL 当重复」的语义保持一致。
                        conds.append(f"{c} IS NULL")
                    else:
                        conds.append(f"{c} = :uk{i}")
                        uk_params[f"uk{i}"] = v
                has_ext = "ext_info" in existing_cols
                row = await session.execute(
                    text(f"SELECT {'id, ext_info' if has_ext else 'id'} FROM {table} "
                         f"WHERE {' AND '.join(conds)} AND tenant_id = :tid LIMIT 1"),
                    uk_params,
                )
                found = row.first()
                if found is not None:
                    existing_id = int(found[0])
                    if has_ext and found[1]:
                        existing_source = str(found[1])
                elif len(key_cols) > 1 and all(filtered.get(c) is not None for c in key_cols):
                    # 兼容「历史行只写了业务号」：精确匹配（业务号 + source_id）落空，
                    # 但同租户同业务号下有一行 source_id 为空 —— 它就是这张单的老行。
                    # 不兼容的表现（2026-10-19 日志）：903 费用单 / 901 提现转款单
                    # INSERT 撞上 uk_*_docno 唯一约束 ⇒ 业务表导入失败；而汇总只按
                    # 「拉取条数」记成功，用户在同步历史里看不到这条丢单。
                    secondary_null = " AND ".join(f"{c} IS NULL" for c in key_cols[1:])
                    row = await session.execute(
                        text(f"SELECT {'id, ext_info' if has_ext else 'id'} FROM {table} "
                             f"WHERE {key_cols[0]} = :uk0 AND {secondary_null} "
                             f"AND tenant_id = :tid LIMIT 1"),
                        {"uk0": filtered.get(key_cols[0]), "tid": tenant_id},
                    )
                    found = row.first()
                    if found is not None:
                        existing_id = int(found[0])
                        legacy_key_missing = True
                        if has_ext and found[1]:
                            existing_source = str(found[1])

        cols = list(filtered.keys())
        param_dict = {f"c{i}": filtered[c] for i, c in enumerate(cols)}

        if existing_id is not None:
            # ⚠️ **SET 必须排除主键 `id`**：`cols` 里带着 `_fill_primary_key` 生成的新雪花 id
            #    （那是给 INSERT 用的），若一并 UPDATE，就会**把已有行的主键改掉**，
            #    而本方法返回的仍是改之前的 `existing_id` ⇒ 主表 id 变了、明细却记着旧 id，
            #    外键永久对不上（2026-09-28 实测：明细 order_id 全悬空、每次重跑 id 都变）。
            # 键列本身也排除（它们正是"匹配上的依据"，改了会把行挪到别的键下）。
            key_set = set(key_cols)
            if legacy_key_missing:
                # 历史行缺的次级键（source_id）正是本次要补的值，必须允许写回；
                # 业务号（第一键）仍排除，避免把行挪到别的单号下。
                key_set -= set(key_cols[1:])
            update_set = ", ".join(
                f"{c} = :c{i}" for i, c in enumerate(cols)
                if c not in key_set and c != "id"
            )
            if update_set:
                await session.execute(
                    text(f"UPDATE {table} SET {update_set} WHERE id = :__id"),
                    {**param_dict, "__id": existing_id},
                )
            logger.debug("[upsert-main] UPDATE {} {} -> id={}",
                         table, filtered.get(key_cols[0]) if key_cols else None, existing_id)
            if key_cols:
                _warn_if_overwriting_local_row(table, key_cols[0], filtered.get(key_cols[0]),
                                               existing_id, existing_source, has_ext=has_ext)
            return existing_id

        placeholders = [f":c{i}" for i in range(len(cols))]
        result = await session.execute(
            text(f"INSERT INTO {table} ({', '.join(cols)}) VALUES ({', '.join(placeholders)}) RETURNING id"),
            param_dict,
        )
        new_id = result.scalar_one_or_none()
        # ⚠️ 这里原先写的是 `filtered.get(unique_key)` —— 而本方法里根本没有 `unique_key`
        #    这个变量（键列叫 `key_cols`）⇒ 每次 INSERT 都抛
        #    `NameError: name 'unique_key' is not defined`。
        #    更要命的是它发生在 **INSERT 之后**：行已经插进去了、异常却把整行判成失败，
        #    调用方按失败回滚 ⇒ **所有单据一行都入库不了**；而流水线的汇总统计数的是
        #    "拉取到的条数"，于是台账显示「601 销售出库单 114239 条成功」，
        #    实际 erp_sale_outbound 是 0 行（2026-10-16 用户实报「同步了十几万条却看不到」）。
        logger.debug("[upsert-main] INSERT {} {} -> id={}",
                     table, filtered.get(key_cols[0]) if key_cols else None, new_id)
        return int(new_id) if new_id is not None else 0

    @staticmethod
    async def _link_reversal(
        session: AsyncSession,
        table: str,
        cols: Dict[str, str],
        data: Dict[str, Any],
        tenant_id: int,
        main_id: int,
    ) -> None:
        """
        建立红冲单与原单的**双向关联**（对齐 SAP 的 `BKPF-STBLG`/`STJAH` 互链、
        ERPNext 的「追加写、绝不覆盖原记录」）。

        ql361 的红冲单与原单**共用单据号**（实测 602 的 `XSTHD-20230130-001`：
        原单 `ifred=1` 金额 +12，红冲单 `ifred=2` 金额 -12）。幂等键带上 `source_id`
        之后两张单各占一行 —— 但"两张同号单"本身不说明它们的关系：报表看到一正一负
        会当成**两笔独立业务**，而不是「一笔已被冲销」。这一步把关系补上：

        * 自己是红冲单（`source_red=2`）⇒ 把同号的**原单**标记为已冲销；
        * 自己是原单（`source_red=1`）⇒ 若同号**已有**红冲单，把**自己**标记为已冲销。

        两条都写、且都幂等，是为了**不依赖到达顺序** —— ql361 按单据日期分页，
        同一天里原单与红冲单谁先落库并不确定。

        表里没有这几列（迁移未跑）时直接返回，不报错也不阻断该单的写入。
        """
        need = {"source_id", "source_red", "is_reversed", "reversed_by_id"}
        if not need <= set(cols):
            return
        key_cols = MAIN_UNIQUE_KEYS.get(table) or ()
        no_col = key_cols[0] if key_cols else None
        if not no_col or no_col not in data:
            return
        sid = data.get("source_id")
        red = data.get("source_red")
        bill_no = data.get(no_col)
        if sid is None or red is None or not bill_no:
            return
        params = {"tid": tenant_id, "no": bill_no, "sid": sid, "mid": main_id}
        if int(red) == 2:
            # 我是红冲单 ⇒ 冲销同号的原单
            await session.execute(
                text(f"""
                    UPDATE {table} SET is_reversed = 1, reversed_by_id = :mid
                     WHERE tenant_id = :tid AND {no_col} = :no
                       AND source_id IS DISTINCT FROM :sid
                       AND COALESCE(source_red, 0) = 1
                """),
                params,
            )
        elif int(red) == 1:
            # 我是原单 ⇒ 同号若已有红冲单，把自己标记为已冲销
            # （覆盖"红冲单先落库、原单后到"的顺序）
            await session.execute(
                text(f"""
                    UPDATE {table} SET is_reversed = 1, reversed_by_id = (
                              SELECT r.id FROM {table} r
                               WHERE r.tenant_id = :tid AND r.{no_col} = :no
                                 AND COALESCE(r.source_red, 0) = 2
                               ORDER BY r.id DESC LIMIT 1)
                     WHERE tenant_id = :tid AND {no_col} = :no
                       AND source_id IS NOT DISTINCT FROM :sid
                       AND COALESCE(source_red, 0) = 1
                       AND EXISTS (SELECT 1 FROM {table} r2
                                    WHERE r2.tenant_id = :tid AND r2.{no_col} = :no
                                      AND COALESCE(r2.source_red, 0) = 2)
                """),
                params,
            )

    async def _write_details(
        self,
        session: AsyncSession,
        detail_table: str,
        detail_cols: Dict[str, str],
        bill_type: str,
        billcode: str,
        detail_rows: List[Dict[str, Any]],
        main_table: str,
        main_id: int,
        tenant_id: int,
        resolver: Any,
        localizer: Any = None,
        synced_product_images: Optional[set] = None,
        db_detail_rules: Optional[List[Tuple[str, str, str]]] = None,
    ) -> None:
        """
        写明细表：同租户 + 同单号先删后插。

        ⚠️ `detail_rows` 必须是**详情接口（getfulldata）的 body 行**。
        2026-09-28 之前这里拿的是列表接口返回的**单据头**（同一 billcode 的分组记录），
        后果是：商品/数量/单价全空，而整单金额因字段名巧合被写进 `discount_amount`
        （实测 244.00 落进折扣列）—— 表面上"有总价"，实际明细全错、且与总价对不上。

        **没有明细就什么都不写**：宁可不写，也不要写一批看着有值、实际全错的行。
        """
        from adapters.mapping.ql361_mapping import map_detail_row, map_with_db_rules
        from adapters.targets.ai_ready.resolver import resolve_record_fks

        if not detail_rows:
            logger.debug("单据 {} 无明细行，跳过明细表 {}", billcode, detail_table)
            return

        # 幂等删除：**优先用指向主表的外键**（order_id / outbound_id …）——
        # 它一定存在且唯一；单号列则不一定有（实测 `erp_sale_order_item` 只有 order_id、
        # 没有 order_no），找不到就只能"不删"，重跑会让明细分身（2026-09-28 实测 198 → 396）。
        fk_col = _pick_main_fk_col(detail_cols, main_table)
        bill_no_col = _pick_bill_no_col(detail_cols, main_table)

        if fk_col and main_id:
            await session.execute(
                text(f"DELETE FROM {detail_table} WHERE tenant_id = :tid AND {fk_col} = :mid"),
                {"tid": tenant_id, "mid": main_id},
            )
        elif bill_no_col and billcode:
            await session.execute(
                text(f"DELETE FROM {detail_table} WHERE tenant_id = :tid AND {bill_no_col} = :no"),
                {"tid": tenant_id, "no": billcode},
            )
        else:
            logger.warning(
                "明细表 {} 既无主表外键也无单号列，无法幂等删除，重跑会产生重复明细",
                detail_table,
            )

        default_create_by = await _resolve_default_create_by(session, tenant_id)
        for idx, raw in enumerate(detail_rows, start=1):
            # 明细同样：代码默认映射打底，DB 映射按目标列覆盖。
            # 这样把个别列从 HEADER 迁到 DETAIL 时，不会丢掉默认映射里的其它明细字段。
            data = map_detail_row(bill_type, raw)
            if db_detail_rules:
                data.update(map_with_db_rules(raw, db_detail_rules, detail_table)["data"])

            # 多单位：把「单据选择单位」的数量/单位/单价落到主字段（基础单位进 small_*）
            data = normalize_document_unit(raw, data, detail_table, detail_cols)

            # 同 _upsert_main：默认值要先补、再统一做类型转换；FK 解析后再归一一次
            data = _fill_defaults(data, detail_cols, tenant_id=tenant_id)
            filtered = _filter_by_columns(data, detail_cols, tenant_id=tenant_id, table=detail_table,
                                          default_create_by=default_create_by)
            filtered = await resolve_record_fks(filtered, resolver, set(detail_cols.keys()))
            filtered = _filter_by_columns(filtered, detail_cols, tenant_id=tenant_id, table=detail_table,
                                          default_create_by=default_create_by)
            filtered = _fill_primary_key(filtered, detail_cols)

            if bill_no_col and billcode and bill_no_col not in filtered:
                filtered[bill_no_col] = billcode
            if fk_col and main_id:
                filtered[fk_col] = main_id
            if "row_no" in detail_cols and "row_no" not in filtered:
                filtered["row_no"] = idx
            if "line_no" in detail_cols and "line_no" not in filtered:
                filtered["line_no"] = idx

            # 图片本地化：外链（ql361 的 img1.ql361.com）换成系统内部地址，
            # 并把商品主档的图片也指过来（幂等，同一商品只更新一次）
            await _localize_image_columns(
                session, filtered, localizer, tenant_id, synced_product_images,
            )

            if not filtered:
                continue

            cols = list(filtered.keys())
            placeholders = [f":c{i}" for i in range(len(cols))]
            param_dict = {f"c{i}": filtered[c] for i, c in enumerate(cols)}
            try:
                # 每条明细一个 SAVEPOINT：明细某列超长/类型不符不该连带其它明细一起回滚
                async with session.begin_nested():
                    await session.execute(
                        text(f"INSERT INTO {detail_table} ({', '.join(cols)}) VALUES ({', '.join(placeholders)})"),
                        param_dict,
                    )
            except Exception as e:
                logger.warning("明细写入失败 [{}.{} 行{}]: {}", detail_table, billcode, idx, _brief_error(e))

    async def close(self) -> None:
        """关闭数据库连接"""
        await self._engine.dispose()
        logger.info("数据库连接已关闭")

    # ── 辅助方法 ──

    async def get_detail_skip_ids(
        self,
        *,
        tenant_id: int,
        source_name: str,
        bill_type: str,
        records: List[Dict[str, Any]],
    ) -> Set[str]:
        """
        返回可以跳过详情请求的 source_id：
        · 该单是**终态**（已记账/完成/取消/作废；红冲会改变列表字段 ⇒ 指纹变）
        · 上次详情已成功写入业务表（detail_synced_at 非空）
        · 列表行指纹与上次一致（源端没有改动）
        认不出状态或从未成功拉过详情的，一律不跳过。
        """
        from adapters.mapping.ql361_mapping import is_final_source_status

        candidates: Dict[str, str] = {}
        for record in records:
            sid = self._extract_source_id(record)
            if not sid or not is_final_source_status(record):
                continue
            candidates[sid] = _list_fingerprint(record)
        if not candidates:
            return set()

        async with self._get_session() as session:
            rows = (await session.execute(
                text("""
                    SELECT source_id, list_fingerprint, detail_synced_at
                      FROM sync_records
                     WHERE tenant_id = :tenant_id
                       AND source_name = :source_name
                       AND bill_type = :bill_type
                       AND source_id = ANY(:ids)
                """),
                {
                    "tenant_id": tenant_id,
                    "source_name": source_name,
                    "bill_type": bill_type,
                    "ids": list(candidates.keys()),
                },
            )).mappings().all()
        return {
            str(row["source_id"])
            for row in rows
            if row["detail_synced_at"] is not None
            and row["list_fingerprint"] == candidates.get(str(row["source_id"]))
        }

    async def mark_detail_synced(
        self,
        *,
        tenant_id: int,
        source_name: str,
        bill_type: str,
        source_ids: List[str],
    ) -> None:
        """详情拉取并写业务表成功后，记录“这张单的详情已同步到什么时候”。"""
        if not source_ids:
            return
        async with self._get_session() as session:
            await session.execute(
                text("""
                    UPDATE sync_records
                       SET detail_synced_at = NOW()
                     WHERE tenant_id = :tenant_id
                       AND source_name = :source_name
                       AND bill_type = :bill_type
                       AND source_id = ANY(:ids)
                """),
                {
                    "tenant_id": tenant_id,
                    "source_name": source_name,
                    "bill_type": bill_type,
                    "ids": source_ids,
                },
            )
            await session.commit()

    @staticmethod
    def _extract_source_id(record: Dict[str, Any]) -> Optional[str]:
        """从记录中提取源系统 ID"""
        for key in ("id", "Id", "ID", "billid", "billId", "saleId", "orderId", "receiptId"):
            value = record.get(key)
            if value is not None:
                return str(value)
        return None

    @staticmethod
    def _to_json(data: Any) -> Any:
        """将数据转为 JSON 兼容格式"""
        if isinstance(data, dict):
            return {k: _serialize_value(v) for k, v in data.items()}
        if isinstance(data, (list, tuple)):
            return [_serialize_value(v) for v in data]
        return data


# ==================== 模块级辅助 ====================

def _list_fingerprint(record: Dict[str, Any]) -> str:
    """列表行内容指纹：用于判断完结单在源端有没有变化。"""
    raw = json.dumps(record, sort_keys=True, ensure_ascii=False, default=str)
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def _masked_for_storage(record: Dict[str, Any]) -> Dict[str, Any]:
    """
    产出「写进 sync_records.data」的**掩码副本**（见 core/pii.py 与 SYNC_RECORD_MASK_MODE）。

    <p>为什么在写入前才掩：</p>
    <ul>
      <li>业务映射（`import_to_business_tables` / `_upsert_main`）用的是内存里的原 `record`，
          掩码只作用于入库副本 —— 业务表字段值一个字符都不能变（`mask_payload` 返回新对象，
          <b>不就地修改</b>，所以这里不需要 deepcopy 也不会污染调用方）；</li>
      <li>台账 `sync_records.data` 是全库备份/运维也能看的地方，明文口令等于交出源账号。</li>
    </ul>

    <p><b>失败策略</b>：掩码出任何异常都退回**原数据**并记 warning —— 掩码是合规加固，
    不该让同步整批失败（漏掩的后果由这条告警兜住，且 data 只是台账副本，不是事实源）。</p>
    """
    try:
        mode = getattr(settings, "SYNC_RECORD_MASK_MODE", "secrets")
        masked = mask_payload(record, mode)
        if isinstance(masked, dict):
            return masked
        logger.warning("台账掩码返回了非 dict（{}），退回原数据", type(masked).__name__)
        return record
    except Exception as e:  # noqa: BLE001 - 掩码失败不能挡住落库
        logger.warning("台账掩码失败，已退回原数据（sync_records.data 可能含敏感字段）: {}",
                       redact_text(e))
        return record


# 主表业务唯一键（用于 UPSERT 与回查主键）；键 = 目标表名
# ⚠️ **每张三标都必须在这里登记**：没有唯一键时 `_upsert_main` 无法查重，
#    只能无条件 INSERT —— 重跑一轮就多一批重复单据（幂等性直接失效）。
MAIN_UNIQUE_KEYS: Dict[str, tuple] = {
    "erp_sale_outbound": ("outbound_no", "source_id"),
    "erp_sale_order": ("order_no", "source_id"),
    "erp_purchase_inbound": ("inbound_no", "source_id"),
    "erp_purchase_order": ("order_no", "source_id"),
    "erp_purchase_return": ("return_no", "source_id"),
    "erp_receipt": ("receipt_no", "source_id"),
    "erp_payment": ("payment_no", "source_id"),
    "erp_stock_transfer": ("transfer_no", "source_id"),
    "erp_sale_return": ("return_no", "source_id"),               # 605 销售退货申请单
    "erp_sale_return_doc": ("return_doc_no", "source_id"),       # 602 销售退货单
    "erp_sale_exchange": ("exchange_no", "source_id"),           # 603 销售换货单
    "erp_retail_order": ("retail_no", "source_id"),              # 607 零售单
    "erp_sale_pre_order": ("order_no", "source_id"),             # 612 预订货单
    "erp_stock_damage": ("damage_no", "source_id"),              # 705 报损单
    "erp_stock_overflow": ("overflow_no", "source_id"),          # 706 报溢单
    "erp_stock_cost_adjust": ("adjust_no", "source_id"),         # 707 成本调价单
    "erp_stock_take": ("stock_take_no", "source_id"),            # 709 抽盘
    "erp_stock_out": ("stock_out_no", "source_id"),              # 711 其他出库单
    "wms_borrow_order": ("order_no", "source_id"),               # 715 借出单
    "erp_stock_assemble": ("assemble_no", "source_id"),          # 733 组装单
    "erp_cost_sharing": ("sharing_no", "source_id"),             # 508 采购费用分摊单
    "erp_pre_receipt": ("pre_receipt_no", "source_id"),          # 807/809 预收款单
    "erp_pre_payment": ("pre_payment_no", "source_id"),          # 808 预付款单
    "erp_cash_transfer": ("doc_no", "source_id"),                # 901 提现存现转款单
    "erp_expense_doc": ("doc_no", "source_id"),                  # 903 费用单
    "fin_other_income_doc": ("doc_no", "source_id"),             # 904 其他收入单
    # 往来台账本来就没有独立单据号列，源单号落在 source_no 上；键直接用 source_id。
    "finance_receivable": ("source_id",),                        # 803/804 应收增减
    "finance_payable": ("source_id",),                           # 805/806 应付增减
    "finance_voucher": ("voucher_no", "source_id"),              # 905 会计凭证
}

# 自动维护、不允许同步写入的列
SYSTEM_COLS: set[str] = {
    "id", "deleted", "create_time", "update_time",
    "create_by", "update_by",
    "approval_status", "approval_user_id", "approval_time",
}

# 同步单据的默认归属人（create_by）。
#
# 外链同步是直连数据库写入、没有登录会话：`create_by` 原先被当作系统列丢弃 ⇒ 全部 NULL。
# 而行级数据权限「仅本人」按 `create_by = 当前用户` 过滤，于是同步进来的单据
# 用户在列表里看不到、按外部单号回查也命中不了（AI 操作员报障即由此暴露）。
# 这里统一落到「租户管理员」（可用环境变量 SYNC_DEFAULT_CREATE_BY 显式覆盖）。
_DEFAULT_CREATE_BY_CACHE: Dict[int, Optional[int]] = {}


async def _resolve_default_create_by(session: AsyncSession, tenant_id: int) -> Optional[int]:
    """解析并缓存某租户同步单据的默认归属人；找不到时返回 None 并告警。"""
    if tenant_id in _DEFAULT_CREATE_BY_CACHE:
        return _DEFAULT_CREATE_BY_CACHE[tenant_id]

    configured = os.environ.get("SYNC_DEFAULT_CREATE_BY")
    user_id: Optional[int] = int(configured) if configured and configured.isdigit() else None

    if user_id is None:
        row = (await session.execute(
            text("""
                SELECT u.id
                  FROM sys_user u
                  JOIN sys_user_role ur ON ur.user_id = u.id AND ur.tenant_id = :tid
                  JOIN sys_role r ON r.id = ur.role_id AND r.deleted = 0
                 WHERE u.tenant_id = :tid AND u.deleted = 0 AND u.status = 1
                   AND r.role_code = 'TENANT_ADMIN'
                 ORDER BY u.id
                 LIMIT 1
            """),
            {"tid": tenant_id},
        )).first()
        user_id = int(row[0]) if row else None

    if user_id is None:
        row = (await session.execute(
            text("""
                SELECT id FROM sys_user
                 WHERE tenant_id = :tid AND deleted = 0 AND status = 1 AND user_type = 1
                 ORDER BY id
                 LIMIT 1
            """),
            {"tid": tenant_id},
        )).first()
        user_id = int(row[0]) if row else None

    if user_id is None:
        logger.warning(
            "同步单据找不到默认归属人（tenant_id={}）：create_by 将留空，"
            "数据权限「仅本人」下这些单据会不可见。请设置 SYNC_DEFAULT_CREATE_BY "
            "或在租户内配置启用状态的管理员账号。",
            tenant_id,
        )

    _DEFAULT_CREATE_BY_CACHE[tenant_id] = user_id
    return user_id

# ── 单据单位口径（多单位商品）────────────────────────────────────────────
# ql361 的商品行同时给两套数量：
#   · qty  / nufullname / price  —— 基础单位（如 650 袋 @5.8）
#   · mqty / mufullname / mprice —— 录入单据时选择的单位（如 65 件 @58）
# 头部 total_quantity / totalmoney 用的是**选择单位**那一套。
# 目标表的 quantity/product_unit/unit_price 是本系统 UI 的「单据单位数量/单位/单价」，
# 必须落选择单位，否则会出现「头部合计 105、明细数量 0、金额却按 650 算」的自相矛盾
# （2026-11-22 采购入库单打印实踩）。
# 基础单位/数量/单价没有专门列，落到 small_unit / small_unit_quantity / small_unit_price，
# 换算关系落 conversion_relation —— 信息不丢，且本系统自己的单据（单单位）保持不变。
_DOC_UNIT_SPECS: Dict[str, Dict[str, str]] = {
    # 明细表: 单据数量列 / 单位列（按存在性取第一个）/ 价格列 / 基础数量来源列
    "erp_purchase_inbound_item": {
        "qty": "inbound_quantity", "unit": "product_unit", "price": "unit_price",
    },
    "erp_sale_outbound_item": {
        "qty": "outbound_quantity", "unit": "product_unit", "price": "unit_price",
    },
    "erp_purchase_order_item": {
        "qty": "quantity", "unit": "unit", "price": "unit_price",
    },
    "erp_sale_order_item": {
        "qty": "quantity", "unit": "unit", "price": "unit_price",
    },
    "erp_purchase_return_item": {
        "qty": "return_quantity", "unit": "product_unit", "price": "unit_price",
    },
    "erp_sale_return_doc_item": {
        "qty": "return_quantity", "unit": "unit", "price": "unit_price",
    },
    "erp_sale_return_item": {
        "qty": "return_quantity", "unit": "unit", "price": "unit_price",
    },
    "erp_retail_order_item": {
        "qty": "quantity", "unit": "unit", "price": "unit_price",
    },
    "erp_sale_pre_order_item": {
        "qty": "quantity", "unit": "unit", "price": "unit_price",
    },
    "erp_stock_transfer_item": {
        "qty": "quantity", "unit": "product_unit", "price": "unit_price",
    },
    "erp_stock_out_item": {
        "qty": "quantity", "unit": "product_unit", "price": "unit_price",
    },
    "erp_stock_assemble_item": {
        "qty": "quantity", "unit": "product_unit", "price": "unit_price",
    },
}


def normalize_document_unit(raw: Dict[str, Any], data: Dict[str, Any],
                             detail_table: str, detail_cols: Dict[str, str]) -> Dict[str, Any]:
    """
    把「单据选择单位」落到主字段，基础单位落到 small_* 字段（见上方说明）。

    - 没有多单位信息（mqty / mufullname 为空）⇒ 原样返回；
    - 目标表没有对应列 ⇒ 该字段跳过，不臆造。
    """
    spec = _DOC_UNIT_SPECS.get(detail_table)
    if not spec:
        return data
    mqty = raw.get("mqty")
    mu = str(raw.get("mufullname") or "").strip()
    if mqty is None or not mu:
        return data

    base_qty = raw.get("qty")
    base_unit = str(raw.get("nufullname") or "").strip()
    base_price = raw.get("price")
    doc_price = raw.get("mprice")

    qty_col = spec["qty"]
    unit_col = spec["unit"]
    price_col = spec["price"]

    if qty_col in detail_cols:
        data[qty_col] = mqty
    if unit_col in detail_cols:
        data[unit_col] = mu
    if price_col in detail_cols and doc_price is not None:
        data[price_col] = doc_price

    # 基础单位信息保留在 small_*（存在才写）
    if "small_unit" in detail_cols and base_unit:
        data["small_unit"] = base_unit
    if "small_unit_quantity" in detail_cols and base_qty is not None:
        # 501/601 的基础数量在 order_quantity（源 qty），其余表就是 quantity 自身
        data["small_unit_quantity"] = base_qty
    if "small_unit_price" in detail_cols and base_price is not None:
        data["small_unit_price"] = base_price
    if "conversion_relation" in detail_cols and raw.get("qtyrate") is not None:
        data["conversion_relation"] = raw.get("qtyrate")

    return data


# NOT NULL 但源系统可能没有的列的兜底值
FK_DEFAULTS: Dict[str, Any] = {
    "customer_id": 0,
    "supplier_id": 0,
    "warehouse_id": 0,
    "from_warehouse_id": 0,
    "to_warehouse_id": 0,
    "transfer_type": 1,
    "salesperson_id": 0,
    "salesman_id": 0,
    "approval_status": 0,
    "payment_status": 0,
    "delivery_status": 0,
    # 2026-09-28 新增目标表的 NOT NULL 列兜底
    "settlement_status": 0,     # erp_sale_pre_order
    "version_no": 0,            # erp_sale_pre_order 等
    "stock_out_type": 1,        # erp_stock_out
    "check_method": 1,          # erp_stock_take
    "check_type": 1,            # erp_stock_take
    "income_type": 1,           # fin_other_income_doc
}


def _attach_ext_info(
    data: Dict[str, Any],
    record: Dict[str, Any],
    detail_rows: List[Dict[str, Any]],
    bill_type: str,
    source_name: str,
    main_cols: Dict[str, str],
    detail_cols: Dict[str, str],
) -> None:
    """
    把**未被业务列消费**的源字段打包进主表 `ext_info`（JSON 文本）。

    用户要求「所有同步过来的数据我们都有对应数据字段，不能遗漏」。
    ql361 头部有 435 个字段、明细行有 327 个，而业务列只承载得了语义明确的那批；
    剩下的大量内部计算字段（canfinished* / posted* / odddiscount* / buf* …）
    没有对应业务概念，硬塞进业务列只会制造噪音 —— 但也不能丢。
    因此：**语义明确的进业务列，其余原样进 ext_info**，一个字段不落。

    ⚠️ 判定「已消费」必须用 `landed_*_sources`（要求目标表真有那一列）。
    只按映射表声明判定的话，**映射到不存在列的字段会两头落空** —— 既没进业务列，
    又被当成"已消费"排除在 ext_info 之外，凭空丢失。

    只在目标表确实有 `ext_info` 列时才写（erp_sale_order / erp_sale_outbound /
    erp_purchase_order / erp_purchase_inbound / erp_receipt / erp_payment /
    erp_stock_transfer 都有；erp_purchase_return 没有，跳过即可）。
    """
    from adapters.mapping.ql361_mapping import (
        BILL_TYPE_SOURCE_LABEL,
        landed_detail_sources,
        landed_header_sources,
        unmapped_fields,
    )

    if "ext_info" not in main_cols:
        return

    leftover = unmapped_fields(record, landed_header_sources(bill_type, set(main_cols)))
    leftover["_source"] = {
        "system": source_name,
        "billType": bill_type,
        "label": BILL_TYPE_SOURCE_LABEL.get(bill_type, bill_type),
    }

    if detail_rows and detail_cols:
        mapped_src = landed_detail_sources(set(detail_cols))
        rows_ext: List[Dict[str, Any]] = []
        for idx, raw in enumerate(detail_rows, start=1):
            rem = unmapped_fields(raw, mapped_src)
            if rem:
                rows_ext.append({"line": idx, **rem})
        if rows_ext:
            leftover["_detail"] = rows_ext

    try:
        data["ext_info"] = json.dumps(leftover, ensure_ascii=False, default=str)
    except Exception as e:  # noqa: BLE001 - 兜底失败不该阻断主表写入
        logger.warning("ext_info 序列化失败 [{}]: {}", bill_type, _brief_error(e))


# 已就「该表没有 ext_info 列 ⇒ 判不了既有行的来源」告警过的表。
# 为什么必须去重：那是**结构性**缺口（表压根没这列），不是"每行一次"的事件 ——
# 不去重的话，那些没 ext_info 的表会让**每一条 UPDATE** 都刷一行告警，
# 把真正有价值的同号撞击告警淹掉（本仓为同类噪音做过专门治理）。
_NO_EXT_INFO_TABLES_WARNED: set = set()


def _warn_if_overwriting_local_row(table: str, unique_key: str, doc_no: Any,
                                   existing_id: int, existing_source: Optional[str],
                                   has_ext: bool) -> None:
    """
    同步的「同号即原地覆盖」撞上一行**没有同步来源标记**的既有行时，把它变成可见。

    <b>只报不改</b>：谁该赢（外链 or 本系统）是产品策略。用户口径是"双系统并行期
    单据仍然同步外链的"，所以这里维持"源赢"的既有行为，只把"可能抹掉了本系统录的单"
    这件事暴露出来 —— 静默覆盖等于无声丢数据，而本仓对"静默"的取向一贯是变成可观测。

    为什么拿 `ext_info._source` 当判据：这是本仓同步写入时**唯一**的来源标记
    （见 `_attach_ext_info`），落在有 ext_info 列的那批表上。没这列的表无从判定。
    """
    if not has_ext:
        if table not in _NO_EXT_INFO_TABLES_WARNED:
            _NO_EXT_INFO_TABLES_WARNED.add(table)
            logger.warning(
                "[来源冲突] 表 {} 没有 ext_info 列 ⇒ 同步的「同号即覆盖」无法判定既有行"
                "是否为本系统所录；本表内若发生同号撞击会静默覆盖本地单据", table)
        return

    if existing_source is None or '"_source"' not in existing_source:
        logger.warning(
            "[来源冲突] 同步覆盖了一条没有同步来源标记的既有行：table={} {}={} id={} "
            "—— 它可能是本系统自己录的单被旧系统同号单撞掉（覆盖结果不改，仅告警）",
            table, unique_key, doc_no, existing_id)


# ── 已知缺口：源系统删单，本系统不会跟着删（2026-10-14 明确留档，非遗漏）──
# 同步是**拉取式**的（逐页 list 源单据），它只能看到"源里有什么"，看不到"源里少了什么"；
# 主表也没有任何删除路径（`_write_details` 里的删除只用于**明细重写**，且限定在该单之下）。
# ⇒ 源侧删掉一张单后，本系统会**永久保留**它，且没有任何信号。
#
# 影响与边界：
#   · 阶段一（外链为准）下问题不大 —— 旧系统还是唯一事实源，删单少见；
#   · 阶段二/三（并行/切换后）会累积"源已不存在、本系统还显示"的单据，
#     报表与库存口径可能对不上；
#   · 要真正处理它需要一次**对账式**的巡检（按 (tenant, bill_type, 单号) 全量比对两侧），
#     属于独立功能，不是本 adapter 能顺手补上的 —— 别在这里加"看到就删"的猜测逻辑：
#     分页拉到一半失败时会误判成"源里没有"，那就变成删数据。
#
# 各业务表里存图片地址的列（不同表列名不同，统一处理）
IMAGE_COLUMNS: Tuple[str, ...] = ("image", "image_url", "product_image", "photo")

# 金额对账容差：小于 1 分钱视为一致（两侧各自四舍五入会差 1 分）
AMOUNT_TOLERANCE = 0.01


def _num(value: Any) -> float:
    try:
        return float(str(value).replace(",", ""))
    except (TypeError, ValueError):
        return 0.0


def _reconcile_amounts(
    source_record: Dict[str, Any],
    detail_rows: List[Dict[str, Any]],
) -> Optional[str]:
    """
    金额对账：单据头金额 vs 明细行金额合计。

    ★ 口径原则（**迁移场景**）：金额一律**以源系统为准同步，绝不用自算值覆盖**。
      理由是源系统的金额是"已发生的账" —— 凭证、对账、税务都基于它；
      自算依赖"明细行完整"这个前提，而明细未必完整（头级的整单优惠、抹零、运费、
      服务行都可能不在商品明细里），何况各家的折扣分摊规则并不相同，复刻必有误差。
      迁移的目标是**搬账**，不是重算账。

    ★ 那为什么还要算？因为差异是**发现同步缺陷最灵敏的信号**：
      明细没拉全、分页丢行、字段映射错位，都会让"行合计"突然对不上"头金额"。
      所以本函数只**报告**，绝不回写 —— 差异会被记进同步历史的 error_detail，
      全量跑完就能一眼看出有多少单需要人工核。

    Returns:
        None 表示一致；否则返回一行差异描述。
    """
    if not detail_rows:
        return None

    head = _num(source_record.get("totalmoney"))
    item_sum = sum(_num(r.get("totalmoney")) for r in detail_rows)
    diff = head - item_sum
    if abs(diff) < AMOUNT_TOLERANCE:
        return None

    return (f"单据头 {head:.2f} ≠ 明细合计 {item_sum:.2f}"
            f"（差 {diff:+.2f}，{len(detail_rows)} 行）")


async def _localize_image_columns(
    session: AsyncSession,
    data: Dict[str, Any],
    localizer: Any,
    tenant_id: int,
    synced_product_images: Optional[set] = None,
) -> None:
    """
    把明细行/主表里的**外链**图片就地换成系统内部地址，并让商品主档也指向本地图。

    幂等：只有值以 http(s) 开头时才处理，本地地址（/api/…）原样保留。
    商品主档的回写带 `image_url LIKE 'http%'` 条件 —— 用户自己换过的图不会被同步覆盖。
    """
    if localizer is None:
        return

    from core.image_localizer import is_external_url

    for col in IMAGE_COLUMNS:
        val = data.get(col)
        if not is_external_url(val):
            continue

        internal = await localizer.localize(val, data.get("product_id"))
        if not internal:
            continue  # 下载失败：保留原外链，后续重跑会再试
        data[col] = internal

        pid = data.get("product_id")
        if not pid or synced_product_images is None or pid in synced_product_images:
            continue
        synced_product_images.add(pid)
        try:
            await session.execute(
                text(
                    "UPDATE erp_product SET image_url = :u, update_time = NOW() "
                    "WHERE id = :pid AND tenant_id = :tid "
                    "AND (image_url IS NULL OR image_url LIKE 'http%')"
                ),
                {"u": internal, "pid": pid, "tid": tenant_id},
            )
        except Exception as e:  # noqa: BLE001 - 主档回写失败不该影响明细落库
            logger.warning("回写商品图片地址失败 [{}]: {}", pid, _brief_error(e))


# 「有值、但目标表没有这一列」被裁掉的统计：(表名, 列名) -> 次数。
# 批次结束时由 import_to_business_tables 汇总成一条 WARNING（见 _filter_by_columns）。
_DROPPED_COLUMNS: Dict[Tuple[str, str], int] = {}
# 每个单据类型的「目标列缺失」告警只打一次，避免每页刷一遍（83 条 × 上千页）
_DROPPED_WARNED: Set[str] = set()


async def _load_columns(session: AsyncSession, table: str) -> Dict[str, str]:
    """读取目标表列名 → 数据类型"""
    rows = await session.execute(
        text(
            "SELECT column_name, data_type FROM information_schema.columns "
            "WHERE table_schema='public' AND table_name=:t"
        ),
        {"t": table},
    )
    return {r[0]: r[1] for r in rows.fetchall()}


def _filter_by_columns(data: Dict[str, Any], cols: Dict[str, str], *, tenant_id: int,
                       table: str = "", default_create_by: Optional[int] = None) -> Dict[str, Any]:
    """只保留目标表存在的列，去掉系统维护列，并**强制**盖上目标租户。

    目标表里没有的列会被丢弃 —— 这是刻意设计（同一套候选列服务多张表），
    但**不能悄悄丢**：2026-09-30 的体检里，「映射写了个目标表不存在的列名」
    是一整类缺陷的共同根因（日期列全空 ⇒ 列表页按日期筛恒空、明细整块不写…），
    而症状只是「同步日志成功、页面上某列永远为空」，极难定位。
    这里把**有值却被丢掉**的 (表, 列) 记进 `_DROPPED_COLUMNS`，
    由 `import_to_business_tables` 在批次结束时汇总成一条 WARNING。
    """
    out: Dict[str, Any] = {}
    for col, val in data.items():
        if col in SYSTEM_COLS:
            continue
        if col not in cols:
            if table and val not in (None, "") and val != 0:
                key = (table, col)
                _DROPPED_COLUMNS[key] = _DROPPED_COLUMNS.get(key, 0) + 1
            continue
        db_type = cols[col]
        if db_type.startswith("timestamp") or db_type == "date":
            out[col] = _parse_timestamp(val)
        elif db_type in ("numeric", "real", "double precision", "money"):
            out[col] = _parse_numeric(val)
        elif db_type in ("integer", "bigint", "smallint"):
            out[col] = _parse_int(val)
        elif db_type == "boolean":
            out[col] = bool(val) if val is not None else None
        else:
            out[col] = _to_text(val)

    # 租户隔离：无论源数据里有什么，一律盖成配置所属租户
    if "tenant_id" in cols:
        out["tenant_id"] = tenant_id

    # 归属人：源系统的 create_by 与本系统用户 ID 不是同一套，不能直接用；
    # 统一写默认归属人（租户管理员 / SYNC_DEFAULT_CREATE_BY），否则行级数据权限
    # 「仅本人」会把同步单据全部过滤掉。
    if default_create_by is not None:
        if "create_by" in cols:
            out["create_by"] = default_create_by
        if "update_by" in cols:
            out["update_by"] = default_create_by
    return out


def _fill_defaults(data: Dict[str, Any], cols: Dict[str, str], *, tenant_id: int) -> Dict[str, Any]:
    """补齐目标表的 NOT NULL 缺省列"""
    if "tenant_id" in cols:
        data["tenant_id"] = tenant_id
    if "deleted" in cols:
        data["deleted"] = 0
    for col_name, default_val in FK_DEFAULTS.items():
        if col_name in cols and col_name not in data:
            data[col_name] = default_val
    return data


def _fill_primary_key(data: Dict[str, Any], cols: Dict[str, str]) -> Dict[str, Any]:
    """
    给插入行补主键。

    本系统的主键由应用层生成（MyBatis-Plus `IdType.ASSIGN_ID` 雪花），
    多数表的 id 列**没有 nextval 默认值**（实测 erp_sale_order / erp_purchase_order /
    erp_supplier 的 column_default 为 null）⇒ 不给 id 就 NOT NULL 违约。
    """
    if "id" in cols and not data.get("id"):
        data["id"] = next_id()
    return data


def _brief_error(e: Exception, limit: int = 200) -> str:
    """把 SQLAlchemy 的超长报错压成一行（含 SQL 与参数的长文对排障无用）"""
    text_ = str(e).strip().splitlines()
    head = " ".join(line.strip() for line in text_[:2] if line.strip())
    return head[:limit]


def _pick_bill_no_col(detail_cols: Dict[str, str], main_table: str) -> Optional[str]:
    """在明细表里挑一个存「单据号」的列（用于先删后插的定位）"""
    for candidate in ("source_bill_no", "bill_no", "outbound_no", "order_no",
                      "inbound_no", "return_no", "receipt_no", "payment_no",
                      "transfer_no", "doc_no"):
        if candidate in detail_cols:
            return candidate
    return None


def _pick_main_fk_col(detail_cols: Dict[str, str], main_table: str) -> Optional[str]:
    """在明细表里挑指向主表主键的外键列"""
    base = main_table.replace("erp_", "")
    for candidate in (f"{base}_id", f"{base.replace('_order', '')}_id", "bill_id",
                      "main_id", "doc_id", "order_id", "outbound_id"):
        if candidate in detail_cols:
            return candidate
    # 兜底：形如 xxx_id 且不是常见业务外键的第一个
    for col in detail_cols:
        if col.endswith("_id") and col not in (
            "tenant_id", "product_id", "customer_id", "supplier_id",
            "warehouse_id", "create_by", "update_by", "unit_id",
        ):
            return col
    return None


def _short(record: Dict[str, Any], limit: int = 120) -> str:
    s = json.dumps(record, ensure_ascii=False, default=str)
    return s[:limit]


def _serialize_value(value: Any) -> Any:
    """将 Python 对象转为 JSON 可序列化格式"""
    if isinstance(value, datetime):
        return value.isoformat()
    if isinstance(value, (int, float, str, bool, type(None))):
        return value
    if isinstance(value, (dict, list)):
        return AiReadyTargetAdapter._to_json(value)
    return str(value)


def _parse_timestamp(value: Any) -> Optional[datetime]:
    """将字符串时间解析为 datetime 对象"""
    if value is None:
        return None
    if isinstance(value, (datetime, date)):
        return value if isinstance(value, datetime) else datetime.combine(value, datetime.min.time())
    s = str(value).strip()
    if not s:
        return None
    for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%dT%H:%M:%S", "%Y-%m-%d", "%Y/%m/%d"):
        try:
            return datetime.strptime(s[:19], fmt)
        except ValueError:
            continue
    return None


def _parse_numeric(value: Any) -> Optional[float]:
    """将值解析为浮点数"""
    if value is None:
        return None
    try:
        return float(str(value).replace(",", ""))
    except (ValueError, TypeError):
        return None


def _to_text(value: Any) -> Optional[str]:
    """
    字符列统一转字符串。

    ⚠️ 不能直接把源值原样交给 asyncpg：**同一个源字段在不同单据类型里类型不同** ——
    ql361 的 `paytype` 在销售单里是名称（'其他'），在收款单里是编码（0）。
    写到 varchar 列时，asyncpg 会直接拒：
    `invalid input for query argument $8: 0 (expected str, got int)`
    —— 后果是该单据类型**整批写入失败**（2026-08-28 实测：801 收款单 3 条全失败）。
    """
    if value is None:
        return None
    if isinstance(value, str):
        return value
    if isinstance(value, bool):
        return "1" if value else "0"
    if isinstance(value, (dict, list)):
        return json.dumps(value, ensure_ascii=False, default=str)
    return str(value)


def _parse_int(value: Any) -> Optional[int]:
    """
    将值解析为整数。

    ⚠️ 先走精确的 `int()`：本系统的 id / tenant_id 是 61 位雪花，而 float 只有 53 位尾数，
    `int(float("2104228493089542145"))` 会变成 `...144`（差 1）。
    只有形如 "3.0" / "3e2" 这种才需要退回 float 兜底。
    """
    if value is None:
        return None
    s = str(value).strip()
    try:
        return int(s)
    except (ValueError, TypeError):
        pass
    try:
        return int(float(s))
    except (ValueError, TypeError):
        return None
