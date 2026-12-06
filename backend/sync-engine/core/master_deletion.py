# -*- coding: utf-8 -*-
"""
资料（基础资料）删除传播 —— **只出候选 + 人工点名软删，绝不自动删数据**

## 为什么需要它

`core/deletion.py` 解决的是**单据**的删除传播（按 `bill_type` + 源主键 billid 对账
`sync_records.source_id`）。而「资料」是另一套东西：

* 商品/客户/供应商/物流/仓库/品牌/单位/区域/标签都落**档案表**，同步走
  `core/master_sync.py` 的 `_upsert`（幂等键是业务编码，不是 billid）；
* 它们**不进 `sync_records`**（那是单据台账），所以单据那套对账永远看不到资料；
* 于是源端删了一个客户/商品，本地档案照旧存在，单据还能继续选到它 ——
  用户看到的是"删掉的客户还能下单"，而接口层面没有任何信号。

本模块补这一环，形态与单据侧**完全一致**：

  ① `scan_master_deletions()`：翻源端某一类资料的**编码全集**，与本地档案表做差集，
     只报告 `missing`（本地有、源端这次没看见），**只读，一行都不写**；
  ② `soft_delete_master()`：只对调用方**逐个点名**的编码把档案行 `deleted` 置 1，
     先写审计（`sync_master_deletion_audit`）再执行，写不进去就中止。

## 硬约束（改动前必读）

════════════════════════════════════════════════════════════════════════
① **没有任何"删除全部缺失"的入口**：`codes` 必须由人显式给出，本模块不会自己去
   `scan_master_deletions` 里取差集来删。少传一个编码最坏结果是"没删"，
   不可能是"删多了"。
② **表名/键列只来自 `core.master_sync.TARGETS` 白名单**（`tag` 的键列由 master_sync
   的 `_sync_simple` 特判得出，这里照着对齐），且再校验一次表名与键列的标识符形态
   `^[a-z_][a-z0-9_]*$`。SQL 里唯一被拼进语句的就是这两个校验过的标识符，
   `tenant_id / codes / kind` 全部走绑定参数。
③ **往来单位必须带 roles 过滤**：客户/供应商/物流同落 `biz_party`，同码不同身份是
   合法的（见 master_sync 的注释）。不带 roles 会跨身份误删。
④ **只更新 `deleted = 0` 的行**：幂等，重复调用第二次影响 0 行，也绝不"复活"已删行。
⑤ **`dry_run` 只有显式 `False` 才执行**（`is not False` ⇒ 预演）：一次"忘了传参"
   的调用绝不能变成真实删数据。
⑥ **真实执行必须先写审计**：写失败就中止，一行都不改；执行后回填 `affected`。
⑦ **单次上限 5000**：超限**报错**，不截断（截断会让人以为都处理了）。
⑧ **"看不见" ≠ "已删除"**：源端权限收窄、分页截断、源接口口径变化、分类节点与叶子
   混排……都会让资料"看不见"。所以本模块只产出候选，删与不删由人确认。
════════════════════════════════════════════════════════════════════════

## 已知误判边界（返回结果里都会如实标记，调用方不得忽略）

* `truncated=true`（单类源端超过 20 万条 / 翻页超过 20 页）：源端只看到了一部分，
  `missing` 里必然混着"其实还在、只是没翻到"的编码 ⇒ **不得据此判定删除**；
* 源端**权限收窄**（账号看不到某些档案）会让整类资料大量"缺失"，这类扫描结果
  通常表现为 `sourceCount` 断崖式下降 —— 看数字先看源端总数；
* 分类树接口只返回**当前层**（商品分类），这里没有做逐层 BFS 展开，`category`
  因此**不在支持范围**（它不是平铺档案，且没有被列为目标）；
* `tag` 源端按位掩码编码、本地落的是"20 个标准槽位 + 标签名"，编码与名称都可能
  对不齐（见 master_sync 的 `tag_code` 说明）⇒ tag 的差集**仅供参考**。
"""
from __future__ import annotations

import json
import re
from typing import Any, Dict, List, Optional, Tuple

from loguru import logger

from .db import get_config_by_id, get_session_factory

# 单次软删的编码上限：见模块文档 ⑦
MAX_CODES = 5000

