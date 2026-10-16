-- ══════════════════════════════════════════════════════════════════════════════
-- erp_product.status 口径归一：'ENABLED' → '1'
--
-- ── 问题（2026-10-16 用户实报）──────────────────────────────────────────
--   「商品同步以后我看不到商品，但在商品价格页面我却能看到商品！」
--
--   根因：`erp_product.status` 上并存两套口径 ——
--     · **列默认值是 `'ENABLED'`**（V5.0.0 建表时定的）；
--     · 而读侧按 **`'1'`** 过滤（`ProductServiceImpl` 把前端的 ENABLED 翻成 '1'
--       再拼 `p.status = '1'`，其注释明确写着「erp_product.status 存的是 '1'/'0'」）。
--   外链同步写商品时**不写 status**（`sync-engine/core/master_sync.py`），于是整批落到
--   列默认值 `'ENABLED'` ⇒ 商品列表默认「只查已启用」把它全部滤掉 ⇒ **一行都看不到**；
--   而商品价格页的 SQL 没有 status 谓词，所以照常显示 —— 同一个库、两种结果。
--
-- ── 为什么往 '1' 归一而不是往 'ENABLED' ──────────────────────────────────
--   模块自己已经把 '1'/'0' 定为存储口径（`ProductServiceImpl#productStatusOf` 就是做
--   这件事的，注释还点名「不能把 ENABLED 这种前端口径写进库里」）。ENABLED/DISABLED
--   是**展示/接口口径**，不该出现在列里。所以这里把存量数据与列默认一起拨到 '1'。
--
-- ── 范围 ─────────────────────────────────────────────────────────────────
--   · 全表（不限租户）：同步是各租户各自跑的，脏值可能在任何租户下；
--   · 只动这两个确切的旧值，不碰已经是 '1'/'0' 的行（幂等，可重复执行）。
--
-- ── 回滚 ─────────────────────────────────────────────────────────────────
--   ALTER TABLE erp_product ALTER COLUMN status SET DEFAULT 'ENABLED';
--   （数据方向的回滚不建议：回不去"哪些行原本是 ENABLED、哪些是 1"。）
--
-- ── 自检 ─────────────────────────────────────────────────────────────────
--   断言不变量：归一之后表里不再有 'ENABLED'/'DISABLED' 这类前端口径值，且列默认是 '1'。
--   失败只 RAISE NOTICE（不炸整条迁移链）。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 存量归一 ────────────────────────────────────────────────────────────
UPDATE erp_product SET status = '1' WHERE status = 'ENABLED';
UPDATE erp_product SET status = '0' WHERE status = 'DISABLED';

-- ── ② 列默认跟着改：否则**任何**漏写 status 的写入方（同步/导入/新脚本）都会再造一遍脏值 ──
ALTER TABLE erp_product ALTER COLUMN status SET DEFAULT '1';

-- ── ③ 自检（不变量，不是快照）────────────────────────────────────────────
DO $$
DECLARE
    bad       integer;
    dflt      text;
BEGIN
    SELECT count(*) INTO bad
    FROM erp_product
    WHERE status IS NOT NULL AND status NOT IN ('1', '0');

    IF bad > 0 THEN
        RAISE NOTICE 'erp_product.status 仍有 % 行不是 1/0 口径（非本次归一范围，需人工看）', bad;
    END IF;

    SELECT column_default INTO dflt
    FROM information_schema.columns
    WHERE table_name = 'erp_product' AND column_name = 'status';

    IF dflt IS NULL OR dflt NOT LIKE '%''1''%' THEN
        RAISE NOTICE 'erp_product.status 的列默认未拨到 1：当前 %', dflt;
    END IF;

    RAISE NOTICE 'erp_product.status 口径归一完成（ENABLED→1，列默认→1）';
END $$;
