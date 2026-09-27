-- 按生产级 ERP 惯例预置组织架构（平台方 + 租户默认模板）
--
-- ── 依据（2026-09-27 联网调研）──
-- · Odoo：装完 HR 模块自带一组默认部门，顶层固定是「Executive Management」（总经办），
--   用 Parent Department 表达层级，另有 Hierarchy（组织图）视图。
--   https://www.odoo.com/documentation/19.0/zh_CN/applications/hr/employees/departments.html
-- · 用友 U8 / 金蝶 K3：**不预置固定部门**，但实施惯例是一级用分级数字编码
--   （10 行政部 / 20 财务部 / 30 销售部 …），二级在其后接两位（1001 行政后勤组）。
-- · SaaS 平台方：Stripe 的团队划分（Marketing / Sales / Customer Success / Product & Engineering
--   + RevOps）、Optima 的分阶段角色（Platform Engineer → SRE → QA → Data）、
--   Kofax 的运维与安全合规**职责分离**。
--
-- ── 两棵树都在 tenant_id = 1（系统租户），靠 is_template 区分 ──
--
-- ⚠️ 本迁移的初版把「平台方组织架构」放进了 tenant_id = 0，**那是错的**：
--    `sys_tenant` 里 id = 0 是一条**随机命名（tenant_mqd4cr9h）、已软删**的普通租户，
--    不是设计上的「模板租户」。本仓的 tenant_id = 0 只用于**系统级「定义」**类数据
--    （`sys_permission` / `sys_module` / `sys_module_permission` 都是 0），
--    而**平台自己的人员、角色、组织**一律在**系统租户（tenant_id = 1）**：
--      · `sys_role` 的 4 个 PLATFORM 角色 + 13 个 `is_system = 1` 的租户级模板 → tenant_id = 1
--      · `sys_permission_template` → tenant_id = 1
--      · `admin` 账号 → tenant_id = 1
--    平台的组织架构当然也该在这里。**tenant_id = 0 那份已由本迁移第 0 步清掉。**
--
-- 两棵树区分靠新增的 `is_template`（与 `sys_role.is_system` 语义对称）：
--   · 平台方组织架构：is_template = 0 —— 平台自己用的，不复制给任何客户；
--   · 租户默认模板  ：is_template = 1 —— 新租户开通时由 TenantDeptInitializer 复制一套。
-- （`sys_role` 那边靠 `scope` 区分 PLATFORM/TENANT；部门没有 scope，故加这个标记。）
--
-- ── 编码规则 ──
--   一级：两位数字（01 / 10 / 20 …）—— 与用友「部门编码 2-2」同构
--   二级：一级编码 + 两位（1001 / 2001 …）
--   ancestors：以 0 为根的全路径（'0' / '0,9101' / '0,9101,9102'），
--   这是「本部门及以下」判定的唯一依据（见 SysUserServiceImpl#loadDeptAndChildIds），**不可为空**。
--
-- 【回滚】
--   DELETE FROM sys_department WHERE id BETWEEN 8001 AND 8007 OR id BETWEEN 9101 AND 9112;
--   UPDATE sys_department SET deleted = 0 WHERE id IN (9001, 9002);

-- ── 0. 清理 ──
-- 0.1 初版误放在 tenant_id = 0 的平台部门（8001-8007）：平台组织不属于「系统级定义」那一类
DELETE FROM sys_department WHERE id BETWEEN 8001 AND 8007 AND tenant_id = 0;

-- 0.2 早期手工建的示例部门 9001「财务部」/ 9002「市场部」：
--     dept_code 是无意义的 D9001、ancestors 为空、实测 0 用户挂靠，用下面的规范化模板替换
UPDATE sys_department SET deleted = 1, update_time = now()
 WHERE id IN (9001, 9002) AND deleted = 0;

-- 0.3 模板标记列（幂等）
ALTER TABLE sys_department ADD COLUMN IF NOT EXISTS is_template SMALLINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN sys_department.is_template IS
    '是否「租户默认组织架构模板」：1 = 新租户开通时复制给该租户；0 = 平台自用（不复制）';

-- ── 1. 平台方组织架构（tenant_id = 1 系统租户，is_template = 0）──
INSERT INTO sys_department
  (id, tenant_id, parent_id, deleted, create_time, update_time, dept_code, dept_name,
   ancestors, sort, status, version, is_template, remark)
VALUES
  (8001, 1, 0, 0, now(), now(), 'PLATFORM',    '平台运营中心',   '0',           1, 0, 0, 0,
   'SaaS 平台运营方（对标 Stripe 的 SaaS 团队拓扑）；不复制给客户租户'),
  (8002, 1, 8001, 0, now(), now(), 'PLATFORM_ENG',  '技术研发部',  '0,8001',      1, 0, 0, 0,
   'Product & Engineering：研发、发布、开发者体验'),
  (8003, 1, 8001, 0, now(), now(), 'PLATFORM_SRE',  '平台运维部',  '0,8001',      2, 0, 0, 0,
   'SRE / DevOps：多租户生产环境运维、值班、SLO（Optima 指出的首批关键岗）'),
  (8004, 1, 8001, 0, now(), now(), 'PLATFORM_PROD', '产品设计部',  '0,8001',      3, 0, 0, 0,
   '需求、原型、可用性'),
  (8005, 1, 8001, 0, now(), now(), 'PLATFORM_CS',   '客户成功部',  '0,8001',      4, 0, 0, 0,
   'Customer Success：租户开通、实施、续费'),
  (8006, 1, 8001, 0, now(), now(), 'PLATFORM_SEC',  '安全合规部',  '0,8001',      5, 0, 0, 0,
   '与运维职责分离（Kofax SOC 模型的 SoD 要求）'),
  (8007, 1, 8001, 0, now(), now(), 'PLATFORM_OPS',  '平台运营部',  '0,8001',      6, 0, 0, 0,
   '租户审核、计费、客服支持')
