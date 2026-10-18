package cn.aiedge.erp.purchase.mapper;

import cn.aiedge.erp.purchase.dto.PurchaseDetailListDTO;
import cn.aiedge.erp.purchase.dto.PurchaseOrderListDTO;
import cn.aiedge.erp.purchase.entity.PurchaseOrder;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 采购订单Mapper
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface PurchaseOrderMapper extends BaseMapper<PurchaseOrder> {

    @Update("UPDATE erp_purchase_order SET status = #{status}, update_time = #{updateTime} WHERE id = #{id}")
    int updateStatus(@Param("id") Long id, @Param("status") Integer status, @Param("updateTime") LocalDateTime updateTime);

    @Update("UPDATE erp_purchase_order SET received_amount = #{receivedAmount}, update_time = #{updateTime} WHERE id = #{id}")
    int updateReceivedAmount(@Param("id") Long id, @Param("receivedAmount") BigDecimal receivedAmount, @Param("updateTime") LocalDateTime updateTime);

    /**
     * 按「已收货入库明细绝对值合计」回写采购订单头收货量与状态（对标 SAP 采购订单的
     * delivered quantity / delivery status）。
     *
     * <p>状态只对已审批/履行中/已完成生效：草稿(0)、待审批(1)、已取消(4) 保持原状，
     * 避免入库动作把未审批或已取消的订单改回 5/6。</p>
     */
    @Update("UPDATE erp_purchase_order SET "
            + "  received_quantity = #{receivedQuantity}, "
            + "  status = CASE WHEN status IN (0, 1, 4) THEN status ELSE #{status} END, "
            + "  update_time = #{updateTime} "
            + "WHERE id = #{id} AND deleted = 0")
    int updateReceiptFulfillment(@Param("id") Long id,
                                 @Param("receivedQuantity") BigDecimal receivedQuantity,
                                 @Param("status") Integer status,
                                 @Param("updateTime") LocalDateTime updateTime);

    /**
     * 按单据Tab查询：JOIN多表解析名称+聚合计算值
     * 通过自定义SQL一次性返回39列+名称解析+聚合值
     *
     * @param page    分页参数（MyBatis-Plus自动处理分页和count）
     * @param wrapper 查询条件（使用PurchaseOrder实体字段名，列名不加别名前缀）
     * @return 分页结果
     */
    Page<PurchaseOrderListDTO> selectDocListWithNames(Page<?> page, @Param("ew") Wrapper<PurchaseOrder> wrapper);

    /**
     * 按明细Tab查询：JOIN明细行+主表+名称解析
     * 以明细行为主表，每条记录是一个明细行（59列+名称解析）
     *
     * @param page    分页参数（按明细行分页）
     * @param wrapper 查询条件（列名需带表别名前缀，如 i.product_name, o.order_date）
     * @return 分页结果
     */
    Page<PurchaseDetailListDTO> selectDetailListWithNames(Page<?> page, @Param("ew") Wrapper<PurchaseOrder> wrapper);
}
