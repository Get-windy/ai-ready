-- =============================================================================
-- 补齐「代码引用但库中缺失」的 69 个权限码 + 关联超管角色
-- V11.628.0 · 2026-10-11（由 tools/gen-permission-seed.py 生成）
--
-- 【为什么有这一支】V11.423.0 当年是基于 **devdb 的 32 个缺口**生成的；而**全新库**（从零跑完
--   迁移链）实测缺口是 **69 个**——dev 库因预置了生产数据，长期把这个缺口掩盖了。
--   决议见 docs/整改-全新库权限种子与迁移自检决议-20261011.md：**「承认全新库种子不全」不是终态**，
--   验收标准是「全新库上 tools/audit-permission-codes.py 的 missing_in_db = 0」。
--
-- 【问题】鉴权取码 SQL（core/base/core-base/src/main/resources/mapper/SysUserMapper.xml:48-59）
--   走 `INNER JOIN sys_permission`，**权限码必须在 sys_permission 里有行**才能被任何人拿到。
--   实测（tools/audit-permission-codes.py **连全新库**）：代码引用 1783 个码、库中 1811 个、
--   交叉命中 1714 ⇒ **69 个码所对应的接口对非超管用户一律 403**，且不报错、不编译失败、不启动失败。
--   超管走 UnifiedPermissionCacheService 的 ["*"] 通配，所以只有超管不受影响——这也掩盖了问题。
--   域分布：tenant-admin 37 / system 10 / sale 7 / erp 7 / log 6 / finance 2。
--
-- 【字段口径】完全沿用 V11.419.0（同 V11.394.0 / V11.407.0 / V11.417.0）：
--   tenant_id=1 / parent_id=0 / deleted=0 / permission_type=3
--   api_path=NULL / method=NULL / visible=1 / status=0
--   sort 从 1000 起递增（沿用同批口径；V11.419.0 用到 941，本批取 1000+ 以避开）。
--
-- 【id 号段纪律】落地前实测（**全新库容器**，2026-10-11）：
--   SELECT count(*) FROM sys_permission      WHERE id BETWEEN 91700 AND 91800     → 0
--   SELECT count(*) FROM sys_role_permission WHERE id BETWEEN 9170000 AND 9171000 → 0
--   （V11.423.0 已占 sys_permission 91603~91692 与 sys_role_permission 9169100~9169300。）
--   `sys_permission.id` / `sys_role_permission.id` 均无序列默认值，必须显式给值。
--   迁移版本号：取 V11.628.0（排在现有最大 V11.627.0 之后）。
--
-- 【幂等】两张表均无 (业务列) 唯一约束 ⇒ 一律用 NOT EXISTS 守卫，重复执行安全。
--
-- 【本迁移不做的事】只登记权限码 + 关联超管。**不给普通角色授权**——
--   普通角色（SYSTEM_ADMIN/DEPT_ADMIN 等）该不该有这些权限属业务决策，
--   由租户在「权限配置」页自行勾选。这样本迁移不改变任何现有账号的实际权限，
--   只把「无法授予」变为「可以授予」。
--
-- 【回滚】
--   DELETE FROM sys_role_permission WHERE permission_id IN
--     (SELECT id FROM sys_permission WHERE id BETWEEN 91700 AND 91768);
--   DELETE FROM sys_permission WHERE id BETWEEN 91700 AND 91768;
-- =============================================================================

