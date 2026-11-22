-- 租户作为交易对手：往来单位关联平台租户 + 双边同意的跨租户共享
-- 设计：docs/reports/身份与主体模型设计-20261121.md §3.6 / §3.7
--
-- 【原则】
--   1. 每个租户只在自己的账本里建对方实体（biz_party），不直接互读内部数据；
--   2. 跨租户共享（订单/对账/库存/价格）必须双方同意，任一方撤销立即失效；
--   3. 库存/价格共享还必须有商品范围（tenant_link_product），不做全店共享。
-- =============================================================

ALTER TABLE biz_party ADD COLUMN IF NOT EXISTS linked_tenant_id BIGINT;
COMMENT ON COLUMN biz_party.linked_tenant_id IS '关联的平台租户（交易对手是平台上的另一家租户时）';
CREATE INDEX IF NOT EXISTS idx_biz_party_linked_tenant
    ON biz_party (linked_tenant_id)
    WHERE linked_tenant_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS tenant_link (
    id                 BIGINT       NOT NULL,
    low_tenant_id      BIGINT       NOT NULL,
    high_tenant_id     BIGINT       NOT NULL,
    initiator_tenant_id BIGINT      NOT NULL,
    status             VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    share_orders       BOOLEAN      NOT NULL DEFAULT FALSE,
    share_reconciliation BOOLEAN    NOT NULL DEFAULT FALSE,
    share_inventory    BOOLEAN      NOT NULL DEFAULT FALSE,
    share_prices       BOOLEAN      NOT NULL DEFAULT FALSE,
    initiator_agreed   BOOLEAN      NOT NULL DEFAULT TRUE,
    partner_agreed     BOOLEAN      NOT NULL DEFAULT FALSE,
    proposed_by        BIGINT,
    agreed_by          BIGINT,
    agreed_at          TIMESTAMP,
    remark             VARCHAR(500),
    deleted            INTEGER      NOT NULL DEFAULT 0,
    create_time        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_tenant_link PRIMARY KEY (id)
);

COMMENT ON TABLE tenant_link IS '租户间共享协议：双方都同意才 ACTIVE；任一方撤销立即失效';
COMMENT ON COLUMN tenant_link.low_tenant_id IS '两个租户 ID 排序后存放，一对租户只有一行';
COMMENT ON COLUMN tenant_link.status IS 'PENDING / ACTIVE / REJECTED / REVOKED';
COMMENT ON COLUMN tenant_link.initiator_agreed IS '发起方同意标记';
COMMENT ON COLUMN tenant_link.partner_agreed IS '对方同意标记；两个都为 true 才可能 ACTIVE';

CREATE UNIQUE INDEX IF NOT EXISTS uk_tenant_link_pair
    ON tenant_link (low_tenant_id, high_tenant_id)
    WHERE deleted = 0;

CREATE TABLE IF NOT EXISTS tenant_link_product (
    id             BIGINT    NOT NULL,
    tenant_link_id BIGINT    NOT NULL,
    owner_tenant_id BIGINT   NOT NULL,
    product_id     BIGINT    NOT NULL,
    deleted        INTEGER   NOT NULL DEFAULT 0,
    create_time    TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_tenant_link_product PRIMARY KEY (id)
);

COMMENT ON TABLE tenant_link_product IS '库存/价格共享的商品范围：只有拥有方显式加入的商品可被对方读取';

CREATE UNIQUE INDEX IF NOT EXISTS uk_tenant_link_product
    ON tenant_link_product (tenant_link_id, product_id)
    WHERE deleted = 0;

-- =============================================================
-- 权限码（id 段实测空闲：91590~91591）
-- 前缀归 master-data 模块，避免落到平台级 system 模块导致租户 403。
-- =============================================================

INSERT INTO sys_permission (id, tenant_id, parent_id, deleted, create_time, update_time,
                            permission_name, permission_code, permission_type, api_path, method, sort, visible, status)
VALUES
 (91590, 1, 0, 0, now(), now(), '跨租户协议管理', 'party:link:manage', 3, NULL, NULL, 1060, 1, 0),
 (91591, 1, 0, 0, now(), now(), '跨租户数据查看', 'party:link:view',   3, NULL, NULL, 1061, 1, 0)
ON CONFLICT (id) DO NOTHING;

UPDATE sys_permission SET module_code = 'master-data'
WHERE permission_code IN ('party:link:manage', 'party:link:view')
  AND (module_code IS NULL OR module_code = '');

WITH base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM sys_role_permission
),
pairs AS (
    SELECT r.id AS role_id,
           r.tenant_id AS tenant_id,
           p.id AS permission_id,
           row_number() OVER (ORDER BY r.id, p.id) AS rn
    FROM sys_role r
    JOIN sys_permission p
      ON (
          (p.permission_code = 'party:link:manage'
           AND r.role_code IN ('SUPER_ADMIN', 'TENANT_ADMIN', 'TENANT_MANAGER', 'SYSTEM_ADMIN'))
          OR
          (p.permission_code = 'party:link:view'
           AND r.role_code IN ('SUPER_ADMIN', 'TENANT_ADMIN', 'TENANT_MANAGER', 'SYSTEM_ADMIN',
                               'SALES_REP', 'ORDER_TAKER'))
      )
     AND p.deleted = 0
     AND p.status = 0
    WHERE r.deleted = 0
      AND NOT EXISTS (
          SELECT 1 FROM sys_role_permission rp
          WHERE rp.role_id = r.id AND rp.permission_id = p.id
      )
)
INSERT INTO sys_role_permission (id, role_id, permission_id, tenant_id, create_time)
SELECT base.max_id + pairs.rn, pairs.role_id, pairs.permission_id, pairs.tenant_id, now()
FROM pairs CROSS JOIN base;
