package cn.aiedge.erp.sale.outbound.mapper;

import cn.aiedge.erp.sale.outbound.entity.SaleOutboundItem;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SaleOutboundItemMapper extends BaseMapper<SaleOutboundItem> {

    @Select("SELECT * FROM erp_sale_outbound_item WHERE outbound_id = #{outboundId} AND deleted = 0 ORDER BY line_no ASC")
    List<SaleOutboundItem> selectByOutboundId(@Param("outboundId") Long outboundId);

    @Select("SELECT SUM(outbound_quantity) FROM erp_sale_outbound_item WHERE outbound_id = #{outboundId} AND deleted = 0")
    java.math.BigDecimal sumOutboundQuantityByOutboundId(@Param("outboundId") Long outboundId);

    /**
     * 某条销售订单明细在**全部未取消出库单**上的出库量合计 —— 源单履约（{@code shipped_quantity}
     * 回写）的唯一口径。已取消（status=12）与软删的行不计入，故取消后重算即天然回退。
     */
    @Select("SELECT COALESCE(SUM(oi.outbound_quantity), 0) FROM erp_sale_outbound_item oi "
            + "JOIN erp_sale_outbound o ON o.id = oi.outbound_id "
            + "WHERE oi.order_item_id = #{orderItemId} AND oi.deleted = 0 AND o.deleted = 0 AND o.status <> 12")
    java.math.BigDecimal sumDeliveredByOrderItemId(@Param("orderItemId") Long orderItemId);

    @Select("SELECT SUM(line_amount) FROM erp_sale_outbound_item WHERE outbound_id = #{outboundId} AND deleted = 0")
    java.math.BigDecimal sumLineAmountByOutboundId(@Param("outboundId") Long outboundId);
}