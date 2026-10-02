-- ============================================================
-- 支付幂等（审计 A6）
--
-- 问题：payment_request / payment_record **没有任何幂等键**，渠道网关按约定会重复推送
--   回调（支付宝/微信在未收到成功应答前会持续重试），每次到达都会：
--     ① payment_record 插一条新记录；② 把 payment_request 置为已支付。
--   后果是同一笔交易被重复入账，对账时金额虚增。
--
-- 处置（两层）：
--   【记录侧】以「渠道 + 渠道交易号」作为幂等键，落**部分唯一索引**；
--     写入侧（PaymentRecordMapper#insertIgnoreDuplicate）用
--     `INSERT ... ON CONFLICT (tenant_id, channel, channel_trade_no) WHERE deleted = 0 DO NOTHING`，
--     插 0 行即视为「该笔交易已处理」，不再改单、不再写记录。
--   【请求侧】（2026-10-02 口径返工，第二批指令 T3 / V11.587 补）
--     同一业务单据 + 同一渠道的**活跃**支付请求（status 0 待支付 / 1 支付中）唯一，
--     防止重复"发起支付"在网关注册出两笔在途订单。
--
--   为什么选「渠道 + 渠道交易号」而不是我方请求号（biz_no）：
--   渠道交易号（支付宝 trade_no / 微信 transaction_id）是渠道侧对**这笔钱**生成的唯一标识，
--   同一笔交易的重复推送必然携带同一个交易号，天然抗重放；而我方请求号是本地生成的，
--   上游重试若换了业务单号就挡不住。
--
--   为什么用数据库唯一索引而不是「先 select 再 insert」：后者在并发下两个线程会同时
--   查不到记录、同时插入 ⇒ 依然重复入账。唯一索引 + ON CONFLICT 能让第二个并发写入
--   阻塞到第一个事务提交后返回 0 行，是真正能挡并发的做法。
--
--   为什么 ON CONFLICT 要带 `WHERE deleted = 0`：目标是一个**部分**唯一索引，
--   PostgreSQL 要求冲突目标与索引谓词一致（本仓既有写法见 PartyMirrorMapper）。
--
-- ## 历史重复流水：在迁移内合并，而不是"有重复就不上"
--   `duplicate_of` 列记录「该行是重复流水、真身是哪条」；合并规则=同一
--   (tenant_id, channel, channel_trade_no) 组内**保留最先成功（status=2）的那条**，
--   其余标 `deleted = 1` 并指向真身。实测 devdb 当前 0 组重复，本段为幂等空跑，
--   但迁移必须自带这一步，否则将来在别的环境会直接建索引失败。
--
-- ## 线下确认收款（channel_trade_no IS NULL）的重复风险
--   渠道交易号为 NULL 的行**不参与**渠道幂等索引（PG 中 NULL 互不相等，这是刻意的，
--   否则人工确认收款会因缺交易号而互相冲突）。但线下确认同样可能被重复提交，
--   因此额外补一条 `(request_id) WHERE deleted = 0 AND channel_trade_no IS NULL` 的部分唯一索引：
--   同一个支付请求只能落一条线下收款记录。逻辑侧 `confirmOfflinePayment` 还会校验
--   `status = 1`，两者互为兜底。
--
-- 幂等：ADD COLUMN IF NOT EXISTS / CREATE INDEX IF NOT EXISTS 可重复执行；
--       合并 UPDATE 只作用于 `deleted = 0` 且 `duplicate_of IS NULL` 的行，重跑无副作用。
-- ============================================================

-- ① 重复流水标记列
ALTER TABLE payment_record ADD COLUMN IF NOT EXISTS duplicate_of BIGINT;

COMMENT ON COLUMN payment_record.duplicate_of IS
    '重复流水指向的真身（A6 幂等合并）：非空表示本行是同一渠道交易号的重复入账，已逻辑删除';

