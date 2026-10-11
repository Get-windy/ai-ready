-- ============================================================
-- B7-3 法人间内部交易（第一步）：内部往来单位标记
--
-- 设计书：《P0-六项架构改造设计-B7C1C5D1D2E5-20261010.md》〇.5「B7-3 多法人：内部交易/合并抵销」
--         （所有者拍板「开发完整，不挂起」）。
--
-- ## 为什么需要「内部往来单位」
--   法人 A 的组织调货给法人 B 的组织 = **A 视同销售、B 视同采购**：两边各开各票、各记各账
--   （增值税上是不同纳税主体，**必须视同销售、要开票、要计税**，不是同法人调拨那种"只挪库存"）。
--   于是 A 的这笔销售必须有一个**客户**、B 的采购必须有一个**供应商** ——
--   这个"客户/供应商"就是**对方法人**，用一条系统生成的虚拟往来主体承载。
--
-- ## 复用既有机制（不新造概念）
--   `biz_party.roles` 已支持多重身份（如 `CUSTOMER,SUPPLIER`）⇒ 内部单位**一条记录同时是
--   客户与供应商**，不需要两张表、也不需要新角色体系。
--
-- ## 本迁移只加两列（落点明确）
--   · `is_internal`     是否内部往来单位：1 是 / 0 否（普通往来单位）
--   · `internal_org_id` 该内部单位代表哪个法人（`sys_org.id`，仅 is_internal=1 有值）
--
-- ## 唯一性（一个法人至多一条内部单位）
--   逻辑删除语义下用**部分唯一索引**（`WHERE deleted = 0 AND is_internal = 1`），
--   范式见 V11.584.0 / V11.621.0。这样"重复 ensure"由数据库兜底，服务层的幂等查询不是唯一防线。
--
-- ## 租户口径
--   `biz_party` 本就带 `tenant_id`（由租户拦截器自动过滤）⇒ 内部单位绝不跨租户。
--
-- 【回滚】
--   DROP INDEX IF EXISTS uk_biz_party_internal_org;
--   ALTER TABLE biz_party DROP COLUMN IF EXISTS is_internal, DROP COLUMN IF EXISTS internal_org_id;
-- ============================================================

ALTER TABLE biz_party ADD COLUMN IF NOT EXISTS is_internal     INTEGER DEFAULT 0;
ALTER TABLE biz_party ADD COLUMN IF NOT EXISTS internal_org_id BIGINT;

COMMENT ON COLUMN biz_party.is_internal     IS '是否内部往来单位（B7-3 法人间内部交易）：1 是（系统按法人自动生成、不可手工删）/ 0 否';
COMMENT ON COLUMN biz_party.internal_org_id IS '该内部单位代表哪个法人（sys_org.id）；仅 is_internal=1 时有值，一个法人至多一条';

-- 一个法人至多一条内部往来单位（软删掉的记录不占位）
CREATE UNIQUE INDEX IF NOT EXISTS uk_biz_party_internal_org
    ON biz_party (tenant_id, internal_org_id) WHERE deleted = 0 AND is_internal = 1;

-- 自检：两列 + 一个索引都在（只断言不变量）
DO $$
DECLARE
    v_col INTEGER;
    v_idx INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_col FROM information_schema.columns
     WHERE table_name = 'biz_party' AND column_name IN ('is_internal','internal_org_id');
    IF v_col <> 2 THEN
        RAISE EXCEPTION '自检失败：biz_party 只加了 % 列（期望 2）', v_col;
    END IF;

    SELECT COUNT(*) INTO v_idx FROM pg_indexes WHERE indexname = 'uk_biz_party_internal_org';
    IF v_idx <> 1 THEN
        RAISE EXCEPTION '自检失败：uk_biz_party_internal_org 未创建';
    END IF;

    RAISE NOTICE 'V11.626.0 自检通过：biz_party 加 is_internal/internal_org_id + 内部单位唯一索引';
END $$;
