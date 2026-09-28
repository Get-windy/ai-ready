-- V11.542.0: 等级体系重构（b + a 组合）
--
-- 方案：docs/往来单位与配送模块合并方案-20260928.md §1（用户 2026-09-28 裁定）
--   往来单位一律统一到 biz_party，「客户/供应商/物流/其他」是**类型**而不是不同的主档。
--   但等级维度**侧重点完全不同**（客户看折扣/授信/账期，供应商看交付/质量/价格竞争力，
--   物流看时效/破损/成本），硬塞一张表只会全靠冗余字段、查询校验互相牵制；
--   而往来单位类型远不止三种，为每类都建表也不现实 ⇒ **主要 3 类独立建表，其余混用一张**。
--
-- 【等级定义表】
--   biz_customer_grade      客户等级      ← 已存在（V8.17.0），保留不动
--   biz_supplier_grade      供应商等级    ← 本迁移新建（独立）
--   biz_logistics_grade     物流等级      ← 本迁移新建（独立）
--   biz_party_grade         其他往来单位等级 ← 本迁移新建（**混用一张**，grade_scope 区分类型）
--
-- 【等级关系表】（往来单位 ↔ 等级）
--   biz_party_customer_grade   ← 由 biz_party_grade_relation **改名迁移**（3357 条数据全带过去）
--   biz_party_supplier_grade   ← 本迁移新建
--   biz_party_logistics_grade  ← 本迁移新建
--   biz_party_grade_relation   ← **保留并扩展**（混用；补 party_role 区分类型、补 tenant_id 与其他关系表对齐）
--
-- 为什么关系表也要分：关系表要能**真正外键指向各自的定义表**，才能避免「靠约定区分类型」的隐患；
-- 只有「其他」类型共用关系表时才靠 party_role 字段区分。

-- ══════════════════════════════════════════════════════════════════
-- 一、等级定义表
-- ══════════════════════════════════════════════════════════════════

