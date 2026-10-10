-- ============================================================
-- B7-2 多组织（第二步）：给「销售 + 库存 + 零售」三类**头表**加组织维度
--
-- 设计书：《P0-六项架构改造设计-B7C1C5D1D2E5-20261010.md》§1.3 ②③、§10.5
--
-- ## 本批范围（批 1：只落三类头表，明细表不落）
--   销售：erp_sale_order / erp_sale_outbound / erp_sale_return / erp_sale_return_doc
--   库存：erp_stock（库存余额）+ 11 张库存单据头
--   零售：erp_retail_order
--   ⚠️ 明细表（*_item / *_payment / *_promo_detail 等）**不加** org_id —— 归属由头表决定。
--   ⚠️ 批 2（采购 + 资金）、批 3（财务 + 报表）不在本迁移内。
--
-- ## 红线
--   ① **nullable 起步，不选组织时行为与改造前逐字一致**：本迁移只加列 + 回填「确定性」的默认值，
--      不加 NOT NULL、不加默认值；查询侧由 OrgLineInnerInterceptor 判「上下文为空 ⇒ 不注入」保证可灰度、可回滚。
--   ② **先租户、后组织**：org_id 只是 tenant_id 之下的第二维再收窄，绝不放大可见范围。
--   ③ 存量行只能回填**确定性情形**，否则留 NULL，不瞎造：
--        · 该租户只有 1 个组织           ⇒ 回填它；
--        · 或该租户所有默认组织的取值唯一 ⇒ 回填它；
--        · 其余（多组织且默认不一致/根本没有组织）⇒ 留 NULL。
--      回填一律 `WHERE org_id IS NULL` ⇒ 幂等，重复执行不会覆盖人工改过的归属。
--
-- ## 索引
--   每张表加 (tenant_id, org_id)：租户条件恒在、组织条件其后，与查询口径（先租户后组织）一致。
--
-- 【回滚】
--   DROP INDEX IF EXISTS idx_<表名>_org;   -- 17 张，逐张执行
--   ALTER TABLE <表名> DROP COLUMN IF EXISTS org_id;  -- 17 张，逐张执行
--   （回滚前请确认没有业务已依赖 org_id；列可空，数据侧无额外约束）
-- ============================================================

-- ══════════════════════════════════════════════════════════════
-- 一、加列（nullable）—— 销售类
-- ══════════════════════════════════════════════════════════════
ALTER TABLE erp_sale_order        ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_sale_outbound     ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_sale_return       ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_sale_return_doc   ADD COLUMN IF NOT EXISTS org_id BIGINT;

-- ══════════════════════════════════════════════════════════════
-- 二、加列（nullable）—— 库存类
-- ══════════════════════════════════════════════════════════════
ALTER TABLE erp_stock               ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_in            ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_out           ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_transfer      ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_take          ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_adjustment    ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_assemble      ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_split         ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_damage        ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_overflow      ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_cost_adjust   ADD COLUMN IF NOT EXISTS org_id BIGINT;
ALTER TABLE erp_stock_replenishment ADD COLUMN IF NOT EXISTS org_id BIGINT;

-- ══════════════════════════════════════════════════════════════
-- 三、加列（nullable）—— 零售类
-- ══════════════════════════════════════════════════════════════
ALTER TABLE erp_retail_order      ADD COLUMN IF NOT EXISTS org_id BIGINT;

