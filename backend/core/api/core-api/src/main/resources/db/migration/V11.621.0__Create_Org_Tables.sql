-- ============================================================
-- B7-1 多组织（第一步）：组织主数据 + 用户组织授权 + 账套表（只建结构）
--
-- 设计书：《P0-六项架构改造设计-B7C1C5D1D2E5-20261010.md》§1.3、§10.3（A 案）
--
-- ## A 案（已拍，勿改）
--   `sys_department` / `sys_dept` **保持不动**（「本部门及以下」数据范围语义不能碰）；
--   新建 `sys_org` 浮在它**之上**；「组织架构」页（菜单 80627）把两者**合并成一棵树**展示。
--   本迁移**不新增菜单**（并入现有 80627），也不落任何业务单据的 org_id（那是 B7-2/B7-3）。
--
-- ## 本批建三张表
--   ① `sys_org`           组织主数据（树形；COMPANY 节点 = 法人主体）
--   ② `sys_user_org`      用户 ↔ 组织（多对多 + 默认组织）—— 决定「能看哪些组织」
--   ③ `sys_accounting_book` 账套（法人级，多法人 = 多账套）—— **本批只建结构、不启用**，
--      为「以后加法人不用改结构」预留（设计书 §1.3 ③）。无实体/无服务，B7-3 启用。
--
-- ## 「法人」怎么落（B7 的关键区分）
--   · `org_type = COMPANY` 的节点 = 法人 ⇒ `is_legal_entity = 1` 且 `legal_entity_id = 自身 id`；
--   · 其下**所有**节点（BRANCH/STORE/WAREHOUSE/DEPT…）的 `legal_entity_id` 指向该 COMPANY。
--   · 「某组织属于哪个法人」= 一条查询读 `sys_org.legal_entity_id`（**不靠遍历祖先猜**）；
--     该列由服务端在**新建 / 改父子关系时级联维护**（见 SysOrgServiceImpl#cascadeLegalEntity）。
--
-- ## 租户口径（红线：tenant_id 优先于组织维度）
--   三张表**都带 `tenant_id`**且**不**登记进 `MyBatisPlusConfig.isTenantIgnoredTable` ——
--   由租户拦截器按会话租户自动过滤。判据与同仓主数据一致：「既有主数据带 tenant_id ⇒ 新表也带」。
--   ⇒ 组织过滤（B7-2 才做）绝不会让 A 租户看到 B 租户的数据：先租户、后组织。
--   本批尚未引入组织过滤插件，但表结构与查询口径（全部经带 tenant_id 的表）已为此留好。
--
-- ## 编码唯一性
--   逻辑删除语义下用**部分唯一索引**（`WHERE deleted = 0`），范式见 V11.584.0：
--   软删掉的档案不占编码，用户删掉一个编码后还能建回同一个编码。
--
-- ## 权限码
--   6 个 `tenant-admin:org:*` 码，归属模块 settings（按 `tenant-admin:` 前缀映射）。
--   除插 sys_permission 外**必须绑定超管角色**（sys_role_permission, role_id=1），
--   否则平台管理员自己点不了（口径见 V11.466.0）。
--   ⚠️ 本批**不新增菜单**：现有 80627 的 menu_code 是 `tenant-admin:department`，由
--   `tenant-admin:department:*` 提供可见性，故菜单侧无需改动（MenuPermissionDeriver 前缀规则）。
--
-- ## id 号段（实测空闲）
--   权限码 134000~134005（133005 起下一个可用；133000~133004 已被占用），
--   角色关联 9920000 起（9900000/9900999 已用，991xxxx 及 992xxxx 空闲）。
--
-- 【回滚】
--   DELETE FROM sys_role_permission WHERE permission_id BETWEEN 134000 AND 134005;
--   DELETE FROM sys_permission     WHERE id BETWEEN 134000 AND 134005;
--   DROP TABLE IF EXISTS sys_accounting_book, sys_user_org, sys_org;
-- ============================================================

-- ══════════════════════════════════════════════════════════════
-- 一、建表
-- ══════════════════════════════════════════════════════════════

