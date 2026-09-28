-- ══════════════════════════════════════════════════════════════════════════════
-- 外链同步权限的模块归属修正：system → settings
--
-- ── 问题（2026-09-27 实测）───────────────────────────────────────────────
-- `system:dataimport:*` 七个码在 V11.529.0 的模块归属回填里按 `system:` 前缀被归到
-- **system 模块**，而 system 模块按 V11.455.0 口径**只开给系统租户**。于是一个客户租户：
--   · 菜单 80626「外链同步」可见（它的 module_code 在 529 里已被归到 settings，
--     且 client_type = tenant-admin）
--   · 点进去每个接口都 403「模块未开通：系统（system）—— 这是平台级功能」
-- 典型的「双桶」：菜单可见、功能全废，且报错文案指向的模块与页面的模块完全不是一个。
--
-- ── 为什么 V11.534.0 的前缀登记不够 ──────────────────────────────────────
-- `ModuleEntitlementResolver.resolveModule()` 的判定是两步：
--   ① 按 `sys_permission.module_code` **精确命中**（列值优先）
--   ② 未命中才回退到 `sys_module_permission` 的前缀规则
-- 534 只登记了前缀（那是给「新码在回填前」兜底用的），列值没动 ⇒ ①②都指向 system。
-- 因此必须把列值也改过来。**改动数据，而不是改 resolver 的优先级**：
-- 「列值优先」是对标 Odoo ir_model_data.module 的设计，不应为了一个历史错配去动它。
--
-- 外链同步本质是**租户级**功能（每个租户绑自己的外部平台账号做数据迁移），
-- 归 settings 与「新租户默认开通哪些模块」的口径一致（settings 在默认白名单内）。
-- ══════════════════════════════════════════════════════════════════════════════

UPDATE sys_permission
   SET module_code = 'settings'
 WHERE deleted = 0
   AND permission_code LIKE 'system:dataimport:%';

-- 自检：这些码不得再指向非 settings 的模块（否则租户侧恒 403）
DO $$
DECLARE n BIGINT;
BEGIN
    SELECT COUNT(*) INTO n FROM sys_permission
     WHERE deleted = 0 AND permission_code LIKE 'system:dataimport:%'
       AND module_code <> 'settings';
    IF n > 0 THEN
        RAISE EXCEPTION '外链同步权限仍挂在非 settings 模块：% 条', n;
    END IF;

    -- 反向确认：settings 模块确实存在于 sys_module（否则模块门会判「未注册模块」）
    SELECT COUNT(*) INTO n FROM sys_module WHERE module_code = 'settings' AND deleted = 0;
    IF n <> 1 THEN
        RAISE EXCEPTION 'settings 模块未注册，外链同步权限的归属无效';
    END IF;
END $$;
