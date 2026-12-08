package cn.aiedge.erp.sale.outbound.mapper;

import cn.aiedge.erp.sale.outbound.entity.SaleOutboundItem;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Mapper
public interface SaleOutboundItemMapper extends BaseMapper<SaleOutboundItem> {

    @Select("SELECT * FROM erp_sale_outbound_item WHERE outbound_id = #{outboundId} AND deleted = 0 ORDER BY line_no ASC")
    List<SaleOutboundItem> selectByOutboundId(@Param("outboundId") Long outboundId);

    @Select("SELECT SUM(outbound_quantity) FROM erp_sale_outbound_item WHERE outbound_id = #{outboundId} AND deleted = 0")
    java.math.BigDecimal sumOutboundQuantityByOutboundId(@Param("outboundId") Long outboundId);

    /**
     * 某条销售订单明细在**已过账出库单**（status=11）上的出库量合计 —— 源单履约
     * （{@code shipped_quantity} 回写）的唯一口径。草稿/审核中/已取消都不算“已发货”。
     *
     * <p>2026-10-19 修正：原口径是 {@code status <> 12}，把草稿和待审批也计入了已出库量
     * ⇒ 订单显示“已发完”、库存/毛利与单据对不上。现口径为**已发货(10) / 已完成(11)**：
     * 本地 WMS 流程在 SHIPPED(10) 时已 postOutbound 扣库存，不能等到 11 才算已发。</p>
     */
    @Select("SELECT COALESCE(SUM(oi.outbound_quantity), 0) FROM erp_sale_outbound_item oi "
            + "JOIN erp_sale_outbound o ON o.id = oi.outbound_id "
            + "WHERE oi.order_item_id = #{orderItemId} AND oi.deleted = 0 AND o.deleted = 0 AND o.status IN (10, 11)")
    java.math.BigDecimal sumDeliveredByOrderItemId(@Param("orderItemId") Long orderItemId);

    /**
     * 某条订单明细在**全部未取消出库单**（含草稿/待审批）上的占用数量。
     *
     * <p>用途：由订单生成出库单时计算“未清数量”，防止连续点两次生成两张全量出库单；
     * 不能与 {@link #sumDeliveredByOrderItemId} 混用 —— 前者用于“还能发多少”，
     * 后者用于“已经发了多少”。</p>
     */
    @Select("SELECT COALESCE(SUM(oi.outbound_quantity), 0) FROM erp_sale_outbound_item oi "
            + "JOIN erp_sale_outbound o ON o.id = oi.outbound_id "
            + "WHERE oi.order_item_id = #{orderItemId} AND oi.deleted = 0 AND o.deleted = 0 AND o.status <> 12")
    java.math.BigDecimal sumAllocatedByOrderItemId(@Param("orderItemId") Long orderItemId);

    /** 同上，但排除指定出库单（修改草稿出库单时校验本行新数量是否超过订单余量）。 */
    @Select("SELECT COALESCE(SUM(oi.outbound_quantity), 0) FROM erp_sale_outbound_item oi "
            + "JOIN erp_sale_outbound o ON o.id = oi.outbound_id "
            + "WHERE oi.order_item_id = #{orderItemId} AND oi.deleted = 0 AND o.deleted = 0 "
            + "  AND o.status <> 12 AND oi.outbound_id <> #{excludeOutboundId}")
    java.math.BigDecimal sumAllocatedByOrderItemIdExcluding(
            @Param("orderItemId") Long orderItemId,
            @Param("excludeOutboundId") Long excludeOutboundId);

    /**
     * 批量版 {@link #sumAllocatedByOrderItemIdExcluding}：一次取回多条订单明细的占用量，
     * 避免修改出库单时逐行查询（N+1）。
     */
    @Select("""
            <script>
            SELECT oi.order_item_id AS item_id, COALESCE(SUM(oi.outbound_quantity), 0) AS allocated
            FROM erp_sale_outbound_item oi
            JOIN erp_sale_outbound o ON o.id = oi.outbound_id
            WHERE oi.order_item_id IN
              <foreach collection="orderItemIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              AND oi.deleted = 0 AND o.deleted = 0
              AND o.status &lt;&gt; 12 AND oi.outbound_id &lt;&gt; #{excludeOutboundId}
            GROUP BY oi.order_item_id
            </script>
            """)
    List<Map<String, Object>> sumAllocatedByOrderItemIdsExcluding(
            @Param("orderItemIds") Collection<Long> orderItemIds,
            @Param("excludeOutboundId") Long excludeOutboundId);

    @Select("SELECT SUM(line_amount) FROM erp_sale_outbound_item WHERE outbound_id = #{outboundId} AND deleted = 0")
    java.math.BigDecimal sumLineAmountByOutboundId(@Param("outboundId") Long outboundId);
}