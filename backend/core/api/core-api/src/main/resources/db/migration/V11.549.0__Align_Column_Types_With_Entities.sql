-- 让「数据库列类型」与「Java 实体字段类型」对齐（24 处）
--
-- 由来：`tools/audit-entity-column-types.py` 比对全部实体与 DB 元数据扫出来的。
-- 其中**只有 varchar → LocalDate 那一类会真的炸**（PostgreSQL JDBC 不做这种转换，
-- 报 `Cannot convert the column of type VARCHAR to requested type java.time.LocalDate`），
-- 已在 V11.548.0 修掉 `erp_sale_outbound_item.expiry_date`。
-- 其余 23 处 PG JDBC 能隐式转换（实测销售订单/成本调价/出库单三个接口都 200），
-- 但类型不一致本身就是隐患：换个驱动、换个人写 SQL 就可能踩。
-- 这里统一**以实体的声明为准**改列类型（实体是业务建模的真值）。
--
-- 安全性：改前列内数据已逐张核过 ——
--   · 日期列的值全部是 00:00:00（或为空），转 date 无损；
--   · 数值列的字符串形如 '0.00'/'1'（或为空），可安全 parse；
--   · `erp_stock_alert_config` 整表 0 行。
-- 全部用 DO 块做幂等（已是目标类型则跳过）+ NULLIF 兜住空串。

