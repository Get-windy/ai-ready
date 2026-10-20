-- ============================================================
-- 打印审计日志表
--
-- 目的：记录每次单据打印（render/reprint）的模板、份数、打印方式与结果，
--   既用于问题追溯，也用于「打印次数限制」（按成功记录计数）。
--
-- 口径：
--   · result = SUCCESS/FAIL；只有 SUCCESS 计入打印次数；
--   · print_mode = LOCAL（本机打印）/ REMOTE（远程打印客户端）；
--   · document_type 取业务页面编码（与 page_code 同值），便于按业务域聚合。
-- ============================================================

CREATE TABLE IF NOT EXISTS sys_print_audit_log (
    audit_id        BIGSERIAL       PRIMARY KEY,
    tenant_id       BIGINT          NOT NULL,
    user_id         BIGINT,
    page_code       VARCHAR(100)    NOT NULL,
    document_type   VARCHAR(100),
    document_id     BIGINT          NOT NULL,
    document_no     VARCHAR(200),
    template_id     BIGINT,
    template_name   VARCHAR(200),
    scene           VARCHAR(40),
    copies          INTEGER         NOT NULL DEFAULT 1,
    print_mode      VARCHAR(20)     NOT NULL DEFAULT 'LOCAL',
    result          VARCHAR(20)     NOT NULL,
    error_message   VARCHAR(1000),
    created_at      TIMESTAMP       NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_spal_print_mode CHECK (print_mode IN ('LOCAL', 'REMOTE')),
    CONSTRAINT ck_spal_result CHECK (result IN ('SUCCESS', 'FAIL'))
);

CREATE INDEX IF NOT EXISTS idx_spal_tenant_created
    ON sys_print_audit_log (tenant_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_spal_tenant_page_doc
    ON sys_print_audit_log (tenant_id, page_code, document_id);

CREATE INDEX IF NOT EXISTS idx_spal_template
    ON sys_print_audit_log (tenant_id, template_id);

COMMENT ON TABLE sys_print_audit_log IS '打印审计日志——记录单据打印的模板、份数、方式与结果';
COMMENT ON COLUMN sys_print_audit_log.document_type IS '单据类型：取业务页面编码 page_code';
COMMENT ON COLUMN sys_print_audit_log.print_mode IS '打印方式：LOCAL=本机 REMOTE=远程客户端';
COMMENT ON COLUMN sys_print_audit_log.result IS '打印结果：SUCCESS=成功 FAIL=失败';
COMMENT ON COLUMN sys_print_audit_log.error_message IS '失败原因（成功时为空）';