-- ══════════════════════════════════════════════════════════════
-- 四、列注释（口径写进库注释，后来者不必翻设计书）
-- ══════════════════════════════════════════════════════════════
COMMENT ON COLUMN erp_sale_order.org_id        IS '组织 id（sys_org.id）；B7-2：销售订单按组织归属。null=未归属（组织上下文为空时不参与过滤）';
COMMENT ON COLUMN erp_sale_outbound.org_id     IS '组织 id（sys_org.id）；B7-2：销售出库单按组织归属。null=未归属';
COMMENT ON COLUMN erp_sale_return.org_id       IS '组织 id（sys_org.id）；B7-2：销售退货申请单按组织归属。null=未归属';
COMMENT ON COLUMN erp_sale_return_doc.org_id   IS '组织 id（sys_org.id）；B7-2：销售退货单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock.org_id             IS '组织 id（sys_org.id）；B7-2：库存余额按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_in.org_id          IS '组织 id（sys_org.id）；B7-2：入库单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_out.org_id         IS '组织 id（sys_org.id）；B7-2：出库单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_transfer.org_id    IS '组织 id（sys_org.id）；B7-2：调拨单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_take.org_id        IS '组织 id（sys_org.id）；B7-2：盘点单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_adjustment.org_id  IS '组织 id（sys_org.id）；B7-2：库存调整单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_assemble.org_id    IS '组织 id（sys_org.id）；B7-2：组装单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_split.org_id       IS '组织 id（sys_org.id）；B7-2：拆分单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_damage.org_id      IS '组织 id（sys_org.id）；B7-2：报损单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_overflow.org_id    IS '组织 id（sys_org.id）；B7-2：报溢单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_cost_adjust.org_id IS '组织 id（sys_org.id）；B7-2：成本调整单按组织归属。null=未归属';
COMMENT ON COLUMN erp_stock_replenishment.org_id IS '组织 id（sys_org.id）；B7-2：补货单按组织归属。null=未归属';
COMMENT ON COLUMN erp_retail_order.org_id      IS '组织 id（sys_org.id）；B7-2：零售单按组织归属。null=未归属';

