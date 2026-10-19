-- ============================================================
-- V11.653.0: 采购域单据明细补齐 ql361 行级字段
--
-- 对标来源：tool-results/ql361/column-maps.json
--   · 采购订单   504_BuyOrderDraft_gridElement
--   · 采购入库单 501_BuyOrderBill_gridElement
--   · 采购退货单 502_BuyReturnBill_gridElement
--
-- 口径（先审计后新增）：
--   · 已存在、仅名称口径不同的字段一律复用，不在本迁移重复建列：
--       taxRate/taxAmount、batchNo、serialNos（序列号走序列号主数据，明细仅瞬态）、
--       可用库存/可用库存换算/账面库存、自定义字段 1~10（订单、退货）、
--       优惠折扣/惠后单价/惠后金额（订单、退货）等。
--   · 商品自定义字段 1~5（ql361 uf1~uf5）、口味（deal1name）、实物库存（real_qty）
--     按「主数据联表展示」处理，不落明细快照列：
--       口味 ← erp_product.taste；实物库存 ← erp_stock.quantity；
--       商品自定义字段 1~5 目前商品主数据无对应列，待产品定义，本次不建列。
--   · 仅新增 ql361 明确按行存储、且本系统三张明细表确实没有的列。
--
-- 所有新列可空、带 COMMENT；PostgreSQL，ADD COLUMN IF NOT EXISTS。
-- ============================================================

-- ────────────────────────────────────────────────────────────
-- 1) 采购订单明细 erp_purchase_order_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS piece_quantity        DECIMAL(18,4);
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS float_unit            VARCHAR(50);
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS float_quantity        DECIMAL(18,4);
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS discount_percent      DECIMAL(10,2);
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS discount_unit_price   DECIMAL(18,2);
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS discount_line_amount  DECIMAL(18,2);
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS restaurant            BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS canteen               BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS out_restaurant        BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS vip_self              BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS large_group           BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS vip_level1            BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS vip_level2            BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_order_item ADD COLUMN IF NOT EXISTS special_customer      BOOLEAN DEFAULT FALSE;

COMMENT ON COLUMN erp_purchase_order_item.piece_quantity       IS '件散数量(ql361 fconvert)';
COMMENT ON COLUMN erp_purchase_order_item.float_unit           IS '浮动单位(ql361 floatufullname，行快照)';
COMMENT ON COLUMN erp_purchase_order_item.float_quantity       IS '浮动数量(ql361 floatqty，行快照)';
COMMENT ON COLUMN erp_purchase_order_item.discount_percent     IS '折扣%(ql361 discount)';
COMMENT ON COLUMN erp_purchase_order_item.discount_unit_price  IS '折后单价(ql361 mdiscountprice1)';
COMMENT ON COLUMN erp_purchase_order_item.discount_line_amount IS '折后金额(ql361 discountmoney1)';
COMMENT ON COLUMN erp_purchase_order_item.restaurant           IS '价格等级：餐饮店(ql361 presaleprice1)';
COMMENT ON COLUMN erp_purchase_order_item.canteen              IS '价格等级：食堂团餐(ql361 presaleprice2)';
COMMENT ON COLUMN erp_purchase_order_item.out_restaurant       IS '价格等级：外围餐饮店(ql361 presaleprice3)';
COMMENT ON COLUMN erp_purchase_order_item.vip_self             IS '价格等级：自助vip(ql361 presaleprice4)';
COMMENT ON COLUMN erp_purchase_order_item.large_group          IS '价格等级：大团餐(ql361 presaleprice5)';
COMMENT ON COLUMN erp_purchase_order_item.vip_level1           IS '价格等级：重点|vip01(ql361 presaleprice6)';
COMMENT ON COLUMN erp_purchase_order_item.vip_level2           IS '价格等级：连锁|vip(ql361 presaleprice7)';
COMMENT ON COLUMN erp_purchase_order_item.special_customer     IS '价格等级：特价客户(ql361 presaleprice8)';

