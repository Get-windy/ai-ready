-- ══════════════════════════════════════════════════════════════════════════════
-- 岗位权限模板（6 个）：让「新建角色」有「先套模板、再微调」这条路
--
-- 背景（docs/权限配置页-生产级差距与简化建议-20261012.md §4、§8.2）：
--   后端的 PermissionTemplateController（/api/permission-template）早就齐了，
--   但前端零接入，而库里那 2 个"系统模板"**是坏的** —— 见本文件 ① 的说明。
--   所有者 2026-10-12 拍板岗位清单：店长（管理员）/ 业务员 / 仓管 / 采购 / 财务 / 客服。
--
-- ── 构成口径：**复用 V11.528.0 已校准的预置角色谓词**，不另拍一套码表 ─────────
--   与《功能/模块不重复开发》一致：业务对"业务员/仓管/采购/客服"的口径已经写死在
--   V11.528.0__Seed_Preset_Roles.sql 的授权谓词里，本迁移直接沿用同一套谓词，
--   只按所有者的三条追加口径做增删：
--     · 店长 = 全部租户级 − hr 域 − tenant-admin 族（所有者：「店长不包括 HR 与 tenant-admin」）
--     · 业务员 = sale 域 + **整个 crm 域**（所有者：「业务员含整个 CRM」）＝ SALES_MANAGER 的口径
--     · 客服  = crm 域（不含审批类）＋ **售后单据域**（所有者：「客服含售后单据域」）
--   另两个直接沿用预置角色口径：仓管 = stock/wms/product（WAREHOUSE_KEEPER）、
--   采购 = purchase 域不含审批（PURCHASE_BUYER）。
--
--   ⚠️ 财务 = **FINANCE_ACCOUNTANT（会计）**，不是 finance 域全量。原因：V11.528.0 把财务
--   刻意拆成主管/会计/出纳三个岗位并做职责分离（SoD），其自检 7.3 明文断言
--   「FINANCE_MANAGER 不得有制单类码、FINANCE_ACCOUNTANT 不得有审批类码」。
--   把三者并成一个「财务」模板会**直接破坏该不变量**，所以这里取"制单岗"（会计）作为
--   通用财务模板；需要审批/出纳岗时，用预置角色或再建一个模板。
--
-- ── 硬规则（与 V11.528.0 同源，勿改）──────────────────────────────────────
--   租户级模板**不得包含「系统」模块（平台专属）的权限码**：判据不写死前缀，而是查
--   sys_module_permission 里 module_code='system' 的前缀，凡是命中的码一律排除。
--   理由见 V11.528.0 文件头硬规则①（否则是纯噪音，且模块一旦误开就成真实越权面）。
--
-- ── 为什么把 codes 解析成 id 放进 permission_config ────────────────────────
--   `sys_permission_template.permission_config` 存的是**权限 id 数组**（不是码），
--   V11.456.0 明文记过这一点。所以这里用 `json_agg(p.id)` 在**迁移执行时**按谓词解析，
--   既天然幂等，也不会因为码表变化而留着悬空 id。
--
-- 幂等：模板按 template_code 判重；主键用「当前 max(id) + 1」逐条生成
--       （本表 id 是 BIGINT 且**没有序列/默认值**，见 schema.sql；不要硬编码 id）。
--
-- 实测口径（devdb 2026-10-12，仅作记录、不是断言）：店长 1525 / 业务员 183 /
--   仓管 276 / 采购 86 / 财务 156 / 客服 112；全库启用码 1855。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 软删两个坏的存量模板 ───────────────────────────────────────────────
-- ADMIN_TEMPLATE / USER_TEMPLATE 由 PermissionInitializationConfig#initPermissionTemplates
-- 在**每次启动**时 saveOrUpdate 写入，permission_config 硬编码 [1..15] / [1,2,3] ——
-- 而 sys_permission 里 `id < 100` 一行都没有（本仓权限 id 是雪花号）。
-- ⇒ 套用这两个模板等于**什么都没套**（空），且每次重启都会把库里修好的值覆盖回去。
-- 那个初始化器已在本批一并删除（模板从此只有本迁移一处事实来源），这里把两行**软删**
-- （保留行以便回溯，不物理删除）。
UPDATE sys_permission_template
SET deleted = 1, update_time = now(), update_by = 1
WHERE deleted = 0
  AND template_code IN ('ADMIN_TEMPLATE', 'USER_TEMPLATE');

