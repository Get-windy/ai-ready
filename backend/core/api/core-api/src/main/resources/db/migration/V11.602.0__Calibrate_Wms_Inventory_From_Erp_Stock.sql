-- ============================================================
-- 两轨库存校准：把**已开通 wms 模块**租户的「仓库级」wms_inventory 行与 erp_stock 对齐
-- （2026-10-02，L0-4；口径沿用 2026-09-20 用户决策与 V11.437.0）
--
-- ## 一、为什么现在要做
--
--   迁移 V11.600.0 把 WMS 拆成可选模块、V11.601.0 按数据证据只给「有 WMS 使用痕迹」的租户
--   开通。开通之后，这些租户的库存变动会走 WMS 库位账
--   （{@code InventoryService.decrease} 要求 wms_inventory 有对应行，否则抛
--   「库存记录不存在，无法扣减」）。因此**开通前**必须先把两轨对齐，
--   否则开通等于把一个必失败的路径接上。
--
--   口径不是本迁移自创的：{@code InventoryServiceImpl.decrease} 里已写明
--   「以 erp_stock 为准（用户 2026-09-20 决策）：镜像失败必须回滚……
--    历史差异已由迁移 V11.437.0 按 erp_stock 校准」。本迁移是同一口径的再次执行
--   —— V11.437.0 之后又产生了新漂移。
--
-- ## 二、实测漂移（2026-10-02，devdb，tenant_id = 1）
--
--   | 商品×仓库                    | erp_stock | wms_inventory | 差      |
--   |------------------------------|-----------|---------------|---------|
--   | SP-TEST-001 @ wh1            | 200       | 0             | −200    |
--   | SP-20260704-041 @ wh1        | 105       | 95            | −10     |
--   | SP-TEST-002 @ wh1            | 80        | 无行          | 缺行    |
--   | SP-20260704-041 @ wh2        | 0         | 无行          | 缺行    |
--   | SP-TEST-003 @ wh1            | 152       | 152           | ✓       |
--
--   当前 wms_inventory 全部 3 行都是**仓库级行**（location_id IS NULL AND batch_no IS NULL），
--   没有任何库位/批次级行 —— 故本次校准不涉及「库位汇总 vs 仓库级」的内部一致性推导。
--
-- ## 三、范围与边界
--
--   · 只处理**仓库级行**（location_id IS NULL AND batch_no IS NULL）：
--     ERP 账没有库位/批次维度，推算库位级数据等于伪造现场数据；
--   · 只处理**已开通 wms 的租户**（sys_tenant_module 有效行）：未开通的租户走 ERP 直写，
--     不需要 wms_inventory 有行；
--   · 库位成本单价（unit_cost）不回填：erp_stock.unit_price 为 NULL 时表示「无可靠成本」，
--     按 0 或猜一个值都会污染移动加权平均（审计 A2 的口径），故保持原值不动；
--   · 「反向多余」（wms 有仓库级行、erp_stock 无对应行）**不删**，只报 NOTICE：
--     删除是不可逆动作，且可能是 ERP 侧缺行而非 WMS 多行，交人工判断。
--
-- 幂等：UPDATE 只命中仍有差异的行；INSERT 带 NOT EXISTS。重复执行无副作用。
-- ============================================================

-- ── ① 修正已有仓库级行的数量 ────────────────────────────────────────
UPDATE wms_inventory w
   SET quantity           = s.quantity,
       available_quantity = s.available_quantity,
       frozen_quantity    = COALESCE(s.frozen_quantity, 0),
       update_time        = now()
  FROM erp_stock s
 WHERE s.tenant_id = w.tenant_id
   AND s.product_id = w.product_id
   AND s.warehouse_id = w.warehouse_id
   AND s.deleted = 0
   AND w.deleted = 0
   AND w.location_id IS NULL
   AND w.batch_no IS NULL
   AND w.tenant_id IN (SELECT tm.tenant_id FROM sys_tenant_module tm
                        WHERE tm.module_code = 'wms' AND tm.deleted = 0 AND tm.status = 0)
   AND (w.quantity IS DISTINCT FROM s.quantity
        OR w.available_quantity IS DISTINCT FROM s.available_quantity
        OR w.frozen_quantity IS DISTINCT FROM COALESCE(s.frozen_quantity, 0));

-- ── ② 补齐缺失的仓库级行（含数量为 0 的行：有行时扣减报「库存不足」，无行时报「记录不存在」，
--       前者是业务语义、后者是故障语义，宁可给前者）─────────────────────
INSERT INTO wms_inventory (id, tenant_id, product_id, product_code, product_name,
                           warehouse_id, warehouse_name, location_id, batch_no,
                           quantity, available_quantity, frozen_quantity,
                           supplier_id, supplier_name, production_date, validity_date,
                           create_time, update_time, deleted, version)
SELECT (SELECT COALESCE(max(id), 0) FROM wms_inventory) + row_number() OVER (ORDER BY s.tenant_id, s.product_id, s.warehouse_id),
       s.tenant_id, s.product_id, s.product_code, s.product_name,
       s.warehouse_id, s.warehouse_name, NULL, NULL,
       s.quantity, s.available_quantity, COALESCE(s.frozen_quantity, 0),
       s.supplier_id, s.supplier_name, s.production_date, s.validity_date,
       now(), now(), 0, 1
  FROM erp_stock s
 WHERE s.deleted = 0
   AND s.tenant_id IN (SELECT tm.tenant_id FROM sys_tenant_module tm
                        WHERE tm.module_code = 'wms' AND tm.deleted = 0 AND tm.status = 0)
   AND NOT EXISTS (SELECT 1 FROM wms_inventory w
                    WHERE w.tenant_id = s.tenant_id
                      AND w.product_id = s.product_id
                      AND w.warehouse_id = s.warehouse_id
                      AND w.location_id IS NULL
                      AND w.batch_no IS NULL
                      AND w.deleted = 0);

