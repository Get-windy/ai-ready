-- ============================================================
-- V11.588.0: wms_receipt_detail 补齐 unit_cost 列（审计 A2 / D-5 收尾）
--
-- 背景：
--   WMS 收货确认经 InventoryService.increase 过账到 wms_inventory 并镜像 erp_stock，
--   increase 已支持随数量带成本做移动加权（审计 A2）。但收货明细此前没有任何价格列，
--   ReceiptServiceImpl.confirmReceipt 只能传 null，导致「采购成本进库存」只在实际走
--   ERP 采购入库单时成立；凡由 WMS 收货任务入库的，成本永远进不去（残留缺口）。
--
-- 口径：
--   取值优先级：明细 unit_cost（下推时从采购订单带出的快照）> 采购订单行单价
--   （erp_purchase_order_item.unit_price，确认收货时按 order_id + product_id 兜底解析）；
--   两者都取不到则保持 NULL —— 库存侧数量照增、单价保持不动，绝不按 0 参与加权。
--
-- 内控：
--   本列不允许从界面手工录入，只由采购订单价带入（收货明细保存/扫码写回均忽略客户端传入值）。
--   如需"授权角色手工覆盖"，须先有对应权限码；当前 wms:receipt:* 权限集内无合适码，
--   故先实现保守版本，不新造权限码（避免引入新的授权缺口）。
-- ============================================================

ALTER TABLE wms_receipt_detail ADD COLUMN IF NOT EXISTS unit_cost DECIMAL(18,4);

COMMENT ON COLUMN wms_receipt_detail.unit_cost IS '入库核定成本单价（采购订单价带入，收货确认时随库存事件传给 wms_inventory/erp_stock；NULL=无可靠成本，保持原单价）';