# 单个 kind 的差集样例最多回几条（够人工抽查即可）
DEFAULT_SAMPLE = 50

# 默认最多扫几类资料（8 类全翻一遍等于又跑一次资料全量同步）
DEFAULT_MAX_KINDS = 8

# 源端单类资料超过这个条数就标记 truncated（20 万条，实测最大的是商品条码 6138）
SOURCE_TRUNCATE_ROWS = 200_000

# 标识符校验：表名与键列都会拼进 SQL（PG 不接受标识符走绑定参数）
_IDENT_RE = re.compile(r"^[a-z_][a-z0-9_]*$")

# 支持的资料类型（**白名单**）。顺序即默认扫描顺序：档案量大、最常被删的在前。
MASTER_KINDS: Tuple[str, ...] = (
    "goods", "customer", "supplier", "logistics",
    "store", "brand", "unit", "region", "tag",
)

# kind → 源记录里用于取"业务编码"的字段（**必须与 TARGETS 的键列同口径**）。
#   · goods → `code` → erp_product.product_code
#   · customer/supplier/logistics → `code` → biz_party.party_code（+ roles）
#   · store → `code` → erp_warehouse.warehouse_code
#   · brand → `fullname` → erp_product_brand.brand_name（品牌没有独立编码，名称即键）
#   · unit → `fullname` → erp_product_unit_dict.unit_name（同上）
#   · region → `rid` → erp_customer_region.region_code（源侧区域编号字段叫 rid）
#   · tag → `fullname` → erp_mall_tag.tag_code（见下方 SPECIAL_TARGETS 的说明）
SOURCE_CODE_FIELDS: Dict[str, Tuple[str, ...]] = {
    "goods": ("code",),
    "customer": ("code",),
    "supplier": ("code",),
    "logistics": ("code",),
    "store": ("code",),
    "brand": ("fullname",),
    "unit": ("fullname",),
    "region": ("rid", "code"),
    # tag 的真实落点见 SPECIAL_TARGETS：本字段只用于"源端编码全集"
    "tag": ("fullname",),
}

# kind → （目标表, 键列, roles 过滤值）
#
# ⚠️ 表名/键列**正常情况**取 `core.master_sync.TARGETS`（同一份事实只能有一份）；
#    这里只登记 TARGETS 表达不了的两件事：
#      · roles —— 往来单位三种身份同表，删除必须限定身份，否则同码不同身份会一起被删；
#      · tag  —— `TARGETS` 里根本没有 tag（master_sync 在 `_sync_simple` 里特判：
#                表 erp_mall_tag / 键 tag_code），且本地标签是"标准槽位 TAG_1..TAG_20 +
#                真实标签名"，源端的 `gtid` 只在"槽位用尽"时才被写进 tag_code。
#                因此 tag 的键列这里对齐到 `tag_name`（源 `fullname`）——
#                **这是有意的偏离，差集只能当参考**（见模块文档"已知误判边界"）。
SPECIAL_TARGETS: Dict[str, Tuple[str, str, Optional[str]]] = {
    "customer": ("biz_party", "party_code", "CUSTOMER"),
    "supplier": ("biz_party", "party_code", "SUPPLIER"),
    "logistics": ("biz_party", "party_code", "LOGISTICS"),
    "tag": ("erp_mall_tag", "tag_name", None),
}


# ══════════════════════════════════════════════════════════════════
# 白名单解析
# ══════════════════════════════════════════════════════════════════


