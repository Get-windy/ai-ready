-- ══════════════════════════════════════════════════════════════════════════════
-- 资料（基础资料）删除传播审计
--
-- 【背景】
--   V11.761.0 的 `sync_deletion_audit` 解决的是**单据**的删除传播（按 bill_type +
--   源主键 billid 软删业务主表）。但「资料」是另一套：
--     · 商品/客户/供应商/物流/仓库/品牌/单位/区域/标签 落的是**档案表**，同步走
--       `core/master_sync.py`，幂等键是**业务编码**（不是 billid）；
--     · 它们不进 `sync_records`，所以单据那套对账永远看不到资料；
--     · 于是源端删了一个客户/商品，本地档案照旧存在、单据还能继续选到它。
--
--   本次补上资料的「对账 → 人工确认 → 执行」闭环（见 core/master_deletion.py）：
--     · 每日 `sync_master_deletion_scan` 只翻源端编码全集做差集 + 告警（**只读**）；
--     · 人工确认后调用 `POST /api/sync/master-deletion/soft-delete`，只对**显式点名**
--       的编码把档案行 `deleted` 置 1（软删，可人工改回）；
--     · 每次真实执行前先在本表留一行审计，写不进去就**中止执行**。
--
--   【为什么和单据审计分表】
--     两者维度不同（bill_type + source_ids vs kind + codes），混在一张表里
--     `bill_type`/`kind` 二选一、`source_ids`/`codes` 二选一，查询与告警文案立刻变糊。
--     分表后「最近被软删过哪些资料」是一次简单的 (tenant_id, kind) 查询。
--
--   【为什么审计要"先写意图、再执行"】（与 V11.760.0 / V11.761.0 同口径）
--     这次软删是谁点的、动了哪类资料、影响多少行 —— 事故复盘第一个要问的就是这个。
--     若等删完再写，进程中途被杀就什么都不剩。因此：INSERT 时写好 codes / requested /
--     matched（命中行数），执行 UPDATE 后回填 affected（实际更新行数）；
--     三者放在一起能看出"传了 10 个编码、本地命中 7 行、实际更新 7 行"这类偏差。
--
-- 【硬约束】
--   · 审计写入失败 ⇒ 中止软删并返回 500（宁可这次不删，也不能删了没痕迹）；
--   · 表名/键列永远来自引擎白名单（master_sync.TARGETS + 校验后的标识符），
--     本表只做记录、不驱动 SQL；
--   · 软删只更新 `deleted = 0` 的行（幂等，重复调用第二次影响 0 行）。
--
-- 【幂等】CREATE TABLE / INDEX 均带 IF NOT EXISTS。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS sync_master_deletion_audit (
    id           BIGSERIAL PRIMARY KEY,
    -- 数据归属租户（软删固定带 tenant_id，取 sync_data_source.tenant_id）
    tenant_id    BIGINT,
    -- 触发本次软删的同步配置；配置删了也保留 id（审计不跟配置级联）
    config_id    BIGINT,
    -- 资料类型（引擎侧编码：goods/customer/supplier/logistics/store/brand/unit/region/tag）
    kind         VARCHAR(32),
    -- 本次点名的资料编码清单（JSON 字符串数组；上限 5000 条）
    codes        JSONB,
    -- 请求的编码数（去重、剔除空值之后的个数）
    requested    INTEGER,
    -- 本地命中行数（tenant_id + 编码 且 deleted = 0 的行数，执行前统计）
    matched      INTEGER,
    -- 实际被更新的行数（真实执行后回填）
    affected     INTEGER,
    -- 操作人（来自请求体 actor；引擎没有登录会话，可信性由调用方保证）
    actor        VARCHAR(128),
    -- 是否 dry-run 记录（当前 dry-run 不落审计，列为将来预留）
    dry_run      BOOLEAN     DEFAULT FALSE,
    create_time  TIMESTAMP   DEFAULT now()
);

-- 审计查询主路径：按租户倒序看"最近被软删过哪些资料、谁删的"
CREATE INDEX IF NOT EXISTS idx_sync_master_deletion_audit_tenant_time
    ON sync_master_deletion_audit (tenant_id, create_time DESC);

-- 按配置 / 资料类型回查（页面"这条配置最近删过哪些客户/商品"）
CREATE INDEX IF NOT EXISTS idx_sync_master_deletion_audit_config_kind
    ON sync_master_deletion_audit (config_id, kind, create_time DESC);

COMMENT ON TABLE  sync_master_deletion_audit            IS '资料删除传播（软删）审计：谁、何时、按哪些编码软删了哪类资料、影响多少行';
COMMENT ON COLUMN sync_master_deletion_audit.kind       IS '资料类型：goods/customer/supplier/logistics/store/brand/unit/region/tag';
COMMENT ON COLUMN sync_master_deletion_audit.codes      IS '本次点名的资料编码清单（JSON 字符串数组）';
COMMENT ON COLUMN sync_master_deletion_audit.requested  IS '请求的编码数（去重、剔除空值之后的个数）';
COMMENT ON COLUMN sync_master_deletion_audit.matched    IS '本地命中行数（执行前统计：tenant_id + 编码 且 deleted = 0）';
COMMENT ON COLUMN sync_master_deletion_audit.affected   IS '实际更新行数（执行后回填）';
COMMENT ON COLUMN sync_master_deletion_audit.actor      IS '操作人标识（请求体 actor 传入）';
COMMENT ON COLUMN sync_master_deletion_audit.dry_run    IS '是否 dry-run（当前 dry-run 不落审计，列为将来预留）';