-- ── ① 69 个权限码（id 91700~91768，sort 942 起）──────────────────────────────
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status)
SELECT 91700, 1, 0, 0, now(), now(), 'ERPExpenseApproval列表', 'erp:expense:approval:list', 3, NULL, NULL, 1000, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'erp:expense:approval:list')
UNION ALL
SELECT 91701, 1, 0, 0, now(), now(), 'ERPExpensePayment取消', 'erp:expense:payment:cancel', 3, NULL, NULL, 1001, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'erp:expense:payment:cancel')
UNION ALL
SELECT 91702, 1, 0, 0, now(), now(), 'ERPExpensePaymentconfirm', 'erp:expense:payment:confirm', 3, NULL, NULL, 1002, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'erp:expense:payment:confirm')
UNION ALL
SELECT 91703, 1, 0, 0, now(), now(), 'ERPExpensePayment新增', 'erp:expense:payment:create', 3, NULL, NULL, 1003, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'erp:expense:payment:create')
UNION ALL
SELECT 91704, 1, 0, 0, now(), now(), 'ERPExpensePayment列表', 'erp:expense:payment:list', 3, NULL, NULL, 1004, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'erp:expense:payment:list')
UNION ALL
SELECT 91705, 1, 0, 0, now(), now(), 'ERPExpensePayment查询', 'erp:expense:payment:query', 3, NULL, NULL, 1005, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'erp:expense:payment:query')
UNION ALL
SELECT 91706, 1, 0, 0, now(), now(), 'ERPExpenseReimbursement查询', 'erp:expense:reimbursement:query', 3, NULL, NULL, 1006, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'erp:expense:reimbursement:query')
UNION ALL
SELECT 91707, 1, 0, 0, now(), now(), '财务Receivable新增', 'finance:receivable:create', 3, NULL, NULL, 1007, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'finance:receivable:create')
UNION ALL
SELECT 91708, 1, 0, 0, now(), now(), '财务Receivable删除', 'finance:receivable:delete', 3, NULL, NULL, 1008, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'finance:receivable:delete')
UNION ALL
SELECT 91709, 1, 0, 0, now(), now(), '日志Audit新增', 'log:audit:create', 3, NULL, NULL, 1009, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'log:audit:create')
UNION ALL
SELECT 91710, 1, 0, 0, now(), now(), '日志Audit删除', 'log:audit:delete', 3, NULL, NULL, 1010, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'log:audit:delete')
UNION ALL
SELECT 91711, 1, 0, 0, now(), now(), '日志Audit详情', 'log:audit:detail', 3, NULL, NULL, 1011, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'log:audit:detail')
UNION ALL
SELECT 91712, 1, 0, 0, now(), now(), '日志Audit导出', 'log:audit:export', 3, NULL, NULL, 1012, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'log:audit:export')
UNION ALL
SELECT 91713, 1, 0, 0, now(), now(), '日志Audit列表', 'log:audit:list', 3, NULL, NULL, 1013, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'log:audit:list')
UNION ALL
SELECT 91714, 1, 0, 0, now(), now(), '日志Audit统计', 'log:audit:stats', 3, NULL, NULL, 1014, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'log:audit:stats')
UNION ALL
SELECT 91715, 1, 0, 0, now(), now(), '销售订单审批', 'sale:order:approve', 3, NULL, NULL, 1015, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'sale:order:approve')
UNION ALL
SELECT 91716, 1, 0, 0, now(), now(), '销售订单取消', 'sale:order:cancel', 3, NULL, NULL, 1016, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'sale:order:cancel')
UNION ALL
SELECT 91717, 1, 0, 0, now(), now(), '销售订单新增', 'sale:order:create', 3, NULL, NULL, 1017, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'sale:order:create')
UNION ALL
SELECT 91718, 1, 0, 0, now(), now(), '销售订单删除', 'sale:order:delete', 3, NULL, NULL, 1018, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'sale:order:delete')
UNION ALL
SELECT 91719, 1, 0, 0, now(), now(), '销售订单payment', 'sale:order:payment', 3, NULL, NULL, 1019, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'sale:order:payment')
UNION ALL
SELECT 91720, 1, 0, 0, now(), now(), '销售订单ship', 'sale:order:ship', 3, NULL, NULL, 1020, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'sale:order:ship')
UNION ALL
SELECT 91721, 1, 0, 0, now(), now(), '销售订单提交', 'sale:order:submit', 3, NULL, NULL, 1021, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'sale:order:submit')
UNION ALL
SELECT 91722, 1, 0, 0, now(), now(), '系统配置删除', 'system:config:delete', 3, NULL, NULL, 1022, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:config:delete')
UNION ALL
SELECT 91723, 1, 0, 0, now(), now(), '系统配置导出', 'system:config:export', 3, NULL, NULL, 1023, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:config:export')
UNION ALL
SELECT 91724, 1, 0, 0, now(), now(), '系统配置编辑', 'system:config:update', 3, NULL, NULL, 1024, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:config:update')
UNION ALL
SELECT 91725, 1, 0, 0, now(), now(), '系统Dataimportsync', 'system:dataimport:sync', 3, NULL, NULL, 1025, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:dataimport:sync')
UNION ALL
SELECT 91726, 1, 0, 0, now(), now(), '系统Dataimport测试', 'system:dataimport:test', 3, NULL, NULL, 1026, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:dataimport:test')
UNION ALL
SELECT 91727, 1, 0, 0, now(), now(), '系统Dict新增', 'system:dict:create', 3, NULL, NULL, 1027, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:dict:create')
UNION ALL
SELECT 91728, 1, 0, 0, now(), now(), '系统Dict删除', 'system:dict:delete', 3, NULL, NULL, 1028, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:dict:delete')
UNION ALL
SELECT 91729, 1, 0, 0, now(), now(), '系统Dict导出', 'system:dict:export', 3, NULL, NULL, 1029, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:dict:export')
UNION ALL
SELECT 91730, 1, 0, 0, now(), now(), '系统Dict编辑', 'system:dict:update', 3, NULL, NULL, 1030, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:dict:update')
UNION ALL
SELECT 91731, 1, 0, 0, now(), now(), '系统simulate', 'system:simulate', 3, NULL, NULL, 1031, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'system:simulate')
UNION ALL
SELECT 91732, 1, 0, 0, now(), now(), 'tenant-adminData-scope指派', 'tenant-admin:data-scope:assign', 3, NULL, NULL, 1032, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:data-scope:assign')
UNION ALL
SELECT 91733, 1, 0, 0, now(), now(), 'tenant-adminData-scope删除', 'tenant-admin:data-scope:delete', 3, NULL, NULL, 1033, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:data-scope:delete')
UNION ALL
SELECT 91734, 1, 0, 0, now(), now(), 'tenant-adminData-scope列表', 'tenant-admin:data-scope:list', 3, NULL, NULL, 1034, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:data-scope:list')
UNION ALL
SELECT 91735, 1, 0, 0, now(), now(), 'tenant-adminField-permission指派', 'tenant-admin:field-permission:assign', 3, NULL, NULL, 1035, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:field-permission:assign')
UNION ALL
SELECT 91736, 1, 0, 0, now(), now(), 'tenant-adminField-permission删除', 'tenant-admin:field-permission:delete', 3, NULL, NULL, 1036, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:field-permission:delete')
UNION ALL
SELECT 91737, 1, 0, 0, now(), now(), 'tenant-adminField-permission列表', 'tenant-admin:field-permission:list', 3, NULL, NULL, 1037, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:field-permission:list')
UNION ALL
SELECT 91738, 1, 0, 0, now(), now(), 'tenant-adminPermission指派', 'tenant-admin:permission:assign', 3, NULL, NULL, 1038, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:assign')
UNION ALL
SELECT 91739, 1, 0, 0, now(), now(), 'tenant-adminPermissioncache', 'tenant-admin:permission:cache', 3, NULL, NULL, 1039, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:cache')
UNION ALL
SELECT 91740, 1, 0, 0, now(), now(), 'tenant-adminPermissionclear', 'tenant-admin:permission:clear', 3, NULL, NULL, 1040, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:clear')
UNION ALL
SELECT 91741, 1, 0, 0, now(), now(), 'tenant-adminPermission新增', 'tenant-admin:permission:create', 3, NULL, NULL, 1041, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:create')
UNION ALL
SELECT 91742, 1, 0, 0, now(), now(), 'tenant-adminPermission删除', 'tenant-admin:permission:delete', 3, NULL, NULL, 1042, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:delete')
UNION ALL
SELECT 91743, 1, 0, 0, now(), now(), 'tenant-adminPermission详情', 'tenant-admin:permission:detail', 3, NULL, NULL, 1043, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:detail')
UNION ALL
SELECT 91744, 1, 0, 0, now(), now(), 'tenant-adminPermission列表', 'tenant-admin:permission:list', 3, NULL, NULL, 1044, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:list')
UNION ALL
SELECT 91745, 1, 0, 0, now(), now(), 'tenant-adminPermission编辑', 'tenant-admin:permission:update', 3, NULL, NULL, 1045, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:update')
UNION ALL
SELECT 91746, 1, 0, 0, now(), now(), 'tenant-adminPermission查看', 'tenant-admin:permission:view', 3, NULL, NULL, 1046, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:permission:view')
UNION ALL
SELECT 91747, 1, 0, 0, now(), now(), 'tenant-adminRecord-rule新增', 'tenant-admin:record-rule:create', 3, NULL, NULL, 1047, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:record-rule:create')
UNION ALL
SELECT 91748, 1, 0, 0, now(), now(), 'tenant-adminRecord-rule删除', 'tenant-admin:record-rule:delete', 3, NULL, NULL, 1048, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:record-rule:delete')
UNION ALL
SELECT 91749, 1, 0, 0, now(), now(), 'tenant-adminRecord-rule列表', 'tenant-admin:record-rule:list', 3, NULL, NULL, 1049, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:record-rule:list')
UNION ALL
SELECT 91750, 1, 0, 0, now(), now(), 'tenant-adminRecord-rule编辑', 'tenant-admin:record-rule:update', 3, NULL, NULL, 1050, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:record-rule:update')
UNION ALL
SELECT 91751, 1, 0, 0, now(), now(), 'tenant-adminRole指派', 'tenant-admin:role:assign', 3, NULL, NULL, 1051, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:role:assign')
UNION ALL
SELECT 91752, 1, 0, 0, now(), now(), 'tenant-adminRoleclear', 'tenant-admin:role:clear', 3, NULL, NULL, 1052, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:role:clear')
UNION ALL
SELECT 91753, 1, 0, 0, now(), now(), 'tenant-adminRole新增', 'tenant-admin:role:create', 3, NULL, NULL, 1053, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:role:create')
UNION ALL
SELECT 91754, 1, 0, 0, now(), now(), 'tenant-adminRole删除', 'tenant-admin:role:delete', 3, NULL, NULL, 1054, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:role:delete')
UNION ALL
SELECT 91755, 1, 0, 0, now(), now(), 'tenant-adminRole列表', 'tenant-admin:role:list', 3, NULL, NULL, 1055, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:role:list')
UNION ALL
SELECT 91756, 1, 0, 0, now(), now(), 'tenant-adminRole编辑', 'tenant-admin:role:update', 3, NULL, NULL, 1056, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:role:update')
UNION ALL
SELECT 91757, 1, 0, 0, now(), now(), 'tenant-adminRole查看', 'tenant-admin:role:view', 3, NULL, NULL, 1057, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:role:view')
UNION ALL
SELECT 91758, 1, 0, 0, now(), now(), 'tenant-adminSod-rule新增', 'tenant-admin:sod-rule:create', 3, NULL, NULL, 1058, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:sod-rule:create')
UNION ALL
SELECT 91759, 1, 0, 0, now(), now(), 'tenant-adminSod-rule删除', 'tenant-admin:sod-rule:delete', 3, NULL, NULL, 1059, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:sod-rule:delete')
UNION ALL
SELECT 91760, 1, 0, 0, now(), now(), 'tenant-adminSod-rule列表', 'tenant-admin:sod-rule:list', 3, NULL, NULL, 1060, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:sod-rule:list')
UNION ALL
SELECT 91761, 1, 0, 0, now(), now(), 'tenant-adminSod-rule编辑', 'tenant-admin:sod-rule:update', 3, NULL, NULL, 1061, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:sod-rule:update')
UNION ALL
SELECT 91762, 1, 0, 0, now(), now(), 'tenant-adminSod-rulevalidate', 'tenant-admin:sod-rule:validate', 3, NULL, NULL, 1062, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:sod-rule:validate')
UNION ALL
SELECT 91763, 1, 0, 0, now(), now(), 'tenant-adminUser新增', 'tenant-admin:user:create', 3, NULL, NULL, 1063, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:user:create')
UNION ALL
SELECT 91764, 1, 0, 0, now(), now(), 'tenant-adminUser删除', 'tenant-admin:user:delete', 3, NULL, NULL, 1064, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:user:delete')
UNION ALL
SELECT 91765, 1, 0, 0, now(), now(), 'tenant-adminUser详情', 'tenant-admin:user:detail', 3, NULL, NULL, 1065, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:user:detail')
UNION ALL
SELECT 91766, 1, 0, 0, now(), now(), 'tenant-adminUser导出', 'tenant-admin:user:export', 3, NULL, NULL, 1066, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:user:export')
UNION ALL
SELECT 91767, 1, 0, 0, now(), now(), 'tenant-adminUser列表', 'tenant-admin:user:list', 3, NULL, NULL, 1067, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:user:list')
UNION ALL
SELECT 91768, 1, 0, 0, now(), now(), 'tenant-adminUser编辑', 'tenant-admin:user:update', 3, NULL, NULL, 1068, 1, 0
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE permission_code = 'tenant-admin:user:update');

