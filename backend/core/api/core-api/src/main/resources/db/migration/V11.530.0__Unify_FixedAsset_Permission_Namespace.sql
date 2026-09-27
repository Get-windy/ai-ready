-- 统一固定资产权限码命名空间：erp:fixed-asset:* → fixed-asset:*
--
-- 背景：同一个业务域被劈成了两个前缀 ——
--   · 固定资产业务的 40 个码用的是 `fixed-asset:`（V11.406.0 等）；
--   · V11.519.0 为「前端 v-permission 漂移」补的 4 个码沿用了旧命名空间 `erp:fixed-asset:`；
--   · 前端 v-permission 在 A 档漂移修复里已统一到 `fixed-asset:`；
--   · 后端 `erp-fixed-asset` 模块的注解仍写着 `erp:fixed-asset:*`。
--
-- 实测后果（2026-09-27 用 tools/audit-permission-codes.py 查出）：固定资产整个模块的
-- 36 个接口对**非超管一律 403** —— 注解引用的码在「角色-权限关联」上取不到，
-- 而界面上按钮照常显示，全程不报错。这是静默失效，属最该拦的一类缺陷。
--
-- 处置：库里这 4 个码改名为 `fixed-asset:*`（与其余 40 个同域）；后端注解同步改（本批已改）。
-- 授权行按 permission_id 关联，改名不影响既有授权。
-- module_code 已在 V11.529.0 按「固定资产业务 → finance」回填过，改名不产生新行，无需重设。
--
-- 【回滚】
--   UPDATE sys_permission SET permission_code = 'erp:' || permission_code
--    WHERE permission_code IN ('fixed-asset:asset:depreciate',
--                              'fixed-asset:depreciation:calculate',
--                              'fixed-asset:purchase:accept',
--                              'fixed-asset:report:query');

-- ── ① 改名（幂等：旧名不存在时影响 0 行）──
UPDATE sys_permission SET permission_code = 'fixed-asset:asset:depreciate', update_time = now()
 WHERE permission_code = 'erp:fixed-asset:asset:depreciate' AND deleted = 0;

UPDATE sys_permission SET permission_code = 'fixed-asset:depreciation:calculate', update_time = now()
 WHERE permission_code = 'erp:fixed-asset:depreciation:calculate' AND deleted = 0;

UPDATE sys_permission SET permission_code = 'fixed-asset:purchase:accept', update_time = now()
 WHERE permission_code = 'erp:fixed-asset:purchase:accept' AND deleted = 0;

UPDATE sys_permission SET permission_code = 'fixed-asset:report:query', update_time = now()
 WHERE permission_code = 'erp:fixed-asset:report:query' AND deleted = 0;

-- ── ② 自检：旧前缀不得残留，新码必须齐全 ──
DO $$
DECLARE n BIGINT;
BEGIN
    SELECT COUNT(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'erp:fixed-asset:%';
    IF n > 0 THEN
        RAISE EXCEPTION '固定资产命名空间统一不完整：仍有 % 条 erp:fixed-asset:* 残留', n;
    END IF;

    SELECT COUNT(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND permission_code IN (
        'fixed-asset:asset:depreciate',
        'fixed-asset:depreciation:calculate',
        'fixed-asset:purchase:accept',
        'fixed-asset:report:query');
    IF n <> 4 THEN
        RAISE EXCEPTION '固定资产动作码缺失：期望 4 条，实到 % 条', n;
    END IF;
END $$;