def resolve_target(kind: str) -> Tuple[Optional[str], Optional[str], Optional[str], Optional[str]]:
    """
    kind → `(表名, 键列, roles 过滤值, 错误信息)`。

    <p>前三项任一为 None 时，第四项说明原因（调用方把它写进该类的 `error`，
    永远不要在这里抛异常 —— 扫描/删除的入口都不该因为"某个 kind 认不出"而整体失败）。</p>

    <p>表名与键列都会拼进 SQL，所以除了"来自白名单常量"之外，还要再挡一道标识符正则：
    常量被人改坏（比如写成 `biz_party; DROP ...`）时也不会走到 SQL。</p>
    """
    k = str(kind or "").strip()
    if not k:
        return None, None, None, "缺少 kind"
    if k not in MASTER_KINDS:
        return None, None, None, (
            f"不支持删除传播的资料类型: {k}（仅支持 {', '.join(MASTER_KINDS)}）")

    special = SPECIAL_TARGETS.get(k)
    if special:
        table, keycol, roles = special
    else:
        try:
            from .master_sync import TARGETS

            target = TARGETS.get(k)
        except Exception as e:                          # noqa: BLE001
            return None, None, None, f"加载资料表映射失败: {str(e)[:160]}"
        if not target:
            return None, None, None, f"资料类型 {k} 在 master_sync.TARGETS 里没有目标表"
        table, keycol, _pairs = target
        roles = None

    table = str(table or "")
    keycol = str(keycol or "")
    if not _IDENT_RE.match(table):
        return None, None, None, f"资料 {k} 映射到的表名不合法: {table!r}"
    if not _IDENT_RE.match(keycol):
        return None, None, None, f"资料 {k} 的幂等键列不合法: {keycol!r}"
    return table, keycol, roles, None


def supported_kinds() -> List[Dict[str, Any]]:
    """支持的资料类型清单（含表名/键列/是否按 roles 过滤），供文档与接口自检。"""
    out: List[Dict[str, Any]] = []
    for k in MASTER_KINDS:
        table, keycol, roles, err = resolve_target(k)
        out.append({"kind": k, "table": table, "keyCol": keycol,
                    "roles": roles, "error": err})
    return out


def normalize_codes(codes: Any) -> Tuple[List[str], List[str]]:
    """
    清洗编码列表：去重 → 只留非空字符串。

    Returns:
        `(干净的编码列表, 被丢弃的原始项)` —— 丢弃项回给调用方看，
        让"我传了 10 个只处理了 7 个"有明确解释，而不是静默吞掉。

    <p>资料编码可以是字母数字（如商品 `SP001`、单位 `kg`），所以这里**不**像单据
    主键那样要求纯数字；只拒绝 None / 空串 / 纯空白 / 非标量（dict/list）。</p>
    """
    kept: List[str] = []
    dropped: List[str] = []
    seen: set = set()
    for raw in codes or []:
        if isinstance(raw, bool) or raw is None:
            dropped.append(str(raw)[:64])
            continue
        if isinstance(raw, float) and raw.is_integer():
            raw = int(raw)
        if isinstance(raw, (dict, list, tuple, set)):
            dropped.append(str(raw)[:64])
            continue
        s = str(raw).strip()
        if not s:
            dropped.append("")
            continue
        if s in seen:
            continue
        seen.add(s)
        kept.append(s[:128])
    return kept, dropped


def _norm_code(value: Any) -> Optional[str]:
    """源侧/本地编码统一成字符串形态做集合差（去空白、去 `.0`、忽略纯 0）。"""
    if value is None:
        return None
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    s = str(value).strip()
    if not s or s in ("0", "None", "null", "undefined"):
        return None
    if s.endswith(".0") and s[:-2].lstrip("-").isdigit():
        s = s[:-2]
    return s


# ══════════════════════════════════════════════════════════════════
# ① 扫描（只读，一行都不写）
# ══════════════════════════════════════════════════════════════════


async def _source_codes(client, kind: str) -> Dict[str, Any]:
    """
    翻源端某一类资料的**编码全集**（只读）。

    Returns:
        `{"codes": set, "count": int, "truncated": bool, "error": str|None}`
    """
    fields = SOURCE_CODE_FIELDS.get(kind) or ("code",)
    try:
        from .master_sync import _fetch_all

        rows = await _fetch_all(client, kind)
    except Exception as e:                              # noqa: BLE001 - 单类失败不整体失败
        return {"codes": set(), "count": 0, "truncated": False,
                "error": f"拉取源端资料失败: {type(e).__name__}: {str(e)[:300]}"}

    if not isinstance(rows, list):
        return {"codes": set(), "count": 0, "truncated": False,
                "error": f"源端返回类型异常: {type(rows).__name__}"}

    codes: set = set()
    for row in rows:
        if not isinstance(row, dict):
            continue
        for f in fields:
            got = _norm_code(row.get(f))
            if got:
                codes.add(got)
                break
    truncated = len(rows) >= SOURCE_TRUNCATE_ROWS or not codes
    if not codes:
        # 一条编码都没取到：可能是源端为空，但更可能是字段名/权限出了问题。
        # 这时"本地全集 - 空集 = 本地全集"，差集会把整类档案报成缺失 —— 必须当成错误。
        return {"codes": codes, "count": 0, "truncated": False,
                "error": f"源端未返回任何可用编码（字段 {', '.join(fields)}），无法对账"}
    return {"codes": codes, "count": len(codes), "truncated": truncated, "error": None}


