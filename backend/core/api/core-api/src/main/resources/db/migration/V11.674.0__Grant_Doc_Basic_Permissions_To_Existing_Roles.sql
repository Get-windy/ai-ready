-- 基础打印/导出权默认授予现有角色（2026-10-31）
--
-- 背景：print:format:view 与 doc:export 是「打印/导出自己的单据」的基础授权点。
-- 若只作为新增授权点而不补授，上线瞬间所有普通角色的打印/导出都会失效。
-- 故对**现有全部角色**补授（已有则不重复），只补基础权：
--   · print:format:view —— 打印自己的单据
--   · doc:export        —— 导出自己的单据
-- 他人单据的 print:others / doc:export-others 不默认授予，按需人工授权。
--
-- id 采用「当前最大 id + 行号」生成，避免与雪花主键冲突（本表主键无唯一业务键，不能 ON CONFLICT）。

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
      ON p.permission_code IN ('print:format:view', 'doc:export')
    WHERE r.deleted = 0
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;
