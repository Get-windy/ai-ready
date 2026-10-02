-- ============================================================
-- 库存调整单号段模板（补齐 V11.597.0 的漏项）
--
-- ## 问题（实测，2026-10-02 端到端验证时暴露）
--
-- V11.597.0 建了库存调整单表，但**没有种子 `KCTZ` 号段**。而
-- `BizNumberGeneratorService.nextNumber` 的"按模板自愈"要求
-- **该 bizType 在任一租户/语言下已有一条模板行**可复制 —— 本仓一条都没有，
-- 于是过账时直接抛：
--   `未配置编号序列: bizType=KCTZ, locale=zh_CN, tenantId=1`
-- 结果：草稿单永远过不了账（调度器每 30s 报一次错）。
-- 教训：**新增单号前缀时，号段模板必须与表结构同一个批次落库** —— 这不是
-- "运行时自愈"能兜住的（自愈的前提是先有模板）。
--
-- ## 处置
--
-- 种一条模板行（tenant_id=1 / zh_CN，与 PDD 等同款）：其它租户由
-- `seedMissingSequence` 按这条模板在各自租户下自愈。
--
-- 幂等：`WHERE NOT EXISTS` + 唯一索引 (tenant_id, biz_type, locale)。
-- 回滚：删除该行（代码侧同时回滚 V11.597.0 的两张表）。
-- ============================================================

-- ① 体检
DO $$
DECLARE
    v_cnt INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_cnt FROM biz_number_sequence WHERE biz_type = 'KCTZ';
    RAISE NOTICE '体检：biz_number_sequence 中 KCTZ 行数=%（0 表示需要补种）', v_cnt;
END $$;

-- ② 补种模板行（prefix 直接用 KCTZ，seq_length=4，与库存类单据一致）
INSERT INTO biz_number_sequence (id, biz_type, seq_date, current_seq, max_seq,
                                 prefix, seq_length, update_time, tenant_id, locale)
SELECT (SELECT COALESCE(MAX(id), 0) + 1 FROM biz_number_sequence),
       'KCTZ', to_char(now(), 'YYYYMMDD'), 0, 999999,
       'KCTZ', 4, NOW(), 1, 'zh_CN'
 WHERE NOT EXISTS (SELECT 1 FROM biz_number_sequence
                    WHERE tenant_id = 1 AND biz_type = 'KCTZ' AND locale = 'zh_CN');

-- ③ 变更留痕
INSERT INTO biz_migration_log (source_table, target_table, source_id, status, error_msg, migrate_time)
SELECT 'biz_number_sequence（KCTZ 号段模板）', '(INSERT 1 row)', 1, 'SUCCESS',
       'V11.597.0 漏种号段：KCTZ 无模板行 ⇒ nextNumber 抛「未配置编号序列」，库存调整单永不过账。'
       '补种 tenant_id=1/zh_CN 模板行，其它租户由 seedMissingSequence 自愈',
       NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM biz_migration_log
     WHERE source_table = 'biz_number_sequence（KCTZ 号段模板）' AND target_table = '(INSERT 1 row)'
);

-- ④ 自检
DO $$
DECLARE
    v_cnt INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_cnt FROM biz_number_sequence
     WHERE tenant_id = 1 AND biz_type = 'KCTZ' AND locale = 'zh_CN';
    IF v_cnt <> 1 THEN
        RAISE EXCEPTION '自检失败：KCTZ 号段模板行应恰好 1 条，实为 %', v_cnt;
    END IF;
    RAISE NOTICE 'V11.598.0 自检通过：KCTZ 号段模板已就位';
END $$;
