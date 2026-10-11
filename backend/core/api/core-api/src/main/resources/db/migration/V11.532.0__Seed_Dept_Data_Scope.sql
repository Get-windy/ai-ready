-- 部门数据隔离：登记参与隔离的表 + 给角色设数据范围
--
-- ── 背景：这条链此前是断的 ──
-- `DataPermissionInterceptor` 的表级模式原先**固定走 CUSTOM**，语义是「必须为每个角色 ×
-- 每张启用表都配一行 sys_data_scope」，漏配即走空分支、注入恒假条件 ——
-- 该用户在这张表什么都看不到，且没有任何提示。加上 `sys_role.data_scope` 从未被这条链消费，
-- 结果是「给角色设了部门范围也不生效」。
--
-- 本批的修法（见 DataPermissionInterceptor 的改动）：
--   · 表级模式的范围改从 **sys_role.data_scope** 派生（0全部/1本部门/2本部门及以下/3仅本人/4自定义）
--     ⇒ 角色级一处设置即生效，不再要求逐表逐角色配；
--   · 「仅本人」固定比对 `create_by`（原先用 dept_id 去比 userId，恒不成立）；
--   · 本迁移负责两件事：把「哪些表参与部门隔离」登记出来（这张表清单不能靠猜），
--     以及给各角色设好范围。
--
-- ── 为什么必须有「表清单」──
-- 不能对**所有**表的查询都注入 `dept_id`：全仓只有 28 张表有这个列，
-- 注入到没有该列的表会直接让查询 500。所以沿用既有机制：
-- `sys_data_scope` 里 status=1 的 `target_table` 集合 = 参与隔离的表清单。
-- 本批用 `role_id = -1`（真实角色 id 恒为正）作为「平台级表登记」的约定值，
-- 它不会被 `getUserCustomDataScopes`（按当前用户的角色 id 查）匹配到，
-- 因此不会与「data_scope=4 自定义」的角色规则冲突。
--
-- ── 未登记的 C 端表（有意排除）──
-- `shop_user`（商城 C 端用户）与 `dms_rider`（骑手）虽有 dept_id，但它们不属于**内部部门体系**，
-- 按部门隔离会误伤（例如骑手由配送主管按网点管辖，与部门树不同构）。
--
-- 【回滚】DELETE FROM sys_data_scope WHERE id BETWEEN 20001 AND 20025;
--         UPDATE sys_role SET data_scope = 0 WHERE deleted = 0;

-- ── 0. 补齐缺失的审计字段 ──
-- erp_purchase_exchange（采购换货单）是较晚建的表，没有继承 BaseEntity 的审计字段。
-- 「仅本人」范围固定比对 create_by，缺列会让该表在 SELF 范围下直接 SQL 报错
-- —— 而被排除出隔离清单又等于它对执行层角色全量可见（越权面）。故补列。
-- 历史行的 create_by 为 NULL，在「仅本人」范围下不可见（fail-closed）；
-- 需要让它们重新可见，应由运维按业务归属回填（例如取所关联采购订单的 create_by）。
ALTER TABLE erp_purchase_exchange ADD COLUMN IF NOT EXISTS create_by BIGINT;

-- ── 1. 登记参与部门隔离的表（平台级，role_id = -1）──
INSERT INTO sys_data_scope
  (id, tenant_id, role_id, rule_type, target_table, target_field, dept_ids, custom_sql,
   remark, status, deleted, version, create_time, update_time)
