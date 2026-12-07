-- 外链同步执行端（全局单行）：production = 生产服务器引擎；onprem = 本地/办公网节点。
--
-- 为什么单独一张表而不是塞进 sync_data_source：
--   执行端是**部署级**选择（整套系统同时只应该有一个引擎在写），不属于某个租户的配置；
--   放在配置表里会被租户隔离/多配置语义带偏。
CREATE TABLE IF NOT EXISTS sync_engine_mode (
    id          SMALLINT PRIMARY KEY,
    mode        VARCHAR(16) NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by  BIGINT,
    CONSTRAINT ck_sync_engine_mode_mode CHECK (mode IN ('production', 'onprem')),
    CONSTRAINT ck_sync_engine_mode_singleton CHECK (id = 1)
);

COMMENT ON TABLE sync_engine_mode IS '外链同步执行端（全局单行）：production=生产引擎，onprem=本地节点';
COMMENT ON COLUMN sync_engine_mode.mode IS 'production / onprem';

INSERT INTO sync_engine_mode (id, mode)
VALUES (1, 'production')
ON CONFLICT (id) DO NOTHING;
