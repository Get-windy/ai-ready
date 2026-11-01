-- 基础打印/导出权补进权限模板（2026-10-31）
--
-- 现有角色由 V11.674.0 补授；本迁移保证**以后通过模板创建的角色**也默认拥有：
--   · print:format:view（id 116013）—— 打印自己的单据
--   · doc:export       （id 91580） —— 导出自己的单据
--
-- permission_config 是 JSON 数组文本；用 jsonb 展开后去重追加，避免字符串拼接产生非法 JSON。

UPDATE sys_permission_template t
SET permission_config = (
    SELECT jsonb_agg(DISTINCT x)::text
    FROM (
        SELECT jsonb_array_elements_text(t.permission_config::jsonb) AS x
        UNION ALL SELECT '116013'
        UNION ALL SELECT '91580'
    ) merged
)
WHERE t.deleted = 0
  AND t.permission_config IS NOT NULL
  AND t.permission_config ~ '^\s*\[';
