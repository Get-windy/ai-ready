-- 出库单发号切到号段表（2026-10-02）
--
-- 背景：SaleOutboundServiceImpl#generateOutboundNo 原为「查当天最大号 +1」，并发/多实例下
-- 会让两个单据拿到同一个号。2026-10-02 起改走 BizNumberGeneratorService 的 XSCK 号段
-- （selectForUpdate 行锁 + 按日重置），配合 V11.604.0 的部分唯一索引做兜底。
--
-- 为什么还要本迁移：号段表里 XSCK 模板虽然早已存在（tenant_id=1 / zh_CN / seq_length=4），
-- 但它从未被消费过，current_seq 停在 0。直接启用会从 0001 重新开始，撞上库里已经存在的
-- XSCK202610020001…0007。这里把「当天已有出库单」的租户的 XSCK 号段对齐到已用的最大序号。
--
-- 幂等：重复执行结果相同（GREATEST 取大者）；没有当天单号的租户不会被插入/改动。
-- 回滚：本迁移只改 biz_number_sequence 的一行/数行，回滚即把 current_seq 与 seq_date 改回原值
-- （原值可从迁移前的备份里取；代码侧同时回滚 generateOutboundNo 与 V11.604.0）。

INSERT INTO biz_number_sequence (biz_type, locale, seq_date, current_seq, max_seq, prefix, seq_length, tenant_id)
SELECT 'XSCK',
       'zh_CN',
       TO_CHAR(CURRENT_DATE, 'YYYYMMDD'),
       MAX(SUBSTRING(o.outbound_no FROM 'XSCK[0-9]{8}([0-9]{4})$')::INTEGER),
       999999,
       'XSCK',
       4,
       o.tenant_id
FROM erp_sale_outbound o
WHERE o.deleted = 0
  AND o.outbound_no ~ ('^XSCK' || TO_CHAR(CURRENT_DATE, 'YYYYMMDD') || '[0-9]{4}$')
GROUP BY o.tenant_id
ON CONFLICT (tenant_id, biz_type, locale)
    DO UPDATE SET seq_date    = EXCLUDED.seq_date,
                  current_seq = GREATEST(biz_number_sequence.current_seq, EXCLUDED.current_seq);
