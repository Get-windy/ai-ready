-- ============================================================
-- V11.686.0: 实体↔表列漂移收口（2026-11-15 全量审计）
--
-- 背景：tools/audit-entity-table-drift.py 报出 12 个实体声明了真库不存在的列。
-- 这些接口一旦被调用就是 500（MyBatis 把列名拼进 SELECT/INSERT）。本迁移按
-- 「表结构落后 ⇒ 补列」处理；实体误标 @TableName 的 PriceCalculationRequest 已改为纯 DTO
-- （不在本文件中）。
--
-- 全部 ADD COLUMN IF NOT EXISTS，对已手工补过列的环境是 no-op。
-- 新列一律允许 NULL 或带默认值，避免既有 INSERT 因新增 NOT NULL 列失败。
-- ============================================================

-- ── sys_file_permission：表是旧口径（user_id/role_id/permission），
--    实体/Mapper/Service 一致使用新口径（principal_type/principal_id/permission_type）。
--    真库该表 0 行，按代码口径补列；旧列保留（不删数据，避免不可逆操作）。──
ALTER TABLE sys_file_permission ADD COLUMN IF NOT EXISTS permission_type varchar(32);
ALTER TABLE sys_file_permission ADD COLUMN IF NOT EXISTS principal_type  varchar(32);
ALTER TABLE sys_file_permission ADD COLUMN IF NOT EXISTS principal_id    bigint;
ALTER TABLE sys_file_permission ADD COLUMN IF NOT EXISTS inheritable     boolean NOT NULL DEFAULT true;
ALTER TABLE sys_file_permission ADD COLUMN IF NOT EXISTS expire_time     timestamp without time zone;
ALTER TABLE sys_file_permission ADD COLUMN IF NOT EXISTS granted_by      bigint;
ALTER TABLE sys_file_permission ADD COLUMN IF NOT EXISTS deleted         integer NOT NULL DEFAULT 0;

-- ── BaseEntity 公共列缺失（继承 core-base BaseEntity）──
ALTER TABLE quality_standard        ADD COLUMN IF NOT EXISTS create_by bigint;
ALTER TABLE quality_standard        ADD COLUMN IF NOT EXISTS update_by bigint;
ALTER TABLE quality_standard        ADD COLUMN IF NOT EXISTS version   integer NOT NULL DEFAULT 0;
ALTER TABLE external_channel_config ADD COLUMN IF NOT EXISTS create_by bigint;
ALTER TABLE external_channel_config ADD COLUMN IF NOT EXISTS update_by bigint;
ALTER TABLE external_channel_config ADD COLUMN IF NOT EXISTS version   integer NOT NULL DEFAULT 0;

-- ── payment_request：支付链接 ──
ALTER TABLE payment_request ADD COLUMN IF NOT EXISTS pay_url varchar(1000);

-- ── fin_reconciliation_item：对账明细（create_by 在实体里是 String）──
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS item_type        varchar(32);
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS item_id          bigint;
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS item_no          varchar(64);
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS system_amount    numeric(18,2);
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS actual_amount    numeric(18,2);
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS difference       numeric(18,2);
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS matched          boolean NOT NULL DEFAULT false;
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS difference_reason varchar(500);
ALTER TABLE fin_reconciliation_item ADD COLUMN IF NOT EXISTS create_by        varchar(50);

-- ── erp_offset：往来冲销 ──
ALTER TABLE erp_offset ADD COLUMN IF NOT EXISTS party_type         varchar(32);
ALTER TABLE erp_offset ADD COLUMN IF NOT EXISTS party_id           bigint;
ALTER TABLE erp_offset ADD COLUMN IF NOT EXISTS party_name         varchar(200);
ALTER TABLE erp_offset ADD COLUMN IF NOT EXISTS receivable_amount  numeric(18,2);
ALTER TABLE erp_offset ADD COLUMN IF NOT EXISTS payable_amount     numeric(18,2);
ALTER TABLE erp_offset ADD COLUMN IF NOT EXISTS balance_amount     numeric(18,2);
ALTER TABLE erp_offset ADD COLUMN IF NOT EXISTS version_no         integer NOT NULL DEFAULT 0;

