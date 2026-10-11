-- ============================================================
-- 补齐预置角色 `DEPT_ADMIN`（部门管理员）—— 让它不再依赖 Java 启动类
--
-- ## 为什么单开这一支（2026-10-11 实测）
--   `DEPT_ADMIN` 一直**只由 Java 配置类**创建：
--     core-base/src/main/java/cn/aiedge/base/config/PermissionInitializationConfig.java
--     「创建部门管理员角色」那段（saveOrUpdate，role_type=0 / data_scope=2 / tenant_id=1）。
--   **迁移链里从来没有它**。后果：
--     · dev 库：早被启动过 ⇒ Java 建好了它 ⇒ V11.532.0 的「预置租户角色模板 14 个」断言通过；
--     · **全新库首次部署**：Flyway 跑 V11.532.0 时它还不存在（Java 在其后）⇒ 13 <> 14 ⇒
--       **整条迁移链中断，新客户装不起来**。探针（纯迁移、不启应用）复现了这个失败。
--   本迁移把它纳入迁移链 ⇒ 「全新库种子自足」，不再依赖"应用启动过一次"这个隐含前提。
--
-- ## 幂等 / 与 Java 的关系
--   按 (tenant_id=1, role_code='DEPT_ADMIN') NOT EXISTS 守卫 ⇒ 重复执行安全。
--   Java 那边是 saveOrUpdate（按 role_code 查到就更新）⇒ 两边不会打架：
--   先跑迁移则 Java 只更新、先有 Java 则本迁移空操作。
--
-- ## 口径（逐条对齐 Java 那段的属性 + 本仓 V11.528.0 预置角色的写法）
--   role_name='部门管理员' / role_type=0（系统角色） / data_scope=2（本部门及以下）
--   status=0（启用） / scope='TENANT' / tenant_id=1 / is_system=1
--   sort=15：排在 V11.528.0 那批 TENANT_ADMIN(10)~DATA_VIEWER(90) 之后不抢位。
--   ⚠️ V11.532.0 的模板清单按 `scope='TENANT' AND tenant_id=1` 取 ⇒ scope 必须是 TENANT。
--
-- ## id 号段
--   2300000000000000001~…0013 已被 V11.528.0 占用 ⇒ 取空闲的 **2300000000000000000**。
--
-- 【回滚】
--   DELETE FROM sys_role WHERE id = 2300000000000000000;
-- ============================================================

INSERT INTO sys_role (id, tenant_id, role_code, role_name, role_type, scope, data_scope,
                      status, deleted, is_system, create_time, update_time, sort, remark)
SELECT 2300000000000000000::bigint, 1, 'DEPT_ADMIN', '部门管理员', 0, 'TENANT', 2,
       0, 0, 1, now(), now(), 15,
       '部门管理角色：本部门及以下数据范围（2026-10-11 起由迁移补齐，原仅由 Java 启动类创建）'
WHERE NOT EXISTS (
    SELECT 1 FROM sys_role r
     WHERE r.tenant_id = 1 AND r.role_code = 'DEPT_ADMIN' AND r.deleted = 0
);

-- ── 自检：系统租户的预置租户角色模板至少这 14 个齐全（含本支补的 DEPT_ADMIN）────
--   断言「**下界**」而不是「恰好等于」：后续再增模板角色不该把本自检弄红；
--   也避免 V11.532.0 那种"锁绝对条数"的老毛病（见 flyway-selfcheck-no-snapshot-assert）。
DO $$
DECLARE
    v_missing INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_missing
      FROM (VALUES ('TENANT_ADMIN'), ('DEPT_ADMIN'), ('SALES_MANAGER'), ('SALES_REP'),
                   ('PURCHASE_MANAGER'), ('PURCHASE_BUYER'), ('WAREHOUSE_KEEPER'),
                   ('HR_MANAGER'), ('CRM_AGENT'), ('FINANCE_MANAGER'), ('FINANCE_ACCOUNTANT'),
                   ('FINANCE_CASHIER'), ('BUDGET_ADMIN'), ('DATA_VIEWER')) AS v(code)
     WHERE NOT EXISTS (
         SELECT 1 FROM sys_role r
          WHERE r.deleted = 0 AND r.scope = 'TENANT' AND r.tenant_id = 1
            AND r.role_code = v.code);

    IF v_missing > 0 THEN
        RAISE EXCEPTION '自检失败：系统租户仍缺 % 个预置租户角色模板', v_missing;
    END IF;

    RAISE NOTICE 'V11.629.0 自检通过：DEPT_ADMIN 已入迁移；系统租户 14 个预置租户角色模板齐全';
END $$;
