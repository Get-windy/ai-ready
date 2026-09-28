-- ══════════════════════════════════════════════════════════════════════════════
-- 复合角色（角色继承）的表约束补齐
--
-- 背景：`sys_role_inheritance` 是「复合角色」的载体（对标 Odoo `res.groups.implied_ids`、
-- SAP Composite Role）：`child_role_id` 继承 `parent_role_id` 的权限。
-- 服务层早已具备环检测（`RoleInheritanceServiceImpl#wouldCreateCycle`），
-- 但**表上一条约束都没有**（此前只有主键）——
-- 于是：① 同一对 (parent, child) 可以被插多次（重复行会让权限展开重复计算、
-- 也让"这个角色由哪些角色组成"的界面出现重复项）；② 自引用只能靠应用层拦，
-- 任何绕开 Service 的写路径（脚本、历史 SQL）都能插出 `parent = child`。
--
-- 这里把两条最基本的完整性下沉到库：唯一 + 不自引用。
-- **环（A→B→C→A）无法用单行约束表达**，仍由服务层的 `wouldCreateCycle` 负责，
-- 二者是互补关系，不是替代。
--
-- 幂等：约束不存在才加（PG 的 ADD CONSTRAINT 不支持 IF NOT EXISTS，用 DO 块探测）。
-- 前置事实：本表当前 0 行，加约束不会失败。
-- ══════════════════════════════════════════════════════════════════════════════

DO $$
BEGIN
    -- ① 同一对角色只能有一条继承关系
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid = 'sys_role_inheritance'::regclass
           AND conname = 'uk_role_inheritance_parent_child'
    ) THEN
        ALTER TABLE sys_role_inheritance
            ADD CONSTRAINT uk_role_inheritance_parent_child
            UNIQUE (parent_role_id, child_role_id);
    END IF;

    -- ② 不得继承自身
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid = 'sys_role_inheritance'::regclass
           AND conname = 'ck_role_inheritance_not_self'
    ) THEN
        ALTER TABLE sys_role_inheritance
            ADD CONSTRAINT ck_role_inheritance_not_self
            CHECK (parent_role_id <> child_role_id);
    END IF;
END $$;

-- 自检：两条约束都必须在
DO $$
DECLARE n INTEGER;
BEGIN
    SELECT count(*) INTO n FROM pg_constraint
     WHERE conrelid = 'sys_role_inheritance'::regclass
       AND conname IN ('uk_role_inheritance_parent_child', 'ck_role_inheritance_not_self');
    IF n <> 2 THEN
        RAISE EXCEPTION '角色继承约束未就位：期望 2 条，实到 %', n;
    END IF;
    RAISE NOTICE '角色继承约束已就位（唯一 + 不自引用；环仍由服务层检测）';
END $$;
