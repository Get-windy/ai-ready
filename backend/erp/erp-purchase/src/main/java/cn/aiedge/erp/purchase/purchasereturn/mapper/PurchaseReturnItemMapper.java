package cn.aiedge.erp.purchase.purchasereturn.mapper;

import cn.aiedge.erp.purchase.purchasereturn.entity.PurchaseReturnItem;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface PurchaseReturnItemMapper extends BaseMapper<PurchaseReturnItem> {

    /**
     * ql361 主数据列按行联表展示，不落明细快照：
     * 口味 ← erp_product.taste；实物库存 ← erp_stock.quantity；仓库名 ← 表头仓库。
     */
    @Select("SELECT i.*, "
            + "       p.taste AS flavor, "
            + "       s.quantity AS actual_stock, "
            + "       h.warehouse_name AS warehouse_name "
            + "FROM erp_purchase_return_item i "
            + "LEFT JOIN erp_purchase_return h ON h.id = i.return_id AND h.deleted = 0 "
            + "LEFT JOIN erp_product p ON p.id = i.product_id AND p.deleted = 0 "
            + "LEFT JOIN erp_stock s ON s.product_id = i.product_id "
            + "     AND s.warehouse_id = h.warehouse_id "
            + "     AND s.tenant_id = i.tenant_id AND s.deleted = 0 "
            + "WHERE i.return_id = #{returnId} AND i.deleted = 0 "
            + "ORDER BY i.line_no ASC")
    List<PurchaseReturnItem> selectByReturnId(@Param("returnId") Long returnId);

    @Select("SELECT SUM(return_quantity) FROM erp_purchase_return_item WHERE return_id = #{returnId} AND deleted = 0")
    java.math.BigDecimal sumReturnQuantityByReturnId(@Param("returnId") Long returnId);

    @Select("SELECT SUM(line_amount) FROM erp_purchase_return_item WHERE return_id = #{returnId} AND deleted = 0")
    java.math.BigDecimal sumLineAmountByReturnId(@Param("returnId") Long returnId);

    @Select("SELECT SUM(tax_amount) FROM erp_purchase_return_item WHERE return_id = #{returnId} AND deleted = 0")
    java.math.BigDecimal sumTaxAmountByReturnId(@Param("returnId") Long returnId);

    @Select("SELECT SUM(line_total) FROM erp_purchase_return_item WHERE return_id = #{returnId} AND deleted = 0")
    java.math.BigDecimal sumLineTotalByReturnId(@Param("returnId") Long returnId);
}
