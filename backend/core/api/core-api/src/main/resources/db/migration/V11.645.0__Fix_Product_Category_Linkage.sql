-- ══════════════════════════════════════════════════════════════════════════════
-- 商品 ↔ 商品分类「脱节」的收口：加节点码列 + 清掉被污染的分类表
--
-- ── 问题（2026-10-16 用户实报）──────────────────────────────────────────
--   「外链同步的商品资料好像和商品分类是脱节的！」——
--   实测：3291 个商品全部有 category_id、也没有悬空外键，但 **3288 个都落在「其他」**，
--   整表只用到 3 个分类（其他 3288 / 冻品 2 / 粮油 1）。
--
-- ── 根因（三条证据链）─────────────────────────────────────────────────
--   ① **读错了字段**：商品行的 `goodsclassname` 源端根本没回填 —— 直连源端取 3291 条，
--      该字段 3288 条是「其他」；而真分类挂在**树节点**上：每行有 `tnode`（自身节点）
--      与 `pnode`（父节点＝分类），`pnode` 共 82 种取值。
--   ② **分类表被写进了商品**：ql361 的商品树**叶子就是商品本身**（isparent=0 / stage=3、
--      code 是商品编码）。原实现按 `bastype=goods` 展开这棵树且不过滤，于是
--      "博多家园…果酱"这种商品名成了分类表里的行（category_code 是商品编码）。
--      同一件事还有个副作用：几千个商品节点被排进队列逐个展开 ⇒ 同步 400s 超时被 kill，
--      于是原作者加了节点上限、又改用 `goodsclassname` 补分类 —— 那个字段恰恰是空的。
--   ③ **键口径对不上**：分类表存的是源端的 `code`（ml0011 这种），而商品侧带的是
--      `pnode`（10002 这种节点码）⇒ 就算有真分类也关联不上。
--   引擎侧已改（只收 isparent=1 的节点、category_code 存 tnode、商品侧记 pnode、
--   回填改为按节点码 join），本迁移补两件它改不了的事：**加列**与**清污染**。
--
-- ── 为什么这批数据直接删（用户 2026-10-16 拍板：「清掉重写」）───────
--   分类表在这套体系里是**同步产物**（由引擎按源端树重建）。现存 156 行的键口径已作废
--   （旧的是 code、新的是 tnode），留着既有商品名噪声、又会和重建出来的行并存。
--   所以按租户整表清掉，由下一次「资料同步」重建；商品上指向旧行的 category_id 一并清空，
--   等重建后按节点码重新关联。
--
--   范围：**只清已同步到数据的租户**（本迁移执行时表里有行的那些），不写死租户号 ——
--   没同步过的租户本来就没有行，不需要动；别的手工建过分类的租户不受影响。
--
-- ── 回滚 ────────────────────────────────────────────────────────────────
--   数据不可回滚（本来就是要重写的脏数据）；结构回滚：
--   ALTER TABLE erp_product DROP COLUMN IF EXISTS category_code;
--
-- ── 自检 ────────────────────────────────────────────────────────────────
--   只报事实（NOTICE），不炸迁移链：清完还有多少分类行、多少商品挂着旧分类。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 商品侧记「分类节点码」：与源端 pnode 同口径，供按码关联 ──────────────
ALTER TABLE erp_product ADD COLUMN IF NOT EXISTS category_code VARCHAR(64);

COMMENT ON COLUMN erp_product.category_code IS
    '商品所属分类的树节点码（源端 pnode，如 1000210001）；与 erp_product_category.category_code 同口径';

-- ── ② 清掉被污染的分类表（按租户整表重写）────────────────────────────────
--   只清「有商品数据的租户」—— 分类表是同步产物，这些租户的行必然是同步写进来的；
--   没有商品数据的租户不动（避免误伤别人手工建的分类）。
DELETE FROM erp_product_category
WHERE tenant_id IN (SELECT DISTINCT tenant_id FROM erp_product WHERE tenant_id IS NOT NULL);

-- ── ③ 商品上指向旧分类的 id 一并清空：重建后按节点码重新关联 ──────────────
--   判据是「指向的分类行已经不在了」——上面删掉的就是它们，避免页面拿着悬空 id 查分类名。
UPDATE erp_product p SET category_id = NULL, category = NULL
WHERE p.category_id IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM erp_product_category cat WHERE cat.id = p.category_id);

-- ── ④ 自检（只报事实）───────────────────────────────────────────────────
DO $$
DECLARE
    left_cat   integer;
    dangling   integer;
BEGIN
    SELECT count(*) INTO left_cat FROM erp_product_category;
    SELECT count(*) INTO dangling
    FROM erp_product p
    WHERE p.category_id IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM erp_product_category c WHERE c.id = p.category_id);

    RAISE NOTICE '商品分类收口：分类表剩余 % 行（应由下次资料同步重建）；商品侧悬空分类引用 % 行',
                 left_cat, dangling;
END $$;
