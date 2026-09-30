-- 给 sys_oper_log 补索引。
--
-- 背景：V5.0.0 建表时没有建任何索引（只有主键），后续迁移也没补。
-- 该表是纯追加的操作审计表，增长快；管理端「操作日志」按时间倒序翻页，
-- 且常按用户 / 模块筛选，缺索引会随数据量线性劣化 —— 数据量小时看不出来，
-- 上线几个月后才会暴露成「日志页打不开」。
--
-- 幂等：CREATE INDEX IF NOT EXISTS。
-- 注意：大表上建索引会短暂持有写锁，生产执行请放在低峰期
-- （如需在线建索引，可改用 CREATE INDEX CONCURRENTLY，但它不能在 Flyway 事务里执行）。

CREATE INDEX IF NOT EXISTS idx_sys_oper_log_time
    ON sys_oper_log (tenant_id, oper_time DESC);

CREATE INDEX IF NOT EXISTS idx_sys_oper_log_user
    ON sys_oper_log (tenant_id, user_id, oper_time DESC);

CREATE INDEX IF NOT EXISTS idx_sys_oper_log_module
    ON sys_oper_log (tenant_id, module, oper_time DESC);
