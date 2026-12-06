# -*- coding: utf-8 -*-
"""
删除传播闭环（**绝不自动删数据**）

## 为什么需要它

拉取式同步看不到源端删除：源端作废/删除一张单，本地业务表照旧按它算库存、应收应付。
`core/reconcile.py` 已经能算出「本地有、源端这一趟没看见」的主键差集，但差集只是
一份**JSON 报告**——没有人确认，它就不会变成任何动作；而如果让它自动去删，一次误判
就是不可逆的数据损失。

所以这里把「对账 → 人工确认 → 执行」补成一条**闭环，但闸门在人手上**：

  ① `scan_deletions()`：周期扫描，只汇总差异 + 告警（复用 `reconcile_deleted`，只读）；
  ② `soft_delete_sources()`：**只对调用方显式点名的 source_id 做主表软删**
     （`deleted=1`），先写审计、再执行、回填实际影响行数。

## 硬约束（改动前必读）

════════════════════════════════════════════════════════════════════════
① **没有任何"删除全部缺失"的入口**：`source_ids` 必须由调用方（人）显式给出，
   本模块**不**接受 `bill_type` 级别的"全删"语义，也不会自己去 `reconcile` 里取差集
   来删。少传一个参数最坏结果是"没删"，不可能是"删多了"。
② **表名只来自白名单常量**：`BILL_TYPE_TABLE_MAPPING[bill_type][0]`，且再校验一次
   `^[a-z_][a-z0-9_]*$`。SQL 里唯一被拼进语句的就是这个校验过的表名，
   `tenant_id / source_ids` 全部走绑定参数 —— 不拼任何用户输入。
   只处理**主表**：明细表通过外键跟着主表走（业务查询一律 `deleted=0`），
   逐个软删明细既没必要、也更容易删错。
③ **只更新 `deleted = 0` 的行**：幂等，重复调用第二次影响 0 行；也绝不"复活"已删的行。
④ **审计先行**：真实执行（`dry_run=False`）前先写 `sync_deletion_audit`（V11.761.0），
   写不进去就**中止**，一行都不改。dry_run 只统计、不落审计。
⑤ **上限 5000 条 / 单次**：一次性软删上万行意味着"这是一次没想清楚的批量操作"。
   超限直接报错，让调用方分批 —— 而不是悄悄截断（截断会让人以为都删了）。
⑥ `dry_run` **默认 True**：不传 = 只看不删。
════════════════════════════════════════════════════════════════════════

## 为什么是软删而不是物理删

物理删掉的主表行，重跑同步会**按单号 UPSERT 重新插回来**（源端若恢复了该单据），
但期间产生的本地数据（审核记录、关联引用、已生成的下游单据）就已经丢了；
`deleted=1` 既能让业务查询立刻看不见它，又保留了"删错了能改回来"的余地。
"""
from __future__ import annotations

import json
import re
from typing import Any, Dict, List, Optional, Tuple

from loguru import logger
from sqlalchemy import text

from .db import get_config_by_id, get_session_factory

# 单次软删的主键上限：见模块文档 ⑤
MAX_SOURCE_IDS = 5000

# 默认最多扫几类单据 / 每类最多翻几页（与 reconcile 的默认口径对齐）
DEFAULT_MAX_TYPES = 5
DEFAULT_MAX_PAGES = 30

# 表名合法性：白名单映射本身是常量，这里再挡一道（PG 不接受表名走绑定参数）
_TABLE_RE = re.compile(r"^[a-z_][a-z0-9_]*$")

# 主键必须是**纯数字字符串**：`sync_records.source_id` = 源侧 billid，
# ql361 的 billid 全是整数（红冲单是负数）。放行非数字会把报表行的
# `undefined` / 空串之类塞进 `source_id IN (...)`，匹配不到还算好的，
# 一旦列类型是 BIGINT 就直接报错。
_ID_RE = re.compile(r"^-?\d+$")