async def _local_codes(tenant_id: int, table: str, keycol: str,
                       roles: Optional[str]) -> Dict[str, Any]:
    """
    查本地档案表的**编码全集**（只读）。

    <p>只取 `deleted = 0` 的行：已经被软删的行不再是候选（重复扫描不应该重复报）。
    往来单位额外带 `roles` —— 同码不同身份是合法的，不带就会跨身份误报/误删。</p>

    Returns:
        `{"codes": set, "count": int, "error": str|None}`
    """
    # 表名 / 键列此时已通过 `resolve_target` 的标识符校验 —— 这是本模块唯一拼进 SQL 的部分
    sql = f"SELECT {keycol} FROM {table} WHERE tenant_id = :tid AND deleted = 0"  # noqa: S608
    params: Dict[str, Any] = {"tid": int(tenant_id)}
    if roles:
        sql += " AND roles = :roles"
        params["roles"] = roles
    # 多取一行用于判断"本地是否被截断"：正好取满 20 万时差集同样可能失真
    sql += f" LIMIT {SOURCE_TRUNCATE_ROWS + 1}"

    try:
        from sqlalchemy import text

        async with get_session_factory()() as session:
            rows = (await session.execute(text(sql), params)).fetchall()
    except Exception as e:                              # noqa: BLE001
        return {"codes": set(), "count": 0, "truncated": False,
                "error": f"查询本地资料失败: {type(e).__name__}: {str(e)[:300]}"}

    codes = {c for c in (_norm_code(r[0]) for r in rows) if c}
    return {"codes": codes, "count": len(codes),
            "truncated": len(rows) > SOURCE_TRUNCATE_ROWS, "error": None}


def _wanted_kinds(kinds: Optional[List[str]], max_kinds: int) -> Tuple[List[str], List[str]]:
    """
    本次要扫的资料类型。

    Returns:
        `(合法的 kind 列表, 不认识的 kind 列表)` —— 不认识的直接回给调用方，
        **不兜底成全量**（"你传了个错的 kind，我就给你全扫一遍"是最坏的行为）。
    """
    if not kinds:
        return list(MASTER_KINDS)[:max_kinds], []
    if isinstance(kinds, str):
        kinds = [kinds]
    valid: List[str] = []
    unknown: List[str] = []
    for raw in kinds:
        k = str(raw or "").strip()
        if not k:
            continue
        if k not in MASTER_KINDS:
            unknown.append(k)
            continue
        if k not in valid:
            valid.append(k)
    return valid[:max_kinds], unknown


