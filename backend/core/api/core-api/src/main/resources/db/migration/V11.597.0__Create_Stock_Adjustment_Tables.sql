-- ============================================================
-- 库存调整单（第三批整改指令 T2 / 拍板 D2）
--
-- ## 一、为什么需要它
--
-- 库存有三种语义，此前缺第三种：
--   ① 事件式（业务发生）—— `increaseStock` / `decreaseStock` 传**增减量**；
--   ② 盘点式（本期实存）—— 盘点单过账，传**实盘绝对量**；
--   ③ **镜像式（外部系统的绝对量）** —— 此前**没有单据**：`sync-engine/core/master_sync.py`
--      直接 `UPDATE erp_stock`，是一条**绕过唯一写入口、无单据、无审计**的旁路
--      （2026-10-01 审计 R2/R4 的现场就是这条路径）。
--
-- 成熟系统（Odoo inventory adjustment / SAP physical inventory document / 金蝶库存调整单）
-- 对"外部实盘/绝对量"都走**调整单**语义：先成单、再过账。本迁移建这两张表。
--
-- ## 二、幂等键的分层（与设计文档 §7-1 一致）
--
--   · 主表唯一键 `(tenant_id, idempotency_key)`，`idempotency_key = source|source_batch|warehouse_id`
--     ⇒ 一次同步的"整仓一张单"，重复同步同一批次不会产生第二张单；
--   · 明细唯一键 `(tenant_id, adjustment_id, product_id)` ⇒ 同单同商品只有一行。
--
-- ## 三、权限码（先补种子，再补注解 —— 本仓铁律）
--
--   新增 `stock:adjustment:{create,list,detail,post}` 四个码，`module_code='warehouse'`。
--   ⚠️ 归属必须是 `warehouse`：租户超管的权限集是**按已开通模块动态算**的
--   （`SysPermissionMapper.selectCodesByTenantModules`），归错模块 = 业务租户永远取不到
--   （T6 的 403 就是这个坑）。
--
-- 幂等：CREATE TABLE IF NOT EXISTS + 条件插入 + 自检只断言不变量。
-- 回滚：DROP TABLE 两张 + 删四个权限码（代码侧同步回滚）。
-- ============================================================

-- ① 体检：报告是否已存在（NOTICE，不中断）
DO $$
DECLARE
    v_exists INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_exists FROM information_schema.tables
     WHERE table_schema = 'public' AND table_name IN ('erp_stock_adjustment', 'erp_stock_adjustment_item');
    RAISE NOTICE '体检：erp_stock_adjustment(-item) 已存在的表数=%（2 表示已建过，本迁移幂等）', v_exists;
    SELECT COUNT(*) INTO v_exists FROM sys_permission
     WHERE permission_code LIKE 'stock:adjustment:%' AND deleted = 0;
    RAISE NOTICE '体检：stock:adjustment:* 权限码已存在=% 条', v_exists;
END $$;

-- ② 建表：主表
CREATE TABLE IF NOT EXISTS erp_stock_adjustment (
    id                BIGINT       PRIMARY KEY,
    tenant_id         BIGINT       NOT NULL,
    -- 可空：同步引擎（Python）直插**草稿**时拿不到 Java 侧的号段，留空由过账时补号
    -- （`StockAdjustmentServiceImpl.post` 发现为空就用 biz_number_sequence 取 KCTZ- 号）。
    adjust_no         VARCHAR(64),
    source            VARCHAR(32)  NOT NULL,
    source_batch      VARCHAR(64)  NOT NULL,
    adjust_reason     VARCHAR(32)  NOT NULL,
    warehouse_id      BIGINT       NOT NULL,
    warehouse_name    VARCHAR(200),
    status            VARCHAR(16)  NOT NULL DEFAULT 'DRAFT',
    idempotency_key   VARCHAR(160) NOT NULL,
    item_count        INTEGER      NOT NULL DEFAULT 0,
    diff_quantity     NUMERIC(18,4) NOT NULL DEFAULT 0,
    diff_cost_amount  NUMERIC(18,2),
    posted_at         TIMESTAMP,
    posted_by         BIGINT,
    remark            VARCHAR(500),
    deleted           INTEGER      NOT NULL DEFAULT 0,
    create_time       TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_time       TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    create_by         BIGINT,
    update_by         BIGINT
);
COMMENT ON TABLE  erp_stock_adjustment IS '库存调整单（绝对量语义；同步镜像/手工/盘点差异）';
COMMENT ON COLUMN erp_stock_adjustment.source IS 'QL361_SYNC / MANUAL / STOCKTAKE';
COMMENT ON COLUMN erp_stock_adjustment.idempotency_key IS '幂等键 = source|source_batch|warehouse_id';

CREATE UNIQUE INDEX IF NOT EXISTS uk_stock_adj_tenant_key
    ON erp_stock_adjustment (tenant_id, idempotency_key) WHERE deleted = 0;