# ══════════════════════════════════════════════════════════════════
# ① 扫描（只读，不删任何东西）
# ══════════════════════════════════════════════════════════════════


async def scan_deletions(
    config_id: int,
    max_types: int = DEFAULT_MAX_TYPES,
    max_pages: int = DEFAULT_MAX_PAGES,
    sample: int = 20,
) -> Dict[str, Any]:
    """
    对一条配置做「源端删除候选」扫描（**只读**）。

    <p>直接复用 `core/reconcile.py` 的 `reconcile_deleted`：对账口径（源端主键全集 vs
    `sync_records.source_id`）只能有一份，另写一份必然与 reconcile 对不上。</p>

    <p><b>只汇总、不判定</b>：`truncated=True` 的类目，其 `missingCount` 只是「没翻完」，
    不是删除。这类结果照样返回（人要看得见），但会被标成 `truncated`，
    调用方**不得**把它的缺失数量当成待处理候选。</p>

    Args:
        config_id: `sync_data_source.id`
        max_types: 最多扫几类单据（对账翻全集，全类一起翻等于又跑一次全量同步）
        max_pages: 每类最多翻几页（防打爆源站）
        sample: 每类最多回几个缺失主键样例

    Returns:
        ```
        {
          "success": bool, "error": str|None,
          "configId": 7, "tenantId": 2, "sourceType": "ql361",
          "totalMissing": 3,              # 所有**未截断**类目的缺失数之和
          "candidates": [                 # 只列 missingCount>0 的类目
            {"billType": "601", "billTypeName": "销售出库单",
             "missingCount": 2, "missingSample": ["1393425168"], "truncated": false}
          ],
          "truncatedTypes": ["604"],      # 没翻完、数字不可信的类目
          "errorTypes": {"705": "..."}    # 单类失败（不影响其它类）
        }
        ```

    <p>⚠️ 本函数**从不删除、不改写**任何业务数据；它连审计都不写（没有动作可审计）。
    失败只回 `success=False` + `error`，<b>不抛异常</b> —— 它是周期任务的入口。</p>
    """
    from .reconcile import reconcile_deleted

    try:
        max_types = max(1, min(int(max_types or DEFAULT_MAX_TYPES), 50))
        max_pages = max(1, min(int(max_pages or DEFAULT_MAX_PAGES), 200))
        sample = max(0, min(int(sample if sample is not None else 20), 200))

        # 先用 reconcile 自身的类型选择逻辑取候选类型，再按 max_types 截断：
        # 直接把 max_types 传进去会改掉 reconcile 的全局默认（它自己也有上限），
        # 这里显式按类型逐个对账，行为更可预测。
        config = await get_config_by_id(int(config_id))
        if config is None:
            return {"success": False, "configId": config_id,
                    "error": f"同步配置不存在: {config_id}"}

        wanted = _wanted_types(config, max_types)
        if not wanted:
            return {"success": False, "configId": config_id,
                    "error": "没有可对账的单据类型（配置未启用任何 bill_type）"}

        base: Dict[str, Any] = {
            "success": True,
            "error": None,
            "configId": int(config_id),
            "tenantId": int(config.get("tenant_id") or 0),
            "sourceType": config.get("source_type"),
            "maxTypes": max_types,
            "maxPages": max_pages,
            "totalMissing": 0,
            "candidates": [],
            "truncatedTypes": [],
            "errorTypes": {},
        }

        for bt in wanted:
            single = await reconcile_deleted(
                config_id=int(config_id), bill_type=bt,
                max_pages=max_pages, page_size=200, sample=sample,
            )
            if not single.get("success"):
                # 登录失败会让每一类都失败：第一次就整体返回，别把同一个错误重复 N 遍
                err = single.get("error") or "对账未执行"
                if not base["candidates"] and not base["errorTypes"]:
                    base.update({"success": False, "error": err})
                    return base
                base["errorTypes"][bt] = err
                continue

            for item in single.get("results") or []:
                if item.get("error") and not item.get("missingCount"):
                    base["errorTypes"][bt] = item["error"]
                    continue
                if item.get("truncated"):
                    base["truncatedTypes"].append(bt)
                if int(item.get("missingCount") or 0) <= 0:
                    continue
                if item.get("truncated"):
                    # 截断 = 数字不可信，不进 totalMissing（见函数的「只汇总、不判定」）
                    logger.info(
                        "删除候选扫描：configId={} billType={} 缺失 {} 条，但本次对账被截断，"
                        "不计入候选（请调大 max_pages 后重扫）",
                        config_id, bt, item.get("missingCount"))
                    continue
                base["totalMissing"] += int(item.get("missingCount") or 0)
                base["candidates"].append({
                    "billType": bt,
                    "billTypeName": item.get("billTypeName") or "",
                    "missingCount": int(item.get("missingCount") or 0),
                    "missingSample": list(item.get("missingSample") or [])[:sample],
                    "sourceCount": int(item.get("sourceCount") or 0),
                    "localCount": int(item.get("localCount") or 0),
                })

        if base["candidates"]:
            logger.warning(
                "删除候选扫描：configId={} 共 {} 条本地有而源端不可见（{} 类）；"
                "**未删除任何数据**，需人工确认后调用 /api/sync/deletion/soft-delete",
                config_id, base["totalMissing"],
                ", ".join(c["billType"] for c in base["candidates"]))
        else:
            logger.info("删除候选扫描：configId={} 未发现候选（{} 类，截断 {} 类）",
                        config_id, len(wanted), len(base["truncatedTypes"]))
        return base

    except Exception as e:                          # noqa: BLE001 - 扫描是观测动作，不抛
        logger.warning("删除候选扫描失败（不影响调度）configId={}: {}", config_id, str(e)[:200])
        return {"success": False, "configId": config_id,
                "error": f"{type(e).__name__}: {str(e)[:300]}"}


