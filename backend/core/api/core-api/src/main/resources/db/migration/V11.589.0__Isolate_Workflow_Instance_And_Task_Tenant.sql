-- ============================================================
-- 工作流四表「按表分治」：实例/任务纳入强制租户隔离（审计 B1 / 决策 D-2）
--
-- ## 为什么只动这两张表
--
-- 工作流四表的租户语义**本来就不一样**，此前被当作一类处理（四张表全部登记在
-- `MyBatisPlusConfig.IGNORE_TENANT_TABLES`，靠 Service 手写条件），于是：
--
--   · `workflow_definition` / `workflow_node` —— **共享定义 + 租户覆盖**：
--       系统级内置流程（`WorkflowSeedRunner` 与迁移种子）落在 `tenant_id = 0`，
--       租户自建流程落本租户。读必须 `tenant_id IN (当前租户, 0)`，写必须落当前租户。
--       这两张表**保留显式过滤**（D-2 拍板），不加自动注入。
--
--   · `workflow_instance` / `workflow_task` —— **在途实例与待办，没有共享语义**：
--       一条审批实例只可能属于某一个租户，不存在"全局默认实例"这种概念。
--       把它们挂 `tenant_id = 0` 只是历史遗留，不是设计 ⇒ 必须强制按租户隔离。
--
-- ============================================================
-- ## 2026-10-02 口径返工（第二批整改指令 T3.1）：初版做法在"不留债"口径下不合格
--
-- 初版把两表 `tenant_id = 0/NULL` 的行**回填为 1（系统租户）**，并把列默认值改成
-- `DEFAULT 1`。两处都是"留债"：
--   · 回填 = 把早期演示数据"收养"成系统租户的真实在途审批 —— 假数据从此留在库里，
--     且它在 `workflow_definition` 里的定义（`test_flow` / 测试流程V2）本身就是
--     `tenant_id = 0`，推导不出任何真实租户；
--   · `DEFAULT 1` 是"猜租户"的另一种写法 —— 租户拦截器一旦漏盖章，真实审批会被
--     静默归到租户 1，正是 T2.3 要清掉的那类回落。
--
-- 本版改为三件事：
--   ① **删除**那批演示数据（5 条 instance + 15 条 task），删除清单落 `biz_migration_log`
--      （可追溯、可人工还原），**不回填**成租户 1；
--   ② 其余 0/NULL 行按 `definition_id → workflow_definition.tenant_id` 推导回填；
--      推导结果仍为 0/NULL 的**直接 RAISE EXCEPTION 并列出 id**，不许默认；
--   ③ 去掉列默认值并把 `tenant_id` 改 `NOT NULL` —— 让"漏盖租户"从静默归 1
--      变成**显式失败**（开发阶段抛异常是我们要的，不是风险）。
--
-- 迁移前实测（2026-10-02，devdb）：
--   `workflow_instance` 12 行 = 5 行 `tenant_id = 0` + 7 行 `> 0`；
--   `workflow_task`     30 行 = 15 行 `tenant_id = 0` + 15 行 `> 0`。
--   那 5/15 行 0-租户数据 = `business_type = 'order'`、`business_id = 10001~10005`、
--   `create_time = 2026-07-22`、`definition_id` 指向 `process_code = 'test_flow'`
--   （测试流程V2，`tenant_id = 0`）的**早期演示数据**；
--   且 `business_id` 10001~10005 在 `erp_sale_order` 中**零命中**，确认无真实业务引用。
--
-- 幂等：① 删过即 0 行（并按 0 行跳过落档）；② 推导 UPDATE 带 `tenant_id = 0 OR NULL`
--       条件；③ `DROP DEFAULT` / `SET NOT NULL` 重复执行无副作用。
-- ============================================================

-- ① 演示数据：先落档，再删除（幂等：已删则跳过）
DO $$
DECLARE
    v_inst_cnt INTEGER;
    v_task_cnt INTEGER;
    v_inst_ids TEXT;
BEGIN
    CREATE TEMP TABLE _wf_demo_inst ON COMMIT DROP AS
    SELECT i.id
      FROM workflow_instance i
      JOIN workflow_definition d ON d.id = i.definition_id
     WHERE (i.tenant_id IS NULL OR i.tenant_id = 0)
       AND (d.tenant_id IS NULL OR d.tenant_id = 0)
       AND (d.process_code ILIKE '%test%' OR d.process_name LIKE '%测试%')
       AND i.business_id BETWEEN 10001 AND 10005;

    CREATE TEMP TABLE _wf_demo_task ON COMMIT DROP AS
    SELECT t.id FROM workflow_task t
     WHERE t.instance_id IN (SELECT id FROM _wf_demo_inst);

    SELECT COUNT(*) INTO v_inst_cnt FROM _wf_demo_inst;
    SELECT COUNT(*) INTO v_task_cnt FROM _wf_demo_task;

    IF v_inst_cnt = 0 THEN
        RAISE NOTICE 'V11.589.0：未发现演示数据（已删除过或本环境无），跳过删除';
        RETURN;
    END IF;

    SELECT string_agg(id::text, ',' ORDER BY id) INTO v_inst_ids FROM _wf_demo_inst;

    INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
    VALUES ('workflow_instance / workflow_task 早期演示数据',
            '(DELETE 演示数据)',
            v_inst_cnt,
            'SUCCESS',
            format('删除 %s 条演示实例 + %s 条演示任务（不回填租户）；判据=business_type=order、business_id=10001~10005、create_time=2026-07-22、定义=测试流程(tenant_id=0)；instance_id=%s',
                   v_inst_cnt, v_task_cnt, v_inst_ids),
            NOW());

    DELETE FROM workflow_task     WHERE id IN (SELECT id FROM _wf_demo_task);
    DELETE FROM workflow_instance WHERE id IN (SELECT id FROM _wf_demo_inst);

    RAISE NOTICE 'V11.589.0：已删除演示数据 instance=% task=%', v_inst_cnt, v_task_cnt;
