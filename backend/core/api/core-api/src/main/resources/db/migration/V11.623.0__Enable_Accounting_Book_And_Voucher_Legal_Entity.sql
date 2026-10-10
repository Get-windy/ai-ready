-- ============================================================
-- B7-3（地基部分）：启用账套 + 凭证落法人 + 权限码
--
-- 设计书：《P0-六项架构改造设计-B7C1C5D1D2E5-20261010.md》§1.3、§10.3、§10.5
--
-- ## 本迁移做三件事
--   ① `sys_accounting_book` 本批**启用**（B7-1 只建了结构）：
--      编码 CRUD 的权限码 6 个（tenant-admin:accounting-book:*，归属 settings）
--      + 绑定超管角色。表结构不动（B7-1 已建好）。
--   ② `finance_voucher` 加两列：`org_id` / `legal_entity_id`（均 nullable）。
--      · `org_id` = 发生组织（记账时单据头传入的组织）；
--      · `legal_entity_id` = 发生组织所属法人的冗余（= 发起组织的法人，避免每次 JOIN 找祖先）。
--      两列由记账写路径写入（见 VoucherServiceImpl）。**不加 NOT NULL、不加默认值**，
--      存量凭证一律留 NULL —— 历史凭证没有记录发生组织，凭空回填 = 瞎造归属（红线）。
--   ③ `finance_voucher` 加 (tenant_id, org_id) 与 (tenant_id, legal_entity_id) 索引，
--      供「分法人筛选凭证 / 报表」使用。
--
-- ## 「分法人视图」口径（明确不做的事）
--   只在**现有**凭证查询 / 明细账查询上增加 `legal_entity_id` 页内筛选，报表口径**沿用现有实现**，不重定义。
--   **不做**法人间内部交易（内部客户/内部供应商虚拟主体、内部结算单、视同销售/视同采购）
--   与集团合并报表 / 内部交易抵销 —— 二者必须先由产品定义口径，本批不发明。
--
-- ## 权限码 id 号段（实测空闲）
--   B7-1 用了 134000~134005；本批用 **134006~134011**（连号 6 个）。
--   角色关联 id：B7-1 用 9920000 起的 6 个（9920000~9920005）；本批用 **9920010~9920015**。
--
-- 【回滚】
--   DELETE FROM sys_role_permission WHERE permission_id BETWEEN 134006 AND 134011;
--   DELETE FROM sys_permission     WHERE id BETWEEN 134006 AND 134011;
--   DROP INDEX IF EXISTS idx_finance_voucher_legal, idx_finance_voucher_org;
--   ALTER TABLE finance_voucher DROP COLUMN IF EXISTS legal_entity_id;
--   ALTER TABLE finance_voucher DROP COLUMN IF EXISTS org_id;
-- ============================================================

-- ══════════════════════════════════════════════════════════════
-- 一、finance_voucher 加两列（nullable；不回填，历史留 NULL）
-- ══════════════════════════════════════════════════════════════
ALTER TABLE finance_voucher ADD COLUMN IF NOT EXISTS org_id          BIGINT;
ALTER TABLE finance_voucher ADD COLUMN IF NOT EXISTS legal_entity_id BIGINT;

COMMENT ON COLUMN finance_voucher.org_id IS
    '发生组织 id（sys_org.id，B7-3）。记账时取单据头传入的组织；null=未归属（不参与分法人筛选）';
COMMENT ON COLUMN finance_voucher.legal_entity_id IS
    '所属法人 id（sys_org.id，COMPANY 节点）的冗余，= 发生组织的法人；B7-3。null=未归属。避免每次 JOIN 找祖先';

CREATE INDEX IF NOT EXISTS idx_finance_voucher_org
    ON finance_voucher (tenant_id, org_id);
CREATE INDEX IF NOT EXISTS idx_finance_voucher_legal
    ON finance_voucher (tenant_id, legal_entity_id);

-- ══════════════════════════════════════════════════════════════
-- 二、账套权限码（6 个）+ 绑定超管
--
-- 口径：与 B7-1 的组织权限码同族（tenant-admin: 前缀，module_code=settings）。
--   settings 的 sys_module_permission 已有 'tenant-admin:' 前缀映射（V11.456.0），
--   故本批**不新增** sys_module_permission 映射行。
-- ══════════════════════════════════════════════════════════════
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type,
                            api_path, method, sort, visible, status, module_code)