def _wanted_types(config: dict, max_types: int) -> List[str]:
    """
    本次要扫的单据类型：取配置的 `bill_types`，按上限截断。

    <p>与 `reconcile._wanted_bill_types` 同源逻辑，但**必须尊重调用方给的上限**
    （那边硬编码 `MAX_BILL_TYPES=5`）：这里按配置顺序取前 N 类，
    不猜、不补齐 —— 顺序就是租户在配置页里的勾选顺序。</p>
    """
    raw = config.get("bill_types") or []
    if isinstance(raw, str):
        try:
            raw = json.loads(raw)
        except (json.JSONDecodeError, TypeError):
            raw = []
    types = [str(b).strip() for b in raw if str(b).strip()]
    if types:
        return types[:max_types]
    try:
        from adapters.sources import get_source_spec

        spec = get_source_spec(config.get("source_type") or "")
        return list(spec.ordered_bill_types())[:max_types]
    except Exception as e:                          # noqa: BLE001 - 取不到清单不该整体失败
        logger.warning("删除候选扫描：取数据源单据类型清单失败: {}", str(e)[:160])
        return []


# ══════════════════════════════════════════════════════════════════
# ② 执行（只对显式点名的主键软删）
# ══════════════════════════════════════════════════════════════════


def resolve_table(bill_type: str) -> Tuple[Optional[str], Optional[str]]:
    """
    单据类型 → 业务**主表**（白名单）。

    Returns:
        `(表名, 错误信息)`：表名为 None 时第二项说明原因。

    <p>为什么只取 `[0]`：`BILL_TYPE_TABLE_MAPPING[bt]` 的第 1 项起是明细表，
    明细行挂在主表下、业务查询一律带 `主表.deleted = 0`，软删主表即可让整张单据消失；
    逐表软删反而给"删一半"留了口子。</p>
    """
    try:
        from adapters.mapping import BILL_TYPE_TABLE_MAPPING
    except Exception as e:                          # noqa: BLE001
        return None, f"加载单据表映射失败: {str(e)[:160]}"

    bt = str(bill_type or "").strip()
    if not bt:
        return None, "缺少 bill_type"
    tables = BILL_TYPE_TABLE_MAPPING.get(bt)
    if not tables:
        return None, f"未知单据类型（引擎映射里没有对应的业务表）: {bt}"
    table = str(tables[0])
    # 双保险：常量被写错/被改坏时也挡在 SQL 之外
    if not _TABLE_RE.match(table):
        return None, f"单据 {bt} 映射到的表名不合法: {table!r}"
    return table, None


