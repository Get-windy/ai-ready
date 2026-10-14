-- ============================================================
-- 外链同步：订正 source_password 的口径注释（原先写着「加密存储」但实际是明文）
--
-- ## 为什么
--   V1.3.0 建表时 source_password 行尾写的是 `-- 加密存储`，但那是**SQL 行内注释**，
--   不是 COMMENT ON，库里该列压根没有注释；而全链路（Java / 引擎）也确实没有任何加解密，
--   明文原样落库。这行字误导了所有读建表脚本的人，以为凭据已经受保护。
--
--   现已补上 AES-256-GCM 的字段级加密（Java 写侧 cn.aiedge.integration.crypto.SyncCredCipher，
--   引擎读侧 core/crypto.py），本迁移把真实口径写进库，别再让注释和实现不一致。
--
-- ## 真实口径（写清楚，尤其是"没配密钥时就是明文"）
--   * SYNC_CRED_KEY 已配置：密文，形如 `enc:v1:` + base64(iv(12) || 密文 || tag(16))。
--   * SYNC_CRED_KEY 未配置：**明文** —— 这是刻意的 opt-in，不是遗漏。
--     加密方（Java 写库）与解密方（Python 引擎登录源系统）必须同时持有同一把密钥，
--     只在一侧配置会让引擎把密文当口令去登录、整个同步全挂，因此"没配就明文"。
--   * 存量行（无 `enc:v1:` 前缀）一律按明文原样使用，本迁移**不改任何数据**、无需回填。
--
-- ## 为什么不改 V1.3.0
--   V1.3.0 早已应用过，Flyway 按 checksum 校验，改动它会让所有已迁移的库起不来
--   （本仓有明确教训）。所以新开一支只做 COMMENT。
--
-- ## 幂等 / 回滚
--   COMMENT ON COLUMN 天然幂等，DO 块只断言不写数据 ⇒ 可重复执行。
--   回滚：COMMENT ON COLUMN sync_data_source.source_password IS NULL;
--         （列与数据都不受影响，仅去掉注释）
--
-- ## 自检（断言不变量，不锁条数 —— 见 flyway-selfcheck-no-snapshot-assert）
--   ① 列存在；② 注释确实落上（本迁移的目的就是它，没落上等于白跑）；
--   ③ 凡带 enc:v1: 前缀的值必须是结构合法的密文信封（写侧只会产出这种形状）。
--   **不断言条数、也不断言非空**：配置条数与"有没有填口令"都是活数据 ——
--   dev 库实测就有 source_password 为 NULL 的行（凭据曾被迁移刻意清空过，见 V11.608.0），
--   把它当脏数据拦下来会直接让 Flyway 拒绝启动。只断言写侧的不变量。
-- ============================================================

COMMENT ON COLUMN sync_data_source.source_password IS
    '外部系统登录口令。已加密时为密文：enc:v1:+base64(iv(12)||密文||tag(16))，'
    'AES-256-GCM，密钥取自环境变量 SYNC_CRED_KEY（base64 的 32 字节）。'
    '**SYNC_CRED_KEY 未配置时不加密、本列即明文**（刻意的 opt-in：Java 写侧与 Python 引擎读侧'
    '必须共用同一把密钥，只配一侧会让同步整体失败）。无 enc:v1: 前缀的存量值按明文原样使用。';

DO $$
DECLARE
    v_comment TEXT;
    v_bad     INTEGER;
BEGIN
    -- ① 列必须在（用 information_schema 而不是 select * 探测）
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
         WHERE table_name = 'sync_data_source' AND column_name = 'source_password'
    ) THEN
        RAISE EXCEPTION '自检失败：sync_data_source.source_password 列不存在';
    END IF;

    -- ② 注释必须真的落在该列上，且带新口径的标记（V1.3.0 的行内注释不是库注释，原先为 NULL）
    SELECT d.description INTO v_comment
      FROM pg_description d
     WHERE d.objoid = 'sync_data_source'::regclass
       AND d.objsubid = (SELECT a.attnum FROM pg_attribute a
                          WHERE a.attrelid = 'sync_data_source'::regclass
                            AND a.attname = 'source_password');
    IF v_comment IS NULL OR v_comment NOT LIKE '%enc:v1:%' THEN
        RAISE EXCEPTION '自检失败：source_password 的口径注释未落库（当前=%）', COALESCE(v_comment, '<null>');
    END IF;

    -- ③ 不变量：带 enc:v1: 前缀的值必须是结构合法的密文信封（写侧只会产出这种形状；
    --    出现别的说明有人手改过库或写侧写坏了）。
    --    不带前缀的（含 NULL / 空串 / 存量明文）一律合法，不在这里判 —— 那是活数据。
    --    最短密文 = 7(前缀) + base64(12 IV + 16 tag) = 47 字符（明文可为空串）。
    SELECT COUNT(*) INTO v_bad
      FROM sync_data_source
     WHERE source_password LIKE 'enc:v1:%'
       AND (source_password !~ '^enc:v1:[A-Za-z0-9+/]+={0,2}$'
            OR length(source_password) < 47);
    IF v_bad > 0 THEN
        RAISE EXCEPTION '自检失败：source_password 有 % 行带 enc:v1: 前缀但不是合法密文信封', v_bad;
    END IF;

    RAISE NOTICE 'V11.632.0 自检通过：source_password 口径注释已订正（缺 SYNC_CRED_KEY 时本列即明文）';
END $$;