-- ── ② 店长（管理员）：全部租户级 − hr − tenant-admin ──────────────────────
INSERT INTO sys_permission_template
    (id, tenant_id, template_name, template_code, description, template_type, status,
     permission_config, deleted, create_time, update_time, create_by, update_by)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_permission_template),
       1, '店长（管理员）', 'PRESET_MANAGER',
       '租户内的管理岗：全部租户级业务权限。不含平台专属（系统模块）、不含人力资源、不含角色/权限管理（tenant-admin 族）',
       1, 0,
       (SELECT json_agg(p.id ORDER BY p.id)::text
          FROM sys_permission p
         WHERE p.deleted = 0 AND p.status = 0
           AND NOT EXISTS (SELECT 1 FROM sys_module_permission mp
                            WHERE mp.module_code = 'system'
                              AND p.permission_code LIKE mp.permission_prefix || '%')
           AND p.permission_code NOT LIKE 'hr:%'
           AND p.permission_code NOT LIKE 'tenant-admin:%'),
       0, now(), now(), 1, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_permission_template t
                   WHERE t.template_code = 'PRESET_MANAGER' AND t.deleted = 0);

-- ── ③ 业务员：sale 域 + 整个 crm 域 ──────────────────────────────────────
INSERT INTO sys_permission_template
    (id, tenant_id, template_name, template_code, description, template_type, status,
     permission_config, deleted, create_time, update_time, create_by, update_by)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_permission_template),
       1, '业务员', 'PRESET_SALES',
       '前台业务：销售域全部（含审批）+ 客户关系域全部；不含库存、采购、财务',
       1, 0,
       (SELECT json_agg(p.id ORDER BY p.id)::text
          FROM sys_permission p
         WHERE p.deleted = 0 AND p.status = 0
           AND NOT EXISTS (SELECT 1 FROM sys_module_permission mp
                            WHERE mp.module_code = 'system'
                              AND p.permission_code LIKE mp.permission_prefix || '%')
           AND (p.permission_code LIKE 'sale:%' OR p.permission_code LIKE 'crm:%')),
       0, now(), now(), 1, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_permission_template t
                   WHERE t.template_code = 'PRESET_SALES' AND t.deleted = 0);

-- ── ④ 仓管：仓储 / WMS / 商品档案（沿用 WAREHOUSE_KEEPER 口径）───────────
INSERT INTO sys_permission_template
    (id, tenant_id, template_name, template_code, description, template_type, status,
     permission_config, deleted, create_time, update_time, create_by, update_by)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_permission_template),
       1, '仓管', 'PRESET_WAREHOUSE',
       '仓储岗：出入库、库存、盘点、调拨、库内作业与商品档案；不含销售/采购/财务',
       1, 0,
       (SELECT json_agg(p.id ORDER BY p.id)::text
          FROM sys_permission p
         WHERE p.deleted = 0 AND p.status = 0
           AND NOT EXISTS (SELECT 1 FROM sys_module_permission mp
                            WHERE mp.module_code = 'system'
                              AND p.permission_code LIKE mp.permission_prefix || '%')
           AND (p.permission_code LIKE 'stock:%'
                OR p.permission_code LIKE 'wms:%'
                OR p.permission_code LIKE 'product:%')),
       0, now(), now(), 1, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_permission_template t
                   WHERE t.template_code = 'PRESET_WAREHOUSE' AND t.deleted = 0);

