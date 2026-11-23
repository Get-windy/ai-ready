-- ── 采购入库单历史数据：从同步时留存的 ext_info._detail 回填选择单位 ──────────
--
-- 为什么单独一条：501 的字段映射里**没有** mufullname/mqty/mprice 规则，
-- 所以历史行既没有 small_unit 可换（V11.723.0 覆盖不到），inbound_quantity
-- 也一直停在 0（inqty 在源明细行里根本不存在）。
-- 但同步时这些源字段被原样存进了主表 ext_info._detail（见 _attach_ext_info），
-- 可直接解析，不必重新拉外链。
--
-- 覆盖范围：所有带 ext_info._detail 的采购入库单（含 source_id 为空的历史导入单）。
-- 只回填「入库数量为 0 / 空」且「源行确实是多单位」的行：
--   主字段 = 选择单位（件/箱），small_* = 基础单位（袋/盒），金额不变。
-- 本系统自己录的单（没有 ext_info._detail）不受影响。
-- ────────────────────────────────────────────────────────────────────────────

UPDATE erp_purchase_inbound_item i SET
    inbound_quantity    = COALESCE(NULLIF(d ->> 'mqty', '')::numeric, i.order_quantity),
    product_unit        = COALESCE(NULLIF(d ->> 'mufullname', ''), i.product_unit),
    unit_price          = COALESCE(NULLIF(d ->> 'mprice', '')::numeric, i.unit_price),
    small_unit          = COALESCE(NULLIF(d ->> 'nufullname', ''), i.product_unit),
    small_unit_quantity = COALESCE(NULLIF(d ->> 'qty', '')::numeric, i.order_quantity),
    small_unit_price    = COALESCE(NULLIF(d ->> 'price', '')::numeric, i.unit_price),
    conversion_relation = COALESCE(NULLIF(d ->> 'qtyrate', ''), i.conversion_relation)
FROM erp_purchase_inbound m
CROSS JOIN LATERAL jsonb_array_elements((m.ext_info::jsonb) -> '_detail') AS e(d)
WHERE i.inbound_id = m.id
  AND m.ext_info IS NOT NULL
  AND jsonb_typeof((m.ext_info::jsonb) -> '_detail') = 'array'
  AND (d ->> 'line')::int = i.line_no
  AND d ? 'mqty'
  AND d ? 'mufullname'
  AND COALESCE(NULLIF(d ->> 'mqty', '')::numeric, 0) <> 0
  AND (i.inbound_quantity IS NULL OR i.inbound_quantity = 0);
