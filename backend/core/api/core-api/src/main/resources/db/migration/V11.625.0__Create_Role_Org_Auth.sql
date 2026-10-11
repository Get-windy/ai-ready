-- ============================================================
-- B7-3：角色 × 组织/法人授权轴（`sys_role_org`）
--
-- 设计书：《P0-六项架构改造设计-B7C1C5D1D2E5-20261010.md》〇.5「权限：角色 × 法人授权」、
--         §1.3 ④「权限（双轴：部门轴 + 组织/法人轴）」。
--
-- ## 为什么是第二条数据轴（不是加两个字段）
--   所有者原话：「某些角色，具有多法人权限。某些角色只能指定法人操作。」
--   ⇒ 两种角色形态**不是两个字段，而是同一个字段（法人集合）的两种大小**：
--     · 多法人角色 = 授**多个**法人（或「全部法人」）⇒ 页内法人下拉**可选**；
--     · 单法人角色 = 只授 **1 个**法人       ⇒ 页内法人字段**锁定只读**。
--
-- ## 与部门轴（sys_data_scope）的关系：互不替代
--   · 部门轴（现状，**保留不动**）：`sys_data_scope`（角色 × 目标表 × rule_type），
--     管「**行级可见范围**」，由 DataPermissionInterceptor 消费；
--   · 组织/法人轴（本表）：`sys_role_org`（角色 × 组织），管「**该角色能在哪些组织/法人下作业**」，
--     由 OrgLineInnerInterceptor + 会话组织上下文共同消费。
--   两轴并列表述、互不替代（一个角色可以既限部门、又限法人）。
--
-- ## 有效法人集合（合并口径）
--   用户的有效组织/法人集合 = **其所有角色的并集**（本表，经 sys_user_role）
--                              ∪ **用户直授**（`sys_user_org`，B7-1 已建）
--   收敛成两样东西：① 会话「可选法人列表」（页内下拉的选项来源）；② SQL 过滤集（org_id IN (…)）。
--
-- ## 红线（写进注释，防后来者扩权）
--   ① 组织/法人过滤**永远在「授权集合内」收敛** —— 这是**减权**，不是扩权：
--      配置本表**绝不能**让用户看到授权外法人；
--   ② `tenant_id` 优先级**高于** `org_id` —— **先租户、后组织**，组织过滤绝不让 A 租户看到 B 租户数据。
--
-- ## can_operate（预留，一期统一置 1）
--   设计书〇.5 待拍处按推荐收口：**一期不分离「可见」与「可操作」**，但**预留列**——
--   与「账套先建结构、先启用 1 个」同一思路（以后要做分离时不用改结构）。
--
-- ## 租户口径
--   与 sys_org / sys_user_org 一致：本表带 `tenant_id` 且**不**登记进
--   `MyBatisPlusConfig.isTenantIgnoredTable`，由租户拦截器按会话租户自动过滤。
--
-- ## 编码唯一性
--   逻辑删除语义下用**部分唯一索引**（`WHERE deleted = 0`），范式见 V11.584.0 / V11.621.0。
--
-- ## 权限码
--   2 个 `tenant-admin:role-org:*` 码（id 134012~134013），归属模块 settings
--   （按 `tenant-admin:` 前缀映射）。**必须绑定超管角色**（role_id=1），否则平台管理员自己点不了
--   （口径见 V11.466.0 / V11.621.0）。
--   ⚠️ 本批**不新增菜单**：本轴并进「角色管理」页的新页签（RoleOrgTab），
--   由现有角色菜单提供入口，菜单侧无需改动。
--
-- ## id 号段（2026-10-11 更正 —— 首版号段撞车，见下）
--   权限码 **134012~134013**。首版误写 134006~134007「以为 134000~134005 是全部占用」，
--   实测 V11.621.0 占 134000~134005、**V11.623.0 占 134006~134011**（账套 5 + 删除 1）⇒
--   134006/134007 与「账套查询/详情」撞 `sys_permission_pkey`（全新库上必失败，已被
--   Testcontainers 真跑抓到）。本文件是新增、尚未在任何库应用，改号**无部署代价**。
--   角色关联 9920100 起（9920000~9920015 已被 V11.621.0/V11.623.0 占用）。
--
-- 【回滚】
--   DELETE FROM sys_role_permission WHERE permission_id BETWEEN 134012 AND 134013;
--   DELETE FROM sys_permission     WHERE id BETWEEN 134012 AND 134013;
--   DROP TABLE IF EXISTS sys_role_org;
-- ============================================================