-- ══════════════════════════════════════════════════════════════
-- 五、索引：(tenant_id, org_id) —— 先租户、后组织
-- ══════════════════════════════════════════════════════════════
CREATE INDEX IF NOT EXISTS idx_erp_sale_order_org          ON erp_sale_order (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_sale_outbound_org       ON erp_sale_outbound (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_sale_return_org         ON erp_sale_return (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_sale_return_doc_org     ON erp_sale_return_doc (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_org               ON erp_stock (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_in_org            ON erp_stock_in (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_out_org           ON erp_stock_out (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_transfer_org      ON erp_stock_transfer (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_take_org          ON erp_stock_take (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_adjustment_org    ON erp_stock_adjustment (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_assemble_org      ON erp_stock_assemble (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_split_org         ON erp_stock_split (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_damage_org        ON erp_stock_damage (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_overflow_org      ON erp_stock_overflow (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_cost_adjust_org   ON erp_stock_cost_adjust (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_stock_replenishment_org ON erp_stock_replenishment (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_erp_retail_order_org        ON erp_retail_order (tenant_id, org_id);

-- ══════════════════════════════════════════════════════════════
-- 六、存量回填（幂等；只回填确定性情形，其余留 NULL）
--
--   确定性默认组织（每租户一条）：
--     A. 该租户未删除的组织恰好 1 个                       ⇒ 用它
--     B. 否则该租户 sys_user_org.is_default=1 指向的唯一组织（distinct=1）⇒ 用它
--   多组织且默认不一致 / 无组织 ⇒ 不进映射表 ⇒ 相关行保持 NULL（不瞎造）。
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_tables TEXT[] := ARRAY[
        'erp_sale_order','erp_sale_outbound','erp_sale_return','erp_sale_return_doc',
        'erp_stock','erp_stock_in','erp_stock_out','erp_stock_transfer','erp_stock_take',
        'erp_stock_adjustment','erp_stock_assemble','erp_stock_split','erp_stock_damage',
        'erp_stock_overflow','erp_stock_cost_adjust','erp_stock_replenishment',
        'erp_retail_order'
    ];
    t TEXT;
    v_rows BIGINT;
BEGIN
    -- 租户 → 确定性默认组织 映射（迁移提交后随临时表消失）
    CREATE TEMP TABLE b7_default_org ON COMMIT DROP AS
    WITH org_cnt AS (
        SELECT tenant_id, COUNT(*) AS org_cnt, MIN(id) AS only_org
          FROM sys_org
         WHERE deleted = 0
         GROUP BY tenant_id
    ),
    user_default AS (
        SELECT tenant_id,
               MIN(org_id)            AS default_org,
               COUNT(DISTINCT org_id) AS distinct_cnt
          FROM sys_user_org
         WHERE deleted = 0 AND is_default = 1
         GROUP BY tenant_id
    )
    SELECT o.tenant_id,
           COALESCE(
               CASE WHEN o.org_cnt = 1 THEN o.only_org END,
               CASE WHEN u.distinct_cnt = 1 THEN u.default_org END
           ) AS default_org_id
      FROM org_cnt o
      LEFT JOIN user_default u ON u.tenant_id = o.tenant_id
     WHERE COALESCE(
               CASE WHEN o.org_cnt = 1 THEN o.only_org END,
               CASE WHEN u.distinct_cnt = 1 THEN u.default_org END
           ) IS NOT NULL;

    FOR t IN SELECT unnest(v_tables) LOOP
        EXECUTE format(
            'UPDATE %I x SET org_id = d.default_org_id '
            'FROM b7_default_org d '
            'WHERE x.tenant_id = d.tenant_id AND x.org_id IS NULL', t);
        GET DIAGNOSTICS v_rows = ROW_COUNT;
        RAISE NOTICE 'B7-2 回填 %：% 行', t, v_rows;
    END LOOP;
END $$;

-- ══════════════════════════════════════════════════════════════
-- 七、自检：只断言不变量（列存在 / 索引存在），不断言行数快照
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_tables TEXT[] := ARRAY[
        'erp_sale_order','erp_sale_outbound','erp_sale_return','erp_sale_return_doc',
        'erp_stock','erp_stock_in','erp_stock_out','erp_stock_transfer','erp_stock_take',
        'erp_stock_adjustment','erp_stock_assemble','erp_stock_split','erp_stock_damage',
        'erp_stock_overflow','erp_stock_cost_adjust','erp_stock_replenishment',
        'erp_retail_order'
    ];
    v_cols  INTEGER;
    v_idx   INTEGER;
    v_nullable INTEGER;
    v_bad_org INTEGER;
BEGIN
    -- 1) 17 张表都有 org_id 列
    SELECT COUNT(*) INTO v_cols FROM information_schema.columns
     WHERE column_name = 'org_id' AND table_name::text = ANY(v_tables);
    IF v_cols <> array_length(v_tables, 1) THEN
        RAISE EXCEPTION '自检失败：只有 % 张头表有 org_id（期望 %）', v_cols, array_length(v_tables, 1);
    END IF;

    -- 2) org_id 必须可空（红线：nullable 起步、不选组织行为不变）
    SELECT COUNT(*) INTO v_nullable FROM information_schema.columns
     WHERE column_name = 'org_id' AND table_name::text = ANY(v_tables) AND is_nullable = 'YES';
    IF v_nullable <> array_length(v_tables, 1) THEN
        RAISE EXCEPTION '自检失败：只有 % 张头表的 org_id 可空（期望全部可空）', v_nullable;
    END IF;

    -- 3) 每张表都有 (tenant_id, org_id) 索引
    SELECT COUNT(DISTINCT tablename) INTO v_idx FROM pg_indexes
     WHERE tablename::text = ANY(v_tables)
       AND indexdef LIKE '%(tenant_id, org_id)%';
    IF v_idx <> array_length(v_tables, 1) THEN
        RAISE EXCEPTION '自检失败：只有 % 张头表建了 (tenant_id, org_id) 索引（期望 %）', v_idx, array_length(v_tables, 1);
    END IF;

    -- 4) 回填不得指向不存在的组织（防脏数据）
    SELECT COUNT(*) INTO v_bad_org
      FROM (
        SELECT org_id FROM erp_sale_order WHERE org_id IS NOT NULL
        UNION ALL SELECT org_id FROM erp_stock WHERE org_id IS NOT NULL
        UNION ALL SELECT org_id FROM erp_retail_order WHERE org_id IS NOT NULL
      ) s
     WHERE NOT EXISTS (SELECT 1 FROM sys_org o WHERE o.id = s.org_id);
    IF v_bad_org > 0 THEN
        RAISE EXCEPTION '自检失败：有 % 行 org_id 指向不存在的组织', v_bad_org;
    END IF;
END $$;
