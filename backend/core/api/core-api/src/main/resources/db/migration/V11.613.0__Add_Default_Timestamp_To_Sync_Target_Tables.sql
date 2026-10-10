-- 同步目标表的 create_time / update_time 默认值补齐
--
-- 【问题】同步引擎写业务表时，target adapter 的 _filter_by_columns() 会**剔除** SYSTEM_COLS
--   （id / deleted / create_time / update_time / create_by / update_by / approval_*），
--   预期由目标表的**列默认值**兜底 —— ORM 路径有 MyBatisPlusConfig 的 strictInsertFill 填充，
--   但同步引擎走**原生 SQL**，绕过了 ORM，只能靠 DB 默认值。
--   而下列表在批量补建迁移（V9.32.0__Create_All_Missing_Tables.sql 等）里被写成
--   `create_time TIMESTAMP`（**无 DEFAULT**），于是同步 INSERT 既不写该列、数据库也不补，
--   整列落成 NULL。
--
-- 【实测后果（2026-10-06，devdb）】8 张表已暴露，合计约 35.3 万行 create_time 为 NULL：
--   erp_sale_outbound_item     344071 行中 344057 行为 NULL（非空的 14 行是手工/测试数据）
--   erp_stock_damage_item        5497 行全 NULL
--   erp_stock_overflow_item      3424 行全 NULL
--   erp_sale_exchange             100 行全 NULL
--   erp_sale_exchange_item        105 行全 NULL
--   erp_purchase_return            31 行全 NULL
--   erp_purchase_return_item       75 行全 NULL
--   erp_stock_cost_adjust_item     16 行全 NULL
--   create_time 为 NULL 会让「按创建时间排序/筛选」恒失效：PostgreSQL 下 DESC 时 NULL 排最前，
--   且 NULL 之间没有确定顺序 —— 表现为翻页重复/漏行、时间区间筛选取不到数据。
--
-- 【处置】与其余同步表（erp_sale_outbound / erp_stock_take_item / biz_party 等本就有
--   DEFAULT CURRENT_TIMESTAMP）对齐。ALTER COLUMN SET DEFAULT 是元数据操作，不重写表、不锁表。
--
-- 【存量 NULL】本脚本**只补默认值，不回填历史行** —— 同步入库时刻已不可考（update_time 同为 NULL，
--   无法互推）。明细行的 create_time 可考虑用主表的 create_time 回填，但属于数据变更，需先确认再单独执行。
--
-- 【同类隐患】全库另有约 124 张表同样无 DEFAULT，但不在同步目标清单内，本次不动；
--   若它们将来被原生 SQL 写入 create_time，会重演同一问题。

-- 报损单明细（705 → erp_stock_damage / erp_stock_damage_item）
ALTER TABLE erp_stock_damage_item       ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_stock_damage_item       ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;

-- 报溢单明细（706 → erp_stock_overflow / erp_stock_overflow_item）
ALTER TABLE erp_stock_overflow_item     ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_stock_overflow_item     ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;

-- 销售出库单明细（801 → erp_sale_outbound / erp_sale_outbound_item），34 万行，最严重
ALTER TABLE erp_sale_outbound_item      ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_sale_outbound_item      ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;

-- 销售换货单（603 → erp_sale_exchange / erp_sale_exchange_item）
ALTER TABLE erp_sale_exchange           ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_sale_exchange           ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_sale_exchange_item      ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_sale_exchange_item      ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;

-- 采购退货单（604 → erp_purchase_return / erp_purchase_return_item）
ALTER TABLE erp_purchase_return         ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_purchase_return         ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_purchase_return_item    ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_purchase_return_item    ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;

-- 成本调价单明细（707 → erp_stock_cost_adjust / erp_stock_cost_adjust_item）
ALTER TABLE erp_stock_cost_adjust_item  ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_stock_cost_adjust_item  ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;

-- 以下 4 张是同步目标，但当前尚无数据 —— 提前对齐，避免首次同步即产生 NULL
ALTER TABLE biz_party_grade_relation    ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE biz_party_grade_relation    ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_product_category        ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_product_category        ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_product_grade           ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_product_grade           ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_customer_product_price  ALTER COLUMN create_time SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE erp_customer_product_price  ALTER COLUMN update_time SET DEFAULT CURRENT_TIMESTAMP;