-- 1) 供应商等级：侧重「交付准时率 / 质量合格率 / 价格竞争力 / 合作年限 / 考核总分」
CREATE TABLE IF NOT EXISTS biz_supplier_grade (
    id                      BIGSERIAL PRIMARY KEY,
    tenant_id               BIGINT DEFAULT 1,
    grade_code              VARCHAR(50),
    grade_name              VARCHAR(100) NOT NULL,
    grade_level             INTEGER DEFAULT 0,
    on_time_delivery_rate   DECIMAL(6,2),
    quality_pass_rate       DECIMAL(6,2),
    price_competitiveness   DECIMAL(6,2),
    cooperation_years       DECIMAL(6,2),
    assessment_score        DECIMAL(10,2),
    min_score               DECIMAL(10,2),
    max_score               DECIMAL(10,2),
    grade_icon              VARCHAR(100),
    grade_color             VARCHAR(50),
    sort_order              INTEGER DEFAULT 0,
    status                  INTEGER DEFAULT 1,
    description             VARCHAR(500),
    remark                  VARCHAR(500),
    deleted                 INTEGER DEFAULT 0,
    create_by               BIGINT,
    create_time             TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by               BIGINT,
    update_time             TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE biz_supplier_grade IS '供应商等级定义（独立表；往来单位统一后按类型分开的等级体系之一）';
CREATE UNIQUE INDEX IF NOT EXISTS uk_biz_supplier_grade_code
    ON biz_supplier_grade(tenant_id, grade_code) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_biz_supplier_grade_tenant ON biz_supplier_grade(tenant_id);
CREATE INDEX IF NOT EXISTS idx_biz_supplier_grade_status ON biz_supplier_grade(status, deleted);

-- 2) 物流等级：侧重「时效达成率 / 破损率 / 平均成本 / 覆盖区域 / 响应时长」
CREATE TABLE IF NOT EXISTS biz_logistics_grade (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT DEFAULT 1,
    grade_code          VARCHAR(50),
    grade_name          VARCHAR(100) NOT NULL,
    grade_level         INTEGER DEFAULT 0,
    on_time_rate        DECIMAL(6,2),
    damage_rate         DECIMAL(6,2),
    avg_cost            DECIMAL(18,2),
    coverage_area       VARCHAR(500),
    response_hours      DECIMAL(8,2),
    min_score           DECIMAL(10,2),
    max_score           DECIMAL(10,2),
    grade_icon          VARCHAR(100),
    grade_color         VARCHAR(50),
    sort_order          INTEGER DEFAULT 0,
    status              INTEGER DEFAULT 1,
    description         VARCHAR(500),
    remark              VARCHAR(500),
    deleted             INTEGER DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE biz_logistics_grade IS '物流等级定义（独立表；侧重时效/破损/成本）';
CREATE UNIQUE INDEX IF NOT EXISTS uk_biz_logistics_grade_code
    ON biz_logistics_grade(tenant_id, grade_code) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_biz_logistics_grade_tenant ON biz_logistics_grade(tenant_id);
CREATE INDEX IF NOT EXISTS idx_biz_logistics_grade_status ON biz_logistics_grade(status, deleted);

-- 3) 其他往来单位等级：**混用一张**，靠 grade_scope（值域同 biz_party.roles）区分类型。
--    只放共性字段；差异字段走 ext_info(JSON)，确有必要再升格为独立列。
CREATE TABLE IF NOT EXISTS biz_party_grade (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT DEFAULT 1,
    grade_scope     VARCHAR(32) NOT NULL,
    grade_code      VARCHAR(50),
    grade_name      VARCHAR(100) NOT NULL,
    grade_level     INTEGER DEFAULT 0,
    ext_info        TEXT,
    grade_icon      VARCHAR(100),
    grade_color     VARCHAR(50),
    sort_order      INTEGER DEFAULT 0,
    status          INTEGER DEFAULT 1,
    description     VARCHAR(500),
    remark          VARCHAR(500),
    deleted         INTEGER DEFAULT 0,
    create_by       BIGINT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE biz_party_grade IS '其他往来单位等级定义（混用表；grade_scope 值域同 biz_party.roles）';
COMMENT ON COLUMN biz_party_grade.grade_scope IS '等级所属往来单位类型：OTHER 及未来新增类型（CUSTOMER/SUPPLIER/LOGISTICS 走各自独立表）';
-- 唯一键：同一 scope 内编码唯一
CREATE UNIQUE INDEX IF NOT EXISTS uk_biz_party_grade_scope_code
    ON biz_party_grade(tenant_id, grade_scope, grade_code) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_biz_party_grade_tenant ON biz_party_grade(tenant_id);
CREATE INDEX IF NOT EXISTS idx_biz_party_grade_scope ON biz_party_grade(grade_scope);

-- ══════════════════════════════════════════════════════════════════
-- 二、等级关系表（4 张形状一致，只是指向不同定义表）
-- ══════════════════════════════════════════════════════════════════

-- 4) 客户等级关系（由 biz_party_grade_relation 改名迁移而来）
CREATE TABLE IF NOT EXISTS biz_party_customer_grade (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT DEFAULT 1,
    party_id            BIGINT NOT NULL,
    grade_id            BIGINT,
    grade_code          VARCHAR(50),
    grade_name          VARCHAR(100),
    total_amount        DECIMAL(18,2),
    total_orders        INTEGER,
    obtain_time         TIMESTAMP,
    expire_time         TIMESTAMP,
    permanent           BOOLEAN DEFAULT FALSE,
    previous_grade_id   BIGINT,
    upgrade_time        TIMESTAMP,
    downgrade_time      TIMESTAMP,
    downgrade_reason    VARCHAR(500),
    manual_adjust       BOOLEAN DEFAULT FALSE,
    adjust_by           BIGINT,
    adjust_reason       VARCHAR(500),
    status              INTEGER DEFAULT 1,
    deleted             INTEGER DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE biz_party_customer_grade IS '客户等级关系（biz_party × biz_customer_grade）；由 biz_party_grade_relation 改名迁移';
CREATE INDEX IF NOT EXISTS idx_bpcg_party ON biz_party_customer_grade(party_id);
CREATE INDEX IF NOT EXISTS idx_bpcg_grade ON biz_party_customer_grade(grade_id);
CREATE INDEX IF NOT EXISTS idx_bpcg_tenant ON biz_party_customer_grade(tenant_id, status, deleted);

-- 5) 供应商等级关系
CREATE TABLE IF NOT EXISTS biz_party_supplier_grade (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT DEFAULT 1,
    party_id            BIGINT NOT NULL,
    grade_id            BIGINT,
    grade_code          VARCHAR(50),
    grade_name          VARCHAR(100),
    total_amount        DECIMAL(18,2),
    total_orders        INTEGER,
    obtain_time         TIMESTAMP,
    expire_time         TIMESTAMP,
    permanent           BOOLEAN DEFAULT FALSE,
    previous_grade_id   BIGINT,
    upgrade_time        TIMESTAMP,
    downgrade_time      TIMESTAMP,
    downgrade_reason    VARCHAR(500),
    manual_adjust       BOOLEAN DEFAULT FALSE,
    adjust_by           BIGINT,
    adjust_reason       VARCHAR(500),
    status              INTEGER DEFAULT 1,
    deleted             INTEGER DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE biz_party_supplier_grade IS '供应商等级关系（biz_party × biz_supplier_grade）';
CREATE INDEX IF NOT EXISTS idx_bpsg_party ON biz_party_supplier_grade(party_id);
CREATE INDEX IF NOT EXISTS idx_bpsg_grade ON biz_party_supplier_grade(grade_id);
CREATE INDEX IF NOT EXISTS idx_bpsg_tenant ON biz_party_supplier_grade(tenant_id, status, deleted);

-- 6) 物流等级关系
CREATE TABLE IF NOT EXISTS biz_party_logistics_grade (
    id                  BIGSERIAL PRIMARY KEY,
    tenant_id           BIGINT DEFAULT 1,
    party_id            BIGINT NOT NULL,
    grade_id            BIGINT,
    grade_code          VARCHAR(50),
    grade_name          VARCHAR(100),
    total_amount        DECIMAL(18,2),
    total_orders        INTEGER,
    obtain_time         TIMESTAMP,
    expire_time         TIMESTAMP,
    permanent           BOOLEAN DEFAULT FALSE,
    previous_grade_id   BIGINT,
    upgrade_time        TIMESTAMP,
    downgrade_time      TIMESTAMP,
    downgrade_reason    VARCHAR(500),
    manual_adjust       BOOLEAN DEFAULT FALSE,
    adjust_by           BIGINT,
    adjust_reason       VARCHAR(500),
    status              INTEGER DEFAULT 1,
    deleted             INTEGER DEFAULT 0,
    create_by           BIGINT,
    create_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by           BIGINT,
    update_time         TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE biz_party_logistics_grade IS '物流等级关系（biz_party × biz_logistics_grade）';
CREATE INDEX IF NOT EXISTS idx_bplg_party ON biz_party_logistics_grade(party_id);
CREATE INDEX IF NOT EXISTS idx_bplg_grade ON biz_party_logistics_grade(grade_id);
CREATE INDEX IF NOT EXISTS idx_bplg_tenant ON biz_party_logistics_grade(tenant_id, status, deleted);

-- 7) biz_party_grade_relation：保留为「其他类型」混用关系表，并与其他三张对齐
--    · 补 party_role（值域同 biz_party.roles）：混用表靠它区分类型
--    · 补 tenant_id：原表无此列、租户归属靠 party_id 推导并被登记进 IGNORE_TENANT_TABLES；
--      客户数据迁出后本表只服务「其他」类型，补齐租户列后可与其他关系表同口径自动过滤
ALTER TABLE biz_party_grade_relation ADD COLUMN IF NOT EXISTS party_role VARCHAR(32);
ALTER TABLE biz_party_grade_relation ADD COLUMN IF NOT EXISTS tenant_id BIGINT DEFAULT 1;
COMMENT ON COLUMN biz_party_grade_relation.party_role IS '往来单位角色：OTHER 及未来新增类型（值域同 biz_party.roles）';
CREATE INDEX IF NOT EXISTS idx_bpgr_party_role ON biz_party_grade_relation(party_role);