END $$;

-- ② 其余 0/NULL 行：按定义/实例推导；推导不出即失败（不许默认成 1）
DO $$
DECLARE
    v_bad TEXT;
BEGIN
    -- 实例：definition_id → workflow_definition.tenant_id
    UPDATE workflow_instance i
       SET tenant_id = d.tenant_id
      FROM workflow_definition d
     WHERE d.id = i.definition_id
       AND (i.tenant_id IS NULL OR i.tenant_id = 0)
       AND d.tenant_id IS NOT NULL
       AND d.tenant_id <> 0;

    SELECT string_agg(i.id::text, ',' ORDER BY i.id) INTO v_bad
      FROM workflow_instance i
     WHERE i.tenant_id IS NULL OR i.tenant_id = 0;
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'workflow_instance 存在无法推导租户的行（其定义为 0/NULL，无真实租户可归属）：id=%', v_bad;
    END IF;

    -- 任务：instance_id → workflow_instance.tenant_id
    UPDATE workflow_task t
       SET tenant_id = i.tenant_id
      FROM workflow_instance i
     WHERE i.id = t.instance_id
       AND (t.tenant_id IS NULL OR t.tenant_id = 0);

    SELECT string_agg(t.id::text, ',' ORDER BY t.id) INTO v_bad
      FROM workflow_task t
     WHERE t.tenant_id IS NULL OR t.tenant_id = 0;
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'workflow_task 存在无法推导租户的行：id=%', v_bad;
    END IF;
END $$;

-- ③ 去掉"猜租户"的默认值，并把租户改为强制非空
ALTER TABLE workflow_instance ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE workflow_task     ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE workflow_instance ALTER COLUMN tenant_id SET NOT NULL;
ALTER TABLE workflow_task     ALTER COLUMN tenant_id SET NOT NULL;

COMMENT ON COLUMN workflow_instance.tenant_id IS
    '所属租户（强制隔离，D-2：实例无共享语义）。NOT NULL 无默认值：漏盖租户必须显式失败，不许回落租户 1；'
    '读路径由 MyBatis-Plus 租户拦截器按会话租户自动注入，写路径必须显式 setTenantId';
COMMENT ON COLUMN workflow_task.tenant_id IS
    '所属租户（强制隔离，D-2：待办无共享语义）。NOT NULL 无默认值：漏盖租户必须显式失败，不许回落租户 1；'
    '读路径由 MyBatis-Plus 租户拦截器按会话租户自动注入，写路径必须显式 setTenantId';

-- ============================================================
-- ④ 自检：只断言「不变量」，不断言行数快照（行数会被并行会话的 E2E 数据改变）
-- ============================================================
DO $$
DECLARE
    inst_bad   INTEGER;
    task_bad   INTEGER;
    demo_bad   INTEGER;
    inst_null  TEXT;
    task_null  TEXT;
BEGIN
    -- 不变量 1：不再有 0 / NULL 租户行
    SELECT COUNT(*) INTO inst_bad FROM workflow_instance WHERE tenant_id = 0 OR tenant_id IS NULL;
    IF inst_bad > 0 THEN
        RAISE EXCEPTION 'workflow_instance 仍有 % 行 tenant_id = 0 或 NULL', inst_bad;
    END IF;
    SELECT COUNT(*) INTO task_bad FROM workflow_task WHERE tenant_id = 0 OR tenant_id IS NULL;
    IF task_bad > 0 THEN
        RAISE EXCEPTION 'workflow_task 仍有 % 行 tenant_id = 0 或 NULL', task_bad;
    END IF;

    -- 不变量 2：演示 id 段不得再被"收养"成系统租户 1（初版的错误形态）
    SELECT COUNT(*) INTO demo_bad
      FROM workflow_instance
     WHERE tenant_id = 1 AND business_id BETWEEN 10001 AND 10005;
    IF demo_bad > 0 THEN
        RAISE EXCEPTION 'workflow_instance 仍有 % 行演示 id 段被归到租户 1', demo_bad;
    END IF;

    -- 不变量 3：tenant_id 已改为 NOT NULL 且无默认值（漏盖章必须显式失败）
    SELECT string_agg(table_name || '=' || is_nullable || '/' || COALESCE(column_default, 'NO_DEFAULT'), ', ' ORDER BY table_name)
      INTO inst_null
      FROM information_schema.columns
     WHERE table_name IN ('workflow_instance', 'workflow_task') AND column_name = 'tenant_id';
    SELECT string_agg(table_name, ', ') INTO task_null
      FROM information_schema.columns
     WHERE table_name IN ('workflow_instance', 'workflow_task') AND column_name = 'tenant_id'
       AND (is_nullable <> 'NO' OR column_default IS NOT NULL);
    IF task_null IS NOT NULL THEN
        RAISE EXCEPTION 'tenant_id 未收口为 NOT NULL 无默认值：%', inst_null;
    END IF;

    RAISE NOTICE 'V11.589.0 自检通过：instance=% 行、task=% 行均为有效租户（NOT NULL 无默认值）',
        (SELECT COUNT(*) FROM workflow_instance), (SELECT COUNT(*) FROM workflow_task);
END $$;