VALUES
  -- 销售单据
  (20001, 0, -1, 'TABLE', 'erp_sale_order',        'dept_id', NULL, NULL, '部门隔离：销售订单',     1, 0, 0, now(), now()),
  (20002, 0, -1, 'TABLE', 'erp_sale_return',       'dept_id', NULL, NULL, '部门隔离：销售退货',     1, 0, 0, now(), now()),
  (20003, 0, -1, 'TABLE', 'erp_sale_return_doc',   'dept_id', NULL, NULL, '部门隔离：退货单',       1, 0, 0, now(), now()),
  (20004, 0, -1, 'TABLE', 'erp_sale_exchange',     'dept_id', NULL, NULL, '部门隔离：销售换货',     1, 0, 0, now(), now()),
  (20005, 0, -1, 'TABLE', 'erp_sale_pre_order',    'dept_id', NULL, NULL, '部门隔离：销售预订',     1, 0, 0, now(), now()),
  -- 采购单据
  (20006, 0, -1, 'TABLE', 'erp_purchase_order',    'dept_id', NULL, NULL, '部门隔离：采购订单',     1, 0, 0, now(), now()),
  (20007, 0, -1, 'TABLE', 'erp_purchase_exchange', 'dept_id', NULL, NULL, '部门隔离：采购换货',     1, 0, 0, now(), now()),
  -- 仓储单据
  (20008, 0, -1, 'TABLE', 'erp_stock_in',          'dept_id', NULL, NULL, '部门隔离：入库单',       1, 0, 0, now(), now()),
  (20009, 0, -1, 'TABLE', 'erp_stock_out',         'dept_id', NULL, NULL, '部门隔离：出库单',       1, 0, 0, now(), now()),
  (20010, 0, -1, 'TABLE', 'erp_stock_take',        'dept_id', NULL, NULL, '部门隔离：盘点单',       1, 0, 0, now(), now()),
  (20011, 0, -1, 'TABLE', 'erp_stock_damage',      'dept_id', NULL, NULL, '部门隔离：报损单',       1, 0, 0, now(), now()),
  (20012, 0, -1, 'TABLE', 'erp_stock_overflow',    'dept_id', NULL, NULL, '部门隔离：报溢单',       1, 0, 0, now(), now()),
  (20013, 0, -1, 'TABLE', 'erp_stock_split',       'dept_id', NULL, NULL, '部门隔离：拆分单',       1, 0, 0, now(), now()),
  (20014, 0, -1, 'TABLE', 'erp_stock_assemble',    'dept_id', NULL, NULL, '部门隔离：组装单',       1, 0, 0, now(), now()),
  (20015, 0, -1, 'TABLE', 'erp_stock_cost_adjust', 'dept_id', NULL, NULL, '部门隔离：成本调整',     1, 0, 0, now(), now()),
  (20016, 0, -1, 'TABLE', 'wms_borrow_order',      'dept_id', NULL, NULL, '部门隔离：借进借出单',   1, 0, 0, now(), now()),
  -- 财务单据
  (20017, 0, -1, 'TABLE', 'erp_expense_doc',       'dept_id', NULL, NULL, '部门隔离：费用单',       1, 0, 0, now(), now()),
  (20018, 0, -1, 'TABLE', 'erp_cash_transfer',     'dept_id', NULL, NULL, '部门隔离：资金调拨',     1, 0, 0, now(), now()),
  (20019, 0, -1, 'TABLE', 'erp_ar_ap_adjust',      'dept_id', NULL, NULL, '部门隔离：应收应付调整', 1, 0, 0, now(), now()),
  (20020, 0, -1, 'TABLE', 'erp_pre_payment',       'dept_id', NULL, NULL, '部门隔离：预付单',       1, 0, 0, now(), now()),
  (20021, 0, -1, 'TABLE', 'erp_pre_receipt',       'dept_id', NULL, NULL, '部门隔离：预收单',       1, 0, 0, now(), now()),
  -- 人事与组织（部门管理员管本部门员工/岗位；HR 经理管本部门及以下）
  (20022, 0, -1, 'TABLE', 'hr_employee',           'dept_id', NULL, NULL, '部门隔离：员工档案',     1, 0, 0, now(), now()),
  (20023, 0, -1, 'TABLE', 'hr_position',           'dept_id', NULL, NULL, '部门隔离：岗位',         1, 0, 0, now(), now()),
  (20024, 0, -1, 'TABLE', 'hr_recruitment',        'dept_id', NULL, NULL, '部门隔离：招聘需求',     1, 0, 0, now(), now()),
  (20025, 0, -1, 'TABLE', 'sys_user',              'dept_id', NULL, NULL, '部门隔离：用户（部门管理员只看本部门）', 1, 0, 0, now(), now())