-- ══════════════════════════════════════════════════════════════
-- 一、建表
-- ══════════════════════════════════════════════════════════════
CREATE TABLE IF NOT EXISTS sys_role_org (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT    DEFAULT 1,
    role_id     BIGINT    NOT NULL,
    org_id      BIGINT    NOT NULL,
    can_operate INTEGER   DEFAULT 1,
    deleted     INTEGER   DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  sys_role_org             IS '角色↔组织/法人授权（B7-3；与 sys_data_scope 部门轴**并列**的第二条数据轴，互不替代）';
COMMENT ON COLUMN sys_role_org.tenant_id   IS '所属租户（由租户拦截器自动过滤；红线：tenant_id 优先于 org_id，先租户后组织）';
COMMENT ON COLUMN sys_role_org.role_id     IS '角色 id（sys_role.id）；该角色能在哪些组织/法人下作业由本表决定';
COMMENT ON COLUMN sys_role_org.org_id      IS '组织 id（sys_org.id）；可指向 COMPANY(法人) 或任意组织节点';
COMMENT ON COLUMN sys_role_org.can_operate IS '是否可操作：1 可开单/过账 / 0 仅可见（一期统一置 1，预留列，见设计书〇.5）';
COMMENT ON COLUMN sys_role_org.deleted     IS '逻辑删除：0 未删 / 1 已删';
COMMENT ON COLUMN sys_role_org.create_time IS '创建时间';
COMMENT ON COLUMN sys_role_org.update_time IS '更新时间';

-- ══════════════════════════════════════════════════════════════
-- 二、索引：角色×组织唯一 + 常用查询
-- ══════════════════════════════════════════════════════════════
-- 同一角色不能重复授权同一组织
CREATE UNIQUE INDEX IF NOT EXISTS uk_sys_role_org_binding
    ON sys_role_org (tenant_id, role_id, org_id) WHERE deleted = 0;
-- 按角色取授权集合（角色授权页 / 有效集合合并）
CREATE INDEX IF NOT EXISTS idx_sys_role_org_role
    ON sys_role_org (tenant_id, role_id);
-- 按组织反查（组织删除时的引用保护、按组织归集授权）
CREATE INDEX IF NOT EXISTS idx_sys_role_org_org
    ON sys_role_org (tenant_id, org_id);

-- ══════════════════════════════════════════════════════════════
-- 三、权限码（2 个）+ 绑定超管角色
-- ══════════════════════════════════════════════════════════════
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type,
                            api_path, method, sort, visible, status, module_code)
SELECT v.id, 0, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0, 'settings'
FROM (VALUES
 (134012, '角色法人授权查询', 'tenant-admin:role-org:list',   '/api/role-org/list', 'GET',  1352),
 (134013, '角色法人授权保存', 'tenant-admin:role-org:assign', '/api/role-org/save', 'POST', 1353)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 绑定超管角色（role_id=1）：不绑则平台管理员自己也被 403（V11.466.0 口径）
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT 9920100 + row_number() OVER (ORDER BY p.id), 1, p.id, 1, now()
FROM sys_permission p
WHERE p.id BETWEEN 134012 AND 134013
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
    v_op     INTEGER;
BEGIN
    -- 1) 表存在
    SELECT COUNT(*) INTO v_tables FROM information_schema.tables WHERE table_name = 'sys_role_org';
    IF v_tables <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_role_org 未创建';
    END IF;

    -- 2) 带 tenant_id（红线：租户口径由拦截器过滤，不进忽略清单）
    SELECT COUNT(*) INTO v_tid FROM information_schema.columns
     WHERE table_name = 'sys_role_org' AND column_name = 'tenant_id';
    IF v_tid <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_role_org 缺 tenant_id（先租户后组织的物理前提）';
    END IF;

    -- 3) can_operate 预留列必须在（设计书〇.5 一期不分离、但留位）
    SELECT COUNT(*) INTO v_op FROM information_schema.columns
     WHERE table_name = 'sys_role_org' AND column_name = 'can_operate';
    IF v_op <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_role_org 缺 can_operate 预留列';
    END IF;

    -- 4) 3 个索引都在
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE indexname IN ('uk_sys_role_org_binding','idx_sys_role_org_role','idx_sys_role_org_org');
    IF v_idx <> 3 THEN
        RAISE EXCEPTION '自检失败：sys_role_org 索引只建了 % 个（期望 3）', v_idx;
    END IF;

    -- 5) 2 个权限码在库且归属 settings
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE deleted = 0 AND module_code = 'settings'
       AND permission_code IN ('tenant-admin:role-org:list','tenant-admin:role-org:assign');
    IF v_perm <> 2 THEN
        RAISE EXCEPTION '自检失败：角色法人授权权限码只入库 % 个（期望 2）', v_perm;
    END IF;

    -- 6) 权限码已绑定超管角色
    SELECT COUNT(*) INTO v_rp
      FROM sys_role_permission rp
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE rp.role_id = 1 AND p.id BETWEEN 134012 AND 134013;
    IF v_rp <> 2 THEN
        RAISE EXCEPTION '自检失败：仅 %/2 个角色法人授权权限码绑定了超管角色', v_rp;
    END IF;

    RAISE NOTICE 'V11.625.0 自检通过：sys_role_org（带 tenant_id + can_operate）+ 3 索引 + 2 权限码（已绑超管）';
END $$;
