-- ══════════════════════════════════════════════════════════════════════════════
-- 一级菜单默认顺序归一 + 补种「系统 → 系统管理 → 菜单管理」
--
-- ★ 初始化规范（2026-12-04 用户裁定，长期有效）★
--   首页一级菜单的**初始化顺序**固定为：
--     工作台、销售、采购、仓储、配送、财务、CRM、营销、交易、分析、
--     人力资源、资料、设置、系统
--   ⇒ 以后新增一级菜单、调整种子数据或补初始化脚本，都必须落在这个顺序里；
--     排序值沿用 10/100/200/…/1400 的百位段（见下方 ①），不要再从 1300 起追加。
--   ⇒ 本文件是该顺序的唯一权威落点，文件末尾 ③ 有硬自检，顺序漂移会直接阻断迁移。
--
--   现状（devdb 实测）：
--     工作台10 / 销售100 / 采购200 / 仓储300 / 配送500 / 财务600 / CRM700 /
--     营销800 / 分析1000 / 资料1100 / 交易1300 / 人力资源1400 / 设置1500 / 系统1600
--   差异：交易应排在营销之后（900），人力资源应在资料之前（1100），资料顺延 1200。
--
--   另外：6130701「菜单管理」在**任何 Flyway 迁移里都没有创建语句**，只在开发库里
--   被手工插入过；且该行 tenant_id=1、client_type='tenant-admin'、menu_level=0，
--   与同组（61307 系统管理，system-admin / menu_level=1）不一致。
--   ⇒ 全新库部署后「系统」下根本没有「菜单管理」入口。本迁移一并修复。
--
-- 说明：
--   · 本系统的菜单域是 sys_menu（tenant_id=0 的全局资源），排序只认 sort 列。
--   · 只动一级菜单的 sort 与 6130701 一行，不删不改其它菜单。
--   · 幂等：UPDATE 按 id；INSERT 用 ON CONFLICT (id) DO UPDATE，可重复执行。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 一级菜单排序归一（工作台 → … → 系统）──────────────────────────────────
UPDATE sys_menu AS m
SET sort = v.sort, update_time = now()
FROM (VALUES
    (50010::BIGINT,  10),   -- 工作台
    (60001::BIGINT, 100),   -- 销售
    (60002::BIGINT, 200),   -- 采购
    (60003::BIGINT, 300),   -- 仓储
    (60005::BIGINT, 500),   -- 配送
    (60006::BIGINT, 600),   -- 财务
    (60007::BIGINT, 700),   -- CRM
    (60008::BIGINT, 800),   -- 营销
    (60015::BIGINT, 900),   -- 交易（原 1300，移到营销之后）
    (60010::BIGINT,1000),   -- 分析
    (60014::BIGINT,1100),   -- 人力资源（原 1400，移到资料之前）
    (60011::BIGINT,1200),   -- 资料（原 1100，顺延）
    (60012::BIGINT,1300),   -- 设置（原 1500，顺延）
    (60013::BIGINT,1400)    -- 系统（原 1600，顺延到末尾）
) AS v(id, sort)
WHERE m.id = v.id
  AND m.deleted = 0
  AND m.parent_id = 0;

-- ── ② 补种「菜单管理」（6130701）────────────────────────────────────────────
-- 口径对齐同组 6130702/6130703/6130704：
--   tenant_id=0 / client_type='system-admin' / menu_level=1 / status=1 / visible=1。
-- 已存在的手工行（tenant_id=1 / tenant-admin / menu_level=0）就地纠正，不换 id，
-- 避免影响 sys_role_menu 里可能存在的引用。
INSERT INTO sys_menu (id, tenant_id, parent_id, deleted, create_time, update_time,
                      menu_name, menu_code, menu_type, path, component, route_name, redirect,
                      icon, sort, is_external, is_cache, visible, status, client_type,
                      remark, biz_flow_tag, display_group, display_mode, menu_level, module_code)