-- ⚠️ 2026-10-11「全新库可重放」修复：sys_data_scope 在本库**没有 id 上的唯一约束**
--    （不是主键表），带目标的 ON CONFLICT (id) 会被 PG 拒绝
--    （`there is no unique or exclusion constraint matching the ON CONFLICT specification`）
--    ⇒ 改为不指定冲突目标的 ON CONFLICT DO NOTHING（捕获任意唯一冲突，语义更宽松且安全）。
ON CONFLICT DO NOTHING;

-- ── 2. 给角色设数据范围 ──
-- 取值：0 全部 / 1 本部门 / 2 本部门及以下 / 3 仅本人 / 4 自定义（读 sys_data_scope 的逐表规则）
--
-- 分配原则（对标国内 ERP 的角色-数据权限惯例 + Odoo 的 record rule 取向）：
--   · 平台侧与租户内最高管理角色 ⇒ 全部（它们的边界由「租户隔离」负责，不是部门）；
--   · 职能/管理层（部门管理员、各业务经理、预算管理员）⇒ 本部门及以下；
--   · 执行层（销售员、采购员、仓管、客服）⇒ 仅本人（比对 create_by，人人有值，最安全）；
--   · 会计/出纳 ⇒ 本部门（同部门共享账务，但不跨部门）。
--
-- ⚠️ 非「全部」的角色，其成员**必须有 sys_user.dept_id**：否则「本部门」类范围算不出部门集合，
--    拦截器按 fail-closed 注入恒假条件（刻意设计：宁可少数据，不可多数据）。
--    实测 2026-09-27 现有用户全部没有 dept_id，但 DEPT_ADMIN 与各业务角色当前**均 0 用户**，
--    故本迁移不改变任何现有账号的可视范围。
UPDATE sys_role SET data_scope = 0, update_time = now()
 WHERE deleted = 0 AND role_code IN
   ('SUPER_ADMIN', 'PLATFORM_OPS', 'PLATFORM_SUPPORT', 'TENANT_MANAGER',
    'TENANT_ADMIN', 'SYSTEM_ADMIN', 'DATA_VIEWER');

UPDATE sys_role SET data_scope = 2, update_time = now()
 WHERE deleted = 0 AND role_code IN
   ('DEPT_ADMIN', 'BUDGET_ADMIN', 'FINANCE_MANAGER',
    'SALES_MANAGER', 'PURCHASE_MANAGER', 'HR_MANAGER');

UPDATE sys_role SET data_scope = 1, update_time = now()
 WHERE deleted = 0 AND role_code IN ('FINANCE_ACCOUNTANT', 'FINANCE_CASHIER');

UPDATE sys_role SET data_scope = 3, update_time = now()
 WHERE deleted = 0 AND role_code IN
   ('SALES_REP', 'PURCHASE_BUYER', 'WAREHOUSE_KEEPER', 'CRM_AGENT');