DO $$
BEGIN
    -- ── A. LocalDate ← timestamp ⇒ 改成 date（7 处）──
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='fin_reconciliation' AND column_name='start_date') = 'timestamp without time zone' THEN
        ALTER TABLE fin_reconciliation ALTER COLUMN start_date TYPE date USING start_date::date;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='fin_reconciliation' AND column_name='end_date') = 'timestamp without time zone' THEN
        ALTER TABLE fin_reconciliation ALTER COLUMN end_date TYPE date USING end_date::date;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_purchase_exchange' AND column_name='exchange_date') = 'timestamp without time zone' THEN
        ALTER TABLE erp_purchase_exchange ALTER COLUMN exchange_date TYPE date USING exchange_date::date;
    END IF;
    -- erp_sale_order.order_date 是**例外：保持 timestamp，不跟着销售实体降成 date**。
    -- 同一张表被两个类映射且声明不同：销售侧 `SaleOrder.orderDate` 是 LocalDate，
    -- 商城侧 `ErpSaleOrderMall.orderDate` 是 LocalDateTime，且
    -- `MallOrderServiceImpl` 下单时写的是 `LocalDateTime.now()` —— 降成 date 会把时间截掉。
    -- 而 `LocalDate ← timestamp` 实测 PG JDBC 能正常转换（销售订单/成本调价接口都 200），
    -- 所以保留 timestamp 让两边都能工作。
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_sale_order' AND column_name='order_date') = 'date' THEN
        ALTER TABLE erp_sale_order ALTER COLUMN order_date TYPE timestamp USING order_date::timestamp;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_stock_cost_adjust' AND column_name='adjust_date') = 'timestamp without time zone' THEN
        ALTER TABLE erp_stock_cost_adjust ALTER COLUMN adjust_date TYPE date USING adjust_date::date;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_purchase_return_item' AND column_name='production_date') = 'timestamp without time zone' THEN
        ALTER TABLE erp_purchase_return_item ALTER COLUMN production_date TYPE date USING production_date::date;
        ALTER TABLE erp_purchase_return_item ALTER COLUMN expiry_date TYPE date USING expiry_date::date;
        ALTER TABLE erp_purchase_return_item ALTER COLUMN latest_purchase_date TYPE date USING latest_purchase_date::date;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_sale_order_item' AND column_name='production_date') = 'timestamp without time zone' THEN
        ALTER TABLE erp_sale_order_item ALTER COLUMN production_date TYPE date USING production_date::date;
        ALTER TABLE erp_sale_order_item ALTER COLUMN expiry_date TYPE date USING expiry_date::date;
    END IF;

    -- ── B. LocalDateTime ← date ⇒ 改成 timestamp（4 处）──
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_sale_return' AND column_name='payment_date') = 'date' THEN
        ALTER TABLE erp_sale_return ALTER COLUMN payment_date TYPE timestamp USING payment_date::timestamp;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_sale_return' AND column_name='reconciliation_date') = 'date' THEN
        ALTER TABLE erp_sale_return ALTER COLUMN reconciliation_date TYPE timestamp USING reconciliation_date::timestamp;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_stock_split' AND column_name='split_date') = 'date' THEN
        ALTER TABLE erp_stock_split ALTER COLUMN split_date TYPE timestamp USING split_date::timestamp;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_sale_return_item' AND column_name='last_sale_date') = 'date' THEN
        ALTER TABLE erp_sale_return_item ALTER COLUMN last_sale_date TYPE timestamp USING last_sale_date::timestamp;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_sale_return_doc_item' AND column_name='last_sale_date') = 'date' THEN
        ALTER TABLE erp_sale_return_doc_item ALTER COLUMN last_sale_date TYPE timestamp USING last_sale_date::timestamp;
    END IF;

    -- ── C. Boolean ← integer ⇒ 改成 boolean（4 处，erp_stock_alert_config 空表）──
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_stock_alert_config' AND column_name='active') <> 'boolean' THEN
        -- 这 4 列都带默认值（'1'/'0'）：不改默认值直接转类型会报
        -- 「字段 active 的默认值不能转换成类型 boolean」⇒ 先摘掉、转完再装回布尔默认
        ALTER TABLE erp_stock_alert_config ALTER COLUMN active DROP DEFAULT;
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_low_stock_alert DROP DEFAULT;
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_over_stock_alert DROP DEFAULT;
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_expiry_alert DROP DEFAULT;

        ALTER TABLE erp_stock_alert_config ALTER COLUMN active TYPE boolean USING (COALESCE(active,0) <> 0);
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_low_stock_alert TYPE boolean USING (COALESCE(enable_low_stock_alert,0) <> 0);
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_over_stock_alert TYPE boolean USING (COALESCE(enable_over_stock_alert,0) <> 0);
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_expiry_alert TYPE boolean USING (COALESCE(enable_expiry_alert,0) <> 0);

        ALTER TABLE erp_stock_alert_config ALTER COLUMN active SET DEFAULT true;
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_low_stock_alert SET DEFAULT true;
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_over_stock_alert SET DEFAULT false;
        ALTER TABLE erp_stock_alert_config ALTER COLUMN enable_expiry_alert SET DEFAULT false;
    END IF;

    -- ── D. Long ← varchar ⇒ 改成 bigint（2 处）──
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_stock_alert_config' AND column_name='create_by') = 'character varying' THEN
        ALTER TABLE erp_stock_alert_config ALTER COLUMN create_by TYPE bigint USING NULLIF(create_by,'')::bigint;
        ALTER TABLE erp_stock_alert_config ALTER COLUMN update_by TYPE bigint USING NULLIF(update_by,'')::bigint;
    END IF;

    -- ── E. BigDecimal ← varchar ⇒ 改成 numeric（2 处）──
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_sale_outbound_item' AND column_name='tax_rate') = 'character varying' THEN
        ALTER TABLE erp_sale_outbound_item ALTER COLUMN tax_rate TYPE numeric USING NULLIF(tax_rate,'')::numeric;
    END IF;
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='erp_sale_outbound_item' AND column_name='available_stock_converted') = 'character varying' THEN
        ALTER TABLE erp_sale_outbound_item
            ALTER COLUMN available_stock_converted TYPE numeric USING NULLIF(available_stock_converted,'')::numeric;
    END IF;

    -- ── F. Integer ← varchar ⇒ 改成 integer（1 处，值只有 '1'/'0' 与空）──
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_schema='public' AND table_name='sys_role' AND column_name='role_type') = 'character varying' THEN
        ALTER TABLE sys_role ALTER COLUMN role_type TYPE integer USING NULLIF(role_type,'')::integer;
    END IF;
END $$;
