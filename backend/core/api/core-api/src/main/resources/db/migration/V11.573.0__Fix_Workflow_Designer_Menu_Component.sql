-- ============================================================
-- 流程定义(801) / 流程设计(80610) 点开白屏 —— 修 component 指向
--
-- 现象：两页正文都渲染「页面组件未找到: workflow/designer/index」。
--
-- 根因：这两行的 component 写的是**文件真实路径** 'views/workflow/designer/index.vue'，
--       而前端 dynamicRoutes.ts 的 componentMap 是**用菜单 path 作键**的：
--           'workflow/definition' : () => import('@/views/workflow/designer/index.vue')
--           'set/workflow-designer': () => import('@/views/workflow/designer/index.vue')
--       getComponent() 只做 `去掉 views/ 前缀 + 去掉 .vue`，
--       归一化得到 'workflow/designer/index' —— 三级回退（精确 / +/index / 去掉 /index）
--       一个都命中不了，落到 Vite 动态 import 兜底
--       `../views/workflow/designer/index/index.vue`（**多了一层目录**）⇒ 文件不存在 ⇒ 白屏。
--
-- 修法：与全库其它菜单写法统一 —— component 写成**与 path 一致**的 componentMap 键。
--       （另一条路是给 componentMap 加 'workflow/designer/index' 键；改数据不必动前端，
--         且不会让"同一个组件两种写法"继续扩散。）
--
-- 影响面：全库 414 条菜单用 tools/audit-menu-reachability.py 扫过，解析失败的白屏菜单
--         只有这两条。
--
-- 幂等：按 id 更新且带 <> 判断，重复执行无副作用。
-- ============================================================

UPDATE sys_menu
   SET component = 'workflow/definition'
 WHERE id = 801
   AND COALESCE(component, '') <> 'workflow/definition';

UPDATE sys_menu
   SET component = 'set/workflow-designer'
 WHERE id = 80610
   AND COALESCE(component, '') <> 'set/workflow-designer';
