-- ============================================================
-- 打印模板版本快照表
--
-- 目的：模板一旦发布即禁止直接修改，但历史改动此前只涨 version 号、
--   没有内容快照，无法回滚。本表保存每次发布/修改/手动快照的完整模板体，
--   支持按 template_id + version_no 查看与回滚。
--
-- 口径：
--   · version_no 是按模板递增的「快照序号」（不是 sys_print_template.version），
--     唯一 (template_id, version_no) 保证同一模板序号不重复；
--   · template_json 用 TEXT 原样保存模板 JSON 字符串，避免 JSONB 写入时的
--     参数类型推断问题；读取侧自行解析。
-- ============================================================

CREATE TABLE IF NOT EXISTS sys_print_template_version (
    version_id      BIGSERIAL       PRIMARY KEY,
    template_id     BIGINT          NOT NULL,
    tenant_id       BIGINT          NOT NULL,
    version_no      INTEGER         NOT NULL,
    template_json   TEXT            NOT NULL DEFAULT '{}',
    paper_size      VARCHAR(20)     NOT NULL DEFAULT 'A4',
    paper_width     NUMERIC(10,2),
    paper_height    NUMERIC(10,2),
    margin_top      NUMERIC(10,2),
    margin_bottom   NUMERIC(10,2),
    margin_left     NUMERIC(10,2),
    margin_right    NUMERIC(10,2),
    status          VARCHAR(20)     NOT NULL DEFAULT 'DRAFT',
    created_by      BIGINT,
    created_at      TIMESTAMP       NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_stv_template_version UNIQUE (template_id, version_no)
);

CREATE INDEX IF NOT EXISTS idx_stv_tenant_template
    ON sys_print_template_version (tenant_id, template_id);

CREATE INDEX IF NOT EXISTS idx_stv_template_version
    ON sys_print_template_version (template_id, version_no DESC);

COMMENT ON TABLE sys_print_template_version IS '打印模板版本快照——用于发布留痕与回滚';
COMMENT ON COLUMN sys_print_template_version.version_no IS '快照序号：同一模板内从 1 递增';
COMMENT ON COLUMN sys_print_template_version.template_json IS '快照时刻的模板 JSON 原文';
COMMENT ON COLUMN sys_print_template_version.status IS '快照时模板状态：DRAFT/PUBLISHED/DISABLED';
