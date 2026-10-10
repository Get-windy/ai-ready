-- 给本批（V11.615 / 618 / 620 / 621 / 623）新增的权限码域补「模块归属」（2026-10-10）
--
-- 【先做了一次全量审计，结论分两半，别照抄任务描述里的前提】
--   ① **前缀映射**：这几个新域其实**已被既有「宽前缀」覆盖**，逐条核对如下（静态审计 +
--      真库 devdb 双口径一致，见 tools/audit-permission-prefix-gaps.py）：
--        · `md:*`（V11.615.0）                    → 已被 `md:`    → master-data 覆盖
--        · `tenant-admin:org:*`（V11.621.0）      → 已被 `tenant-admin:` → settings 覆盖
--        · `tenant-admin:accounting-book:*`（V11.623.0） → 同上
--        · `sale:retail:promo:*`（V11.620.0）     → 已被 `sale:`   → sale 覆盖
--        · `pricing:rule:*`（V11.618.0）          → 已被 `pricing:` → master-data 覆盖
--      （所谓「`pricing:` 自 V11.466.0 起没有映射」是**过期结论**：V11.470.0 已把
--        `pricing:` 登记为 master-data，属历史遗留已被修掉。）
--      故**不存在**「解析不出模块 ⇒ 模块门不生效」的功能缺口；宽前缀**不删、不拆**。
--   ② **归属列**：真正的漂移在 `sys_permission.module_code` —— V11.618.0 的 5 个
--      `pricing:rule:*` 码**没有写归属列**（其注释自述"沿用 V11.466.0 未写 module_code"）。
--      模块门的运行口径是「**列优先、前缀兜底**」（ModuleEntitlementResolver），缺列时靠
--      `pricing:` 兜底虽仍能判到 master-data，但 `tools/audit-module-ownership.py --check`
--      要求「在役码必须有 module_code」，本批会把它判红 ⇒ 必须补列。
--
-- 【本迁移做两件事】
--   ① 为上面 4 个**新子域**补显式前缀行（`md:` 已存在，不重复插）——把新域登记进账本，
--      即便当前与宽前缀同判一个模块，也不依赖"宽前缀将来不被人改判"这一假设；
--   ② 按「最长前缀」回填 `sys_permission.module_code` 为空的在役码（本批实际命中
--      `pricing:rule:*` 5 条 → master-data），并带一条通用兜底，防止以后再漏写列。
--
-- 【口径（人工裁定，逐条给理由）】
--   · `tenant-admin:org:` / `tenant-admin:accounting-book:`
--                  → **settings**。与 V11.456.0 的 `tenant-admin:`（租户内的人/角色/权限/设置）
--                    同族；迁移文件自身也把 module_code 标成 settings。
--   · `sale:retail:promo:` → **sale**。零售收银属线下销售域，与 `sale:retail:*` 全系一致
--                    （V11.620.0 的 module_code 即 sale）。
--   · `pricing:rule:`      → **master-data**。价格引擎/策略/等级价一直归「资料」（V11.470.0
--                    的 `pricing:` → master-data），结构化定价规则同域同族，不另立模块。
--
-- 【sort】同长前缀并列时才起作用；本批 4 个前缀互不重叠，也不与既有前缀同长冲突，
--   取 164~167 续 V11.483.0 的 163。
--
-- 幂等：前缀行 `NOT EXISTS` 守卫；归属列 UPDATE 带 `module_code IS NULL` 条件，重复执行 0 行。
-- =============================================================

-- ── ① 新子域显式前缀行（`md:` 已存在，不重复插）─────────────────────────────
-- ⚠️ id 用「max(id) + row_number()」，**不要**依赖 BIGSERIAL 序列：本表早期（V11.454~483）
--    走序列插行，而 V11.487 起改用**显式 id**，序列已落后于 max(id)（devdb 实测序列仍产出 55，
--    而 55 已被占用）⇒ 这里再走序列会 `duplicate key sys_module_permission_pkey`。
--    与 V11.600.0 的写法保持一致。
INSERT INTO sys_module_permission (id, tenant_id, deleted, module_code, permission_prefix, sort, remark, create_time, update_time)
SELECT (SELECT COALESCE(MAX(id), 0) FROM sys_module_permission) + row_number() OVER (ORDER BY v.prefix),
       0, 0, v.module_code, v.prefix, v.sort, v.remark, now(), now()
FROM (VALUES
  ('settings',    'tenant-admin:org:',             164, '本批登记：组织（B7-1，V11.621.0）。与 tenant-admin: 同族归设置'),
  ('settings',    'tenant-admin:accounting-book:', 165, '本批登记：账套（B7-3，V11.623.0）。与 tenant-admin: 同族归设置'),
  ('sale',        'sale:retail:promo:',            166, '本批登记：零售可用优惠查询（D2，V11.620.0）。与 sale:retail 全系一致归销售'),
  ('master-data', 'pricing:rule:',                 167, '本批登记：结构化定价规则（D1，V11.618.0）。与 pricing: 同族归资料')
) AS v(module_code, prefix, sort, remark)
WHERE NOT EXISTS (
  SELECT 1 FROM sys_module_permission mp
  WHERE mp.deleted = 0 AND mp.module_code = v.module_code AND mp.permission_prefix = v.prefix
);

