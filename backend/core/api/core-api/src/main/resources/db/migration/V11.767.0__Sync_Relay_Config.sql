-- ══════════════════════════════════════════════════════════════════════════════
-- 外链同步：本地中转（本地代理）开关
--
-- 【背景】
--   外链平台按出口 IP 限流 / 白名单。开发与集成阶段引擎跑在容器里，容器出网 IP
--   与「已在平台备案的那个 IP」不一致，于是同步被拒或频繁 502。
--   解法：在**本地**机器起一个 Docker 中转（7890），让引擎的出网流量走它；
--   本表只负责记录「这个开关现在是开还是关」以及「是谁在哪个客户端 IP 上开的」。
--
-- 【为什么是一张单行表】
--   中转代理是**整个引擎实例共用**的一个出口，不按租户/配置区分：
--     · 引擎每 5 秒读一次本表（id 恒为 1），读到 enabled 就切换出网方式；
--     · 不放进 sync_data_source（配置表是多行、按租户的），否则引擎要回答
--       「两个租户一个开一个关时走哪条出口」—— 物理上做不到。
--   因此用 CHECK (id = 1) 把「只能有一行」写进约束，防止误插第二行造成语义歧义。
--
-- 【为什么 proxy_url 有默认值且 NOT NULL】
--   引擎侧代码里本来就硬编码了 http://172.17.0.1:7890（Docker 默认桥网关上宿主机的
--   地址）。这里给同一个默认值：即使运维从未在本页面点过保存，引擎照旧能工作；
--   将来换端口/换宿主只需 UPDATE 这一列，不必改引擎代码。
--
-- 【为什么记 client_ip】
--   中转在**用户自己的机器**上，服务端探测 7890 通不通只能说明「服务端视角可达」。
--   出问题时第一个要回答的是「当时是哪台机器开的开关」，故留下一列。
--
-- 【默认关闭】
--   建表即 INSERT 单行且 enabled=false：本功能是集成期的临时通道，
--   不能因为部署了新版本就让所有环境默默改走代理。集成阶段再按需置 true。
--
-- 【幂等】CREATE TABLE IF NOT EXISTS + ON CONFLICT DO NOTHING，重复执行无副作用。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS sync_relay_config (
    -- 单行表：id 恒为 1（约束在下面，主键即约束的一部分）
    id         SMALLINT    PRIMARY KEY,
    -- 是否走本地中转：false = 引擎直连外链平台
    enabled    BOOLEAN     NOT NULL DEFAULT false,
    -- 本地中转地址（host:port 用于 TCP 探测；协议头用于引擎侧组 URL）
    proxy_url  TEXT        NOT NULL DEFAULT 'http://172.17.0.1:7890',
    -- 触发开启的客户端 IP（X-Forwarded-For 首个非空值，否则 RemoteAddr）
    client_ip  TEXT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- 操作人（sys_user.id）；只做审计展示，不做外键（用户可被删除）
    updated_by BIGINT,
    -- 单行约束：第二行插不进来，避免「两行 enabled 冲突时听谁」的歧义
    CONSTRAINT ck_sync_relay_singleton CHECK (id = 1)
);

-- 种入唯一的一行（默认关闭）；重复执行不会覆盖运维已经调过的值
INSERT INTO sync_relay_config (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

COMMENT ON TABLE  sync_relay_config            IS '外链同步本地中转开关（单行表，id 恒为 1，引擎每 5 秒轮询）';
COMMENT ON COLUMN sync_relay_config.enabled    IS '是否走本地中转：false=引擎直连，true=经本地代理出网';
COMMENT ON COLUMN sync_relay_config.proxy_url  IS '本地中转地址，默认 http://172.17.0.1:7890（Docker 桥网关上宿主机）';
COMMENT ON COLUMN sync_relay_config.client_ip  IS '触发开启的客户端 IP（用于排查「是哪台机器开的」）';
COMMENT ON COLUMN sync_relay_config.updated_by IS '最近一次修改人（sys_user.id）';
