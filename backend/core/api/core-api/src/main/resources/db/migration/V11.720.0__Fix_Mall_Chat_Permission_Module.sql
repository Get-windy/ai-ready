-- mall:chat:* 的归属列被 V11.707.0 写成 'mall'，但 sys_module 里没有 'mall' 模块，
-- 租户的 sys_tenant_module 也没有开通它。结果：
--   1) 租户超管的有效权限集合（按 sys_permission.module_code ∈ 已开通模块 取全集）
--      漏掉这三个码 → 接口返回「无权限访问: mall:chat:list」；
--   2) 接口层模块门按 module_code 精确命中 'mall' → 直接判「模块未开通」。
--
-- 同一批数据的其他事实都指向 trade：
--   · 菜单 sys_menu(80480 'mall:chat') 的 module_code = 'trade'；
--   · sys_module_permission 里 trade 模块登记的前缀是 'mall:'。
-- 因此以 trade 为准修正归属列，让「菜单可见 / 权限可授 / 接口放行」三者一致。
UPDATE sys_permission
SET module_code = 'trade', update_time = now()
WHERE permission_code IN ('mall:chat:list', 'mall:chat:reply', 'mall:chat:rule')
  AND module_code IS DISTINCT FROM 'trade';
