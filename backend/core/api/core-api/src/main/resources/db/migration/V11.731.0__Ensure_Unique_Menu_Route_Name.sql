-- 菜单 route_name 唯一化（2026-12-04）
--
-- 【背景】前端动态路由名规则是 `route_name || menu_code`；双入口菜单（display_mode=1）
--   会生成一条隐藏的 `${routeName}_list` 列表路由。
--   很多历史迁移只填了 menu_code、没填 route_name，而 menu_code 又有重复
--   （如同一 `crm:customer` 被客户列表/客户分级/客户分析/客户表单共用），
--   于是前端生成大量重名路由，后者覆盖前者，被覆盖的地址渲染 404。
--
-- 【修法】给所有空 route_name 补唯一值（R + id，id 为全局唯一主键）。
--   前端 `_list` 名同步改为 `${route_name || menu_code}_list`，route_name 非空唯一后
--   `_list` 也唯一。（前端改动见 dynamicRoutes.ts 的 listRoute.name。）
--
-- 【幂等】只更新空值；已补齐的库重跑影响 0 行。

UPDATE sys_menu
SET route_name = 'R' || id
WHERE deleted = 0
  AND (route_name IS NULL OR trim(route_name) = '');