VALUES
    (6130701, 0, 61307, 0, now(), now(),
     '菜单管理', 'system:menu', 1, 'system/menu/index', 'views/system/menu/index.vue', 'SystemMenu', '',
     'MenuOutlined', 100, 0, 1, 1, 1, 'system-admin',
     '', '', 0, 0, 1, 'system')
ON CONFLICT (id) DO UPDATE
SET tenant_id    = EXCLUDED.tenant_id,
    parent_id    = EXCLUDED.parent_id,
    deleted      = EXCLUDED.deleted,
    menu_name    = EXCLUDED.menu_name,
    menu_code    = EXCLUDED.menu_code,
    menu_type    = EXCLUDED.menu_type,
    path         = EXCLUDED.path,
    component    = EXCLUDED.component,
    route_name   = EXCLUDED.route_name,
    icon         = EXCLUDED.icon,
    sort         = EXCLUDED.sort,
    is_external  = EXCLUDED.is_external,
    is_cache     = EXCLUDED.is_cache,
    visible      = EXCLUDED.visible,
    status       = EXCLUDED.status,
    client_type  = EXCLUDED.client_type,
    display_group= EXCLUDED.display_group,
    display_mode = EXCLUDED.display_mode,
    menu_level   = EXCLUDED.menu_level,
    module_code  = EXCLUDED.module_code,
    update_time  = now();

-- ── ③ 自检：规范内的一级菜单必须按约定相对顺序排列 ──────────────────────────
-- 只校验这 14 个规范菜单的相对次序，不要求「全库只有这 14 个」——
-- 平台侧通过菜单管理新增的顶级菜单（如将来某模块自带入口）可以存在，
-- 但不能插进规范菜单之间改变它们的先后。
DO $$
DECLARE
    actual text;
    bad    int;
BEGIN
    WITH canonical(id, expected_pos) AS (VALUES
        (50010::BIGINT,  1), (60001::BIGINT,  2), (60002::BIGINT,  3),
        (60003::BIGINT,  4), (60005::BIGINT,  5), (60006::BIGINT,  6),
        (60007::BIGINT,  7), (60008::BIGINT,  8), (60015::BIGINT,  9),
        (60010::BIGINT, 10), (60014::BIGINT, 11), (60011::BIGINT, 12),
        (60012::BIGINT, 13), (60013::BIGINT, 14)
    ), ranked AS (
        SELECT m.id,
               row_number() OVER (ORDER BY m.sort, m.id) AS actual_pos
          FROM sys_menu m
          JOIN canonical c ON c.id = m.id
         WHERE m.deleted = 0 AND m.parent_id = 0
    )
    SELECT count(*) FILTER (WHERE r.actual_pos <> c.expected_pos)
      INTO bad
      FROM ranked r JOIN canonical c ON c.id = r.id;

    -- 先确认 14 个规范菜单都在（缺任意一个都视为初始化数据不全）
    IF (SELECT count(*) FROM sys_menu
         WHERE deleted = 0 AND parent_id = 0
           AND id IN (50010,60001,60002,60003,60005,60006,60007,
                      60008,60015,60010,60014,60011,60012,60013)) <> 14 THEN
        RAISE EXCEPTION '一级菜单初始化数据不全：14 个规范菜单中有缺失';
    END IF;

    IF bad > 0 THEN
        SELECT string_agg(menu_name, '、' ORDER BY sort, id)
          INTO actual
          FROM sys_menu
         WHERE deleted = 0
           AND parent_id = 0
           AND id IN (50010,60001,60002,60003,60005,60006,60007,
                      60008,60015,60010,60014,60011,60012,60013);
        RAISE EXCEPTION '一级菜单初始顺序不符（期望 工作台、销售、采购、仓储、配送、财务、CRM、营销、交易、分析、人力资源、资料、设置、系统；实际 %）', actual;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM sys_menu
         WHERE id = 6130701 AND deleted = 0
           AND parent_id = 61307
           AND client_type = 'system-admin'
           AND menu_level = 1
           AND status = 1 AND visible = 1
    ) THEN
        RAISE EXCEPTION '「系统 → 系统管理 → 菜单管理」(6130701) 种子异常';
    END IF;
END $$;
