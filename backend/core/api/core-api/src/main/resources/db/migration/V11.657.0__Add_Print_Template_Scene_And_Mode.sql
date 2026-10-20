-- ============================================================
-- 打印模板增加「场景」与「渲染模式」两个维度
--
-- 背景：ql361 的打印类目按 billtype（箱号/物流/条码/套餐条码/批次条码/货位码）
--   区分，本系统此前只有 page_code 一个维度，同一页面无法同时承载
--   「整页单据模板」和「标签模板」。
--
-- 口径：
--   scene         业务场景。DOC = 普通单据整页打印（历史数据的默认值）；
--                 其余为标签场景，取值与前端 API 契约一致。
--   template_mode PAGE  = 整页单据（现有自由布局 / 分区模板）
--                 LABEL = 标签（固定 mm 画布，按份数/行列排版）
--
-- 兼容性：
--   · 两列均带 DEFAULT，历史数据自动落 DOC/PAGE，行为与迁移前完全一致；
--   · 唯一约束从 (tenant_id, page_code, template_name) 放宽为
--     (tenant_id, page_code, scene, template_name)，旧数据仍满足新约束。
-- ============================================================

ALTER TABLE sys_print_template
    ADD COLUMN IF NOT EXISTS scene VARCHAR(40) NOT NULL DEFAULT 'DOC';

ALTER TABLE sys_print_template
    ADD COLUMN IF NOT EXISTS template_mode VARCHAR(20) NOT NULL DEFAULT 'PAGE';

-- 旧唯一约束只按 page_code，会让「同一页面 + 不同场景」的同名模板冲突
ALTER TABLE sys_print_template
    DROP CONSTRAINT IF EXISTS uk_st_tenant_name;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'uk_st_tenant_scene_name'
          AND conrelid = 'sys_print_template'::regclass
    ) THEN
        ALTER TABLE sys_print_template
            ADD CONSTRAINT uk_st_tenant_scene_name
            UNIQUE (tenant_id, page_code, scene, template_name);
    END IF;
END $$;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'ck_st_scene'
          AND conrelid = 'sys_print_template'::regclass
    ) THEN
        ALTER TABLE sys_print_template
            ADD CONSTRAINT ck_st_scene CHECK (scene IN (
                'DOC',
                'BOX',
                'LOGISTICS',
                'BARCODE',
                'COMBO_BARCODE',
                'BATCH_BARCODE',
                'LOCATION_BARCODE'
            ));
    END IF;
END $$;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'ck_st_template_mode'
          AND conrelid = 'sys_print_template'::regclass
    ) THEN
        ALTER TABLE sys_print_template
            ADD CONSTRAINT ck_st_template_mode CHECK (template_mode IN ('PAGE', 'LABEL'));
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_st_tenant_page_scene
    ON sys_print_template (tenant_id, page_code, scene);

COMMENT ON COLUMN sys_print_template.scene IS
    '打印场景：DOC=单据整页；BOX=箱号；LOGISTICS=物流面单；BARCODE=商品条码；COMBO_BARCODE=套餐条码；BATCH_BARCODE=批次条码；LOCATION_BARCODE=货位码';
COMMENT ON COLUMN sys_print_template.template_mode IS
    '渲染模式：PAGE=整页单据；LABEL=标签画布';
