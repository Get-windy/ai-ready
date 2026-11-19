-- 打印机组：把多台「客户端 + 打印机」作为一个逻辑目标。
-- 链路步骤绑定分组后，一次提交会展开为组内每台打印机各一个任务（门店/仓库多机同时出单）。

CREATE TABLE IF NOT EXISTS sys_print_printer_group (
    group_id     BIGSERIAL PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL,
    group_name   VARCHAR(100) NOT NULL,
    store_id     BIGINT,
    store_name   VARCHAR(100),
    status       VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    remark       VARCHAR(500),
    created_by   BIGINT,
    updated_by   BIGINT,
    created_at   TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at   TIMESTAMP,
    deleted      INTEGER      NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_print_printer_group_tenant
    ON sys_print_printer_group (tenant_id, deleted);

CREATE TABLE IF NOT EXISTS sys_print_printer_group_item (
    item_id      BIGSERIAL PRIMARY KEY,
    group_id     BIGINT      NOT NULL,
    client_id    BIGINT      NOT NULL,
    printer_name VARCHAR(200),
    sort_order   INTEGER     NOT NULL DEFAULT 0,
    created_at   TIMESTAMP   NOT NULL DEFAULT now(),
    deleted      INTEGER     NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_print_printer_group_item_group
    ON sys_print_printer_group_item (group_id, deleted);

COMMENT ON TABLE sys_print_printer_group IS '打印机组（多台打印机的逻辑目标）';
COMMENT ON TABLE sys_print_printer_group_item IS '打印机组内的客户端打印机';

-- 链路步骤可绑定打印机组；绑定后 client_id 只是兜底目标
ALTER TABLE sys_print_chain_item ADD COLUMN IF NOT EXISTS group_id BIGINT NULL;
COMMENT ON COLUMN sys_print_chain_item.group_id IS '打印机组 ID；非空时该步骤展开为组内每台打印机各一个任务';