-- ── ② 关联给超级管理员（role_id = 1），口径同 V11.394.0 / V11.407.0 / V11.417.0 / V11.419.0 ──
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT 9170000 + row_number() OVER (ORDER BY p.id), 1, p.id, 1, now()
FROM sys_permission p
WHERE p.id BETWEEN 91700 AND 91768
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                  WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- ── ③ 模块归属回填（验收标准②：每条在役码都要有 module_code）──────────────
-- 口径与 V11.529.0 / ModuleEntitlementService#loadRules 一致：
--   **最长前缀优先，同长取 sort 小**（sys_module_permission 里 `system:dataimport:` 有两行
--   ——sync 与 settings 同前缀，靠 sort 分先后）。
-- 本批 69 码的落点（按现有映射推导，非新裁定）：
--   tenant-admin:* → settings(37)；system:* → system(10；其中 system:dataimport: 按最长前缀)；
--   sale:order:* → sale(7)；erp:expense:* → finance(7)；log:audit:* → system(6)；
--   finance:receivable:* → finance(2)。
-- **全库兜底回填**：不限于本批 69 条 —— 本脚本是链尾，凡到此刻仍无归属的在役码都补上
--（V11.529/V11.600 的自检之所以在本时点放行，正是因为这条在这里收口）。
UPDATE sys_permission p
SET module_code = (
    SELECT m.module_code
      FROM sys_module_permission m
     WHERE p.permission_code LIKE m.permission_prefix || '%'
     ORDER BY length(m.permission_prefix) DESC, m.sort ASC
     LIMIT 1
)
WHERE p.module_code IS NULL;