def normalize_source_ids(source_ids: Any) -> Tuple[List[int], List[str]]:
    """
    清洗主键列表：去重 → 只留**数字字符串** → 转 int → 校验上限。

    Returns:
        `(干净的 int 列表, 被丢弃的原始项)` —— 丢弃项回给调用方看，
        让"我传了 10 个只删了 7 个"有明确解释，而不是静默吞掉。

    <p>为什么坚持"数字字符串"：`source_id` = 源侧 billid，ql361 全是整数
    （红冲单为负数）；报表行里常见的 `undefined`/空串/`0` 都不是单据，
    混进来最坏会让 `source_id IN (...)` 整条语句类型转换失败。</p>
    """
    kept: List[int] = []
    seen = set()
    dropped: List[str] = []
    for raw in source_ids or []:
        if isinstance(raw, bool):
            dropped.append(str(raw))
            continue
        if isinstance(raw, float) and raw.is_integer():
            raw = int(raw)
        s = str(raw).strip()
        if not s or not _ID_RE.match(s):
            dropped.append(s[:64])
            continue
        try:
            val = int(s)
        except (TypeError, ValueError):
            dropped.append(s[:64])
            continue
        if val in seen:
            continue
        seen.add(val)
        kept.append(val)
    return kept, dropped


async def soft_delete_sources(
    config_id: int,
    bill_type: str,
    source_ids: List[str],
    actor: str = "unknown",
    dry_run: bool = True,
) -> Dict[str, Any]:
    """
    对**显式传入的** `source_ids` 做主表软删（`deleted = 1`）。

    <p><b>这是本模块唯一的写操作，也是最危险的一个</b>，所以每一道闸门都是硬性的：</p>

    <ol>
      <li>`source_ids` 必须非空且全部是数字（见 `normalize_source_ids`）；</li>
      <li>去重后不得超过 `MAX_SOURCE_IDS`(5000) —— 超了**报错**，不截断；</li>
      <li>表名只来自 `BILL_TYPE_TABLE_MAPPING`，且通过标识符正则；</li>
      <li>只更新 `tenant_id = 配置的租户 AND source_id IN (...) AND deleted = 0`；</li>
      <li>`dry_run=True`（默认）只 `SELECT COUNT(*)`，一行都不改、不写审计；</li>
      <li>真实执行先写 `sync_deletion_audit`（V11.761.0），写失败 → **中止**并返回错误；</li>
      <li>执行后**回填同一行**审计的实际影响行数（审计里能看出"打算删 N、实际删 M"）</li>
    </ol>

    Args:
        config_id: `sync_data_source.id`（取其 `tenant_id` 作为删除范围）
        bill_type: 单据类型（决定表）
        source_ids: 源侧主键（billid）列表，**只按这些删**
        actor: 操作人标识（来自调用方/请求体，用于审计）
        dry_run: True = 只统计；False = 真的写 `deleted = 1`

    Returns:
        ```
        {"success": bool, "message": str|None, "error": str|None,
         "configId": 7, "tenantId": 2, "billType": "601", "table": "erp_sale_outbound",
         "requested": 3,          # 去重后要处理的主键数（=审计的 requested）
         "matched": 2,            # 本地存在且 deleted=0 的行数
         "affected": 0,           # 实际更新行数（dry_run 时恒为 0）
         "dryRun": true, "auditId": None, "dropped": ["undefined"], "actor": "zhangsan"}
        ```

    <p>参数层面的问题（配置不存在/表未知/主键非法/超上限）回 `success=False` + `status`，
    由 HTTP 层映射成 4xx；<b>不抛异常</b>。</p>
    """
    # 只有显式 False 才是真实执行：None / 缺省 / 空串 一律按"只看不删"处理。
    # 用 `is False` 而不是 `bool(dry_run)`：后者会把 None 变成 False ——
    # 一次"忘了传参"的调用就变成真实删数据，这个默认值必须落在失败安全侧。
    dry_run = dry_run is not False
    actor = (str(actor or "").strip() or "unknown")[:128]
    result: Dict[str, Any] = {
        "success": False, "message": None, "error": None, "status": 400,
        "configId": config_id, "tenantId": None, "billType": str(bill_type or ""),
        "table": None, "requested": 0, "matched": 0, "affected": 0,
        "dryRun": dry_run, "auditId": None, "dropped": [], "actor": actor,
    }

    try:
        try:
            config_id_int = int(config_id)
        except (TypeError, ValueError):
            result["error"] = "config_id 必须是数字"
            return result

        table, err = resolve_table(bill_type)
        if err:
            result["error"] = err
            return result
        result["table"] = table

        ids, dropped = normalize_source_ids(source_ids)
        result["dropped"] = dropped
        result["requested"] = len(ids)
        if dropped:
            logger.info("软删：{} 个非数字/重复主键已忽略（前 5: {}）",
                        len(dropped), dropped[:5])
        if not ids:
            result["error"] = "source_ids 为空或没有合法的主键（必须是数字字符串）"
            return result
        if len(ids) > MAX_SOURCE_IDS:
            result["error"] = (f"source_ids 超过单次上限 {MAX_SOURCE_IDS}（本次 {len(ids)}），"
                               "请分批处理")
            result["status"] = 400
            return result

        config = await get_config_by_id(config_id_int)
        if config is None:
            result["error"] = f"同步配置不存在: {config_id_int}"
            result["status"] = 404
            return result
        tenant_id = int(config.get("tenant_id") or 0)
        result["tenantId"] = tenant_id
        if tenant_id <= 0:
            result["error"] = "配置的 tenant_id 非法，拒绝执行（删除必须按租户隔离）"
            return result

        # 表名此时已确认来自白名单常量 —— 这是本模块唯一拼进 SQL 的标识符
        count_sql = text(
            f"SELECT COUNT(*) FROM {table} "                     # noqa: S608 - 表名来自白名单
            "WHERE tenant_id = :tid AND deleted = 0 AND source_id = ANY(:ids)"
        )
        update_sql = text(
            f"UPDATE {table} SET deleted = 1 "                   # noqa: S608 - 表名来自白名单
            "WHERE tenant_id = :tid AND deleted = 0 AND source_id = ANY(:ids)"
        )
        params = {"tid": tenant_id, "ids": ids}

        async with get_session_factory()() as session:
            matched = int((await session.execute(count_sql, params)).scalar() or 0)
            result["matched"] = matched
            if dry_run:
                await session.rollback()
                result.update({"success": True, "status": 200})
                logger.info(
                    "软删预演（dry_run）：configId={} 租户={} 表={} 命中 {} 行（请求 {} 个主键），"
                    "**未修改任何数据**", config_id_int, tenant_id, table, matched, len(ids))
                return result

            # ── 审计先行：写不进去就中止（一行都不改）──
            try:
                audit_id = await _write_audit(
                    session,
                    tenant_id=tenant_id, config_id=config_id_int,
                    bill_type=str(bill_type), table=table,
                    source_ids=ids, matched=matched, actor=actor,
                )
            except Exception as e:                  # noqa: BLE001
                await session.rollback()
                logger.error("软删审计写入失败，已中止（未修改任何数据）: {}", str(e)[:200])
                result["error"] = (f"审计写入失败，已中止（未修改任何数据）：{str(e)[:200]}。"
                                   "请确认已执行 V11.761.0 迁移且 sync_deletion_audit 可写")
                result["status"] = 500
                return result

            try:
                affected = int((await session.execute(update_sql, params)).rowcount or 0)
                await _finish_audit(session, audit_id, affected)
                await session.commit()
            except Exception as e:                  # noqa: BLE001
                await session.rollback()
                logger.error("软删执行失败（已回滚，未修改任何数据）configId={}: {}",
                             config_id_int, str(e)[:200])
                result["error"] = f"执行失败（已回滚）：{str(e)[:200]}"
                result["status"] = 500
                result["auditId"] = audit_id
                return result

        result.update({"success": True, "status": 200, "affected": affected,
                       "auditId": audit_id})
        logger.warning(
            "软删已执行：configId={} 租户={} 表={} 请求 {} 个主键、命中 {} 行、实际更新 {} 行，"
            "操作人={}（auditId={}；可用 UPDATE ... SET deleted=0 WHERE source_id=... 人工撤回）",
            config_id_int, tenant_id, table, len(ids), matched, affected, actor, audit_id)
        return result

    except Exception as e:                          # noqa: BLE001 - 入口函数不抛
        logger.exception("软删处理异常: configId={} billType={}", config_id, bill_type)
        result["error"] = f"{type(e).__name__}: {str(e)[:300]}"
        result["status"] = 500
        result["success"] = False
        return result


