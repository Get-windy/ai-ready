-- ============================================================
-- 商品编码「同租户唯一」约束补齐（审计 E1）
--
-- ## 背景：为什么这条约束必须补
--
-- `ProductServiceImpl` 原先在编码重复时**静默追加 -2 / -3 … 后缀**再落库：
-- 交互式建档（createProduct）与导入建档（importFromCsv / importFromExcel）都走同一条逻辑。
-- 后果有两层：
--   ① 编码唯一性在**数据库层从未被约束过** —— 只要有一条旁路没有走那段 Java 查重
--      （实测：Excel 导入 createImportedProduct 就直接写 product_code，完全没有查重），
--      重复编码照样落库；
--   ② 并发下 Java 侧「先 count 再 insert」天然有竞态窗口，两个请求可同时通过查重。
--
-- ## 2026-10-02 口径返工（第二批整改指令 T3 / V11.584）
--
-- 初版只在 Java 侧保留了两套语义：交互式建档拒绝、导入建档自动加后缀。本版按
-- 「不留第三态」口径把**导入路径的自动加后缀也删掉**（见 ProductServiceImpl：
-- `resolveImportProductCode` 已删除，两条导入路径统一调用 `assertProductCodeAvailable`，
-- 冲突即拒绝该行并计入 errors 回传）。
-- 数据库这条**部分唯一索引**是最后一道兜底 —— 让"编码唯一"成为库层事实，
-- 而不是靠某一段 Java 代码自觉；也是并发下的唯一可靠保证。
--
-- ⚠️ 历史脏编码（本迁移**不自动改写**）：
--   自动后缀行为已在库中留下既成事实，实测（2026-10-02，devdb）
--   **29 条**编码形如 `基码-N` 且同租户内基码真实存在（全部落在租户 2104228493089542145，
--   源同一次批量建档的 `11137078204722-2 … -29` 与 `6972111542332-1`）。
--   清单与判据见 `tools/audit-product-code-suffix.py`（可重复执行）与
--   `docs/整改-历史脏编码清单-20261002.md`。是否改回需**人工裁决**（编码可能被外部系统引用），
--   本迁移只建约束、不猜测业务意图。
--
-- ## 口径：部分唯一索引（WHERE deleted = 0）
--
-- 逻辑删除语义下不能用无条件唯一索引：软删掉的档案仍会占住编码，
-- 用户删掉一个商品后就再也建不回同一个编码。因此只约束 `deleted = 0` 的活跃行
-- （与 `erp_stock` 的 `uk_erp_stock_tenant_product_warehouse` 同类处理一致）。
--
-- ## 幂等
--
-- 体检是只读；`CREATE UNIQUE INDEX IF NOT EXISTS` 与 `DO $$` 自检重复执行均无副作用。
-- ============================================================

-- ① 数据体检：重复即显式失败并列出冲突，绝不"有重复就不建索引"
DO $$
DECLARE
    v_dup TEXT;
BEGIN
    SELECT string_agg(tenant_id || ':' || product_code || ' x' || cnt, ', ' ORDER BY tenant_id, product_code)
      INTO v_dup
      FROM (SELECT tenant_id, product_code, COUNT(*) AS cnt
              FROM erp_product
             WHERE deleted = 0
             GROUP BY tenant_id, product_code
            HAVING COUNT(*) > 1) d;

    IF v_dup IS NOT NULL THEN
        RAISE EXCEPTION '商品编码存在同租户重复，无法建立唯一索引。请先合并/改码这些行：%', v_dup;
    END IF;
END $$;

-- ② 约束：同租户 + 未删除 的商品编码唯一
CREATE UNIQUE INDEX IF NOT EXISTS uk_erp_product_tenant_code
    ON erp_product (tenant_id, product_code)
    WHERE deleted = 0;

COMMENT ON INDEX uk_erp_product_tenant_code IS
    '商品编码同租户唯一（仅约束未删除行）；审计 E1：替代原「重名静默加 -2 后缀」的隐式行为';

-- ③ 自检：只断言不变量，不断言行数快照
DO $$
DECLARE
    v_dup     INTEGER;
    v_index   INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_dup
      FROM (SELECT tenant_id, product_code FROM erp_product
             WHERE deleted = 0 GROUP BY tenant_id, product_code HAVING COUNT(*) > 1) d;
    IF v_dup > 0 THEN
        RAISE EXCEPTION '自检失败：仍有 % 组重复的商品编码', v_dup;
    END IF;

    SELECT COUNT(*) INTO v_index
      FROM pg_indexes
     WHERE tablename = 'erp_product' AND indexname = 'uk_erp_product_tenant_code';
    IF v_index <> 1 THEN
        RAISE EXCEPTION '自检失败：唯一索引 uk_erp_product_tenant_code 未建立';
    END IF;

    RAISE NOTICE 'V11.584.0 自检通过：商品编码同租户唯一索引已建立，无重复编码';
END $$;