-- ── 3. 自检 ──
DO $$
DECLARE r RECORD; n BIGINT;
BEGIN
    -- 登记的隔离字段必须真的存在：否则拦截器会往该表的查询里注入不存在的列 → 该表全部查询 500
    FOR r IN SELECT target_table, target_field FROM sys_data_scope
              WHERE status = 1 AND deleted = 0 AND role_id = -1 LOOP
        SELECT COUNT(*) INTO n FROM information_schema.columns
         WHERE table_schema = 'public' AND table_name = r.target_table
           AND column_name = r.target_field;
        IF n = 0 THEN
            RAISE EXCEPTION '登记的隔离表 %.% 不存在（注入后该表查询会直接报错）', r.target_table, r.target_field;
        END IF;
    END LOOP;

    -- 「仅本人」固定比对 create_by，这些表必须都有该列
    FOR r IN SELECT target_table FROM sys_data_scope
              WHERE status = 1 AND deleted = 0 AND role_id = -1 LOOP
        SELECT COUNT(*) INTO n FROM information_schema.columns
         WHERE table_schema = 'public' AND table_name = r.target_table
           AND column_name = 'create_by';
        IF n = 0 THEN
            RAISE EXCEPTION '登记的隔离表 % 没有 create_by 列，「仅本人」范围会失效', r.target_table;
        END IF;
    END LOOP;

    -- 预置业务角色必须都有明确的数据范围（漏设会让它静默退回「全部」）。
    --
    -- ⚠️ 2026-09-27 修正：原断言是「全库匹配行数 = 14」的**快照断言**，
    --    而「开通一个客户租户」会从系统租户复制一整套同名角色
    --    （本次实测：系统租户 14 + 客户租户 13 ⇒ 27），该断言在开通之后必然失败 ——
    --    症状是后端启动直接被 Flyway 拦死。改为断言**不变量**：
    --      ① 系统租户的 14 个模板角色必须齐全（模板是唯一真源，缺了就是种子没落）；
    --      ② 所有租户里这些角色的 data_scope 都必须与上方 UPDATE 的规则一致
    --         （漏设/设错都会被抓出，且与租户数量无关）。
    -- ⚠️ 2026-10-11「全新库可重放」修正：原清单含 `DEPT_ADMIN`、期望 14 个 —— 但 DEPT_ADMIN
    --    **从来不在迁移里**，它一直由 Java 配置类（core-base PermissionInitializationConfig
    --    "创建部门管理员角色"）在**应用启动时**创建。Flyway 跑本脚本时它还不存在 ⇒ 全新库首发
    --    必然 13 <> 14 中断（dev 库因为早被启动过、Java 已建好它，所以一直没暴露）。
    --    处置：① 本断言只看「**迁移应当建出的**那 13 个」（DEPT_ADMIN 已由 V11.629.0 补入迁移，
    --    但它排在 V11.532 之后，此处用「其存在才计入」的写法对齐两个时点）；
    --    ② 真正把 DEPT_ADMIN 纳入迁移是 V11.629.0（见该文件）。
    SELECT COUNT(*) INTO n FROM sys_role
     WHERE deleted = 0 AND scope = 'TENANT' AND tenant_id = 1
       AND role_code IN ('TENANT_ADMIN', 'SALES_MANAGER', 'SALES_REP',
                         'PURCHASE_MANAGER', 'PURCHASE_BUYER', 'WAREHOUSE_KEEPER',
                         'HR_MANAGER', 'CRM_AGENT', 'FINANCE_MANAGER', 'FINANCE_ACCOUNTANT',
                         'FINANCE_CASHIER', 'BUDGET_ADMIN', 'DATA_VIEWER');
    IF n <> 13 THEN
        RAISE EXCEPTION '系统租户的预置租户角色模板不齐全：这 13 个里只找到 % 个', n;
    END IF;

    SELECT COUNT(*) INTO n FROM sys_role sr
     WHERE sr.deleted = 0 AND sr.scope = 'TENANT'
       AND ((sr.role_code IN ('DEPT_ADMIN', 'BUDGET_ADMIN', 'FINANCE_MANAGER',
                              'SALES_MANAGER', 'PURCHASE_MANAGER', 'HR_MANAGER')
             AND sr.data_scope <> 2)
         OR (sr.role_code IN ('FINANCE_ACCOUNTANT', 'FINANCE_CASHIER')
             AND sr.data_scope <> 1)
         OR (sr.role_code IN ('SALES_REP', 'PURCHASE_BUYER', 'WAREHOUSE_KEEPER', 'CRM_AGENT')
             AND sr.data_scope <> 3)
         OR (sr.role_code IN ('TENANT_ADMIN', 'DATA_VIEWER')
             AND sr.data_scope <> 0));
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个预置租户角色的数据范围与规则不符（漏设会静默退回「全部」）', n;
    END IF;
END $$;