-- ── ④ 自检（断言**不变量**，不锁条数）──────────────────────────────────────
-- 决议口径：不要「快照条数」断言（本仓教训见 flyway-selfcheck-no-snapshot-assert，2026-09-26）。
DO $$
DECLARE
    v_nomod INTEGER;
    v_dup   INTEGER;
BEGIN
    -- ① 「本批码必须全部在库」——**已由下文 ⑤ 的门禁承担，此处不再重复断言**。
    --
    -- 这里原本写的是 `SELECT COUNT(*) ... WHERE id BETWEEN 91700 AND 91768` 并要求 = 69，
    -- 与它自己声明的意图（本批码有没有入册）**不是同一个口径**：上面每条 INSERT 的守卫都是
    -- `WHERE NOT EXISTS (... permission_code = 该码)`，而 id 只是本次新分配的默认值 ——
    -- 某个码若早已以**别的 id** 在库（本仓 dev 库正是如此：由更早的迁移以雪花 id 入库、
    -- module_code 也已就位），守卫会正确地跳过它，于是 id 区间里一条都没有 ⇒ 断言恒失败。
    -- 2026-10-14 实测踩到：id 区间 0 条、69 个码其实全都在库，后端被 Flyway 拦死。
    -- 处置：删掉这条重复且口径错误的断言，让不变量在 ⑤ 一处收口
    -- （依据 docs/整改-全新库权限种子与迁移自检决议-20261011.md §四「选 A：改成不变量断言」）。
    -- ⚠️ 别把它按 id 区间加回来：id 是本次分配的默认值，不是入册与否的判据。

    -- ② **全库**在役码必须都有模块归属（这是 V11.529/V11.600 那条不变量的**链尾收口点**）
    SELECT COUNT(*) INTO v_nomod FROM sys_permission
     WHERE deleted = 0 AND (module_code IS NULL OR module_code = '');
    IF v_nomod > 0 THEN
        RAISE EXCEPTION '自检失败：全库仍有 % 条在役权限码没有 module_code', v_nomod;
    END IF;

    -- ③ 不得有同码多行（在役、未软删）
    SELECT COUNT(*) INTO v_dup FROM (
        SELECT permission_code FROM sys_permission
         WHERE deleted = 0 GROUP BY permission_code HAVING COUNT(*) > 1
    ) t;
    IF v_dup > 0 THEN
        RAISE EXCEPTION '自检失败：库中有 % 个权限码存在重复行', v_dup;
    END IF;

    RAISE NOTICE 'V11.628.0 自检通过：全库在役码 100%% 有模块归属；无同码多行';