async def scan_master_deletions(
    config_id: int,
    kinds: Optional[List[str]] = None,
    max_kinds: int = DEFAULT_MAX_KINDS,
) -> Dict[str, Any]:
    """
    扫一条配置下「资料」的删除候选（**只读**）。

    Args:
        config_id: `sync_data_source.id`（取其租户与源站账号去登录）
        kinds:     只扫这几类；None = 按 `MASTER_KINDS` 顺序取前 `max_kinds` 类。
                   **传了不认识的 kind 不会被忽略成"全扫"**，会出现在 `unknownKinds`。
        max_kinds: 本次最多扫几类（上限 9 = 全量）

    Returns:
        ```
        {
          "success": bool, "error": str|None, "dryRun": True,
          "configId": 7, "tenantId": 2, "sourceType": "ql361",
          "totalMissing": 3, "unknownKinds": [],
          "results": [
            {"kind": "goods", "table": "erp_product", "keyCol": "product_code",
             "roles": null, "sourceCount": 3283, "localCount": 3285,
             "missingCount": 2, "missingSample": ["SP001", "SP002"],
             "truncated": false, "error": null}
          ]
        }
        ```

    <p>单类失败只写进该类的 `error`，其余类照常给结论；只有「配置不存在 / 登录失败」
    这类前置问题才整体 `success=False`。<b>本函数不写任何表</b>（连审计都不写 ——
    没有动作可审计）。</p>
    """
    base: Dict[str, Any] = {
        "success": False, "error": None, "dryRun": True,
        "configId": config_id, "tenantId": None, "sourceType": None,
        "totalMissing": 0, "unknownKinds": [], "results": [],
    }
    try:
        try:
            config_id_int = int(config_id)
        except (TypeError, ValueError):
            base["error"] = "config_id 必须是数字"
            return base
        base["configId"] = config_id_int
        try:
            max_kinds = max(1, min(int(max_kinds or DEFAULT_MAX_KINDS), len(MASTER_KINDS)))
        except (TypeError, ValueError):
            max_kinds = DEFAULT_MAX_KINDS

        wanted, unknown = _wanted_kinds(kinds, max_kinds)
        base["unknownKinds"] = unknown
        if not wanted:
            base["error"] = ("没有可扫描的资料类型（kinds 为空或不认识：%s）"
                             % (", ".join(unknown) or "无"))
            return base

        config = await get_config_by_id(config_id_int)
        if config is None:
            base["error"] = f"同步配置不存在: {config_id_int}"
            return base
        tenant_id = int(config.get("tenant_id") or 0)
        base["tenantId"] = tenant_id
        base["sourceType"] = config.get("source_type")
        if tenant_id <= 0:
            base["error"] = "配置的 tenant_id 非法，拒绝扫描"
            return base
        if int(config.get("status") or 0) != 1:
            base["error"] = "该同步已停用（status != 1），不允许连接源系统扫描"
            return base

        from adapters.sources import create_source

        source = create_source(
            config["source_type"],
            username=config.get("source_username") or "",
            password=config.get("source_password") or "",
            base_url=config.get("base_url") or None,
            bill_types=None,          # 资料扫描不受配置勾选影响
        )
        try:
            try:
                await source.authenticate()
            except Exception as e:                      # noqa: BLE001 - 登录失败才整体失败
                logger.warning("资料删除扫描：登录源系统失败 configId={}: {}",
                               config_id_int, str(e)[:200])
                base["error"] = f"登录源系统失败: {type(e).__name__}: {str(e)[:300]}"
                return base

            client = getattr(source, "_client", None) or getattr(source, "client", None)
            if client is None:
                base["error"] = "数据源适配器没有暴露 client，无法拉取资料"
                return base

            for kind in wanted:
                table, keycol, roles, err = resolve_target(kind)
                item: Dict[str, Any] = {
                    "kind": kind, "table": table, "keyCol": keycol, "roles": roles,
                    "sourceCount": 0, "localCount": 0, "missingCount": 0,
                    "missingSample": [], "truncated": False, "error": None,
                }
                if err:
                    item["error"] = err
                    base["results"].append(item)
                    continue

                src = await _source_codes(client, kind)
                item["sourceCount"] = int(src["count"])
                item["truncated"] = bool(src["truncated"])
                if src["error"]:
                    item["error"] = src["error"]
                    base["results"].append(item)
                    continue

                local = await _local_codes(tenant_id, table, keycol, roles)
                item["localCount"] = int(local["count"])
                if local["error"]:
                    item["error"] = local["error"]
                    base["results"].append(item)
                    continue
                if local.get("truncated"):
                    # 本地档案超过 20 万行：本地全集本身就不完整，差集只可能是"少报"，
                    # 与源端截断同样处理 —— 标记出来，别让人把它当成准确结论
                    item["truncated"] = True

                # 差集：本地有、源端这一趟没看见。**绝不据此删除**，只报告。
                missing = sorted(local["codes"] - src["codes"])
                item["missingCount"] = len(missing)
                item["missingSample"] = missing[:DEFAULT_SAMPLE]
                if item["truncated"]:
                    item["error"] = ("数据量超出本次扫描窗口（源端或本地被截断），"
                                     "missingCount 仅供参考，不可据此判定删除")
                base["totalMissing"] += item["missingCount"]
                base["results"].append(item)

            base["success"] = True
            if base["totalMissing"]:
                logger.warning(
                    "资料删除扫描：configId={} 共 {} 条本地有而源端不可见（{} 类）；"
                    "**未修改任何数据**，需人工确认后调用 "
                    "POST /api/sync/master-deletion/soft-delete",
                    config_id_int, base["totalMissing"],
                    ", ".join(r["kind"] for r in base["results"] if r["missingCount"]))
            else:
                logger.info("资料删除扫描：configId={} 未发现候选（{} 类）",
                            config_id_int, len(wanted))
            return base
        finally:
            try:
                await source.close()
            except Exception:                           # noqa: BLE001 - 关连接失败不影响结果
                pass

    except Exception as e:                              # noqa: BLE001 - 入口不抛
        logger.warning("资料删除扫描失败（不影响调度）configId={}: {}", config_id, str(e)[:200])
        base["success"] = False
        base["error"] = f"{type(e).__name__}: {str(e)[:300]}"
        return base


