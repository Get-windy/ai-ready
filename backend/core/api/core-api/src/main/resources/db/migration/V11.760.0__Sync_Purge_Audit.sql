-- ══════════════════════════════════════════════════════════════════════════════
-- 回滚清空（purge）审计留痕（sync_purge_audit）
--
-- 【背景】`POST /api/sync/purge` 会**不可逆地删除**同步导入的业务数据（开发/回滚期
--   高频使用）。此前它只写一行 WARNING 日志：日志会滚动、会被清、也不在数据库里，
--   而"谁在什么时候清了哪个租户的哪些表、多少行"恰恰是合规审计第一个会问的问题。
--   出事之后复盘时，没有这张表就只能说"某天有人点过"。
--
-- 【写入时机】（见 backend/sync-engine/api_server.py 的 purge_business_data）
--   ① **删除前**先插一行 `dry_run=false` 的"意图/开始"行（row_counts 是计数结果，
--      表示"即将删除多少行"）。这一行写成后才允许执行 DELETE。
--   ② 删除完成后 **UPDATE 同一行**，把 row_counts 换成实际删除行数、
--      request_summary 补上结果（deleted / imagesDeleted / skipped / partial）。
--
-- 【为什么"更新同一行"而不是"成功后再插一条结果行"】
--   合规优先：审计必须能回答"有没有发生过一次**没有结果的删除**"。
--   若拆成两行（意图行 + 结果行），进程在删除中途崩溃时只剩一条孤零零的意图行，
--   读的人还要自己判断它到底删没删；更新同一行时，`request_summary.finished`
--   缺失本身就明确表示"这次清空没有走完，去查实际数据"。而且一次操作 = 一条记录，
--   查审计时不会因为两行去重而漏看。
--
-- 【硬约束】审计写入失败 ⇒ **中止删除**并返回 500（宁可清不了库，也不能清了没痕迹）。
--   老库若没跑这条迁移，purge 会因表不存在而直接拒绝执行 —— 这是刻意选择。
--
-- 【幂等】CREATE TABLE / INDEX 均带 IF NOT EXISTS。
-- ══════════════════════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS sync_purge_audit (
    id              BIGSERIAL PRIMARY KEY,
    -- 清空作用的租户（purge 按租户隔离，必填；多租户时 request_summary.tenantIds 有完整列表）
    tenant_id       BIGINT,
    -- 操作人（来自请求体 actor；不来自登录会话 —— 引擎是后端调用的，可信性由调用方保证）
    actor           VARCHAR(128),
    -- 清空范围：biz（单据表）/ all（单据表 + 基础资料表 + 台账 + 图片记录）
    scope           VARCHAR(32),
    -- 涉及的表清单（逗号分隔；表名全部来自引擎常量白名单，不接受调用方指定）
    tables          TEXT,
    -- 行数：{表名: 行数}。删除前 = 计数结果（即将删除），删除后 = 实际删除行数
    row_counts      JSONB,
    -- 该行是否为 dry-run 记录（当前实现 dry-run 不落审计；保留列以便将来把预览也留痕）
    dry_run         BOOLEAN     DEFAULT FALSE,
    -- 请求/结果摘要：billTypes、tenantIds、imagesDeleted、skipped、partial、finished …
    request_summary JSONB,
    create_time     TIMESTAMP   DEFAULT now()
);

-- 审计查询的主路径：按租户倒序看"最近被清过几次、谁清的"
CREATE INDEX IF NOT EXISTS idx_sync_purge_audit_tenant_time
    ON sync_purge_audit (tenant_id, create_time DESC);

COMMENT ON TABLE  sync_purge_audit                 IS '回滚清空（purge）审计：谁、何时、清了哪个租户的哪些表、多少行';
COMMENT ON COLUMN sync_purge_audit.actor           IS '操作人标识（请求体 actor 传入）';
COMMENT ON COLUMN sync_purge_audit.scope           IS '清空范围：biz / all';
COMMENT ON COLUMN sync_purge_audit.tables          IS '本次涉及的表清单（逗号分隔，来自引擎白名单）';
COMMENT ON COLUMN sync_purge_audit.row_counts      IS '删除前为计数结果，删除后为实际删除行数（{表名: 行数}）';
COMMENT ON COLUMN sync_purge_audit.dry_run         IS '是否 dry-run（当前 dry-run 不落审计，列为将来预留）';
COMMENT ON COLUMN sync_purge_audit.request_summary IS '请求与结果摘要；缺 finished 键表示本次清空未走完';