END $$;

-- ── ⑤ 「代码引用集 ⊆ 库」的门禁 ─────────────────────────────────────────────
-- 注：真正的全量判据是 `python tools/audit-permission-codes.py --check`（它去扫 Java 注解），
--     SQL 里无法扫源码，故此处只做**已知缺口清单**的核对：本迁移补的 69 条必须全部在库。
--     该 --check 已进提交前/CI 门禁；验收标准「全新库上 missing_in_db = 0」以它为准。
DO $$
DECLARE v_miss INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_miss FROM (VALUES
        ('erp:expense:approval:list'), ('erp:expense:payment:cancel'), ('erp:expense:payment:confirm'),
        ('erp:expense:payment:create'), ('erp:expense:payment:list'), ('erp:expense:payment:query'),
        ('erp:expense:reimbursement:query'), ('finance:receivable:create'), ('finance:receivable:delete'),
        ('log:audit:create'), ('log:audit:delete'), ('log:audit:detail'), ('log:audit:export'),
        ('log:audit:list'), ('log:audit:stats'), ('sale:order:approve'), ('sale:order:cancel'),
        ('sale:order:create'), ('sale:order:delete'), ('sale:order:payment'), ('sale:order:ship'),
        ('sale:order:submit'), ('system:config:delete'), ('system:config:export'), ('system:config:update'),
        ('system:dataimport:sync'), ('system:dataimport:test'), ('system:dict:create'), ('system:dict:delete'),
        ('system:dict:export'), ('system:dict:update'), ('system:simulate'),
        ('tenant-admin:data-scope:assign'), ('tenant-admin:data-scope:delete'), ('tenant-admin:data-scope:list'),
        ('tenant-admin:field-permission:assign'), ('tenant-admin:field-permission:delete'), ('tenant-admin:field-permission:list'),
        ('tenant-admin:permission:assign'), ('tenant-admin:permission:cache'), ('tenant-admin:permission:clear'),
        ('tenant-admin:permission:create'), ('tenant-admin:permission:delete'), ('tenant-admin:permission:detail'),
        ('tenant-admin:permission:list'), ('tenant-admin:permission:update'), ('tenant-admin:permission:view'),
        ('tenant-admin:record-rule:create'), ('tenant-admin:record-rule:delete'), ('tenant-admin:record-rule:list'),
        ('tenant-admin:record-rule:update'), ('tenant-admin:role:assign'), ('tenant-admin:role:clear'),
        ('tenant-admin:role:create'), ('tenant-admin:role:delete'), ('tenant-admin:role:list'),
        ('tenant-admin:role:update'), ('tenant-admin:role:view'), ('tenant-admin:sod-rule:create'),
        ('tenant-admin:sod-rule:delete'), ('tenant-admin:sod-rule:list'), ('tenant-admin:sod-rule:update'),
        ('tenant-admin:sod-rule:validate'), ('tenant-admin:user:create'), ('tenant-admin:user:delete'),
        ('tenant-admin:user:detail'), ('tenant-admin:user:export'), ('tenant-admin:user:list'),
        ('tenant-admin:user:update')
    ) AS v(code)
    WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = v.code AND p.deleted = 0);
    IF v_miss > 0 THEN
        RAISE EXCEPTION '自检失败：代码引用的权限码仍有 % 条不在库（这些端点对非超管一律 403）', v_miss;
    END IF;

    RAISE NOTICE 'V11.628.0 自检通过：已知缺口清单 69 条全部在库';
END $$;