SELECT v.id, 0, 0, 0, now(), now(), v.name, v.code, 3, v.api, v.method, v.sort, 1, 0, 'settings'
FROM (VALUES
 (134006, '账套查询',   'tenant-admin:accounting-book:list',   '/api/system/accounting-book',            'GET',    1346),
 (134007, '账套详情',   'tenant-admin:accounting-book:query',  '/api/system/accounting-book/{id}',       'GET',    1347),
 (134008, '账套新增',   'tenant-admin:accounting-book:create', '/api/system/accounting-book',            'POST',   1348),
 (134009, '账套编辑',   'tenant-admin:accounting-book:edit',   '/api/system/accounting-book/{id}',       'PUT',    1349),
 (134010, '账套启停',   'tenant-admin:accounting-book:toggle', '/api/system/accounting-book/{id}/status','PUT',    1350),
 (134011, '账套删除',   'tenant-admin:accounting-book:delete', '/api/system/accounting-book/{id}',       'DELETE', 1351)
) AS v(id, name, code, api, method, sort)
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code);

-- 绑定超管角色（role_id=1）：不绑则平台管理员自己也被 403（V11.466.0 口径）
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT 9920010 + row_number() OVER (ORDER BY p.id), 1, p.id, 1, now()
FROM sys_permission p
WHERE p.id BETWEEN 134006 AND 134011
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                  WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- ══════════════════════════════════════════════════════════════
-- 三、自检：只断言不变量，不断言行数快照
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_cols     INTEGER;
    v_nullable INTEGER;
    v_idx      INTEGER;
    v_perm     INTEGER;
    v_rp       INTEGER;
BEGIN
    -- 1) finance_voucher 两列都在
    SELECT COUNT(*) INTO v_cols FROM information_schema.columns
     WHERE table_name = 'finance_voucher' AND column_name IN ('org_id', 'legal_entity_id');
    IF v_cols <> 2 THEN
        RAISE EXCEPTION '自检失败：finance_voucher 只加了 % 列（期望 org_id + legal_entity_id）', v_cols;
    END IF;

    -- 2) 两列必须可空（红线：nullable 起步、不回填历史）
    SELECT COUNT(*) INTO v_nullable FROM information_schema.columns
     WHERE table_name = 'finance_voucher' AND column_name IN ('org_id', 'legal_entity_id')
       AND is_nullable = 'YES';
    IF v_nullable <> 2 THEN
        RAISE EXCEPTION '自检失败：finance_voucher 的法人两列只有 % 列可空（期望全部可空）', v_nullable;
    END IF;

    -- 3) 两个索引都在
    SELECT COUNT(*) INTO v_idx FROM pg_indexes
     WHERE indexname IN ('idx_finance_voucher_org', 'idx_finance_voucher_legal');
    IF v_idx <> 2 THEN
        RAISE EXCEPTION '自检失败：finance_voucher 分法人索引只建了 % 个（期望 2）', v_idx;
    END IF;

    -- 4) 6 个账套权限码在库且归属 settings
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE deleted = 0 AND module_code = 'settings'
       AND permission_code IN ('tenant-admin:accounting-book:list','tenant-admin:accounting-book:query',
                               'tenant-admin:accounting-book:create','tenant-admin:accounting-book:edit',
                               'tenant-admin:accounting-book:toggle','tenant-admin:accounting-book:delete');
    IF v_perm <> 6 THEN
        RAISE EXCEPTION '自检失败：账套权限码只入库 % 个（期望 6）', v_perm;
    END IF;

    -- 5) 权限码已绑定超管角色（否则平台管理员自己点不了）
    SELECT COUNT(*) INTO v_rp
      FROM sys_role_permission rp
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE rp.role_id = 1 AND p.id BETWEEN 134006 AND 134011;
    IF v_rp <> 6 THEN
        RAISE EXCEPTION '自检失败：仅 %/6 个账套权限码绑定了超管角色', v_rp;
    END IF;

    RAISE NOTICE 'V11.623.0 自检通过：finance_voucher 两列（可空）+ 2 索引 + 账套 6 权限码（已绑超管）';
END $$;
