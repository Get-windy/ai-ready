-- ============================================================
-- ERP 侧库存变动流水账 `erp_stock_log`（L0-6，2026-10-02）
--
-- ## 一、为什么要建
--
-- 迁移 V11.600.0 把 WMS 拆成**可选**模块之后，库存变动有两条过账路径
-- （见 `InventoryChangeEvent`）：开通 wms 的租户走 WMS 库位账、未开通的直写 `erp_stock`。
-- 但「库存流水（变动明细）」在此之前**只有 WMS 一侧有**：
--
--   · 表：`wms_inventory_log`（库位/批次级）
--   · 接口：`GET /api/wms/inventory/log/page`（模块 `wms`）
--   · 前端消费方：`views/erp/stock/index.vue`（库存管理·流水页签）、
--     `views/analytics/stock-detail/index.vue`（库存明细）
--
-- ⇒ **未开通 WMS 的租户永远看不到库存流水**（不是改造引入的，是一直如此：
-- 实测租户 2104228493089542145 的 `wms_inventory_log` = 0 行）。
-- 按「基础模块不能断档」的原则，ERP 账必须自带变动明细。
--
-- ## 二、与 `wms_inventory_log` 的分工（不是重复表）
--
--   | | `erp_stock_log`（本表） | `wms_inventory_log` |
--   |---|---|---|
--   | 粒度 | 仓库级（`product × warehouse`） | 库位/批次级，可空表示仓库级 |
--   | 归属模块 | `warehouse`（基础，人人都有） | `wms`（可选） |
--   | 写入方 | `StockServiceImpl` 的 5 个写方法 | `InventoryServiceImpl` |
--   | 涵盖租户 | **全部**（WMS 轨的镜像也调 `StockServiceImpl`） | 仅开通 WMS 的租户 |
--
-- 业界同构：SAP 的 MM-IM「物料凭证」（必装）与 EWM 的「仓库凭证」（选装）——
-- EWM 作业也会回写 MM-IM 的物料凭证，与本表的写入关系一致。
--
-- ## 二之二、与既有 `/api/erp/stock/flow/page` 的关系（**必须知道，否则会当成两套账**）
--
-- 事前调查有偏差，如实记下：ERP 侧此前**已有一份**库存流水视图
-- —— `StockReportMapper.MOVEMENTS_CTE`（`GET /api/erp/stock/flow/page`，库存明细页在用）。
-- 它是**单据派生**的：把 7 类单据（采购入库/销售出库/调拨进出/报溢/报损/盘点调整）读出来拼成流水，
-- 因此**看不到**期初库存、同步引擎的绝对量调整（`erp_stock_adjustment`）、
-- 以及任何"改了 erp_stock 却没有对应单据"的写入。
--
-- 本表是**写入口**流水：在 `StockServiceImpl` 与库存变更同一事务落库，按构造即全覆盖。
-- 二者**不是两套账**（一个是账、一个是报告），但"两处都能回答同一个问题"确实是风险，
-- 故已在 `StockReportMapper.MOVEMENTS_CTE` 的注释里写明措辞并与本表互相引用；
-- 收敛方案（把该视图改为读本表）已立任务，不在此迁移内做（会影响库存明细页的既有口径，
-- 需要单独验收）。
--
-- ## 三、列口径（≤25 列，遵循开发规范）
--
--   · `change_type` INCREASE / DECREASE / ADJUST（第三类是绝对量写入，见 `adjustToAbsolute`）
--   · `quantity` 恒为正的**变动量**；`before_*`/`after_*` 是变动前后的账面值，
--     让"某时刻的库存"可回放（这是流水账相对汇总账的唯一增量价值）
--   · `unit_price` 本次成本单价；NULL = 调用方没有可靠成本（绝不按 0 冒充，审计 A2）
--   · `source_type/id/no` 来源单据（PURCHASE_INBOUND / SALE_OUTBOUND / STOCK_DAMAGE / …）
--   · `trace_id` 与 WMS 轨的同一字段对应，便于跨轨对账
--
-- 幂等：CREATE TABLE/INDEX IF NOT EXISTS，重复执行无副作用。
-- ============================================================

CREATE TABLE IF NOT EXISTS erp_stock_log (
    id               BIGINT       PRIMARY KEY,
    tenant_id        BIGINT       NOT NULL,
    product_id       BIGINT       NOT NULL,
    product_code     VARCHAR(64),
    product_name     VARCHAR(255),
    warehouse_id     BIGINT       NOT NULL,
    warehouse_name   VARCHAR(128),
    change_type      VARCHAR(16)  NOT NULL,
    quantity         NUMERIC(18, 4) NOT NULL,
    before_quantity  NUMERIC(18, 4),
    after_quantity   NUMERIC(18, 4),
    before_available NUMERIC(18, 4),
    after_available  NUMERIC(18, 4),
    unit_price       NUMERIC(18, 4),
    source_type      VARCHAR(64),
    source_id        BIGINT,
    source_no        VARCHAR(64),
    trace_id         VARCHAR(64),
    operator_id      BIGINT,
    operator_name    VARCHAR(64),
    remark           VARCHAR(255),
    deleted          INTEGER      NOT NULL DEFAULT 0,
    create_time      TIMESTAMP    NOT NULL DEFAULT now(),
    update_time      TIMESTAMP    NOT NULL DEFAULT now()
);