-- ② 合并历史重复流水（保留最先成功的那条，其余逻辑删除并指向真身）
WITH ranked AS (
    SELECT id,
           FIRST_VALUE(id) OVER (
               PARTITION BY tenant_id, channel, channel_trade_no
               ORDER BY (status = 2) DESC NULLS LAST, create_time ASC NULLS LAST, id ASC
           ) AS keep_id,
           ROW_NUMBER() OVER (
               PARTITION BY tenant_id, channel, channel_trade_no
               ORDER BY (status = 2) DESC NULLS LAST, create_time ASC NULLS LAST, id ASC
           ) AS rn
      FROM payment_record
     WHERE deleted = 0
       AND channel_trade_no IS NOT NULL
)
UPDATE payment_record p
   SET deleted = 1,
       duplicate_of = r.keep_id
  FROM ranked r
 WHERE p.id = r.id
   AND r.rn > 1
   AND p.duplicate_of IS NULL;

-- ③ 记录侧幂等键：同一租户 + 同一渠道下，一笔渠道交易只能有一条支付记录。
--    channel_trade_no 为 NULL 的行不参与唯一性（PG 中 NULL 互不相等），
--    因此人工确认线下收款（confirmOfflinePayment）等无渠道交易号的记录不受影响。
CREATE UNIQUE INDEX IF NOT EXISTS uk_payment_record_channel_trade
    ON payment_record (tenant_id, channel, channel_trade_no)
    WHERE deleted = 0;

COMMENT ON INDEX uk_payment_record_channel_trade IS
    '支付回调幂等键：同一租户+渠道下渠道交易号唯一（A6，配合 ON CONFLICT DO NOTHING）';

-- ④ 线下确认收款的重复风险：同一个支付请求只能有一条无渠道交易号的收款记录
CREATE UNIQUE INDEX IF NOT EXISTS uk_payment_record_offline_request
    ON payment_record (request_id)
    WHERE deleted = 0 AND channel_trade_no IS NULL;

COMMENT ON INDEX uk_payment_record_offline_request IS
    '线下确认收款幂等：同一支付请求只能落一条无渠道交易号的记录（A6，补 channel_trade_no IS NULL 的重复风险）';

-- ⑤ 请求侧幂等键：同一租户 + 业务单据 + 渠道的**活跃**支付请求唯一
--    （只约束 status 0 待支付 / 1 支付中；已取消/已完成/已过期不阻塞重新发起）
CREATE UNIQUE INDEX IF NOT EXISTS uk_payment_request_active_biz
    ON payment_request (tenant_id, biz_type, biz_id, channel)
    WHERE deleted = 0 AND status IN (0, 1);

COMMENT ON INDEX uk_payment_request_active_biz IS
    '支付请求幂等键：同一业务单据+渠道只允许一条活跃（待支付/支付中）请求（A6 请求侧）';

-- ============================================================
-- ⑥ 自检：只断言不变量
-- ============================================================
DO $$
DECLARE
    v_trade_dup INTEGER;
    v_req_dup   INTEGER;
    v_missing   TEXT;
BEGIN
    -- 不变量 1：活跃记录里不存在重复的渠道交易号
    SELECT COUNT(*) INTO v_trade_dup
      FROM (SELECT tenant_id, channel, channel_trade_no
              FROM payment_record
             WHERE deleted = 0 AND channel_trade_no IS NOT NULL
             GROUP BY 1, 2, 3 HAVING COUNT(*) > 1) d;
    IF v_trade_dup > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 组重复的渠道交易号（历史合并未生效）', v_trade_dup;
    END IF;

    -- 不变量 2：不存在同业务单据+渠道的重复活跃请求
    SELECT COUNT(*) INTO v_req_dup
      FROM (SELECT tenant_id, biz_type, biz_id, channel
              FROM payment_request
             WHERE deleted = 0 AND status IN (0, 1)
             GROUP BY 1, 2, 3, 4 HAVING COUNT(*) > 1) d;
    IF v_req_dup > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 组重复的活跃支付请求', v_req_dup;
    END IF;

    -- 不变量 3：三条幂等索引已建立
    SELECT string_agg(x.n, ', ') INTO v_missing
      FROM (VALUES ('uk_payment_record_channel_trade'),
                   ('uk_payment_record_offline_request'),
                   ('uk_payment_request_active_biz')) AS x(n)
     WHERE NOT EXISTS (SELECT 1 FROM pg_class c WHERE c.relname = x.n AND c.relkind = 'i');
    IF v_missing IS NOT NULL THEN
        RAISE EXCEPTION '自检失败：幂等索引未建立 —— %', v_missing;
    END IF;

    RAISE NOTICE 'V11.587.0 自检通过：记录侧/请求侧幂等索引均已建立，历史重复流水已合并';
END $$;