-- ── erp_write_off：收款/付款核销 ──
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS receipt_no        varchar(64);
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS payment_no        varchar(64);
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS payment_id        bigint;
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS receivable_id     bigint;
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS payable_id        bigint;
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS customer_id       bigint;
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS customer_name     varchar(200);
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS supplier_id       bigint;
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS supplier_name     varchar(200);
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS total_amount      numeric(18,2);
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS remaining_amount  numeric(18,2);
ALTER TABLE erp_write_off ADD COLUMN IF NOT EXISTS version_no        integer NOT NULL DEFAULT 0;

-- ── 商品属性选项 ──
ALTER TABLE erp_product_attribute_option ADD COLUMN IF NOT EXISTS option_label varchar(100);
ALTER TABLE erp_product_attribute_option ADD COLUMN IF NOT EXISTS color_hex    varchar(20);
ALTER TABLE erp_product_attribute_option ADD COLUMN IF NOT EXISTS status       integer NOT NULL DEFAULT 1;

-- ── 调拨明细：批次号（调拨批次功能依赖）──
ALTER TABLE erp_stock_transfer_item ADD COLUMN IF NOT EXISTS batch_code varchar(64);

-- ── 供应商通知配置 ──
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS default_language           varchar(20) NOT NULL DEFAULT 'zh-CN';
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS quiet_hours_start            varchar(10) NOT NULL DEFAULT '22:00';
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS quiet_hours_end              varchar(10) NOT NULL DEFAULT '08:00';
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS receive_purchase_order       boolean NOT NULL DEFAULT true;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS receive_payment              boolean NOT NULL DEFAULT true;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS receive_quality              boolean NOT NULL DEFAULT true;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS receive_performance          boolean NOT NULL DEFAULT true;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS receive_delivery_reminder    boolean NOT NULL DEFAULT true;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS enable_sms                   boolean NOT NULL DEFAULT true;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS enable_email                 boolean NOT NULL DEFAULT true;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS enable_in_app                boolean NOT NULL DEFAULT true;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS enable_im                   boolean NOT NULL DEFAULT false;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS enable_app_push              boolean NOT NULL DEFAULT false;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS enable_voice                 boolean NOT NULL DEFAULT false;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS daily_max_notifications      integer NOT NULL DEFAULT 100;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS today_notification_count     integer NOT NULL DEFAULT 0;
ALTER TABLE supplier_notification_config ADD COLUMN IF NOT EXISTS config_version              integer NOT NULL DEFAULT 1;

-- ── 供应商通知记录 ──
ALTER TABLE supplier_notification_record ADD COLUMN IF NOT EXISTS retry_count       integer NOT NULL DEFAULT 0;
ALTER TABLE supplier_notification_record ADD COLUMN IF NOT EXISTS max_retry_count   integer NOT NULL DEFAULT 3;
ALTER TABLE supplier_notification_record ADD COLUMN IF NOT EXISTS cost_currency     varchar(10) NOT NULL DEFAULT 'CNY';
ALTER TABLE supplier_notification_record ADD COLUMN IF NOT EXISTS language          varchar(20) NOT NULL DEFAULT 'zh-CN';
ALTER TABLE supplier_notification_record ADD COLUMN IF NOT EXISTS require_receipt   boolean NOT NULL DEFAULT false;
ALTER TABLE supplier_notification_record ADD COLUMN IF NOT EXISTS has_receipt       boolean NOT NULL DEFAULT false;
ALTER TABLE supplier_notification_record ADD COLUMN IF NOT EXISTS archived          boolean NOT NULL DEFAULT false;