-- ── ⑤ 采购：purchase 域不含审批（沿用 PURCHASE_BUYER 口径）───────────────
INSERT INTO sys_permission_template
    (id, tenant_id, template_name, template_code, description, template_type, status,
     permission_config, deleted, create_time, update_time, create_by, update_by)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_permission_template),
       1, '采购', 'PRESET_PURCHASE',
       '采购岗：采购下单、询价、合同、入库单等制单与查看；不含审批类动作（审批请另配采购主管）',
       1, 0,
       (SELECT json_agg(p.id ORDER BY p.id)::text
          FROM sys_permission p
         WHERE p.deleted = 0 AND p.status = 0
           AND NOT EXISTS (SELECT 1 FROM sys_module_permission mp
                            WHERE mp.module_code = 'system'
                              AND p.permission_code LIKE mp.permission_prefix || '%')
           AND p.permission_code LIKE 'purchase:%'
           AND p.permission_code !~ ':(approve|audit|post|reverse)$'),
       0, now(), now(), 1, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_permission_template t
                   WHERE t.template_code = 'PRESET_PURCHASE' AND t.deleted = 0);

-- ── ⑥ 财务：会计岗（沿用 FINANCE_ACCOUNTANT 口径，保 SoD 不变量）──────────
INSERT INTO sys_permission_template
    (id, tenant_id, template_name, template_code, description, template_type, status,
     permission_config, deleted, create_time, update_time, create_by, update_by)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_permission_template),
       1, '财务', 'PRESET_FINANCE',
       '财务岗（会计口径）：制单/修改/提交/删除 + 只读；按职责分离不含审批与过账 —— 审批岗请另配财务主管',
       1, 0,
       (SELECT json_agg(p.id ORDER BY p.id)::text
          FROM sys_permission p
         WHERE p.deleted = 0 AND p.status = 0
           AND NOT EXISTS (SELECT 1 FROM sys_module_permission mp
                            WHERE mp.module_code = 'system'
                              AND p.permission_code LIKE mp.permission_prefix || '%')
           AND (p.permission_code LIKE 'finance:%'
                OR p.permission_code LIKE 'receipt:%'
                OR p.permission_code LIKE 'payment:%'
                OR p.permission_code LIKE 'budget:%')
           AND (p.permission_code ~ ':(view|list|detail|export)$'
                OR p.permission_code ~ ':(create|update|submit|delete|edit)$')),
       0, now(), now(), 1, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_permission_template t
                   WHERE t.template_code = 'PRESET_FINANCE' AND t.deleted = 0);

-- ── ⑦ 客服：crm 域不含审批 + 售后单据域 ──────────────────────────────────
INSERT INTO sys_permission_template
    (id, tenant_id, template_name, template_code, description, template_type, status,
     permission_config, deleted, create_time, update_time, create_by, update_by)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM sys_permission_template),
       1, '客服', 'PRESET_SERVICE',
       '客服岗：客户建档/跟进/查看（不含审批）+ 销售退货、换货等售后单据域',
       1, 0,
       (SELECT json_agg(p.id ORDER BY p.id)::text
          FROM sys_permission p
         WHERE p.deleted = 0 AND p.status = 0
           AND NOT EXISTS (SELECT 1 FROM sys_module_permission mp
                            WHERE mp.module_code = 'system'
                              AND p.permission_code LIKE mp.permission_prefix || '%')
           AND ((p.permission_code LIKE 'crm:%'
                 AND p.permission_code !~ ':(approve|audit|post|reverse)$')
                OR p.permission_code LIKE 'sale:return%'
                OR p.permission_code LIKE 'sale:exchange%')),
       0, now(), now(), 1, 1
WHERE NOT EXISTS (SELECT 1 FROM sys_permission_template t
                   WHERE t.template_code = 'PRESET_SERVICE' AND t.deleted = 0);

-- ── ⑧ 自检（任一不通过则整个迁移回滚）────────────────────────────────────
DO $$
DECLARE
    n_tpl      int;
    n_empty    int;
    n_leak     int;
    n_mgr_bad  int;
    n_sales_crm int;
    n_svc_after int;
    n_legacy   int;
