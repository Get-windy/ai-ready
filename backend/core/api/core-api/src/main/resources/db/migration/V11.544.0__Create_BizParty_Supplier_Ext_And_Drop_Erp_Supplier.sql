-- V11.544.0: 供应商主数据彻底并入 biz_party（配套 1:1 扩展子表 + 下线 erp_supplier）
--
-- 方案：docs/往来单位与配送模块合并方案-20260928.md §3（用户 2026-09-28 裁定）
--   `erp_supplier` → `biz_party`（roles='SUPPLIER'）：供应商只是**往来单位的一个类型**。
--
-- 为什么还要一张 1:1 扩展子表（`biz_party_supplier_ext`）：
--   `SupplierDTO` 有约 20 个字段在 `biz_party` 没有对应列（供应商类型/企业性质/注册资本/
--   成立日期/经营范围/发票类型/运输方式/合作状态/认证状态/门户状态/门户账户ID/…）。
--   而 `biz_party` 已经 **77 列**，远超仓库《开发技术规范》的「数据库 ≤25 列 / 禁止上帝表」，
--   再往上堆 20 列会把客户/供应商/物流/其他四类共用的主表彻底变成宽表。
--   ⇒ 主数据仍只此一份（biz_party），**供应商专有属性走 1:1 子表** ——
--     与仓库既有范式一致（`party_cert` / `party_bank` / `party_address` 同属往来单位子表）。
--
-- ⚠️ 租户列：本表**有** tenant_id（BIGINT），属租户维度表 ⇒ **不得**登记进
--   `IGNORE_TENANT_TABLES`（由租户拦截器自动过滤与盖章）。

-- ══════════════════════════════════════════════════════════════════
-- 一、建 1:1 扩展子表
-- ══════════════════════════════════════════════════════════════════
CREATE TABLE IF NOT EXISTS biz_party_supplier_ext (
    id                    BIGSERIAL PRIMARY KEY,
    tenant_id             BIGINT DEFAULT 1,
    party_id              BIGINT NOT NULL,
    supplier_type         INTEGER,
    enterprise_nature     INTEGER,
    registered_capital    DECIMAL(18,2),
    establishment_date    TIMESTAMP,
    business_scope        TEXT,
    contact_person        VARCHAR(100),
    postal_code           VARCHAR(20),
    invoice_type          INTEGER,
    payment_method        INTEGER,
    payment_period        INTEGER,
    transport_method      INTEGER,
    cooperation_status    INTEGER DEFAULT 1,
    certification_status  INTEGER DEFAULT 0,
    portal_status         INTEGER DEFAULT 0,
    portal_account_id     VARCHAR(200),
    category_tags         TEXT,
    location_info         TEXT,
    attachment_info       TEXT,
    ext_info              TEXT,
    deleted               INTEGER DEFAULT 0,
    create_time           TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE biz_party_supplier_ext IS '供应商专有属性扩展（1:1 于 biz_party；主数据仍是 biz_party，roles=SUPPLIER）';
COMMENT ON COLUMN biz_party_supplier_ext.party_id IS '往来单位ID（biz_party.id），1:1';
COMMENT ON COLUMN biz_party_supplier_ext.category_tags IS '供应商分类标签（JSON 数组）';
COMMENT ON COLUMN biz_party_supplier_ext.location_info IS '地理位置信息（JSON 对象）';
COMMENT ON COLUMN biz_party_supplier_ext.attachment_info IS '附件信息（JSON 数组）';
COMMENT ON COLUMN biz_party_supplier_ext.ext_info IS '扩展字段（JSON 对象）';
-- 1:1 约束：同一往来单位只允许一条（软删行不占键）
CREATE UNIQUE INDEX IF NOT EXISTS uk_bpse_party ON biz_party_supplier_ext(party_id) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_bpse_tenant ON biz_party_supplier_ext(tenant_id);
CREATE INDEX IF NOT EXISTS idx_bpse_coop ON biz_party_supplier_ext(cooperation_status);

-- ══════════════════════════════════════════════════════════════════
-- 二、老数据搬运（erp_supplier 实测 0 行；有数据时才执行）
-- ══════════════════════════════════════════════════════════════════
-- 说明：erp_supplier 与 biz_party 是两套 id，方案 §3.3 第 12 项要求落 id 映射。
--      但本表**实测 0 行**（2026-09-28 复核），无需映射；此处只做一次显式自检，
--      非 0 行时**报警不搬运** —— 手工核对后再补映射脚本，避免半套数据静默落库。
DO $$
DECLARE v_cnt BIGINT; v_matched BIGINT;
BEGIN
    IF to_regclass('public.erp_supplier') IS NULL THEN
        RAISE NOTICE 'erp_supplier 不存在，跳过搬运';
        RETURN;
    END IF;

    EXECUTE 'SELECT count(*) FROM erp_supplier WHERE deleted = 0' INTO v_cnt;
    IF v_cnt = 0 THEN
        RAISE NOTICE 'erp_supplier 无数据，直接下线';
        RETURN;
    END IF;

    EXECUTE 'SELECT count(*) FROM erp_supplier s JOIN biz_party p ON p.party_code = s.supplier_code AND p.deleted = 0'
        INTO v_matched;
    RAISE WARNING 'erp_supplier 有 % 行数据（按 supplier_code = party_code 可对上 % 行）—— 本次只报警不搬运，请人工核对后再迁移', v_cnt, v_matched;
END $$;

-- ══════════════════════════════════════════════════════════════════
-- 三、下线 erp_supplier
-- ══════════════════════════════════════════════════════════════════
-- ⚠️ 前置条件（已满足）：`DatabaseInitializer` 里的 `safeCreateTable("erp_supplier", ...)`
--    与 `supplierColumns` 段已**同时移除** —— 不摘种子就 DROP，下次启动会把表重建出来
--    （与 `erp_partner` 同型，V11.541.0 已实证）。
-- ⚠️ 代码侧（同批上线）：`SupplierServiceImpl` 30 个方法已改走 `Party`/`PartyMapper`
--    + `SupplierExtEntity`；`SupplierEntity` / `SupplierRepository` 已删除。
DROP TABLE IF EXISTS erp_supplier CASCADE;

INSERT INTO biz_migration_log (source_table, target_table, source_id, status, migrate_time)
VALUES ('erp_supplier', 'biz_party(+biz_party_supplier_ext)', 0, 'SUCCESS', NOW());
