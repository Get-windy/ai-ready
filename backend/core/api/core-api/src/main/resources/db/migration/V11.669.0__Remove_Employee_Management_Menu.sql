-- 「员工列表」已并入「职员管理 → 职员部门」的「员工列表」Tab（唯一可写入口），
-- 原来的 员工管理(61401) 二级菜单与其叶子 员工列表(90001) 不再需要。
--
-- 用户口径（2026-10-29）：这两个节点与「职员部门」的职员信息 Tab 功能重复，
-- 要求从菜单表**硬删除**（不是逻辑删）。
--
-- 先清关联表再删主表：sys_role_menu / sys_tenant_menu 均引用 menu_id。
DELETE FROM sys_role_menu WHERE menu_id IN (61401, 90001);
DELETE FROM sys_tenant_menu WHERE menu_id IN (61401, 90001);
DELETE FROM sys_menu WHERE id IN (61401, 90001);
