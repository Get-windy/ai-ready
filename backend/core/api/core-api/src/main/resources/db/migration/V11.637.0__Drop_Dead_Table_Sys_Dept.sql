-- ============================================================
-- 部门主数据归一：DROP 死表 `sys_dept`
--
-- 依据：`docs/reports/部门主数据-口径拍板-20261015.md`（2026-10-15 所有者拍板）
--
-- 背景 —— 本仓长期并存两张"部门"表，口径分裂且**静默出错**：
--   · `sys_department`（活表）：有部门管理页 `/api/department` 完整 CRUD、**有数据**、
--     「本部门及以下」数据权限（`ancestors`）靠它 ⇒ **部门主数据唯一归它**；
--   · `sys_dept`（死表）：**全表 0 行、全仓零 insert/update/delete**，
--     但曾有 **9 处**业务代码在读它（5 处经 `SysDeptMapper` + 4 处写死 SQL）。
--     读它 = 解析不出 ⇒ 工作流/费用单**审批找不到人**、单据 `deptId` 落空、
--     采购订单部门列为空、辅助核算 DEPT 编码为空；而写死 SQL 的那几处**一旦删表就 500**。
--
-- 前置（**执行本迁移前必须已完成**，否则删表当天就 500）：
--   ① 9 处读点已全部改到 `sys_department`（见同批提交的 Java / XML 变更）；
--      ⚠️ 负责人列**按 `leader_id` 优先、`leader_name` 兜底重写** —— 两表列名不同：
--         死表是 `leader`（文字列），活表是 `leader_id` + `leader_name`、没有 `leader`。
--         直接换个表名还会取 `leader` 会报"列不存在"。
--   ② 全仓 `grep sys_dept` 只剩迁移历史与本迁移。
--
-- ⚠️ 为什么直接 DROP 而不是 RENAME 归档（拍板结论②）：
--   表 0 行 ⇒ **无数据损失**；建表语句永久留在 `V5.0.0`（可追溯）；
--   `RENAME` 换不来额外安全 —— 万一日后冒出未发现的引用，表名一改**照样报错**，
--   与 `DROP` 是同一种失败模式；留一张空归档表反而**误导后人**（它与活表列名不同、
--   语义又重叠，留着就是下一次误读的源头）。
--
-- ⚠️ 硬约束（拍板结论④）：**不许动 `sys_department` 的结构** ——
--   它的 `ancestors` 是「本部门及以下」数据权限的基础。本迁移只删死表，不碰活表。
--
-- 【回滚】
--   数据无从回滚（本来就没有数据）；结构照 `V5.0.0__Consolidate_DDL_And_Seed_Data.sql`
--   里 `sys_dept` 的建表语句重建即可。**但回滚必须连同同批的 9 处代码改动一起回**，
--   否则会停在"表在、代码不读它"的另一个半截状态。
-- ============================================================

DROP TABLE IF EXISTS sys_dept;

-- ══════════════════════════════════════════════════════════════
-- 自检：确认删对了表、没删错
-- ══════════════════════════════════════════════════════════════
DO $$
DECLARE
    v_dead  INTEGER;
    v_alive INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_dead FROM information_schema.tables
     WHERE table_schema = 'public' AND table_name = 'sys_dept';
    IF v_dead <> 0 THEN
        RAISE EXCEPTION '自检失败：sys_dept 仍然存在';
    END IF;

    -- 关键：证明删的是死表、活表还在（删错表是灾难性的，必须断言）
    SELECT COUNT(*) INTO v_alive FROM information_schema.tables
     WHERE table_schema = 'public' AND table_name = 'sys_department';
    IF v_alive <> 1 THEN
        RAISE EXCEPTION '自检失败：活表 sys_department 不见了（删错了表！）';
    END IF;

    RAISE NOTICE 'V11.637.0 自检通过：死表 sys_dept 已删，活表 sys_department 健在';
END $$;
