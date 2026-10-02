-- ============================================================
-- V11.590.0: 单据行「多单位换算率快照」（审计 A7）
--
-- 问题：
--   单据行只存了 conversion_relation（**字符串列**，设计语义是 '1箱=12袋' 这类文本描述；
--   本库这三张表实际存的是纯数值字符串，见下方「历史数据回填」），没有换算率**数值**快照。
--   商品档案 erp_product_unit.conversion_rate 一旦被改动，凡按「当前档案率」重算的
--   历史单据（金额/数量换算）就会跟着变 ⇒ 账实不符且不可追溯。
--   实测 CommissionAnalyticsServiceImpl 的业绩明细就是「查询期用 erp_product_unit
--   现算换算关系/换算结果、不落库」，属该缺陷的确定实例。
--
-- 本次范围（销售主链 + 采购订单行，先把主链打通）：
--   · erp_sale_order_item.conversion_rate      销售订单行
--   · erp_sale_outbound_item.conversion_rate   销售出库行（由订单行带出/建单时解析）
--   · erp_purchase_order_item.conversion_rate  采购订单行
--   其余带 conversion_relation 的单据行（库存/调拨/盘点/拆分/组装/报损/报溢/成本调整/
--   借出借入/预订单/退货/换货/零售等）本次**不动**，列为待办，逐单据补列后再接同一解析器。
--
-- 语义：
--   · 换算率相对**基本单位**（erp_product_unit.is_base_unit = 1）的倍数，基本单位为 1；
--     与 erp_product_unit.conversion_rate 同口径。
--   · 建单/改单时由后端按「商品 + 计价单位」从 erp_product_unit 取**当时**的值写死；
--     档案率此后只用于新建单据的默认值。
--   · 重算/打印/查询历史单据的数量-金额换算一律读本列；
--     本列为 NULL = 该行无快照（历史行或商品/单位无法解析），读取时**退回旧口径**
--     （解析 conversion_relation 文本），不猜、不按当前档案率回填。
--
-- 历史数据回填（能回填，且不是猜）：
--   本库这三张表的 conversion_relation **存的不是 '1箱=12袋' 文本，而是纯数值字符串**
--   （迁移前实测：198/205、435/489、109/121 行非空，且**无一例外**都能匹配
--   ^[0-9]+(\.[0-9]+)?$，取值区间 1.0 ~ 144.0，无 0/负数）。
--   该值在单据行上落库后从未被重算，是「建单当时」的换算率本身
--   ⇒ 可以直接提升为数值列，属还原既有快照，而非按当前档案率猜测。
--   ⚠️ 只回填能确定解析为纯数值的行；其余（空串/NULL/未来若出现中文文本）保持 NULL，
--      NULL 语义 = 无快照，读取侧退回旧口径。
--
-- ## 快照分界（2026-10-02 口径返工，第二批指令 T3.2 要求写明）
--
--   · **本迁移执行日（2026-10-02）之前**建立的历史单据行：
--     只有那些 `conversion_relation` 本身就是纯数值字符串的行被提升为快照（还原既有事实）；
--     其余（空串 / NULL / 中文复合文本）**保持 NULL**，语义 = 「历史单据无换算快照」。
--     读取侧（`SaleOutboundServiceImpl#calculateConversion` 等）遇到 NULL 会**退回解析
--     `conversion_relation` 文本的旧口径**，不按当前档案率猜。仓库/报表若需要区分展示，
--     以「本列 IS NULL」为判据显式标注"历史无快照"。
--   · **本迁移执行日之后**新建/修改的单据行：
--     由后端在落库时用 `UnitConversionRateResolver.resolveRate` 写死**当时**的档案率
--     （写入点：SaleOrderServiceImpl:2418 / SaleOutboundServiceImpl:1824 /
--     PurchaseOrderServiceImpl:415,459），从此每一行都有真快照。
--   · 分界实现方式是"列上有值/无值"本身，不额外加标记列 —— NULL 就是"无快照"，
--     避免再加一个可能与列值不一致的布尔字段。
--
-- 幂等：ADD COLUMN IF NOT EXISTS / COMMENT 可重复执行；
--       回填 UPDATE 带 conversion_rate IS NULL 条件，重跑不会覆盖已有快照。
-- ============================================================

ALTER TABLE erp_sale_order_item
    ADD COLUMN IF NOT EXISTS conversion_rate NUMERIC(18,6);

ALTER TABLE erp_sale_outbound_item
    ADD COLUMN IF NOT EXISTS conversion_rate NUMERIC(18,6);

ALTER TABLE erp_purchase_order_item
    ADD COLUMN IF NOT EXISTS conversion_rate NUMERIC(18,6);

COMMENT ON COLUMN erp_sale_order_item.conversion_rate IS
    '多单位换算率快照（相对基本单位=1 的倍数；建单/改单时取 erp_product_unit.conversion_rate 当时值写死；NULL=无快照，读取退回解析 conversion_relation 的旧口径）';

COMMENT ON COLUMN erp_sale_outbound_item.conversion_rate IS
    '多单位换算率快照（相对基本单位=1 的倍数；由销售订单行带出或建单时解析 erp_product_unit；NULL=无快照，读取退回旧口径）';

COMMENT ON COLUMN erp_purchase_order_item.conversion_rate IS
    '多单位换算率快照（相对基本单位=1 的倍数；建单/改单时取 erp_product_unit.conversion_rate 当时值写死；NULL=无快照，读取退回旧口径）';

-- ── 历史回填：把单据行自身已存的纯数值 conversion_relation 提升为快照 ──
-- btrim + 锚定正则：只有「整串就是一个十进制数」才回填，任何中文/复合文本一律留 NULL。
UPDATE erp_sale_order_item
   SET conversion_rate = btrim(conversion_relation)::numeric
 WHERE conversion_rate IS NULL
   AND conversion_relation IS NOT NULL
   AND btrim(conversion_relation) ~ '^[0-9]+([.][0-9]+)?$';

UPDATE erp_sale_outbound_item
   SET conversion_rate = btrim(conversion_relation)::numeric
 WHERE conversion_rate IS NULL
   AND conversion_relation IS NOT NULL
   AND btrim(conversion_relation) ~ '^[0-9]+([.][0-9]+)?$';

UPDATE erp_purchase_order_item
   SET conversion_rate = btrim(conversion_relation)::numeric
 WHERE conversion_rate IS NULL
   AND conversion_relation IS NOT NULL
   AND btrim(conversion_relation) ~ '^[0-9]+([.][0-9]+)?$';
