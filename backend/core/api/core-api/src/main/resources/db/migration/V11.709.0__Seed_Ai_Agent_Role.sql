-- AI 操作员专用角色（AI 客服同事）
--
-- 【为什么单独建角色】AI 操作员不是一个特殊账号类型，它就是普通 sys_user
-- （ai_enabled=true 只是允许走免验证码的集成登录）。权限当然也按普通角色发：
-- 新建 AI_AGENT，只授「委托 + 回信 + 会话只读」，再由管理员把它挂到 AI 账号上。
--
-- 【授权口径】只给干活必需的四条：
--   · integration:handoff:list  拉取委托
--   · integration:handoff:ack   领取租约
--   · integration:reply:send    回信投递（与人工回复同一条消息流）
--   · mall:chat:list            查看会话内容（只读；回复仍走集成口，便于幂等与审计）
-- 不给 mall:chat:reply / mall:chat:rule：回复入口统一走集成口，规则配置是管理员动作。
--
-- 【范围】只为「已有 AI 操作员的租户」建角色，并把这些账号挂上去；
-- 不改变它们原有的角色（只做加法）。
-- 本迁移可重复执行（每一步都有存在性守卫）。
-- =============================================================

-- 1) 建角色
WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role
),
tenants AS (
    SELECT DISTINCT u.tenant_id,
           row_number() OVER (ORDER BY u.tenant_id) AS rn
    FROM sys_user u
    WHERE u.ai_enabled = true
      AND u.deleted = 0
      AND u.status = 1
      AND NOT EXISTS (
          SELECT 1 FROM sys_role r
          WHERE r.tenant_id = u.tenant_id
            AND r.role_code = 'AI_AGENT'
            AND r.deleted = 0
      )
)
INSERT INTO sys_role (id, tenant_id, deleted, create_time, update_time,
                      role_code, role_name, role_type, scope, data_scope,
                      parent_id, sort, status, remark, is_system)
SELECT base.max_id + t.rn, t.tenant_id, 0, now(), now(),
       'AI_AGENT', 'AI 客服同事', NULL, 'TENANT', 0,
       NULL, 36, 0,
       'AI 操作员专用：委托领取 + 回信投递 + 会话只读；与人工同一条消息流', 1
FROM tenants t CROSS JOIN base;

-- 2) 授权限（按角色所在租户落 sys_role_permission）
WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           p.id AS permission_id,
           row_number() OVER (ORDER BY r.id, p.id) AS rn
    FROM sys_role r
    JOIN sys_permission p
      ON p.permission_code IN ('integration:handoff:list', 'integration:handoff:ack',
                               'integration:reply:send', 'mall:chat:list')
     AND p.deleted = 0
     AND p.status = 0
    WHERE r.deleted = 0
      AND r.role_code = 'AI_AGENT'
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;

-- 3) 把所有 AI 操作员挂到本租户的 AI_AGENT 上
WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_user_role
),
pairs AS (
    SELECT u.id AS user_id,
           r.id AS role_id,
           u.tenant_id AS tenant_id,
           row_number() OVER (ORDER BY u.id) AS rn
    FROM sys_user u
    JOIN sys_role r
      ON r.tenant_id = u.tenant_id
     AND r.role_code = 'AI_AGENT'
     AND r.deleted = 0
    WHERE u.ai_enabled = true
      AND u.deleted = 0
      AND u.status = 1
      AND NOT EXISTS (
          SELECT 1 FROM sys_user_role ur
          WHERE ur.user_id = u.id AND ur.role_id = r.id
      )
)
INSERT INTO sys_user_role (id, user_id, role_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.user_id, pairs.role_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;

-- 4) 自检：存在 AI 操作员却没拿到 AI_AGENT 角色的，直接失败（不允许"建了角色但没挂上"）
DO $$
DECLARE
    n int;
BEGIN
    SELECT count(*) INTO n
      FROM sys_user u
     WHERE u.ai_enabled = true
       AND u.deleted = 0
       AND u.status = 1
       AND NOT EXISTS (
           SELECT 1
             FROM sys_user_role ur
             JOIN sys_role r ON r.id = ur.role_id
            WHERE ur.user_id = u.id
              AND r.role_code = 'AI_AGENT'
              AND r.deleted = 0
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个 AI 操作员没有挂上 AI_AGENT 角色', n;
    END IF;

    SELECT count(*) INTO n
      FROM sys_role r
     WHERE r.role_code = 'AI_AGENT'
       AND r.deleted = 0
       AND NOT EXISTS (
           SELECT 1
             FROM sys_role_permission rp
             JOIN sys_permission p ON p.id = rp.permission_id
            WHERE rp.role_id = r.id
              AND p.permission_code = 'integration:reply:send'
       );
    IF n > 0 THEN
        RAISE EXCEPTION '有 % 个 AI_AGENT 角色缺少 integration:reply:send', n;
    END IF;
END $$;
