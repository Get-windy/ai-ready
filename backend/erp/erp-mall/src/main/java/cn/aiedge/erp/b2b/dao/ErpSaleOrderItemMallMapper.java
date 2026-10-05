package cn.aiedge.erp.b2b.dao;

import cn.aiedge.erp.b2b.dto.MallOrderItemPageDTO;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * erp_sale_order_item 表 Mapper
 *
 * <p>除基础 CRUD 外，提供商城管理端「按明细」分页（明细 JOIN 单头），
 * 与 SalePreOrderItemMapper#selectDetailPage 的成熟写法保持一致。</p>
 */
@Mapper
public interface ErpSaleOrderItemMallMapper extends BaseMapper<ErpSaleOrderItemMall> {

    /**
     * 商城订单「按明细」分页：erp_sale_order_item JOIN erp_sale_order
     *
     * <p>tenant_id 由 MyBatis-Plus TenantLineInnerInterceptor 自动注入（对 JOIN 的每张表分别注入），
     * 因此本 SQL 不再手工拼接租户条件。</p>
     *
     * <p>说明：仅按单头 {@code o.deleted = 0} 过滤（明细表在部分历史环境中无 deleted 列，
     * 故不对明细做逻辑删除过滤，与 SalePreOrderItemMapper 的既有写法一致）。</p>
     *
     * <p>查询条件与 {@code MallAdminServiceImpl#pageOrders} 同口径，全部可选（null/空串即不过滤）；
     * 明细行透出 {@code departmentName}（来源列 {@code erp_sale_order.dept_name}）。</p>
     *
     * @param page          分页对象
     * @param keyword       综合关键词（单据编号 / 客户 / 收货人 / 商品名称 / 商品货号）
     * @param orderStatus   订单状态集合（已由调用方把商城状态串/数字 status 归一为 erp_sale_order.status 整数）；
     *                      调用方传空集合时以 {@code -1} 占位表示「有筛选但无命中」
     * @param orderNo       单据编号（模糊）
     * @param startDate     单据日期(起)，含
     * @param endDate       单据日期(止)，调用方已按「含当日」补足为次日 00:00:00，故此处用 {@code <}
     * @param consignee     收货人（模糊）
     * @param paymentMethod 支付方式（等值）
     * @param orderSource   订单来源（等值 2/3）
     * @param productName   商品名称/货号（明细行模糊）
     * @param promoterName  推广人（单头 promoter_name 模糊）
     * @param handlerName   经手人（单头 salesman_name 模糊）
     * @param paymentStatus 支付状态（单头 payment_status 等值）
     * @param warehouseName 仓库（单头 warehouse_name 模糊）
     * @param deliveryMethod 配送方式（单头 delivery_method 模糊）
     * @param sellerRemark  卖家备注（单头 remark 模糊）
     * @param pickupAddress 提货地址（单头 pickup_address 模糊）
     * @param customerRemark 客户备注（单头 customer_remark 模糊）
     * @param departmentName 部门（单头 dept_name 模糊）
     * @param extNum1      表头数字自定义1（单头 ext_num1 等值，已由调用方转 BigDecimal）
     * @param extNum2      表头数字自定义2（单头 ext_num2 等值，已由调用方转 BigDecimal）
     * @param extText3     表头文本自定义3（单头 ext_text3 等值）
     * @param extText4     表头文本自定义4（单头 ext_text4 等值）
     * @param extText5     表头文本自定义5（单头 ext_text5 等值）
     * @param auditStart   审核时间范围起（业务日期列 audit_time，含）
     * @param auditEnd     审核时间范围止（业务日期列 audit_time，调用方已补足为次日 00:00，用 {@code <}）
     * @param itemRemark   明细备注（明细行 remark 模糊）
     * @param activityProduct 活动商品（已由调用方 {@code parseYesNo} 归一：1=是，其余/null=不过滤）；
     *                     口径 = 该明细所属订单命中过促销活动（EXISTS 侧表 erp_sale_order_promo_detail）
     */
    @Select("""
            <script>
            SELECT
                item.id                AS itemId,
                item.order_id          AS orderId,
                item.line_no           AS lineNo,
                item.product_id        AS productId,
                item.product_code      AS productCode,
                item.product_name      AS productName,
                item.barcode           AS barcode,
                item.small_unit_barcode AS smallUnitBarcode,
                item.specification     AS specification,
                item.model             AS modelNo,
                item.origin            AS originPlace,
                item.brand             AS brand,
                item.unit              AS unit,
                item.batch_code        AS batchBarcode,
                item.production_date   AS productionDate,
                item.expiry_date       AS expiryDate,
                item.quantity          AS saleQuantity,
                item.big_pack          AS bigPack,
                item.mid_pack          AS midPack,
                item.small_pack        AS smallPack,
                item.shipped_quantity  AS shippedItemQty,
                item.small_unit_quantity AS smallUnitQuantity,
                (COALESCE(item.quantity, 0) - COALESCE(item.shipped_quantity, 0)) AS unshippedItemQty,
                item.unit_price        AS unitPrice,
                item.small_unit_price  AS smallUnitPrice,
                item.amount            AS amount,
                item.remark            AS itemRemark,
                o.order_no             AS orderNo,
                o.order_date           AS orderDate,
                o.status               AS status,
                o.order_source         AS orderSource,
                o.customer_id          AS customerId,
                o.customer_name        AS customerName,
                o.total_amount         AS totalAmount,
                o.received_amount      AS receivedAmount,
                o.payment_method       AS paymentMethod,
                o.payment_status       AS paymentStatus,
                o.delivery_status      AS deliveryStatus,
                o.consignee            AS consignee,
                o.consignee_phone      AS consigneePhone,
                COALESCE(o.consignee_address, o.shipping_address) AS consigneeAddress,
                o.remark               AS sellerRemark,
                o.order_remark         AS orderRemark,
                o.buyer_remark         AS buyerRemark,
                o.pickup_address       AS pickupAddress,
                o.creator_name         AS creatorName,
                o.ext_info             AS extInfo,
                o.create_time          AS createTime,
                o.update_time          AS updateTime,
                -- 金标准「按明细」列所需单头字段（ErpSaleOrderMall 已映射的既有列）
                o.shipping_fee         AS freight,
                o.freight_payer        AS freightPayer,
                o.delivery_method      AS deliveryMethod,
                o.logistics_company    AS logisticsCompany,
                o.waybill_no           AS trackingNo,
                o.cod_amount           AS codAmount,
                o.expected_ship_time   AS expectedShipTime,
                o.total_quantity       AS productQuantity,
                o.warehouse_name       AS warehouseName,
                -- 部门名称（V9.49.0 建于 erp_sale_order.dept_name，Tab2「部门」列）
                o.dept_name            AS departmentName,
                o.salesman_name        AS handlerName,
                o.promoter_name        AS promoterName,
                o.print_count          AS printCount,
                o.bookkeeping_status   AS bookkeepingStatus,
                o.settled_amount       AS settledAmount,
                o.coupon_used          AS couponUsed,
                o.audit_time           AS auditTime,
                o.other_fee            AS otherFee,
                o.ext_num1             AS extNum1,
                o.ext_num2             AS extNum2,
                o.ext_text3            AS extText3,
                o.ext_text4            AS extText4,
                o.ext_text5            AS extText5
            FROM erp_sale_order_item item
            INNER JOIN erp_sale_order o ON item.order_id = o.id AND o.deleted = 0
            WHERE o.order_source IN (2, 3)
            <if test="keyword != null and keyword != ''">
                AND (
                    o.order_no LIKE CONCAT('%', #{keyword}, '%')
                    OR o.customer_name LIKE CONCAT('%', #{keyword}, '%')
                    OR o.consignee LIKE CONCAT('%', #{keyword}, '%')
                    OR item.product_name LIKE CONCAT('%', #{keyword}, '%')
                    OR item.product_code LIKE CONCAT('%', #{keyword}, '%')
                )
            </if>
            <if test="orderStatus != null and orderStatus.size() > 0">
                AND o.status IN
                <foreach collection="orderStatus" item="st" open="(" separator="," close=")">
                    #{st}
                </foreach>
            </if>
            <if test="orderNo != null and orderNo != ''">
                AND o.order_no LIKE CONCAT('%', #{orderNo}, '%')
            </if>
            <if test="startDate != null">
                AND o.order_date &gt;= #{startDate}
            </if>
            <if test="endDate != null">
                AND o.order_date &lt; #{endDate}
            </if>
            <if test="consignee != null and consignee != ''">
                AND o.consignee LIKE CONCAT('%', #{consignee}, '%')
            </if>
            <if test="paymentMethod != null and paymentMethod != ''">
                AND o.payment_method = #{paymentMethod}
            </if>
            <if test="orderSource != null">
                AND o.order_source = #{orderSource}
            </if>
            <if test="productName != null and productName != ''">
                AND (
                    item.product_name LIKE CONCAT('%', #{productName}, '%')
                    OR item.product_code LIKE CONCAT('%', #{productName}, '%')
                )
            </if>
            <!-- 订单处理页「按明细」补充筛选项（对齐 order-process/index.vue buildQuery，单头列一律走 o.） -->
            <if test="promoterName != null and promoterName != ''">
                AND o.promoter_name LIKE CONCAT('%', #{promoterName}, '%')
            </if>
            <if test="handlerName != null and handlerName != ''">
                AND o.salesman_name LIKE CONCAT('%', #{handlerName}, '%')
            </if>
            <if test="paymentStatus != null">
                AND o.payment_status = #{paymentStatus}
            </if>
            <if test="warehouseName != null and warehouseName != ''">
                AND o.warehouse_name LIKE CONCAT('%', #{warehouseName}, '%')
            </if>
            <if test="deliveryMethod != null and deliveryMethod != ''">
                AND o.delivery_method LIKE CONCAT('%', #{deliveryMethod}, '%')
            </if>
            <if test="sellerRemark != null and sellerRemark != ''">
                AND o.remark LIKE CONCAT('%', #{sellerRemark}, '%')
            </if>
            <if test="pickupAddress != null and pickupAddress != ''">
                AND o.pickup_address LIKE CONCAT('%', #{pickupAddress}, '%')
            </if>
            <if test="customerRemark != null and customerRemark != ''">
                AND o.customer_remark LIKE CONCAT('%', #{customerRemark}, '%')
            </if>
            <if test="departmentName != null and departmentName != ''">
                AND o.dept_name LIKE CONCAT('%', #{departmentName}, '%')
            </if>
            <if test="extNum1 != null">
                AND o.ext_num1 = #{extNum1}
            </if>
            <if test="extNum2 != null">
                AND o.ext_num2 = #{extNum2}
            </if>
            <if test="extText3 != null and extText3 != ''">
                AND o.ext_text3 = #{extText3}
            </if>
            <if test="extText4 != null and extText4 != ''">
                AND o.ext_text4 = #{extText4}
            </if>
            <if test="extText5 != null and extText5 != ''">
                AND o.ext_text5 = #{extText5}
            </if>
            <!-- 审核时间：业务日期列 audit_time（非 create_time），调用方已按当日 [00:00, 次日 00:00) 归一 -->
            <if test="auditStart != null">
                AND o.audit_time &gt;= #{auditStart}
            </if>
            <if test="auditEnd != null">
                AND o.audit_time &lt; #{auditEnd}
            </if>
            <!-- 明细备注：明细行 item.remark -->
            <if test="itemRemark != null and itemRemark != ''">
                AND item.remark LIKE CONCAT('%', #{itemRemark}, '%')
            </if>
            <!-- 活动商品（order-process/index.vue「活动商品」筛选项，前端提交 yes/no）：
                 口径 = 该明细所属订单命中过促销活动，数据源为促销引擎落库的侧表
                 erp_sale_order_promo_detail（写入点 SaleOrderServiceImpl#savePromotionDetails）。
                 **按 order_id 派生而非 line_no**：引擎分摊行号取自 SaleOrderItemDTO.lineNo，
                 而 PC 开单/改单（erp/sale/form.vue 组装 items）并不回传 lineNo，实体行号在
                 calculateAmount 之后才 lineNo++ 生成 ⇒ 侧表 line_no 实际为 NULL，精确不到行。
                 故放宽为「该订单命中过活动」：命中订单的全部明细行都算活动商品（含整单级优惠）。
                 仅显式选"是"（yes/1/true）时追加；未选/否/无法识别均不加条件，保持默认列表语义不变。
                 p.deleted = 0 过滤侧表逻辑删除；子查询 tenant_id 由多租户拦截器注入。 -->
            <if test="activityProduct != null and activityProduct == 1">
                AND EXISTS (
                    SELECT 1 FROM erp_sale_order_promo_detail p
                    WHERE p.order_id = o.id AND p.deleted = 0
                )
            </if>
            ORDER BY o.create_time DESC, o.id DESC, item.line_no ASC
            </script>
            """)
    IPage<MallOrderItemPageDTO> selectDetailPage(Page<MallOrderItemPageDTO> page,
                                                 @Param("keyword") String keyword,
                                                 @Param("orderStatus") List<Integer> orderStatus,
                                                 @Param("orderNo") String orderNo,
                                                 @Param("startDate") LocalDateTime startDate,
                                                 @Param("endDate") LocalDateTime endDate,
                                                 @Param("consignee") String consignee,
                                                 @Param("paymentMethod") String paymentMethod,
                                                 @Param("orderSource") Integer orderSource,
                                                 @Param("productName") String productName,
                                                 @Param("promoterName") String promoterName,
                                                 @Param("handlerName") String handlerName,
                                                 @Param("paymentStatus") Integer paymentStatus,
                                                 @Param("warehouseName") String warehouseName,
                                                 @Param("deliveryMethod") String deliveryMethod,
                                                 @Param("sellerRemark") String sellerRemark,
                                                 @Param("pickupAddress") String pickupAddress,
                                                 @Param("customerRemark") String customerRemark,
                                                 @Param("departmentName") String departmentName,
                                                 @Param("extNum1") BigDecimal extNum1,
                                                 @Param("extNum2") BigDecimal extNum2,
                                                 @Param("extText3") String extText3,
                                                 @Param("extText4") String extText4,
                                                 @Param("extText5") String extText5,
                                                 @Param("auditStart") LocalDateTime auditStart,
                                                 @Param("auditEnd") LocalDateTime auditEnd,
                                                 @Param("itemRemark") String itemRemark,
                                                 @Param("activityProduct") Integer activityProduct);
}