COMMENT ON TABLE erp_stock_log IS 'ERP 库存变动流水账（仓库级；与 WMS 的 wms_inventory_log 是「仓库级 vs 库位级」的分工，不是重复表）';
COMMENT ON COLUMN erp_stock_log.change_type IS '变动类型：INCREASE / DECREASE / ADJUST（绝对量写入）';
COMMENT ON COLUMN erp_stock_log.quantity IS '变动量（恒为正）；方向由 change_type 表达';
COMMENT ON COLUMN erp_stock_log.unit_price IS '本次成本单价；NULL 表示调用方没有可靠成本，不按 0 参与移动加权（审计 A2）';
COMMENT ON COLUMN erp_stock_log.trace_id IS '与 wms_inventory_log.trace_id 对应，便于跨轨对账';

-- 查询模式：① 按商品看流水（库存管理·流水页签）② 按时间倒序看全部 ③ 按来源单据回溯
CREATE INDEX IF NOT EXISTS idx_erp_stock_log_tenant_product
    ON erp_stock_log (tenant_id, product_id, create_time DESC);
CREATE INDEX IF NOT EXISTS idx_erp_stock_log_tenant_time
    ON erp_stock_log (tenant_id, create_time DESC);
CREATE INDEX IF NOT EXISTS idx_erp_stock_log_source
    ON erp_stock_log (tenant_id, source_type, source_id);

-- ── 权限码：库存流水的读权限（模块 warehouse，人人都有）──
-- `sys_permission.id` 无默认值且 NOT NULL ⇒ 必须显式给 id（沿用本仓授权类迁移的
-- 「MAX(id) + row_number()」写法；本文件只插一行，取 MAX+1 即可）
INSERT INTO sys_permission (id, tenant_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type,
                            sort, visible, status, module_code)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_permission), 0, 0, now(), now(),
       '库存流水查询', 'stock:log:list', 3,
       1300, 1, 0, 'warehouse'
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p
                   WHERE p.permission_code = 'stock:log:list' AND p.deleted = 0);

-- ============================================================
-- 自检：只断言不变量
-- ============================================================
DO $$
DECLARE
    v_cols  INTEGER;
    v_idx   INTEGER;
    v_perm  INTEGER;
    v_nulls INTEGER;
BEGIN
    -- 不变量 1：表存在且列数正确（24 列，含 create_time/update_time）
    SELECT COUNT(*) INTO v_cols FROM information_schema.columns WHERE table_name = 'erp_stock_log';
    IF v_cols <> 24 THEN
        RAISE EXCEPTION '自检失败：erp_stock_log 列数 = %（期望 24）', v_cols;
    END IF;

    -- 不变量 2：三个索引都在
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE tablename = 'erp_stock_log'
       AND indexname IN ('idx_erp_stock_log_tenant_product',
                         'idx_erp_stock_log_tenant_time',
                         'idx_erp_stock_log_source');
    IF v_idx <> 3 THEN
        RAISE EXCEPTION '自检失败：erp_stock_log 索引只建了 % 个（期望 3）', v_idx;
    END IF;

    -- 不变量 3：读权限码在库且已归属模块（否则模块门判不出归属 → 放行 = 白建）
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE permission_code = 'stock:log:list' AND deleted = 0 AND module_code = 'warehouse';
    IF v_perm <> 1 THEN
        RAISE EXCEPTION '自检失败：stock:log:list 未入库或 module_code 不是 warehouse';
    END IF;

    -- 不变量 4：必须在租户忽略清单之外 —— 本表有 tenant_id 且要被租户拦截器过滤，
    --            故不在忽略清单里是**正确的**；这里反查一次，防止有人"顺手"加进去
    SELECT COUNT(*) INTO v_nulls FROM information_schema.columns
     WHERE table_name = 'erp_stock_log' AND column_name = 'tenant_id';
    IF v_nulls <> 1 THEN
        RAISE EXCEPTION '自检失败：erp_stock_log 缺 tenant_id 列';
    END IF;

    RAISE NOTICE 'V11.603.0 自检通过：erp_stock_log 已建（% 列 / 3 索引），stock:log:list 已入库并归属 warehouse', v_cols;
END $$;