-- 1) 组织主数据（树形）
CREATE TABLE IF NOT EXISTS sys_org (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT       DEFAULT 1,
    code            VARCHAR(64)  NOT NULL,
    name            VARCHAR(100) NOT NULL,
    parent_id       BIGINT       DEFAULT 0,
    org_type        VARCHAR(20)  NOT NULL DEFAULT 'DEPT',
    level_path      VARCHAR(500),
    is_legal_entity INTEGER      DEFAULT 0,
    legal_entity_id BIGINT,
    legal_person    VARCHAR(64),
    tax_no          VARCHAR(64),
    reg_address     VARCHAR(255),
    invoice_title   VARCHAR(200),
    bank_name       VARCHAR(128),
    bank_account    VARCHAR(64),
    status          INTEGER      DEFAULT 1,
    sort_no         INTEGER      DEFAULT 0,
    remark          VARCHAR(500),
    create_by       BIGINT,
    create_time     TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_by       BIGINT,
    update_time     TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    deleted         INTEGER      DEFAULT 0
);
COMMENT ON TABLE  sys_org                 IS '组织主数据（树形；B7-1。COMPANY 节点=法人主体，浮在 sys_department 之上，A 案）';
COMMENT ON COLUMN sys_org.tenant_id       IS '所属租户（由租户拦截器自动过滤；红线：tenant_id 优先于组织维度）';
COMMENT ON COLUMN sys_org.code            IS '组织编码（同租户内唯一，仅约束未删除行）';
COMMENT ON COLUMN sys_org.name            IS '组织名称';
COMMENT ON COLUMN sys_org.parent_id       IS '父组织 id，顶层为 0（跨表不关联部门，合并树见 SysOrgService#mergedTree）';
COMMENT ON COLUMN sys_org.org_type        IS '组织类型：COMPANY 公司(法人) / BRANCH 分公司 / STORE 门店 / WAREHOUSE 仓库 / DEPT 部门';
COMMENT ON COLUMN sys_org.level_path      IS '祖级路径（不含自身），顶层为 0，如 0,12,34；改父子关系时级联重算';
COMMENT ON COLUMN sys_org.is_legal_entity IS '是否法人：1 是（仅 COMPANY 节点）/ 0 否';
COMMENT ON COLUMN sys_org.legal_entity_id IS '所属法人的 sys_org.id；COMPANY 节点为自身；「这单属于哪个法人」一条查询定死，不靠遍历猜';
COMMENT ON COLUMN sys_org.legal_person    IS '法人代表（法人要素，仅 COMPANY 节点填写）';
COMMENT ON COLUMN sys_org.tax_no          IS '统一社会信用代码（法人要素，仅 COMPANY 节点填写）';
COMMENT ON COLUMN sys_org.reg_address     IS '注册地址（法人要素，仅 COMPANY 节点填写）';
COMMENT ON COLUMN sys_org.invoice_title   IS '开票抬头（法人要素，仅 COMPANY 节点填写）';
COMMENT ON COLUMN sys_org.bank_name       IS '开户行（法人要素，仅 COMPANY 节点填写）';
COMMENT ON COLUMN sys_org.bank_account    IS '银行账号（法人要素，仅 COMPANY 节点填写）';
COMMENT ON COLUMN sys_org.status          IS '状态：1 启用 / 0 停用（与 bas_* 主数据同口径）';
COMMENT ON COLUMN sys_org.sort_no         IS '同层展示排序号，越小越前';
COMMENT ON COLUMN sys_org.remark          IS '备注';
COMMENT ON COLUMN sys_org.deleted         IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN sys_org.create_by       IS '创建人';
COMMENT ON COLUMN sys_org.create_time     IS '创建时间';
COMMENT ON COLUMN sys_org.update_by       IS '更新人';
COMMENT ON COLUMN sys_org.update_time     IS '更新时间';