-- ────────────────────────────────────────────────────────────
-- 2) 采购入库明细 erp_purchase_inbound_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS image                   VARCHAR(500);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS barcode                 VARCHAR(100);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS model                   VARCHAR(100);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS origin                  VARCHAR(100);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS brand                   VARCHAR(100);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS batch_code              VARCHAR(100);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS shelf_life              VARCHAR(50);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS conversion_relation     VARCHAR(100);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS piece_quantity          DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS big_pack                DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS mid_pack                DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS small_pack              DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS latest_purchase_date    DATE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS retail_price            DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS wholesale_price         DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS small_unit              VARCHAR(50);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS small_unit_price        DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS small_unit_quantity     DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS cost_amount             DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS unit_price_with_tax     DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS float_unit              VARCHAR(50);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS float_quantity          DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS discount_percent        DECIMAL(10,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS discount_unit_price     DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS discount_line_amount    DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS discount_rate           DECIMAL(10,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS discounted_unit_price   DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS discounted_amount       DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS volume                  DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS weight                  DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS gift                    BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS restaurant              BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS canteen                 BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS out_restaurant          BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS vip_self                BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS large_group             BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS vip_level1              BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS vip_level2              BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS special_customer        BOOLEAN DEFAULT FALSE;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_1          DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_2          DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_3          DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_4          VARCHAR(500);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_5          VARCHAR(500);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_6          DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_7          DECIMAL(18,4);
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_8          BIGINT;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_9          BIGINT;
ALTER TABLE erp_purchase_inbound_item ADD COLUMN IF NOT EXISTS custom_field_10         BIGINT;

COMMENT ON COLUMN erp_purchase_inbound_item.image                 IS '图片快照(ql361 imgurl)';
COMMENT ON COLUMN erp_purchase_inbound_item.barcode               IS '条码(ql361 barcode)';
COMMENT ON COLUMN erp_purchase_inbound_item.model                 IS '型号(ql361 deal2name/pattern)';
COMMENT ON COLUMN erp_purchase_inbound_item.origin                IS '产地(ql361 origin)';
COMMENT ON COLUMN erp_purchase_inbound_item.brand                 IS '品牌(ql361 brandfullname)';
COMMENT ON COLUMN erp_purchase_inbound_item.batch_code            IS '批次条码(ql361 batchbarcode)';
COMMENT ON COLUMN erp_purchase_inbound_item.shelf_life            IS '保质期(ql361 shelflife)';
COMMENT ON COLUMN erp_purchase_inbound_item.conversion_relation   IS '换算关系(ql361 fqtyrate)';
COMMENT ON COLUMN erp_purchase_inbound_item.piece_quantity        IS '件散数量(ql361 fconvert)';
COMMENT ON COLUMN erp_purchase_inbound_item.big_pack              IS '大包装(ql361 package3)';
COMMENT ON COLUMN erp_purchase_inbound_item.mid_pack              IS '中包装(ql361 package2)';
COMMENT ON COLUMN erp_purchase_inbound_item.small_pack            IS '小包装(ql361 package1)';
COMMENT ON COLUMN erp_purchase_inbound_item.latest_purchase_date  IS '最近采购日期(ql361 rectracktime)';
COMMENT ON COLUMN erp_purchase_inbound_item.retail_price          IS '零售价(ql361 retailprice)';
COMMENT ON COLUMN erp_purchase_inbound_item.wholesale_price       IS '批发价(ql361 usaleprice)';
COMMENT ON COLUMN erp_purchase_inbound_item.small_unit            IS '小单位(ql361 bufullname)';
COMMENT ON COLUMN erp_purchase_inbound_item.small_unit_price      IS '小单位单价(ql361 price)';
COMMENT ON COLUMN erp_purchase_inbound_item.small_unit_quantity   IS '小单位数量(ql361 qty)';
COMMENT ON COLUMN erp_purchase_inbound_item.cost_amount           IS '成本金额(ql361 costmoney)';
COMMENT ON COLUMN erp_purchase_inbound_item.unit_price_with_tax   IS '税后单价(ql361 mtaxedprice)';
COMMENT ON COLUMN erp_purchase_inbound_item.float_unit            IS '浮动单位(ql361 floatufullname，行快照)';
COMMENT ON COLUMN erp_purchase_inbound_item.float_quantity        IS '浮动数量(ql361 floatqty，行快照)';
COMMENT ON COLUMN erp_purchase_inbound_item.discount_percent      IS '折扣%(ql361 discount)';
COMMENT ON COLUMN erp_purchase_inbound_item.discount_unit_price   IS '折后单价(ql361 mdiscountprice1)';
COMMENT ON COLUMN erp_purchase_inbound_item.discount_line_amount  IS '折后金额(ql361 discountmoney1)';
COMMENT ON COLUMN erp_purchase_inbound_item.discount_rate         IS '优惠折扣%(ql361 discountcut)';
COMMENT ON COLUMN erp_purchase_inbound_item.discounted_unit_price IS '惠后单价(ql361 mdiscountprice)';
COMMENT ON COLUMN erp_purchase_inbound_item.discounted_amount     IS '优惠后金额(ql361 discountmoney)';
COMMENT ON COLUMN erp_purchase_inbound_item.volume                IS '体积m³(ql361 mvolume)';
COMMENT ON COLUMN erp_purchase_inbound_item.weight                IS '重量kg(ql361 mweight)';
COMMENT ON COLUMN erp_purchase_inbound_item.gift                  IS '赠品(ql361 isgift)';
COMMENT ON COLUMN erp_purchase_inbound_item.restaurant            IS '价格等级：餐饮店(ql361 presaleprice1)';
COMMENT ON COLUMN erp_purchase_inbound_item.canteen               IS '价格等级：食堂团餐(ql361 presaleprice2)';
COMMENT ON COLUMN erp_purchase_inbound_item.out_restaurant        IS '价格等级：外围餐饮店(ql361 presaleprice3)';
COMMENT ON COLUMN erp_purchase_inbound_item.vip_self              IS '价格等级：自助vip(ql361 presaleprice4)';
COMMENT ON COLUMN erp_purchase_inbound_item.large_group           IS '价格等级：大团餐(ql361 presaleprice5)';
COMMENT ON COLUMN erp_purchase_inbound_item.vip_level1            IS '价格等级：重点|vip01(ql361 presaleprice6)';
COMMENT ON COLUMN erp_purchase_inbound_item.vip_level2            IS '价格等级：连锁|vip(ql361 presaleprice7)';
COMMENT ON COLUMN erp_purchase_inbound_item.special_customer      IS '价格等级：特价客户(ql361 presaleprice8)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_1        IS '单据自定义1(数字, ql361 buf1)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_2        IS '单据自定义2(数字, ql361 buf2)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_3        IS '单据自定义3(数字, ql361 buf3)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_4        IS '单据自定义4(文本, ql361 buf4)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_5        IS '单据自定义5(文本, ql361 buf5)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_6        IS '单据自定义6(数字, ql361 buf6)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_7        IS '单据自定义7(数字, ql361 buf7)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_8        IS '单据自定义8(往来单位ID, ql361 bufdfullname)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_9        IS '单据自定义9(职员ID, ql361 bufcfullname)';
COMMENT ON COLUMN erp_purchase_inbound_item.custom_field_10       IS '单据自定义10(部门ID, ql361 bufbfullname)';

-- ────────────────────────────────────────────────────────────
-- 3) 采购退货明细 erp_purchase_return_item
-- ────────────────────────────────────────────────────────────
ALTER TABLE erp_purchase_return_item ADD COLUMN IF NOT EXISTS float_unit              VARCHAR(50);
ALTER TABLE erp_purchase_return_item ADD COLUMN IF NOT EXISTS float_quantity          DECIMAL(18,4);
ALTER TABLE erp_purchase_return_item ADD COLUMN IF NOT EXISTS discount_percent        DECIMAL(10,4);
ALTER TABLE erp_purchase_return_item ADD COLUMN IF NOT EXISTS discount_unit_price     DECIMAL(18,4);
ALTER TABLE erp_purchase_return_item ADD COLUMN IF NOT EXISTS discount_line_amount    DECIMAL(18,4);
ALTER TABLE erp_purchase_return_item ADD COLUMN IF NOT EXISTS unit_price_with_tax     DECIMAL(18,4);

COMMENT ON COLUMN erp_purchase_return_item.float_unit            IS '浮动单位(ql361 floatufullname，行快照)';
COMMENT ON COLUMN erp_purchase_return_item.float_quantity        IS '浮动数量(ql361 floatqty，行快照)';
COMMENT ON COLUMN erp_purchase_return_item.discount_percent      IS '折扣%(ql361 discount)';
COMMENT ON COLUMN erp_purchase_return_item.discount_unit_price   IS '折后单价(ql361 mdiscountprice1)';
COMMENT ON COLUMN erp_purchase_return_item.discount_line_amount  IS '折后金额(ql361 discountmoney1)';
COMMENT ON COLUMN erp_purchase_return_item.unit_price_with_tax   IS '税后单价(ql361 mtaxedprice)';
