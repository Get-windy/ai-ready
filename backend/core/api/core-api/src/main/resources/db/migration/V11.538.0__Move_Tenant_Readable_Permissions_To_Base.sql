-- ══════════════════════════════════════════════════════════════════════════════
-- 把「租户自己会用的**读**权限」从 system 模块移到 base（平台通用、不参与模块门）
--
-- ── 问题 ──────────────────────────────────────────────────────────────────
-- V11.529.0 的模块归属回填按 `system:` 前缀把整批码归到了 `system` 模块，
-- 而模块门对 `system` 模块的判据是「该租户是否开通了 system」——system 模块
-- 按 V11.455.0 只开给系统租户 ⇒ 客户的这些接口**一律 403**。
-- 2026-09-28 实测（租户超管，1332 条自动全权在手仍被拒）：
--     GET /dict/type/page       → 403 授权失败: system:dict:list
--     GET /config/value-options → 403 授权失败: system:config:list
--     GET /config/groups        → 403 授权失败: system:config:list
--
-- 这些**不是平台专属功能，而是全站基础数据**（下拉选项、字典、菜单全集），
-- 每个租户都要用 —— 挂 system 模块属于归层错误。
--
-- ── 落点为什么是 base ─────────────────────────────────────────────────────
-- `ModuleEntitlementResolver` 里 `base` = **平台通用标记，不参与模块门**
-- （`resolveModule` 命中 base 直接放行；V11.529.0 的自检也把 base 排除在
-- "必须注册在 sys_module"之外）。这正是「所有租户都该有、又不属于任何业务模块」
-- 的权限码该待的地方。
--
-- ── 只移「读」不动「写」──────────────────────────────────────────────────
-- 字典/菜单的**定义**是平台资产，租户只能读、不能改：
--   · 移动：dict 的 list/view/detail、menu 的 list/detail、tenant-module 的 view
--   · 保留在 system：dict 与 menu 的 create/update/delete/export/check、
--     tenant-module 的 assign/remove（那是"平台给租户授权模块"的动作）
--
-- ── 未一并处理的（登记，避免后来者重复排查）────────────────────────────
-- `system:config:list` **没有**移过来。它同时管着
-- `/config/value-options`（静态选项，安全）与 `/config/list`、`/config/value/{key}`
-- （返回**配置值**，可能含密钥等敏感项）—— 整码放开等于把配置值暴露给租户。
-- 正确做法是**按接口**放宽那三个「元数据类」接口（见同批的 SystemConfigController 改动），
-- 而不是动模块归属。这是"码粒度粗于接口粒度"时的通用取舍。
-- ══════════════════════════════════════════════════════════════════════════════

UPDATE sys_permission SET module_code = 'base'
 WHERE deleted = 0
   AND permission_code IN (
       'system:dict:list', 'system:dict:view', 'system:dict:detail',
       'system:menu:list', 'system:menu:detail',
       'system:tenant-module:view'
   );

-- 自检：读码必须在 base，写码必须仍在 system
DO $$
DECLARE n INTEGER;
BEGIN
    SELECT count(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND module_code = 'base'
       AND permission_code IN ('system:dict:list', 'system:dict:view', 'system:dict:detail',
                               'system:menu:list', 'system:menu:detail',
                               'system:tenant-module:view');
    IF n <> 6 THEN
        RAISE EXCEPTION '应有 6 个读码归入 base，实到 %', n;
    END IF;

    -- 写码不得被误移
    SELECT count(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND module_code = 'base'
       AND (permission_code LIKE 'system:dict:create%' OR permission_code LIKE 'system:dict:update%'
            OR permission_code LIKE 'system:dict:delete%' OR permission_code LIKE 'system:menu:create%'
            OR permission_code LIKE 'system:menu:update%' OR permission_code LIKE 'system:menu:delete%'
            OR permission_code = 'system:tenant-module:assign'
            OR permission_code = 'system:tenant-module:remove');
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 条**写**类码被误移出 system 模块（租户不得改字典/菜单定义）', n;
    END IF;

    RAISE NOTICE '租户可读的字典/菜单/模块读码已归入 base（不参与模块门）';
END $$;