async def _write_audit(
    session,
    *,
    tenant_id: int,
    config_id: int,
    bill_type: str,
    table: str,
    source_ids: List[int],
    matched: int,
    actor: str,
) -> int:
    """
    （内部）在**执行软删之前**写一行审计，返回 auditId。

    <p>审计的用途是回答"这次不可逆的软删是谁做的、动了哪些单据、多少行"。
    如果等删完再写，进程中途被杀就什么都不剩 —— 恰恰是最需要留痕的情况没有痕迹。
    所以先落一行"意图"（`affected` 留 NULL），删完再回填。</p>

    <p>异常向上抛，由调用方转成"中止"。</p>
    """
    audit_id = (await session.execute(
        text("""
            INSERT INTO sync_deletion_audit
                (tenant_id, config_id, bill_type, source_ids, requested, matched,
                 actor, dry_run, target_table)
            VALUES
                (:tenant_id, :config_id, :bill_type, CAST(:source_ids AS jsonb),
                 :requested, :matched, :actor, FALSE, :target_table)
            RETURNING id
        """),
        {
            "tenant_id": int(tenant_id),
            "config_id": int(config_id),
            "bill_type": (bill_type or "")[:64],
            "source_ids": json.dumps(source_ids, ensure_ascii=False),
            "requested": int(len(source_ids)),
            "actor": (actor or "unknown")[:128],
            "target_table": table,
        },
    )).scalar_one()
    return int(audit_id)