BEGIN
    -- 8.1 六个岗位模板都在，且都已软删坏的存量模板
    SELECT count(*) INTO n_tpl FROM sys_permission_template
     WHERE deleted = 0 AND template_code IN
           ('PRESET_MANAGER','PRESET_SALES','PRESET_WAREHOUSE','PRESET_PURCHASE','PRESET_FINANCE','PRESET_SERVICE');
    IF n_tpl <> 6 THEN
        RAISE EXCEPTION '岗位模板应为 6 个，实际 %', n_tpl;
    END IF;

    SELECT count(*) INTO n_legacy FROM sys_permission_template
     WHERE deleted = 0 AND template_code IN ('ADMIN_TEMPLATE','USER_TEMPLATE');
    IF n_legacy <> 0 THEN
        RAISE EXCEPTION '坏的存量模板未被软删（仍剩 % 行）', n_legacy;
    END IF;

    -- 8.2 不能有空模板：空模板一旦被套用 = 把角色已有功能权限**清空**
    SELECT count(*) INTO n_empty FROM sys_permission_template
     WHERE deleted = 0 AND template_code LIKE 'PRESET_%'
       AND (permission_config IS NULL OR length(permission_config) <= 2);
    IF n_empty > 0 THEN
        RAISE EXCEPTION '有 % 个岗位模板的权限清单为空（套用会清空角色权限）', n_empty;
    END IF;

    -- 8.3 硬规则：任何岗位模板都不得含「系统」模块（平台专属）的权限码
    SELECT count(*) INTO n_leak
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
      JOIN sys_permission p ON p.id = e.pid::bigint
      JOIN sys_module_permission mp ON mp.module_code = 'system'
     WHERE t.deleted = 0 AND t.template_code LIKE 'PRESET_%'
       AND p.permission_code LIKE mp.permission_prefix || '%';
    IF n_leak > 0 THEN
        RAISE EXCEPTION '岗位模板含 % 条「系统」模块（平台专属）权限码', n_leak;
    END IF;

    -- 8.4 所有者口径：店长不含 hr / tenant-admin；业务员含整个 CRM；客服含售后单据域
    SELECT count(*) INTO n_mgr_bad
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
      JOIN sys_permission p ON p.id = e.pid::bigint
     WHERE t.deleted = 0 AND t.template_code = 'PRESET_MANAGER'
       AND (p.permission_code LIKE 'hr:%' OR p.permission_code LIKE 'tenant-admin:%');
    IF n_mgr_bad > 0 THEN
        RAISE EXCEPTION '店长模板不应含 hr/tenant-admin，实际 % 条', n_mgr_bad;
    END IF;

    SELECT count(*) INTO n_sales_crm
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
      JOIN sys_permission p ON p.id = e.pid::bigint
     WHERE t.deleted = 0 AND t.template_code = 'PRESET_SALES'
       AND p.permission_code LIKE 'crm:%';
    IF n_sales_crm = 0 THEN
        RAISE EXCEPTION '业务员模板应包含整个 CRM 域，实际 crm 码 0 条';
    END IF;

    SELECT count(*) INTO n_svc_after
      FROM sys_permission_template t
      JOIN LATERAL jsonb_array_elements_text(t.permission_config::jsonb) AS e(pid) ON true
      JOIN sys_permission p ON p.id = e.pid::bigint
     WHERE t.deleted = 0 AND t.template_code = 'PRESET_SERVICE'
       AND (p.permission_code LIKE 'sale:return%' OR p.permission_code LIKE 'sale:exchange%');
    IF n_svc_after = 0 THEN
        RAISE EXCEPTION '客服模板应包含售后单据域，实际 0 条';
    END IF;

    RAISE NOTICE '岗位模板就绪：6 个（店长/业务员/仓管/采购/财务/客服）；业务员含 crm % 条、客服含售后 % 条',
        n_sales_crm, n_svc_after;
END $$;

-- ── 自检（人工查看）：模板与码数 ──────────────────────────────────────────
SELECT t.template_code, t.template_name, t.status,
       jsonb_array_length(t.permission_config::jsonb) AS codes
FROM sys_permission_template t
WHERE t.deleted = 0 AND t.template_code LIKE 'PRESET_%'
ORDER BY t.template_code;
