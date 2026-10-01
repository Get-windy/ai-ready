-- ============================================================
-- 库存表的「唯一键 + 乐观锁」补齐（审计 A1 / A8）
--
-- ## 为什么必须做（代码形态证据）
--
-- `erp_stock` 是「租户 × 商品 × 仓库」的**仓库级汇总账**（库位/批次维度在 `wms_inventory`，
-- 见 InventoryServiceImpl 的镜像注释「同事务；库位/批次维度丢弃」；实测 1865 行里
-- batch_no 全为 NULL，也印证了这一点）。但这张表此前：
--
--   1. **没有任何唯一约束**（`pg_indexes` 只有主键与 is_initial 普通索引）
--      ⇒ 两个并发请求同时首笔入库会各插一行，之后 `getStockDetail()` 用的
--        `getOne()` 命中多行直接抛 TooManyResultsException（页面 500），
--        且两行各自累加，账面永久错（审计 A8）。
--   2. **没有版本列**：所有增减都是「读出数量 → 加减 → updateById」的读改写
--      ⇒ 并发下后写者静默覆盖先写者（lost update），表现为少扣 / 超卖且**无任何报错**（审计 A1）。
--
-- 对照 WMS 轨：`wms_inventory` **本来就有 version 列**且写路径统一走
-- `SELECT ... FOR UPDATE`；ERP 轨这张汇总账一直没有补齐，是双轨里较弱的一侧。
--
-- ## 本迁移做三件事
--
--   ① 合并已存在的重复行（保留 id 最小的一行，数量取组内合计；其余**逻辑删除**，不物理删，
--      保留痕迹可追）；
--   ② 建**部分唯一索引**：只对 `deleted = 0` 生效 —— 兼容逻辑删除语义
--      （已删行不参与约束，历史脏行不会被误判成冲突）；
--   ③ 补 `version` 列（默认 0）供 MyBatis-Plus `OptimisticLockerInnerInterceptor` 使用
--      （插件已在 MyBatisPlusConfig#mybatisPlusInterceptor 注册）。
--
-- 幂等：IF NOT EXISTS + 幂等 UPDATE，重复执行无副作用。
-- 注意：`available_quantity` / `frozen_quantity` / `safety_stock` 等列在部分环境可能为 NULL，
--       合并时一律 COALESCE 后再相加。
-- ============================================================

-- ① 合并重复行（顺序不能颠倒：先归集数量、再逻辑删除被合并行）
--   注意 agg 的口径是「deleted = 0 且该三元组有多行」——
--   若先删再聚合，HAVING 就再也匹配不到任何组，数量会被静默丢掉。
WITH agg AS (
    SELECT tenant_id,
           product_id,
           warehouse_id,
           MIN(id)                              AS keep_id,
           SUM(COALESCE(quantity, 0))           AS sum_quantity,
           SUM(COALESCE(available_quantity, 0)) AS sum_available,
           SUM(COALESCE(frozen_quantity, 0))    AS sum_frozen
      FROM erp_stock
     WHERE deleted = 0
     GROUP BY tenant_id, product_id, warehouse_id
    HAVING COUNT(*) > 1
)
UPDATE erp_stock s
   SET quantity           = a.sum_quantity,
       available_quantity = a.sum_available,
       frozen_quantity    = a.sum_frozen,
       update_time        = NOW()
  FROM agg a
 WHERE s.id = a.keep_id;

-- ①' 被合并的重复行逻辑删除（组内按 id 升序，第 2 行起）
WITH ranked AS (
    SELECT id,
           ROW_NUMBER() OVER (PARTITION BY tenant_id, product_id, warehouse_id ORDER BY id) AS rn
      FROM erp_stock
     WHERE deleted = 0
)
UPDATE erp_stock s
   SET deleted = 1,
       update_time = NOW()
  FROM ranked r
 WHERE s.id = r.id
   AND r.rn > 1;

-- ② 部分唯一索引：同一租户 + 商品 + 仓库只允许一行未删除库存
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_stock_tenant_product_warehouse
    ON erp_stock (tenant_id, product_id, warehouse_id)
 WHERE deleted = 0;

COMMENT ON INDEX uk_erp_stock_tenant_product_warehouse IS
    '同一租户+商品+仓库只允许一行未删除库存（erp_stock 是仓库级汇总账，批次/库位维度在 wms_inventory）。'
    '并发首笔入库由本索引兜底，不会插出重复行';

-- ③ 乐观锁版本列（Stock.version 上的 @Version 与之对应）
ALTER TABLE erp_stock ADD COLUMN IF NOT EXISTS version INTEGER NOT NULL DEFAULT 0;

COMMENT ON COLUMN erp_stock.version IS
    '乐观锁版本号（MyBatis-Plus @Version）。库存写路径必须走读改写，没有它并发下会静默丢更新（少扣/超卖）';

-- ============================================================
-- 自检：只断言「不变量」，不断言行数快照（行数会被并行会话的 E2E 数据改变）
-- ============================================================
DO $$
DECLARE
    dup_cnt   INTEGER;
    has_col   INTEGER;
    has_index INTEGER;
BEGIN
    -- 不变量 1：deleted = 0 的行里不允许存在 (tenant_id, product_id, warehouse_id) 重复
    SELECT COUNT(*) INTO dup_cnt
      FROM (
        SELECT 1 FROM erp_stock WHERE deleted = 0
         GROUP BY tenant_id, product_id, warehouse_id
        HAVING COUNT(*) > 1
      ) t;
    IF dup_cnt > 0 THEN
        RAISE EXCEPTION '库存唯一性不变量被破坏：仍有 % 组重复的 (tenant_id, product_id, warehouse_id)', dup_cnt;
    END IF;

    -- 不变量 2：version 列存在且没有 NULL
    SELECT COUNT(*) INTO has_col
      FROM information_schema.columns
     WHERE table_name = 'erp_stock' AND column_name = 'version' AND is_nullable = 'NO';
    IF has_col = 0 THEN
        RAISE EXCEPTION 'erp_stock.version 列缺失或允许 NULL';
    END IF;

    -- 不变量 3：唯一索引存在
    SELECT COUNT(*) INTO has_index
      FROM pg_indexes
     WHERE tablename = 'erp_stock' AND indexname = 'uk_erp_stock_tenant_product_warehouse';
    IF has_index = 0 THEN
        RAISE EXCEPTION 'uk_erp_stock_tenant_product_warehouse 索引未建立';
    END IF;

    RAISE NOTICE '库存唯一键 + 乐观锁迁移自检通过';
END $$;
