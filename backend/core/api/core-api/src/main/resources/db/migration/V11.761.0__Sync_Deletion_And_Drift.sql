-- ══════════════════════════════════════════════════════════════════════════════
-- 删除传播（软删）审计 + 漂移类型变化列
--
-- 【背景一：删除传播闭环】
--   本引擎是**拉取式**同步：`fetch_page` 只会把源端**还在**的单据拉过来，源端删除/作废的
--   单据在本地永远留着，照旧参与库存、应收应付与报表计算。`core/reconcile.py` 能算出
--   「本地有、源端这一趟没看见」的主键差集，但差集只是报告，没人确认就不会有任何动作；
--   而让它自动去删，一次误判就是不可逆的数据损失（红冲、权限收窄、报表口径变化、
--   分页没翻完，都会让单据"看不见"）。
--
--   所以本次补的是「对账 → 人工确认 → 执行」闭环的最后一环：
--     · 每日 `sync_deletion_scan` 只出候选 + 告警（**只读，不写任何业务数据**）；
--     · 人工确认后调用 `POST /api/sync/deletion/soft-delete`，只对**显式点名**的
--       source_id 把业务主表 `deleted` 置 1（软删，可人工改回）；
--     · 每次真实执行前先在本表留一行审计，写不进去就**中止执行**。
--
--   【为什么审计要"先写意图、再执行"】（同 V11.760.0 的回滚清空口径）
--     这次软删是谁点的、动了哪些单据、影响多少行 —— 事故复盘第一个要问的就是这个。
--     若等删完再写，进程中途被杀就什么都不剩，恰恰是最需要留痕的情况没有痕迹。
--     因此：INSERT 时写好 target_table / source_ids / requested / matched（命中行数），
--     执行 UPDATE 后回填 affected（实际更新行数）；三者放在一起能看出
--     "传了 10 个主键、本地命中 7 行、实际更新 7 行"这类偏差。
--
--   【为什么带 dry_run 列】
--     当前实现 dry-run **不落审计**（它不改任何数据，落审计会把表灌成操作日志）。
--     保留该列是为了将来把"预览"也留痕时不必再改表 —— 与 sync_purge_audit 同口径。
--
-- 【背景二：漂移类型变化（removed / type_changed）】
--   V11.758.0 建的 `sync_schema_drift` 只记录 `added`（源端多了字段）。本次巡检补上：
--     · removed      —— 目录里有、本批（最多 500 条）的字段并集里完全没有；
--     · type_changed —— 同名但推断类型与目录 `data_type` 不一致。
--   type_changed 需要"旧类型"作基线，否则告警里只有一个新类型，读的人无从判断变了什么，
--   故补两列：
--     · old_type —— 目录里的 data_type（归一化后的类型名）
--     · new_type —— 本批推断出的类型名
--   两列对 added / removed 行留空即可（它们没有"类型变化"这回事）。
--
-- 【硬约束】
--   · 审计写入失败 ⇒ 中止软删并返回 500（宁可这次不删，也不能删了没痕迹）；
--   · 表名永远来自引擎白名单 `BILL_TYPE_TABLE_MAPPING`，本表只做记录、不驱动 SQL；
--   · 软删只更新 `deleted = 0` 的行（幂等，重复调用第二次影响 0 行）。
--
-- 【幂等】CREATE TABLE / INDEX 均带 IF NOT EXISTS；ADD COLUMN 均带 IF NOT EXISTS。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 删除传播（软删）审计 ────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS sync_deletion_audit (
    id           BIGSERIAL PRIMARY KEY,
    -- 数据归属租户（软删固定带 tenant_id，取 sync_data_source.tenant_id）
    tenant_id    BIGINT,
    -- 触发本次软删的同步配置；配置删了也保留 id（审计不跟配置级联）
    config_id    BIGINT,
    -- 单据类型（引擎侧编码，如 601）
    bill_type    VARCHAR(64),
    -- 本次点名的源主键清单（billid，JSON 数组，元素是数字；上限 5000 条）
    source_ids   JSONB,
    -- 请求的主键数（去重、剔除非法值之后的个数）
    requested    INTEGER,
    -- 本地命中行数（tenant_id + source_id 且 deleted = 0 的行数，执行前统计）
    matched      INTEGER,
    -- 实际被更新的行数（真实执行后回填；dry_run 不落审计，故非空时即为真实执行）
    affected     INTEGER,
    -- 操作人（来自请求体 actor；引擎没有登录会话，可信性由调用方保证）
    actor        VARCHAR(128),
    -- 本次是否为 dry-run 记录（当前 dry-run 不落审计，列为将来预留）
    dry_run      BOOLEAN     DEFAULT FALSE,
    -- 实际被软删的业务主表（来自 BILL_TYPE_TABLE_MAPPING 白名单，仅用于留痕与排查）
    target_table VARCHAR(128),
    create_time  TIMESTAMP   DEFAULT now()
);

-- 审计查询主路径：按租户倒序看"最近被软删过什么、谁删的"
CREATE INDEX IF NOT EXISTS idx_sync_deletion_audit_tenant_time
    ON sync_deletion_audit (tenant_id, create_time DESC);

-- 按配置 / 单据类型回查（页面"这条配置最近删过哪些单"）
CREATE INDEX IF NOT EXISTS idx_sync_deletion_audit_config
    ON sync_deletion_audit (config_id, bill_type, create_time DESC);

COMMENT ON TABLE  sync_deletion_audit              IS '删除传播（软删）审计：谁、何时、按哪些 source_id 软删了哪张业务主表、影响多少行';
COMMENT ON COLUMN sync_deletion_audit.source_ids   IS '本次点名的源主键清单（billid，JSON 数字数组；引擎去重并只接受数字）';
COMMENT ON COLUMN sync_deletion_audit.requested    IS '请求的主键数（去重、剔除非法值之后的个数）';
COMMENT ON COLUMN sync_deletion_audit.matched      IS '本地命中行数（执行前统计：tenant_id + source_id 且 deleted = 0）';
COMMENT ON COLUMN sync_deletion_audit.affected     IS '实际更新行数（执行后回填）';
COMMENT ON COLUMN sync_deletion_audit.actor        IS '操作人标识（请求体 actor 传入）';
COMMENT ON COLUMN sync_deletion_audit.dry_run      IS '是否 dry-run（当前 dry-run 不落审计，列为将来预留）';
COMMENT ON COLUMN sync_deletion_audit.target_table IS '被软删的业务主表（来自 BILL_TYPE_TABLE_MAPPING 白名单）';

-- ── ② 漂移：类型变化的两列（供 change_type='type_changed' 使用）────────────────
ALTER TABLE sync_schema_drift ADD COLUMN IF NOT EXISTS old_type varchar(64);
ALTER TABLE sync_schema_drift ADD COLUMN IF NOT EXISTS new_type varchar(64);

COMMENT ON COLUMN sync_schema_drift.old_type IS '类型变化前（目录 sync_source_schema_field.data_type，归一化后）；仅 type_changed 行有值';
COMMENT ON COLUMN sync_schema_drift.new_type IS '类型变化后（本批字段并集推断出的类型名）；仅 type_changed 行有值';
COMMENT ON COLUMN sync_schema_drift.change_type IS '漂移类型：added（源端新增）/removed（并集里不再出现）/type_changed（同名异型）';