ON CONFLICT (id) DO NOTHING;

-- ── 2. 租户默认组织架构模板（tenant_id = 1，is_template = 1）──
INSERT INTO sys_department
  (id, tenant_id, parent_id, deleted, create_time, update_time, dept_code, dept_name,
   ancestors, sort, status, version, is_template, remark)
VALUES
  -- 顶层：对标 Odoo 的 Executive Management
  (9101, 1, 0,    0, now(), now(), '01',   '总经理办公室', '0',            1, 0, 0, 1, '租户组织架构模板的根（对标 Odoo 顶层总经办）'),
  (9102, 1, 9101, 0, now(), now(), '10',   '财务部',       '0,9101',       2, 0, 0, 1, NULL),
  (9103, 1, 9102, 0, now(), now(), '1001', '会计组',       '0,9101,9102',  1, 0, 0, 1, NULL),
  (9104, 1, 9102, 0, now(), now(), '1002', '出纳组',       '0,9101,9102',  2, 0, 0, 1, NULL),
  (9105, 1, 9101, 0, now(), now(), '20',   '销售部',       '0,9101',       3, 0, 0, 1, NULL),
  (9106, 1, 9105, 0, now(), now(), '2001', '销售一组',     '0,9101,9105',  1, 0, 0, 1, NULL),
  (9107, 1, 9105, 0, now(), now(), '2002', '客户服务组',   '0,9101,9105',  2, 0, 0, 1, NULL),
  (9108, 1, 9101, 0, now(), now(), '30',   '采购部',       '0,9101',       4, 0, 0, 1, NULL),
  (9109, 1, 9101, 0, now(), now(), '40',   '仓储部',       '0,9101',       5, 0, 0, 1, NULL),
  (9110, 1, 9101, 0, now(), now(), '50',   '人力资源部',   '0,9101',       6, 0, 0, 1, NULL),
  (9111, 1, 9101, 0, now(), now(), '60',   '行政部',       '0,9101',       7, 0, 0, 1, NULL),
  (9112, 1, 9101, 0, now(), now(), '70',   '信息技术部',   '0,9101',       8, 0, 0, 1, NULL)
ON CONFLICT (id) DO NOTHING;

-- ── 2.5 修正已存在的行 ──
-- 上面的 INSERT 用 ON CONFLICT DO NOTHING（幂等）；若这两棵树是本迁移更早的版本落的，
-- 行的 is_template 还是列默认值 0、平台树还可能挂在 tenant_id=0。这里显式拉齐。
UPDATE sys_department SET is_template = 1, tenant_id = 1 WHERE id BETWEEN 9101 AND 9112;
UPDATE sys_department SET is_template = 0, tenant_id = 1 WHERE id BETWEEN 8001 AND 8007;

-- ── 3. 自检 ──
DO $$
DECLARE n BIGINT;
BEGIN
    -- ancestors 是「本部门及以下」判定的唯一依据，为空即该部门及以下判定失效
    SELECT COUNT(*) INTO n FROM sys_department
     WHERE deleted = 0 AND (ancestors IS NULL OR ancestors = '');
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 条部门 ancestors 为空 —— 「本部门及以下」数据权限会退化', n;
    END IF;

    -- ancestors 必须与 parent_id 一致（父链改动后没同步会静默算错部门范围）
    SELECT COUNT(*) INTO n FROM sys_department child
      JOIN sys_department parent ON parent.id = child.parent_id AND parent.deleted = 0
     WHERE child.deleted = 0
       AND child.parent_id <> 0
       AND child.ancestors <> parent.ancestors || ',' || parent.id;
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 条部门的 ancestors 与 parent_id 不一致', n;
    END IF;

    -- 平台组织与租户模板都必须在**系统租户**（tenant_id = 1）里
    SELECT COUNT(*) INTO n FROM sys_department
     WHERE deleted = 0 AND id BETWEEN 8001 AND 8007 AND tenant_id = 1 AND is_template = 0;
    IF n <> 7 THEN
        RAISE EXCEPTION '平台方组织架构应为 7 个部门且 tenant_id=1 / is_template=0，实为 %', n;
    END IF;

    SELECT COUNT(*) INTO n FROM sys_department
     WHERE deleted = 0 AND id BETWEEN 9101 AND 9112 AND tenant_id = 1 AND is_template = 1;
    IF n <> 12 THEN
        RAISE EXCEPTION '租户默认组织架构模板应为 12 个部门且 tenant_id=1 / is_template=1，实为 %', n;
    END IF;

    -- 误放的痕迹必须清干净：tenant_id = 0 不得再有活的部门
    SELECT COUNT(*) INTO n FROM sys_department WHERE deleted = 0 AND tenant_id = 0;
    IF n > 0 THEN
        RAISE EXCEPTION 'tenant_id=0 仍有 % 条活部门 —— 平台组织不属于「系统级定义」那一类', n;
    END IF;
END $$;
