-- 清理 V11.606.0 拆「外链同步」模块时漏删的旧前缀行。
--
-- 症状：sys_module_permission 里 `system:dataimport:` 存在**两条**——
--   · settings / tenant_id = 0 / sort = 900   ← 旧行，应删
--   · sync     / tenant_id = 1 / sort = 40    ← 新行，保留
-- 同长前缀指向不同模块 ⇒ 「前缀兜底」解析出现歧义（2026-10-06 由 tools/verify-module-mapping.cjs 报出）。
-- 运行时 ModuleEntitlementResolver 是「sys_permission.module_code 列优先、前缀兜底」，
-- 所有 system:dataimport:* 的码列上都是 sync，故歧义此前未显形；但前缀表本身不自洽，留着会让
-- 兜底路径把 dataimport 判给 settings。
--
-- 幂等：带 deleted = 0 条件，重复执行无副作用。
UPDATE sys_module_permission
   SET deleted = 1,
       update_time = NOW()
 WHERE module_code = 'settings'
   AND permission_prefix = 'system:dataimport:'
   AND tenant_id = 0
   AND deleted = 0;
