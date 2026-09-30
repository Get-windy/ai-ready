-- ============================================================
-- 双入口菜单「预算编制」（80130）补 tag_label
--
-- 现象：菜单右侧那个进列表页的小按钮没有文字，前端兜底显示「历史」。
--       全库 55 条 display_mode=1 的双入口菜单里，只有这一条 tag_label 为空。
--
-- 配置规则（docs/Yh-Spec/.../41条双入口菜单的正确配置.md）：
--   · 历史/列表型：path → 表单页(/form)，list_path → 列表页(/index)，按钮文字「历史」
--   · 添加型     ：反过来
--   80130 的 path = finance/budget-plan/form、list_path = finance/budget-plan/index，
--   属**历史/列表型**（index.vue 与 form.vue 都真实存在），故 tag_label 补「历史」。
--
-- ⚠️ 同批体检里另外两条**不要动**：
--   · 90201 质检单 / 90202 质量标准的 list_path 用 `quality/xxx/list`，看着不合
--     `/index` 的约定，但它们指向的 **list.vue 是真实文件**（这两个目录下只有
--     list.vue + form.vue，没有 index.vue），componentMap 也登记的是 `.../list` 键。
--     改成 `/index` 会直接 404 —— 报「配置不一致」而不核实文件，反而会改坏。
--
-- 幂等：仅当列为空时写入。
-- ============================================================

UPDATE sys_menu
   SET tag_label = '历史'
 WHERE id = 80130
   AND COALESCE(tag_label, '') = '';
