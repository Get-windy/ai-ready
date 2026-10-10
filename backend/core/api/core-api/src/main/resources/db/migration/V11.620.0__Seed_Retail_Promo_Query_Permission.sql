-- ============================================================
-- D2 前端收口（批 3 续）：零售「可用优惠查询」只读端点权限码
--
-- ## 背景
--   上一轮（V11.617.0）已把零售优惠改为「服务端唯一真源」，但收银台此前只能手输优惠金额，
--   没有「先看有哪些券/活动可用，再选」的入口。本轮补一个**只读**的可用优惠查询端点
--   `POST /api/sales/retail/promo/available`（判据复用同一个促销引擎，与结算同源），
--   需要自己的权限码。
--
-- ## 为什么新造一个码而不是复用既有码
--   既有零售码是 list / view / detail / create / update / delete / print，
--   查询可用优惠属**读操作**，且不应与创建/修改（sale:retail:create / update）捆绑授出，
--   故单列 `sale:retail:promo:query` 一个只读码。
--
-- ## 号段
--   权限码 114099：114000~114098 已被 V11.461.0 占用（该批注释声明 114000~114999 空闲，
--   实测 114098 为最大已用，故取紧随其后的 114099）。
--   角色关联 964099：承接 V11.461.0 的 9640000 号段。
--   归属模块 module_code = 'sale'（与 sale:retail:* 全系一致，见 V11.529.0）。
--
-- ## 必须关联超管角色
--   本仓超管权限来自 sys_role_permission，不关联则平台管理员自己也会被 403（V11.466.0 口径）。
--   注意：**本迁移只绑超管**；收银/店长角色是否授予该码由权限矩阵按数据决定，不在迁移里替业务决定。
--
-- ## 幂等
--   INSERT 带 NOT EXISTS；重复执行插 0 行、不报错。自检只断言不变量。
--
-- 【回滚】
--   DELETE FROM sys_role_permission rp USING sys_permission p
--     WHERE rp.permission_id = p.id AND p.permission_code = 'sale:retail:promo:query';
--   DELETE FROM sys_permission WHERE permission_code = 'sale:retail:promo:query';
-- ============================================================

-- ── ① 权限码本体 ──────────────────────────────────────────────
INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type,
                            api_path, method, sort, visible, status, module_code)
SELECT 114099, 0, 0, 0, now(), now(),
       '销售retail可用优惠查询', 'sale:retail:promo:query', 3,
       '/api/sales/retail/promo/available', 'POST', 1299, 1, 0, 'sale'
WHERE NOT EXISTS (SELECT 1 FROM sys_permission p WHERE p.permission_code = 'sale:retail:promo:query');

-- ── ② 绑定超管角色（role_id=1） ──────────────────────────────
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT 964099, 1, p.id, 1, now()
FROM sys_permission p
WHERE p.permission_code = 'sale:retail:promo:query'
  AND NOT EXISTS (SELECT 1 FROM sys_role_permission rp
                  WHERE rp.role_id = 1 AND rp.permission_id = p.id);

-- ── ③ 自检：只断言不变量 ──────────────────────────────────────
DO $$
DECLARE
    v_perm   INTEGER;
    v_module INTEGER;
    v_rp     INTEGER;
BEGIN
    -- 1) 权限码在库、归属 sale 模块、api_path/method 与端点一致
    SELECT COUNT(*) INTO v_perm FROM sys_permission
     WHERE deleted = 0
       AND permission_code = 'sale:retail:promo:query'
       AND module_code = 'sale'
       AND api_path = '/api/sales/retail/promo/available'
       AND method = 'POST';
    IF v_perm <> 1 THEN
        RAISE EXCEPTION '自检失败：sale:retail:promo:query 未正确入库（或 module_code/api_path/method 不对）';
    END IF;

    -- 2) module_code 必须在 sys_module 注册（audit-module-ownership.py 同口径）
    SELECT COUNT(*) INTO v_module FROM sys_module WHERE module_code = 'sale' AND deleted = 0;
    IF v_module <> 1 THEN
        RAISE EXCEPTION '自检失败：sys_module 里没有注册 sale 模块';
    END IF;

    -- 3) 已绑定超管角色（否则平台管理员自己点不了）
    SELECT COUNT(*) INTO v_rp
      FROM sys_role_permission rp
      JOIN sys_permission p ON p.id = rp.permission_id
     WHERE rp.role_id = 1 AND p.permission_code = 'sale:retail:promo:query';
    IF v_rp <> 1 THEN
        RAISE EXCEPTION '自检失败：sale:retail:promo:query 未绑定超管角色（绑定数=%）', v_rp;
    END IF;

    RAISE NOTICE 'V11.620.0 自检通过：sale:retail:promo:query 已就位（module=sale，已绑超管）';
END $$;