# ══════════════════════════════════════════════════════════════════
# ② 执行（只对显式点名的编码软删）
# ══════════════════════════════════════════════════════════════════


async def soft_delete_master(
    config_id: int,
    kind: str,
    codes: List[str],
    actor: str = "unknown",
    dry_run: bool = True,
) -> Dict[str, Any]:
    """
    对**显式传入的** `codes` 做档案表软删（`deleted = 1`）。

    <p><b>这是本模块唯一的写操作</b>，每一道闸门都是硬性的：</p>
    <ol>
      <li>`kind` 必须在白名单里，表名/键列来自 `TARGETS`（tag 特判）并通过标识符校验；</li>
      <li>`codes` 必须非空、去重后不超过 `MAX_CODES`(5000) —— 超了**报错**，不截断；</li>
      <li>只更新 `tenant_id = 配置租户 AND keycol = ANY(codes) AND deleted = 0`
          （往来单位再加 `roles`）；</li>
      <li>`dry_run` 只有**显式 False** 才执行：None / 缺省 / 空串一律按预演处理；</li>
      <li>真实执行**先写审计**（`sync_master_deletion_audit`），写失败 ⇒ 中止、一行不改；</li>
      <li>执行后回填同一行审计的 `affected`，与 UPDATE 同事务。</li>
    </ol>

    Returns:
        ```
        {"success": bool, "message": str|None, "error": str|None, "status": 200,
         "configId": 7, "tenantId": 2, "kind": "goods", "table": "erp_product",
         "keyCol": "product_code", "roles": null,
         "requested": 3, "matched": 2, "affected": 0,
         "dryRun": true, "auditId": null, "dropped": ["", "SP001"],
         "codes": ["SP002"]}
        ```
    """
    # 只有显式 False 才是真实执行：用 `is not False` 而不是 `bool(dry_run)` ——
    # 后者会把 None 变成 False，一次"忘了传参"的调用就变成真实删数据。
    dry_run = dry_run is not False
    actor = (str(actor or "").strip() or "unknown")[:128]
    result: Dict[str, Any] = {
        "success": False, "message": None, "error": None, "status": 400,
        "configId": config_id, "tenantId": None, "kind": str(kind or ""),
        "table": None, "keyCol": None, "roles": None,
        "requested": 0, "matched": 0, "affected": 0,
        "dryRun": dry_run, "auditId": None, "dropped": [], "codes": [], "actor": actor,
    }

    try:
        try:
            config_id_int = int(config_id)
        except (TypeError, ValueError):
            result["error"] = "config_id 必须是数字"
            return result

        table, keycol, roles, err = resolve_target(kind)
        if err:
            result["error"] = err
            return result
        result.update({"table": table, "keyCol": keycol, "roles": roles})

        kept, dropped = normalize_codes(codes)
        result["dropped"] = dropped
        result["requested"] = len(kept)
        if dropped:
            logger.info("资料软删：{} 个空/重复/非标量编码已忽略（前 5: {}）",
                        len(dropped), dropped[:5])
        if not kept:
            result["error"] = "codes 为空或没有合法的编码（必须是非空字符串）"
            return result
        if len(kept) > MAX_CODES:
            result["error"] = (f"codes 超过单次上限 {MAX_CODES}（本次 {len(kept)}），"
                               "请分批处理")
            return result
        result["codes"] = kept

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

        # 表名 / 键列已确认来自白名单常量并通过标识符校验 —— 本模块唯一拼进 SQL 的部分
        where = "tenant_id = :tid AND deleted = 0 AND {kc} = ANY(:codes)".format(kc=keycol)
        params: Dict[str, Any] = {"tid": tenant_id, "codes": kept}
        if roles:
            where += " AND roles = :roles"
            params["roles"] = roles
        count_sql = f"SELECT COUNT(*) FROM {table} WHERE {where}"          # noqa: S608
        update_sql = f"UPDATE {table} SET deleted = 1 WHERE {where}"       # noqa: S608

        from sqlalchemy import text

        async with get_session_factory()() as session:
            matched = int((await session.execute(text(count_sql), params)).scalar() or 0)
            result["matched"] = matched
            if dry_run:
                await session.rollback()
                result.update({"success": True, "status": 200})
                logger.info(
                    "资料软删预演（dry_run）：configId={} 租户={} 类别={} 表={} "
                    "命中 {} 行（请求 {} 个编码），**未修改任何数据**",
                    config_id_int, tenant_id, kind, table, matched, len(kept))
                return result

            # ── 审计先行：写不进去就中止（一行都不改）──
            try:
                audit_id = await _write_audit(
                    session,
                    tenant_id=tenant_id, config_id=config_id_int, kind=str(kind),
                    codes=kept, requested=len(kept), matched=matched, actor=actor,
                )
            except Exception as e:                      # noqa: BLE001
                await session.rollback()
                logger.error("资料软删审计写入失败，已中止（未修改任何数据）: {}", str(e)[:200])
                result["error"] = (
                    f"审计写入失败，已中止（未修改任何数据）：{str(e)[:200]}。"
                    "请确认已执行 V11.762.0 迁移且 sync_master_deletion_audit 可写")
                result["status"] = 500
                return result

            try:
                affected = int((await session.execute(text(update_sql), params)).rowcount or 0)
                await _finish_audit(session, audit_id, affected)
                await session.commit()
            except Exception as e:                      # noqa: BLE001
                await session.rollback()
                logger.error("资料软删执行失败（已回滚，未修改任何数据）configId={}: {}",
                             config_id_int, str(e)[:200])
                result["error"] = f"执行失败（已回滚）：{str(e)[:200]}"
                result["status"] = 500
                result["auditId"] = audit_id
                return result

        result.update({"success": True, "status": 200,
                       "affected": affected, "auditId": audit_id})
        logger.warning(
            "资料软删已执行：configId={} 租户={} 类别={} 表={} 请求 {} 个编码、命中 {} 行、"
            "实际更新 {} 行，操作人={}（auditId={}；可用 UPDATE ... SET deleted=0 人工撤回）",
            config_id_int, tenant_id, kind, table, len(kept), matched, affected,
            actor, audit_id)
        return result

    except Exception as e:                              # noqa: BLE001 - 入口函数不抛
        logger.exception("资料软删处理异常: configId={} kind={}", config_id, kind)
        result["error"] = f"{type(e).__name__}: {str(e)[:300]}"
        result["status"] = 500
        result["success"] = False
        return result