-- ③ 建表：明细
CREATE TABLE IF NOT EXISTS erp_stock_adjustment_item (
    id                BIGINT        PRIMARY KEY,
    tenant_id         BIGINT        NOT NULL,
    adjustment_id     BIGINT        NOT NULL,
    product_id        BIGINT        NOT NULL,
    product_code      VARCHAR(100),
    product_name      VARCHAR(200),
    qty_before        NUMERIC(18,4) NOT NULL DEFAULT 0,
    qty_after         NUMERIC(18,4) NOT NULL,
    diff_qty          NUMERIC(18,4) NOT NULL DEFAULT 0,
    unit_cost         NUMERIC(18,6),
    diff_cost_amount  NUMERIC(18,2),
    applied           BOOLEAN       NOT NULL DEFAULT FALSE,
    fail_reason       VARCHAR(500),
    deleted           INTEGER       NOT NULL DEFAULT 0,
    create_time       TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_time       TIMESTAMP     DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  erp_stock_adjustment_item IS '库存调整单明细（账面量→绝对量）';
COMMENT ON COLUMN erp_stock_adjustment_item.qty_before IS '过账时从 erp_stock 行锁读到 的账簿数量';
COMMENT ON COLUMN erp_stock_adjustment_item.qty_after  IS '来源报的绝对量（同步镜像值/实盘值）';

CREATE UNIQUE INDEX IF NOT EXISTS uk_stock_adj_item_tenant_doc_product
    ON erp_stock_adjustment_item (tenant_id, adjustment_id, product_id) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_stock_adj_item_doc ON erp_stock_adjustment_item (adjustment_id);

-- ④ 权限码（先补种子；module_code 必须是 warehouse，见文件头 §三）
INSERT INTO sys_permission (id, permission_name, permission_code, permission_type, path, method,
                            sort, module_code, status, visible, tenant_id, deleted, create_time, update_time)
SELECT v.id, v.name, v.code, 3, v.path, v.method, v.sort, 'warehouse', 0, 1, 0, 0, NOW(), NOW()
  FROM (VALUES
        (102700::BIGINT, '库存/库存调整单/新建', 'stock:adjustment:create', '/api/erp/stock/adjustment',      'POST', 1297),
        (102701::BIGINT, '库存/库存调整单/查询', 'stock:adjustment:list',   '/api/erp/stock/adjustment/page', 'GET',  1298),
        (102702::BIGINT, '库存/库存调整单/详情', 'stock:adjustment:detail', '/api/erp/stock/adjustment/{id}', 'GET',  1299),
        (102703::BIGINT, '库存/库存调整单/过账', 'stock:adjustment:post',   '/api/erp/stock/adjustment/{id}/post', 'POST', 1300)
       ) AS v(id, name, code, path, method, sort)
 WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- ⑤ 变更留痕
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT 'erp_stock_adjustment(-item)（T2 库存调整单）',
       '(CREATE TABLE + 4 permission)',
       2,
       'SUCCESS',
       'D2：外部绝对量不再直写 erp_stock，改走"调整单 → 过账走唯一写入口"；'
       '幂等键 (tenant_id, idempotency_key)，unique 明细 (tenant_id, adjustment_id, product_id)；'
       '新增 stock:adjustment:{create,list,detail,post}，module_code=warehouse',
       NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM biz_migration_log
     WHERE source_table = 'erp_stock_adjustment(-item)（T2 库存调整单）'
       AND target_table = '(CREATE TABLE + 4 permission)'
);

-- ============================================================
-- ⑥ 自检：只断言不变量
-- ============================================================
DO $$
DECLARE
    v_tables INTEGER;
    v_idx    INTEGER;
    v_perm   INTEGER;
    v_bad    INTEGER;
BEGIN
    -- 不变量 1：两张表都在
    SELECT COUNT(*) INTO v_tables FROM information_schema.tables
     WHERE table_schema = 'public' AND table_name IN ('erp_stock_adjustment', 'erp_stock_adjustment_item');
    IF v_tables <> 2 THEN
        RAISE EXCEPTION '自检失败：库存调整单表只建立了 % 张（期望 2）', v_tables;
    END IF;

    -- 不变量 2：两个唯一索引都在
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE schemaname = 'public'
       AND indexname IN ('uk_stock_adj_tenant_key', 'uk_stock_adj_item_tenant_doc_product');
    IF v_idx <> 2 THEN
        RAISE EXCEPTION '自检失败：唯一索引只建立了 % 个（期望 2）', v_idx;
    END IF;

    -- 不变量 3：四个权限码都在，且 module_code 必须是 warehouse
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE permission_code IN ('stock:adjustment:create', 'stock:adjustment:list',
                               'stock:adjustment:detail', 'stock:adjustment:post')
       AND deleted = 0 AND module_code = 'warehouse' AND status = 0;
    IF v_perm <> 4 THEN
        RAISE EXCEPTION '自检失败：stock:adjustment:* 只登记了 % 个（期望 4，且 module_code=warehouse）', v_perm;
    END IF;

    -- 不变量 4：明细的 qty_after 必填（NOT NULL 且不是默认 0 的占位列）
    SELECT COUNT(*) INTO v_bad FROM information_schema.columns
     WHERE table_name = 'erp_stock_adjustment_item' AND column_name = 'qty_after' AND is_nullable = 'NO';
    IF v_bad <> 1 THEN
        RAISE EXCEPTION '自检失败：erp_stock_adjustment_item.qty_after 必须 NOT NULL';
    END IF;

    RAISE NOTICE 'V11.597.0 自检通过：库存调整单两张表 + 两个唯一索引 + 4 个权限码就位';
END $$;