-- 2) 用户 ↔ 组织（多对多 + 默认组织）
CREATE TABLE IF NOT EXISTS sys_user_org (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT    DEFAULT 1,
    user_id     BIGINT    NOT NULL,
    org_id      BIGINT    NOT NULL,
    is_default  INTEGER   DEFAULT 0,
    deleted     INTEGER   DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  sys_user_org            IS '用户↔组织授权（B7-1；多对多 + 每用户至多一个默认组织）';
COMMENT ON COLUMN sys_user_org.tenant_id  IS '所属租户（由租户拦截器自动过滤；绝不跨租户授权）';
COMMENT ON COLUMN sys_user_org.user_id    IS '用户 id（sys_user.id）';
COMMENT ON COLUMN sys_user_org.org_id     IS '组织 id（sys_org.id）';
COMMENT ON COLUMN sys_user_org.is_default IS '是否默认组织：1 是（每用户至多一个）/ 0 否';
COMMENT ON COLUMN sys_user_org.deleted    IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN sys_user_org.create_time IS '创建时间';
COMMENT ON COLUMN sys_user_org.update_time IS '更新时间';

-- 3) 账套（法人级）—— 本批只建结构、不启用（B7-3 用）
CREATE TABLE IF NOT EXISTS sys_accounting_book (
    id                BIGSERIAL PRIMARY KEY,
    tenant_id         BIGINT       DEFAULT 1,
    org_id            BIGINT,
    code              VARCHAR(64)  NOT NULL,
    name              VARCHAR(100) NOT NULL,
    fiscal_year_start VARCHAR(5)   DEFAULT '01-01',
    currency          VARCHAR(16)  DEFAULT 'CNY',
    chart_of_accounts VARCHAR(64),
    status            INTEGER      DEFAULT 1,
    remark            VARCHAR(500),
    deleted           INTEGER      DEFAULT 0,
    create_by         BIGINT,
    create_time       TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    update_by         BIGINT,
    update_time       TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  sys_accounting_book                   IS '账套（法人级；多法人=多账套。⚠️ B7-1 只建结构、不启用，B7-3 启用）';
COMMENT ON COLUMN sys_accounting_book.tenant_id         IS '所属租户（由租户拦截器自动过滤）';
COMMENT ON COLUMN sys_accounting_book.org_id            IS '所属法人（sys_org.id，org_type=COMPANY）；单人单法人阶段先只启用 1 个默认账套';
COMMENT ON COLUMN sys_accounting_book.code              IS '账套编码（同租户内唯一，仅约束未删除行）';
COMMENT ON COLUMN sys_accounting_book.name              IS '账套名称';
COMMENT ON COLUMN sys_accounting_book.fiscal_year_start IS '会计年度起始（MM-DD，如 01-01）';
COMMENT ON COLUMN sys_accounting_book.currency          IS '记账本位币（引用 bas_currency.code）';
COMMENT ON COLUMN sys_accounting_book.chart_of_accounts IS '科目表标识（B7-3 启用）';
COMMENT ON COLUMN sys_accounting_book.status            IS '状态：1 启用 / 0 停用';
COMMENT ON COLUMN sys_accounting_book.remark            IS '备注';
COMMENT ON COLUMN sys_accounting_book.deleted           IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN sys_accounting_book.create_by         IS '创建人';
COMMENT ON COLUMN sys_accounting_book.create_time       IS '创建时间';
COMMENT ON COLUMN sys_accounting_book.update_by         IS '更新人';
COMMENT ON COLUMN sys_accounting_book.update_time       IS '更新时间';

-- ══════════════════════════════════════════════════════════════
-- 二、索引：编码（自然键）同租户唯一 + 常用查询
-- ══════════════════════════════════════════════════════════════
CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_org_tenant_code
    ON sys_org (tenant_id, code) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_sys_org_parent
    ON sys_org (tenant_id, parent_id);
-- 法人归属解析（resolveLegalEntityId）与「按法人归集」都走这条
CREATE INDEX IF NOT EXISTS idx_sys_org_legal_entity
    ON sys_org (tenant_id, legal_entity_id);

-- 同一用户不能重复授权同一组织
CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_user_org_binding
    ON sys_user_org (tenant_id, user_id, org_id) WHERE deleted = 0;
-- 同一用户至多一个默认组织（部分唯一索引兜底，Java 侧另有一层校验）
CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_user_org_default
    ON sys_user_org (tenant_id, user_id) WHERE deleted = 0 AND is_default = 1;

CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_accounting_book_tenant_code
    ON sys_accounting_book (tenant_id, code) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_sys_accounting_book_org
    ON sys_accounting_book (tenant_id, org_id);

-- ══════════════════════════════════════════════════════════════
-- 三、权限码（6 个）+ 绑定超管角色
-- ══════════════════════════════════════════════════════════════
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type,
                            api_path, method, sort, visible, status, module_code)