async def _write_audit(
    session,
    *,
    tenant_id: int,
    config_id: int,
    kind: str,
    codes: List[str],
    requested: int,
    matched: int,
    actor: str,
) -> int:
    """
    （内部）在**执行软删之前**写一行审计，返回 auditId。

    <p>先落一行"意图"（`affected` 留空），删完再回填 —— 进程中途被杀也能看出
    "这次打算删什么"。异常向上抛，由调用方转成"中止"。</p>
    """
    from sqlalchemy import text

    audit_id = (await session.execute(
        text("""
            INSERT INTO sync_master_deletion_audit
                (tenant_id, config_id, kind, codes, requested, matched,
                 actor, dry_run)
            VALUES
                (:tenant_id, :config_id, :kind, CAST(:codes AS jsonb),
                 :requested, :matched, :actor, FALSE)
            RETURNING id
        """),
        {
            "tenant_id": int(tenant_id),
            "config_id": int(config_id),
            "kind": (kind or "")[:32],
            "codes": json.dumps(codes, ensure_ascii=False),
            "requested": int(requested),
            "matched": int(matched),
            "actor": (actor or "unknown")[:128],
        },
    )).scalar_one()
    return int(audit_id)


async def _finish_audit(session, audit_id: int, affected: int) -> None:
    """
    （内部）回填同一行的实际影响行数。

    <p>与 UPDATE 在**同一个事务**里：回填报错则整笔软删一起回滚，
    宁可这次不删，也不留一条"说要删、不知道删没删"的悬念审计。</p>
    """
    from sqlalchemy import text

    await session.execute(
        text("UPDATE sync_master_deletion_audit SET affected = :affected WHERE id = :id"),
        {"id": int(audit_id), "affected": int(affected)},
    )