-- ── ③ 报出「反向多余」（不删，交人工判断）────────────────────────────
DO $$
DECLARE
    v_extra INTEGER;
    v_list  TEXT;
BEGIN
    SELECT COUNT(*) INTO v_extra
      FROM wms_inventory w
     WHERE w.deleted = 0
       AND w.location_id IS NULL AND w.batch_no IS NULL
       AND w.tenant_id IN (SELECT tm.tenant_id FROM sys_tenant_module tm
                            WHERE tm.module_code = 'wms' AND tm.deleted = 0 AND tm.status = 0)
       AND NOT EXISTS (SELECT 1 FROM erp_stock s
                        WHERE s.tenant_id = w.tenant_id
                          AND s.product_id = w.product_id
                          AND s.warehouse_id = w.warehouse_id
                          AND s.deleted = 0);

    SELECT string_agg(x, ', ') INTO v_list FROM (
        SELECT w.tenant_id || '/' || w.product_id || '@' || w.warehouse_id AS x
          FROM wms_inventory w
         WHERE w.deleted = 0
           AND w.location_id IS NULL AND w.batch_no IS NULL
           AND w.tenant_id IN (SELECT tm.tenant_id FROM sys_tenant_module tm
                                WHERE tm.module_code = 'wms' AND tm.deleted = 0 AND tm.status = 0)
           AND NOT EXISTS (SELECT 1 FROM erp_stock s
                            WHERE s.tenant_id = w.tenant_id
                              AND s.product_id = w.product_id
                              AND s.warehouse_id = w.warehouse_id
                              AND s.deleted = 0)
         LIMIT 20
    ) q;

    INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
    VALUES ('wms_inventory', 'erp_stock', v_extra,
            CASE WHEN v_extra > 0 THEN 'WARN' ELSE 'SUCCESS' END,
            format('两轨校准（以 erp_stock 为准）：修正已有仓库级行 + 补齐缺行；'
                   '反向多余 %s 行未删除（不删为刻意，可能是 ERP 侧缺行），样例=[%s]',
                   v_extra, COALESCE(v_list, '-')),
            NOW());

    IF v_extra > 0 THEN
        RAISE WARNING 'V11.602.0：有 % 行 wms_inventory 仓库级行在 erp_stock 无对应行，未删除，样例=[%]',
            v_extra, COALESCE(v_list, '-');
    END IF;
END $$;

-- ── ④ 自检：只断言不变量（已开通 wms 的租户，两轨仓库级数量必须一致）──
DO $$
DECLARE
    v_drift   INTEGER;
    v_missing INTEGER;
    v_sample  TEXT;
BEGIN
    SELECT COUNT(*) INTO v_drift
      FROM wms_inventory w
      JOIN erp_stock s
        ON s.tenant_id = w.tenant_id AND s.product_id = w.product_id
       AND s.warehouse_id = w.warehouse_id AND s.deleted = 0
     WHERE w.deleted = 0 AND w.location_id IS NULL AND w.batch_no IS NULL
       AND w.tenant_id IN (SELECT tm.tenant_id FROM sys_tenant_module tm
                            WHERE tm.module_code = 'wms' AND tm.deleted = 0 AND tm.status = 0)
       AND (w.quantity IS DISTINCT FROM s.quantity
            OR w.available_quantity IS DISTINCT FROM s.available_quantity);

    SELECT string_agg(x, ', ') INTO v_sample FROM (
        SELECT w.tenant_id || '/' || w.product_id || '@' || w.warehouse_id AS x
          FROM wms_inventory w
          JOIN erp_stock s
            ON s.tenant_id = w.tenant_id AND s.product_id = w.product_id
           AND s.warehouse_id = w.warehouse_id AND s.deleted = 0
         WHERE w.deleted = 0 AND w.location_id IS NULL AND w.batch_no IS NULL
           AND w.tenant_id IN (SELECT tm.tenant_id FROM sys_tenant_module tm
                                WHERE tm.module_code = 'wms' AND tm.deleted = 0 AND tm.status = 0)
           AND (w.quantity IS DISTINCT FROM s.quantity
                OR w.available_quantity IS DISTINCT FROM s.available_quantity)
         LIMIT 20
    ) q;

    IF v_drift > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 行两轨数量不一致，样例=[%]', v_drift, v_sample;
    END IF;

    SELECT COUNT(*) INTO v_missing
      FROM erp_stock s
     WHERE s.deleted = 0
       AND s.tenant_id IN (SELECT tm.tenant_id FROM sys_tenant_module tm
                            WHERE tm.module_code = 'wms' AND tm.deleted = 0 AND tm.status = 0)
       AND NOT EXISTS (SELECT 1 FROM wms_inventory w
                        WHERE w.tenant_id = s.tenant_id AND w.product_id = s.product_id
                          AND w.warehouse_id = s.warehouse_id
                          AND w.location_id IS NULL AND w.batch_no IS NULL AND w.deleted = 0);
    IF v_missing > 0 THEN
        RAISE EXCEPTION '自检失败：已开通 wms 的租户仍有 % 行 erp_stock 缺对应 wms_inventory 仓库级行', v_missing;
    END IF;

    RAISE NOTICE 'V11.602.0 自检通过：已开通 wms 的租户，两轨仓库级行一一对应且数量一致（库位/批次级行不参与校准）';
END $$;
