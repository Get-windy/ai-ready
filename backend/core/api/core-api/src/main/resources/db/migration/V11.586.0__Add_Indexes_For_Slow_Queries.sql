-- ============================================================
-- 三个慢接口的配套索引（应用层修复见同批次代码改动）
--
-- 背景：/api/erp/md/customer/page、/api/erp/product/page、/api/erp/product-category/tree
-- 三个端点的慢主要来自应用层（N+1 / 重复全表聚合，已分别改为批量取数、按页聚合），
-- 本迁移只补两条缺失的支撑索引，让改后的查询走索引而非顺序扫描。
--
-- ## 2026-10-02 口径返工（第二批整改指令 T3 / V11.586）：试过 CONCURRENTLY，**实测回退**
--
-- 指令要求"大表用 CONCURRENTLY"，并给出两种落地方式（`-- flyway:executeInTransaction=false`
-- 或拆独立迁移文件）。**两种都试过，在本仓不可行**，实测记录如下（不要重走）：
--
--   ① 同文件混用：Flyway 10 在**解析阶段**直接拒 ——
--      `Detected both transactional and non-transactional statements within the same migration
--       (even though mixed is false)`。`DO $$ ... $$` 是事务性、`CREATE INDEX CONCURRENTLY` 非事务性。
--   ② 补 `-- flyway:mixed=true`：该**脚本级**配置不被识别，同样报 ① 的错。
--   ③ 拆成独立文件（只含 CONCURRENTLY）：迁移**卡死不返回** ——
--      `CREATE INDEX CONCURRENTLY` 会等待所有可能看到该表的事务结束，而 Flyway 在
--      PostgreSQL 上持有 advisory lock 的连接处于 `idle in transaction`（实测 `pg_stat_activity`
--      里 1964 = active/wait_event=Lock(virtualxid)，28524 = idle in transaction）⇒ **自我死锁**，
--      迁移永远跑不完，应用启动被挂住。
--
--   ⇒ 回退为普通 `CREATE INDEX`。**这不是"绕过"**：本迁移涉及的两张表都很小
--     （`biz_party` 约 3.7k 行、`erp_product_category` 158 行），普通建索引的 SHARE 锁
--     在毫秒级释放，指令担心的"长时间锁表"在这两张表上不成立。
--     **将来若要给真正的大表建索引**（如 `erp_business_metric`、`erp_metric_data`、`sync_records`），
--     必须走独立迁移文件 + 避开 Flyway 的 advisory lock（例如拆到应用启动外的运维步骤），
--     并重新验证 ③ 是否仍死锁 —— 这是已知的待办，不是已解决。
--
-- 幂等：CREATE INDEX IF NOT EXISTS 重复执行无副作用。
-- ============================================================

-- 1) 往来单位分页（/api/erp/md/customer/page）
--    SQL：SELECT p.* FROM biz_party p
--         WHERE p.deleted = 0 AND p.tenant_id = ? AND p.party_type = ?
--         ORDER BY p.party_code ASC LIMIT ?（count 同条件）
--    现状：无匹配复合索引 ⇒ count 走 Seq Scan biz_party；命中后 count 可走 Index Only Scan。
CREATE INDEX IF NOT EXISTS idx_biz_party_tenant_deleted_type
    ON biz_party (tenant_id, deleted, party_type);

COMMENT ON INDEX idx_biz_party_tenant_deleted_type IS
    '/api/erp/md/customer/page 分页与 count（tenant_id + deleted + party_type）';

-- 2) （**刻意不建**索引）商品分页的按页库存汇总（/api/erp/product/page 的 fillStockSummary）
--    SQL：SELECT s.product_id, SUM(...), (ARRAY_AGG(...))[1] FROM erp_stock s
--         WHERE s.deleted = 0 AND s.tenant_id = ? AND s.product_id IN (当前页 20 个 ID)
--         GROUP BY s.product_id
--    曾计划建 idx_erp_stock_product_deleted(product_id) WHERE deleted = 0，**实测放弃**：
--      · 该查询总是带 tenant_id（租户拦截器注入），而 erp_stock 已有
--        uk_erp_stock_tenant_product_warehouse(tenant_id, product_id, warehouse_id) WHERE deleted = 0
--        —— 以 tenant_id 为前导列，正是这条查询可用的索引；实测 planner 也确实选了它而不用新索引。
--      · erp_stock 是**写热表**（每次出入库都写），多一条无人选的索引只会带来写放大。
--    结论：不再新增；若将来出现不带 tenant_id 的按商品查库存路径，再评估。

-- 3) 商品分类树（/api/erp/product-category/tree 与分类子节点查询）
--    SQL：SELECT * FROM erp_product_category WHERE deleted = 0 ORDER BY parent_id, sort_order
--         （ProductCategoryServiceImpl.getChildren 亦按 parent_id + deleted + sort_order 取子节点）
--    现状：表上除主键外无任何索引 ⇒ 全表扫描后排序；本索引同时服务排序。
CREATE INDEX IF NOT EXISTS idx_erp_product_category_parent_deleted_sort
    ON erp_product_category (parent_id, deleted, sort_order);

COMMENT ON INDEX idx_erp_product_category_parent_deleted_sort IS
    '/api/erp/product-category/tree 全量取分类（parent_id + deleted + sort_order）及按父分类取子节点';

-- 4) 自检：两个索引必须存在且有效（indisvalid = true）
DO $$
DECLARE
    v_missing TEXT;
    v_invalid TEXT;
BEGIN
    SELECT string_agg(x.n, ', ') INTO v_missing
      FROM (VALUES ('idx_biz_party_tenant_deleted_type'),
                   ('idx_erp_product_category_parent_deleted_sort')) AS x(n)
     WHERE NOT EXISTS (SELECT 1 FROM pg_class c WHERE c.relname = x.n AND c.relkind = 'i');
    IF v_missing IS NOT NULL THEN
        RAISE EXCEPTION 'V11.586.0 自检失败：索引不存在 —— %', v_missing;
    END IF;

    SELECT string_agg(c.relname, ', ') INTO v_invalid
      FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
     WHERE c.relname IN ('idx_biz_party_tenant_deleted_type',
                         'idx_erp_product_category_parent_deleted_sort')
       AND NOT i.indisvalid;
    IF v_invalid IS NOT NULL THEN
        RAISE EXCEPTION 'V11.586.0 自检失败：索引处于 INVALID —— %', v_invalid;
    END IF;

    RAISE NOTICE 'V11.586.0 自检通过：两条索引均已建立且有效';
END $$;