-- ── ② 回填缺失的归属列：按「最长前缀」从映射表解析（列优先原则的补漏）──────
-- 只动 module_code 为空的在役码；已有列值的一律不碰（列是运行时真源，不以后缀覆盖）。
UPDATE sys_permission p
   SET module_code = r.module_code,
       update_time = now()
  FROM (
      SELECT c.permission_code,
             (SELECT mp.module_code
                FROM sys_module_permission mp
               WHERE mp.deleted = 0
                 AND c.permission_code LIKE mp.permission_prefix || '%'
               ORDER BY length(mp.permission_prefix) DESC, mp.sort ASC
               LIMIT 1) AS module_code
        FROM sys_permission c
       WHERE c.deleted = 0
         AND c.permission_type <> 1
         AND (c.module_code IS NULL OR c.module_code = '')
  ) r
 WHERE p.permission_code = r.permission_code
   AND p.deleted = 0
   AND r.module_code IS NOT NULL;

-- ── ③ 自检：只断言不变量 ─────────────────────────────────────────────────
DO $$
DECLARE
    v_prefix   int;
    v_rule     int;
    v_null     int;
    v_resolve  int;
BEGIN
    -- 1) 4 条新子域前缀行都在，且都指向已注册模块
    SELECT count(*) INTO v_prefix
      FROM sys_module_permission mp
     WHERE mp.deleted = 0
       AND (mp.module_code, mp.permission_prefix) IN (
           ('settings',    'tenant-admin:org:'),
           ('settings',    'tenant-admin:accounting-book:'),
           ('sale',        'sale:retail:promo:'),
           ('master-data', 'pricing:rule:'));
    IF v_prefix <> 4 THEN
        RAISE EXCEPTION '自检失败：本批应登记 4 条新子域前缀行，实际 % 条', v_prefix;
    END IF;

    -- 2) 前缀指向的 module_code 必须都在 sys_module 里（防拼错模块码）
    SELECT count(*) INTO v_prefix
      FROM sys_module_permission mp
     WHERE mp.deleted = 0
       AND mp.permission_prefix IN ('tenant-admin:org:', 'tenant-admin:accounting-book:',
                                    'sale:retail:promo:', 'pricing:rule:')
       AND NOT EXISTS (SELECT 1 FROM sys_module m WHERE m.module_code = mp.module_code AND m.deleted = 0);
    IF v_prefix > 0 THEN
        RAISE EXCEPTION '自检失败：有 % 条新前缀指向未注册模块', v_prefix;
    END IF;

    -- 3) pricing:rule:* 5 个码必须已落归属列 master-data（本批真正要修的漂移）
    SELECT count(*) INTO v_rule
      FROM sys_permission
     WHERE deleted = 0 AND module_code = 'master-data'
       AND permission_code IN ('pricing:rule:list', 'pricing:rule:create', 'pricing:rule:update',
                               'pricing:rule:delete', 'pricing:rule:check');
    IF v_rule <> 5 THEN
        RAISE EXCEPTION '自检失败：pricing:rule:* 归属列只落 % 个（期望 5，master-data）', v_rule;
    END IF;

    -- 4) 在役码不得再有「无归属列」的行（audit-module-ownership.py 同口径；
    --    `base` 是平台通用标记，sys_module 里没有，但它属列值，不在此列）
    SELECT count(*) INTO v_null
      FROM sys_permission
     WHERE deleted = 0 AND permission_type <> 1
       AND (module_code IS NULL OR module_code = '');
    IF v_null > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 个在役权限码没有 module_code', v_null;
    END IF;

    -- 5) 五个新域各自至少有一个码能被「最长前缀」解析（防前缀行被误删）
    SELECT count(*) INTO v_resolve
      FROM (VALUES ('md:'), ('tenant-admin:org:'), ('tenant-admin:accounting-book:'),
                   ('sale:retail:promo:'), ('pricing:rule:')) AS v(prefix)
     WHERE EXISTS (SELECT 1 FROM sys_module_permission mp
                    WHERE mp.deleted = 0 AND mp.permission_prefix = v.prefix);
    IF v_resolve <> 5 THEN
        RAISE EXCEPTION '自检失败：本批 5 个新域前缀只有 % 个在映射表里', v_resolve;
    END IF;

    RAISE NOTICE 'V11.624.0 自检通过：新子域前缀 4 条已登记；pricing:rule:* 5 码已落 master-data；在役码无归属列缺失';
END $$;