async def _finish_audit(session, audit_id: int, affected: int) -> None:
    """
    （内部）回填同一行的实际影响行数。

    <p>`requested`（请求几个主键）、`matched`（本地命中几行）在插入时就写好了，
    这里补的是**真正被更新**的行数 —— 三者放在一起才能看出
    "传了 10 个、命中 7 个、实际改了 7 行"这类偏差。</p>

    <p>回填失败与 UPDATE 在**同一个事务**里：一旦回填报错，整笔软删一起回滚
    （审计里的"意图行"也会消失），宁可这次不删，也不留一条
    "说要删、不知道删没删"的悬念审计。</p>
    """
    await session.execute(
        text("""
            UPDATE sync_deletion_audit
               SET affected = :affected
             WHERE id = :id
        """),
        {"id": int(audit_id), "affected": int(affected)},
    )


# ══════════════════════════════════════════════════════════════════
# ③ 周期扫描（调度器入口）
# ══════════════════════════════════════════════════════════════════


async def scan_and_alert_deletions() -> Dict[str, Any]:
    """
    每日删除对账：对每条「启用 + 已开启自动同步」的配置跑一次 `scan_deletions`，
    有候选就推一条 webhook 告警（**只告警，绝不删**）。

    <p>为什么只挑 `auto_sync_enabled=1` 的配置：租户没开自动同步，说明它连"自动跑同步"
    都还没同意，更不该被自动去连源站翻全集。停用/阶段三的配置在 `get_auto_sync_configs`
    里就已经排除了。</p>

    <p>去重交给 `core.alerts.send_alert`（按 event + title 做进程内窗口去重）——
    同一个配置每天报一次同样条数的问题，是噪音而不是告警。</p>

    Returns:
        `{"configs": int, "alerted": int, "totalMissing": int, "errors": [...]}`
    """
    from .alerts import send_alert
    from .db import get_auto_sync_configs
    from config import settings

    max_types = int(getattr(settings, "SYNC_DELETE_RECONCILE_MAX_TYPES", DEFAULT_MAX_TYPES) or DEFAULT_MAX_TYPES)
    max_pages = int(getattr(settings, "SYNC_DELETE_RECONCILE_MAX_PAGES", DEFAULT_MAX_PAGES) or DEFAULT_MAX_PAGES)

    summary: Dict[str, Any] = {"configs": 0, "alerted": 0, "totalMissing": 0, "errors": []}
    try:
        configs = await get_auto_sync_configs()
    except Exception as e:                          # noqa: BLE001 - 读配置失败不该抛给调度器
        logger.warning("删除对账：读取待扫描配置失败: {}", str(e)[:200])
        summary["errors"].append({"config": None, "error": str(e)[:200]})
        return summary

    for cfg in configs:
        config_id = int(cfg.get("id") or 0)
        if config_id <= 0:
            continue
        summary["configs"] += 1
        try:
            result = await scan_deletions(config_id, max_types=max_types, max_pages=max_pages)
        except Exception as e:                      # noqa: BLE001 - 单条配置失败不影响其它
            logger.warning("删除对账失败（不影响其它配置）configId={}: {}", config_id, str(e)[:200])
            summary["errors"].append({"config": config_id, "error": str(e)[:200]})
            continue

        if not result.get("success"):
            summary["errors"].append({"config": config_id, "error": result.get("error")})
            continue

        total_missing = int(result.get("totalMissing") or 0)
        if total_missing <= 0:
            continue
        summary["totalMissing"] += total_missing

        detail_lines = [
            f"config {config_id}（租户 {result.get('tenantId')} / {result.get('sourceType')}）"
            f"发现 {total_missing} 条「本地有、源端不可见」"
        ]
        for c in (result.get("candidates") or [])[:5]:
            detail_lines.append(
                f"· {c['billType']} {c.get('billTypeName') or ''}：{c['missingCount']} 条，"
                f"样例 {', '.join(str(x) for x in (c.get('missingSample') or [])[:5]) or '无'}"
            )
        if result.get("truncatedTypes"):
            detail_lines.append(
                "注意：%s 类本次对账被截断，其缺失数不可信（未计入总数），请调大页数后重扫"
                % ", ".join(result["truncatedTypes"]))
        detail_lines.append(
            "本告警**不删除任何数据**。原因可能是源端删除，也可能是权限收窄/红冲/报表口径变化。"
            "人工确认后调用 POST /api/sync/deletion/soft-delete（body 需带 confirm=SOFT_DELETE）。")

        try:
            sent = await send_alert(
                "deletion_candidates",
                f"删除候选：配置 {config_id} 有 {total_missing} 条单据源端不可见",
                "\n".join(detail_lines),
            )
            if sent:
                summary["alerted"] += 1
        except Exception as e:                      # noqa: BLE001 - 告警失败不影响扫描
            logger.warning("删除候选告警发送失败 configId={}: {}", config_id, str(e)[:160])

    logger.info(
        "删除对账完成：扫描 {} 条配置，候选合计 {} 条，发出告警 {} 条，失败 {} 条",
        summary["configs"], summary["totalMissing"], summary["alerted"], len(summary["errors"]))
    return summary
