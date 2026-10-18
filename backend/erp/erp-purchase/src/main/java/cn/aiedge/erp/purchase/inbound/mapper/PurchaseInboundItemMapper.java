package cn.aiedge.erp.purchase.inbound.mapper;

import cn.aiedge.erp.purchase.inbound.entity.PurchaseInboundItem;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface PurchaseInboundItemMapper extends BaseMapper<PurchaseInboundItem> {

    @Select("SELECT * FROM erp_purchase_inbound_item WHERE inbound_id = #{inboundId} AND deleted = 0 ORDER BY line_no ASC")
    List<PurchaseInboundItem> selectByInboundId(@Param("inboundId") Long inboundId);

    @Select("SELECT SUM(inbound_quantity) FROM erp_purchase_inbound_item WHERE inbound_id = #{inboundId} AND deleted = 0")
    java.math.BigDecimal sumInboundQuantityByInboundId(@Param("inboundId") Long inboundId);

    @Select("SELECT SUM(line_amount) FROM erp_purchase_inbound_item WHERE inbound_id = #{inboundId} AND deleted = 0")
    java.math.BigDecimal sumLineAmountByInboundId(@Param("inboundId") Long inboundId);

    @Select("SELECT SUM(tax_amount) FROM erp_purchase_inbound_item WHERE inbound_id = #{inboundId} AND deleted = 0")
    java.math.BigDecimal sumTaxAmountByInboundId(@Param("inboundId") Long inboundId);

    @Select("SELECT SUM(line_total) FROM erp_purchase_inbound_item WHERE inbound_id = #{inboundId} AND deleted = 0")
    java.math.BigDecimal sumLineTotalByInboundId(@Param("inboundId") Long inboundId);
    @Update("UPDATE erp_purchase_inbound_item SET unit_cost = unit_cost + #{allocatedCost} WHERE id = #{id} AND deleted = 0")
    int updateInboundItemCost(@Param("id") Long id, @Param("allocatedCost") java.math.BigDecimal allocatedCost);

    /**
     * 某条采购订单明细在**已实际收货**入库单上的收货量合计。
     *
     * <p>口径：入库单状态 >= 4（已收货/质检/入库/完成）且 <> 10（已取消），排除草稿(0)/待审批(1)。
     * 这是“已收数量”的唯一绝对值来源 —— 取代原先按本次入库量 +/− 的增量写法，
     * 避免重复确认/取消导致累加错误（对标 SAP 采购订单的 delivered quantity）。</p>
     */
    @Select("SELECT COALESCE(SUM(pi.inbound_quantity), 0) FROM erp_purchase_inbound_item pi "
            + "JOIN erp_purchase_inbound p ON p.id = pi.inbound_id "
            + "WHERE pi.order_item_id = #{orderItemId} AND pi.deleted = 0 AND p.deleted = 0 "
            + "  AND p.status >= 4 AND p.status <> 10")
    java.math.BigDecimal sumReceivedByOrderItemId(@Param("orderItemId") Long orderItemId);

    /**
     * 某条订单明细在**全部未取消入库单**（含草稿/待审批）上的占用数量，
     * 用于由订单生成入库单时计算未清数量、防止连续生成两张全量入库单。
     */
    @Select("SELECT COALESCE(SUM(pi.inbound_quantity), 0) FROM erp_purchase_inbound_item pi "
            + "JOIN erp_purchase_inbound p ON p.id = pi.inbound_id "
            + "WHERE pi.order_item_id = #{orderItemId} AND pi.deleted = 0 AND p.deleted = 0 AND p.status <> 10")
    java.math.BigDecimal sumAllocatedByOrderItemId(@Param("orderItemId") Long orderItemId);
}