-- ══════════════════════════════════════════════════════════════════
-- 三、数据迁移
-- ══════════════════════════════════════════════════════════════════

-- 3.1 客户等级关系：biz_party_grade_relation → biz_party_customer_grade
--
-- ⚠️ 三步必须原子完成（插 → 校验行数 → 删源），任何一步不齐就 RAISE 让整迁移回滚，
--    避免出现「拷贝了但源没删（重复）」或「源删了但拷贝不全（丢数据）」。
-- ⚠️ 这里是**同一事务内的 insert/delete 行数比对**，不是跨迁移快照断言
--    （后者会因为两次迁移之间 E2E 又建了数据而恒失败，见 flyway-selfcheck-no-snapshot-assert）。
DO $$
DECLARE
    v_src  BIGINT;
    v_ins  BIGINT;
    v_del  BIGINT;
BEGIN
    SELECT count(*) INTO v_src FROM biz_party_grade_relation WHERE deleted = 0;

    IF v_src = 0 THEN
        RAISE NOTICE 'biz_party_grade_relation 无待迁移的客户等级关系，跳过';
    ELSIF EXISTS (SELECT 1 FROM biz_party_customer_grade) THEN
        RAISE NOTICE 'biz_party_customer_grade 已有数据，判定为已迁移，跳过（幂等）';
    ELSE
        INSERT INTO biz_party_customer_grade (
            id, tenant_id, party_id, grade_id, grade_code, grade_name,
            total_amount, total_orders, obtain_time, expire_time, permanent,
            previous_grade_id, upgrade_time, downgrade_time, downgrade_reason,
            manual_adjust, adjust_by, adjust_reason, status, deleted,
            create_by, create_time, update_by, update_time)
        SELECT r.id,
               COALESCE(p.tenant_id, 1),   -- 租户归属由 party_id 推导；查不到单位时退回系统租户 1
               r.party_id, r.grade_id, r.grade_code, r.grade_name,
               r.total_amount, r.total_orders, r.obtain_time, r.expire_time, r.permanent,
               r.previous_grade_id, r.upgrade_time, r.downgrade_time, r.downgrade_reason,
               r.manual_adjust, r.adjust_by, r.adjust_reason, r.status, r.deleted,
               r.create_by, r.create_time, r.update_by, r.update_time
          FROM biz_party_grade_relation r
          LEFT JOIN biz_party p ON p.id = r.party_id
         WHERE r.deleted = 0;
        GET DIAGNOSTICS v_ins = ROW_COUNT;

        DELETE FROM biz_party_grade_relation WHERE deleted = 0;
        GET DIAGNOSTICS v_del = ROW_COUNT;

        IF v_ins <> v_src THEN
            RAISE EXCEPTION '客户等级关系迁移行数不符：源 % 行、拷贝 % 行', v_src, v_ins;
        END IF;
        IF v_del <> v_ins THEN
            RAISE EXCEPTION '客户等级关系源表清理行数不符：拷贝 % 行、删除 % 行（将回滚）', v_ins, v_del;
        END IF;

        -- 显式带 id 插入后必须把序列推到 max(id)+1，否则后续自增插入撞主键
        PERFORM setval(pg_get_serial_sequence('biz_party_customer_grade', 'id'),
                       COALESCE((SELECT MAX(id) FROM biz_party_customer_grade), 0) + 1, false);
        RAISE NOTICE '客户等级关系已迁移 % 行：biz_party_grade_relation → biz_party_customer_grade', v_ins;
    END IF;