SELECT v.id, 0, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0, 'settings'
FROM (VALUES
 (134000, '组织查询',   'tenant-admin:org:list',   '/api/system/org/tree',            'GET',    1340),
 (134001, '组织详情',   'tenant-admin:org:query',  '/api/system/org/{id}',            'GET',    1341),
 (134002, '组织新增',   'tenant-admin:org:create', '/api/system/org',                 'POST',   1342),
 (134003, '组织编辑',   'tenant-admin:org:edit',   '/api/system/org/{id}',            'PUT',    1343),
 (134004, '组织删除',   'tenant-admin:org:delete', '/api/system/org/{id}',            'DELETE', 1344),
 (134005, '组织授权',   'tenant-admin:org:auth',   '/api/system/org/auth/users/{id}', 'PUT',    1345)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 绑定超管角色（role_id=1）：不绑则平台管理员自己也被 403（V11.466.0 口径）
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT 9920000 + row_number() OVER (ORDER BY p.id), 1, p.id, 1, now()
FROM sys_permission p
WHERE p.id BETWEEN 134000 AND 134005
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                  WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- ══════════════════════════════════════════════════════════════
-- 四、自检：只断言不变量，不断言行数快照
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_tables INTEGER;
    v_tid    INTEGER;
    v_idx    INTEGER;
    v_perm   INTEGER;
    v_rp     INTEGER;
BEGIN
    -- 1) 3 张表都存在
    SELECT COUNT(*) INTO v_tables FROM information_schema.tables
     WHERE table_name IN ('sys_org','sys_user_org','sys_accounting_book');
    IF v_tables <> 3 THEN
        RAISE EXCEPTION '自检失败：B7-1 组织表只建了 % 张（期望 3）', v_tables;
    END IF;

    -- 2) 3 张表都带 tenant_id（红线：租户口径由拦截器自动过滤，不进忽略清单）
    SELECT COUNT(*) INTO v_tid FROM information_schema.columns
     WHERE column_name = 'tenant_id'
       AND table_name IN ('sys_org','sys_user_org','sys_accounting_book');
    IF v_tid <> 3 THEN
        RAISE EXCEPTION '自检失败：只有 % 张组织表带 tenant_id（期望 3）', v_tid;
    END IF;

    -- 3) 法人冗余列必须在（「一条查询定死所属法人」的物理落点）
    SELECT COUNT(*) INTO v_tid FROM information_schema.columns
     WHERE column_name = 'legal_entity_id' AND table_name = 'sys_org';
    IF v_tid <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_org.legal_entity_id 不存在';
    END IF;

    -- 4) 7 个索引都在
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE indexname IN ('uk_sys_org_tenant_code','idx_sys_org_parent','idx_sys_org_legal_entity',
                         'uk_sys_user_org_binding','uk_sys_user_org_default',
                         'uk_sys_accounting_book_tenant_code','idx_sys_accounting_book_org');
    IF v_idx <> 7 THEN
        RAISE EXCEPTION '自检失败：组织表索引只建了 % 个（期望 7）', v_idx;
    END IF;

    -- 5) 6 个权限码在库且归属 settings
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE deleted = 0 AND module_code = 'settings'
       AND permission_code IN ('tenant-admin:org:list','tenant-admin:org:query',
                               'tenant-admin:org:create','tenant-admin:org:edit',
                               'tenant-admin:org:delete','tenant-admin:org:auth');
    IF v_perm <> 6 THEN
        RAISE EXCEPTION '自检失败：组织权限码只入库 % 个（期望 6）', v_perm;
    END IF;

    -- 6) 权限码已绑定超管角色（否则平台管理员自己点不了）
    SELECT COUNT(*) INTO v_rp
      FROM sys_role_permission rp
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE rp.role_id = 1 AND p.id BETWEEN 134000 AND 134005;
    IF v_rp <> 6 THEN
        RAISE EXCEPTION '自检失败：仅 %/6 个组织权限码绑定了超管角色', v_rp;
    END IF;

    RAISE NOTICE 'V11.621.0 自检通过：组织 3 表（均带 tenant_id）+ legal_entity_id + 7 索引 + 6 权限码（已绑超管）';
END $$;