# ══════════════════════════════════════════════════════════════════
# ③ 周期扫描（调度器入口，只告警）
# ══════════════════════════════════════════════════════════════════


async def scan_and_alert_master_deletions() -> Dict[str, Any]:
    """
    每日资料删除对账：对每条「启用 + 已开启自动同步」的配置扫一遍资料差集，
    `totalMissing > 0` 就推一条 webhook 告警（**只告警，绝不删**）。

    <p>只挑 `auto_sync_enabled=1` 的配置：租户连"自动跑同步"都还没同意，
    更不该被自动去连源站翻档案全集（见 `core.db.get_auto_sync_configs`）。</p>

    <p>去重交给 `core.alerts.send_alert`（event + title 窗口去重，含跨进程标记）——
    同一批候选每天重推一次就成了噪音，久了没人再看。</p>

    Returns:
        `{"configs": int, "alerted": int, "totalMissing": int, "errors": [...]}`
    """
    from .alerts import send_alert
    from .db import get_auto_sync_configs
    from config import settings

    max_kinds = int(getattr(settings, "SYNC_MASTER_DELETE_MAX_KINDS", DEFAULT_MAX_KINDS)
                    or DEFAULT_MAX_KINDS)

    summary: Dict[str, Any] = {"configs": 0, "alerted": 0, "totalMissing": 0, "errors": []}
    try:
        configs = await get_auto_sync_configs()
    except Exception as e:                              # noqa: BLE001 - 读配置失败别抛给调度器
        logger.warning("资料删除对账：读取待扫描配置失败: {}", str(e)[:200])
        summary["errors"].append({"config": None, "error": str(e)[:200]})
        return summary

    for cfg in configs:
        config_id = int(cfg.get("id") or 0)
        if config_id <= 0:
            continue
        summary["configs"] += 1
        try:
            result = await scan_master_deletions(config_id, max_kinds=max_kinds)
        except Exception as e:                          # noqa: BLE001 - 单条配置失败不影响其它
            logger.warning("资料删除对账失败（不影响其它配置）configId={}: {}",
                           config_id, str(e)[:200])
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
            f"发现 {total_missing} 条「本地有、源端不可见」的资料"
        ]
        for item in (result.get("results") or [])[:6]:
            if not item.get("missingCount"):
                continue
            detail_lines.append(
                f"· {item['kind']}（{item.get('table')}.{item.get('keyCol')}）："
                f"{item['missingCount']} 条，样例 "
                f"{', '.join(str(x) for x in (item.get('missingSample') or [])[:5]) or '无'}"
                + ("（源端截断，仅供参考）" if item.get("truncated") else "")
            )
        detail_lines.append(
            "本告警**不删除任何数据**。原因可能是源端删除，也可能是权限收窄/分页截断/接口口径变化。"
            "人工确认后调用 POST /api/sync/master-deletion/soft-delete"
            "（需 dry_run=false 且 confirm=MASTER_SOFT_DELETE）。")

        try:
            sent = await send_alert(
                "master_deletion_candidates",
                f"资料删除候选：配置 {config_id} 有 {total_missing} 条资料源端不可见",
                "\n".join(detail_lines),
            )
            if sent:
                summary["alerted"] += 1
        except Exception as e:                          # noqa: BLE001 - 告警失败不影响扫描
            logger.warning("资料删除候选告警发送失败 configId={}: {}", config_id, str(e)[:160])

    logger.info(
        "资料删除对账完成：扫描 {} 条配置，候选合计 {} 条，发出告警 {} 条，失败 {} 条",
        summary["configs"], summary["totalMissing"], summary["alerted"],
        len(summary["errors"]))
    return summary