END $$;

-- 3.2 供应商等级：erp_supplier_level → biz_supplier_grade（改造二的前置，顺手先接上）
--     erp_supplier_level 现有 0 行；表若不存在（已被清理）则整段跳过。
DO $$
DECLARE
    v_ins BIGINT;
BEGIN
    IF to_regclass('public.erp_supplier_level') IS NULL THEN
        RAISE NOTICE 'erp_supplier_level 不存在，跳过供应商等级迁移';
        RETURN;
    END IF;

    IF EXISTS (SELECT 1 FROM biz_supplier_grade) THEN
        RAISE NOTICE 'biz_supplier_grade 已有数据，判定为已迁移，跳过（幂等）';
    ELSE
        INSERT INTO biz_supplier_grade (
            tenant_id, grade_code, grade_name, grade_level,
            min_score, max_score, grade_icon, grade_color,
            sort_order, status, description, deleted,
            create_by, create_time, update_by, update_time)
        SELECT CASE WHEN l.tenant_id ~ '^[0-9]+$' THEN l.tenant_id::BIGINT ELSE 1 END,
               l.level_code, l.level_name, COALESCE(l.priority_level, l.sort_order, 0),
               l.min_score, l.max_score, l.level_icon, l.level_color,
               l.sort_order, CASE WHEN l.is_active IS FALSE THEN 0 ELSE 1 END,
               l.level_description, 0,
               NULL, COALESCE(l.created_time, NOW()), NULL, COALESCE(l.updated_time, NOW())
          FROM erp_supplier_level l
         WHERE l.deleted = 0;
        GET DIAGNOSTICS v_ins = ROW_COUNT;
        RAISE NOTICE '供应商等级已迁移 % 行：erp_supplier_level → biz_supplier_grade', v_ins;
    END IF;
END $$;

-- 3.3 迁移日志（供追溯与回滚）
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, migrate_time)
VALUES
    ('biz_party_grade_relation', 'biz_party_customer_grade', 0, 'SUCCESS', NOW()),
    ('erp_supplier_level',       'biz_supplier_grade',       0, 'SUCCESS', NOW());

-- ══════════════════════════════════════════════════════════════════
-- 四、下线旧表
-- ══════════════════════════════════════════════════════════════════
-- erp_supplier_level 的等级数据已迁入 biz_supplier_grade；代码侧 SupplierLevelEntity
-- 同步改指新表（否则 /api/v1/supplier-portal/levels 会 500）。
DROP TABLE IF EXISTS erp_supplier_level CASCADE;
