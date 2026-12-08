package cn.aiedge.erp.sale.mapper;

import cn.aiedge.erp.sale.entity.SaleOrder;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Constants;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 销售订单Mapper - 扩展版
 * 基础CRUD使用 MyBatis-Plus BaseMapper，复杂查询在 Service 层用 QueryWrapper
 */
@Mapper
public interface SaleOrderMapper extends BaseMapper<SaleOrder> {

    /**
     * 订单中心分组聚合的公共 SELECT 片段（WHERE / GROUP BY 由传入的 wrapper 提供）。
     * 放在 Mapper 里是为了让下面三个 {@code @Select} 能以编译期常量拼接。
     */
    String ORDER_CENTER_AGG_COLUMNS =
            "COUNT(*) AS \"totalOrders\","
                    + " COALESCE(SUM(bill_amount), 0) AS \"totalAmount\","
                    + " SUM(CASE WHEN status = 1 THEN 1 ELSE 0 END) AS \"pendingReviewCount\","
                    + " SUM(CASE WHEN status = 2 THEN 1 ELSE 0 END) AS \"pendingOutboundCount\","
                    + " SUM(CASE WHEN status IN (2, 3) THEN 1 ELSE 0 END) AS \"pendingShipCount\","
                    + " SUM(CASE WHEN status IN (3, 4, 5) THEN 1 ELSE 0 END) AS \"outboundCount\","
                    + " SUM(CASE WHEN status = 4 THEN 1 ELSE 0 END) AS \"shippedCount\","
                    + " SUM(CASE WHEN status = 5 THEN 1 ELSE 0 END) AS \"completedCount\"";

    /** 订单中心：按单据日期聚合（wrapper 负责全部筛选 + GROUP BY）。 */
    @Select("SELECT order_date AS \"orderDay\", " + ORDER_CENTER_AGG_COLUMNS
            + " FROM erp_sale_order ${ew.customSqlSegment}")
    List<Map<String, Object>> groupOrderCenterByDate(@Param(Constants.WRAPPER) Wrapper<SaleOrder> wrapper);

    /** 订单中心：按配送线路聚合（线路取订单快照 delivery_route）。 */
    @Select("SELECT COALESCE(delivery_route, '无线路') AS \"deliveryRoute\", " + ORDER_CENTER_AGG_COLUMNS
            + " FROM erp_sale_order ${ew.customSqlSegment}")
    List<Map<String, Object>> groupOrderCenterByRoute(@Param(Constants.WRAPPER) Wrapper<SaleOrder> wrapper);

    /** 订单中心：按客户聚合。 */
    @Select("SELECT customer_id AS \"customerId\", " + ORDER_CENTER_AGG_COLUMNS
            + " FROM erp_sale_order ${ew.customSqlSegment}")
    List<Map<String, Object>> groupOrderCenterByCustomer(@Param(Constants.WRAPPER) Wrapper<SaleOrder> wrapper);

    /** 根据订单号查询 */
    @Select("SELECT * FROM erp_sale_order WHERE order_no = #{orderNo} AND tenant_id = #{tenantId} AND deleted = 0")
    SaleOrder selectByOrderNo(@Param("orderNo") String orderNo, @Param("tenantId") Long tenantId);

    /**
     * 条件更新订单状态：只有当前状态仍等于 {@code fromStatus} 时才更新。
     * 返回 0 表示订单已被他人处理（并发冲突），调用方必须提示刷新而不是静默成功。
     */
    @Update("UPDATE erp_sale_order SET status = #{status}, update_time = NOW() "
            + "WHERE id = #{id} AND status = #{fromStatus} AND deleted = 0")
    int updateStatus(@Param("id") Long id, @Param("fromStatus") Integer fromStatus,
                     @Param("status") Integer status);

    /** 更新收款金额 */
    @Update("UPDATE erp_sale_order SET received_amount = received_amount + #{amount}, update_time = NOW() WHERE id = #{id}")
    int addReceivedAmount(@Param("id") Long id, @Param("amount") java.math.BigDecimal amount);

    /** 增加打印次数 */
    @Update("UPDATE erp_sale_order SET print_count = print_count + 1, update_time = NOW() WHERE id = #{id}")
    int incrementPrintCount(@Param("id") Long id);

    /** 查询待审批订单 */
    @Select("SELECT * FROM erp_sale_order WHERE tenant_id = #{tenantId} AND status = 1 AND deleted = 0 ORDER BY create_time DESC")
    List<SaleOrder> selectPendingOrders(@Param("tenantId") Long tenantId);

    /** 查询客户订单 */
    @Select("SELECT * FROM erp_sale_order WHERE customer_id = #{customerId} AND deleted = 0 ORDER BY order_date DESC")
    List<SaleOrder> selectByCustomerId(@Param("customerId") Long customerId);

    /** 查询今日新增订单数量 */
    @Select("SELECT COUNT(*) FROM erp_sale_order WHERE tenant_id = #{tenantId} AND order_date::date = CURRENT_DATE AND deleted = 0")
    int countTodayOrders(@Param("tenantId") Long tenantId);

    /** 查询本月新增订单数量 */
    @Select("SELECT COUNT(*) FROM erp_sale_order WHERE tenant_id = #{tenantId} AND EXTRACT(YEAR FROM order_date) = EXTRACT(YEAR FROM CURRENT_DATE) AND EXTRACT(MONTH FROM order_date) = EXTRACT(MONTH FROM CURRENT_DATE) AND deleted = 0")
    int countMonthOrders(@Param("tenantId") Long tenantId);

    /** 查询待审核订单数量（状态=1） */
    @Select("SELECT COUNT(*) FROM erp_sale_order WHERE tenant_id = #{tenantId} AND status = 1 AND deleted = 0")
    int countPendingApproval(@Param("tenantId") Long tenantId);

    /** 查询待处理订单数量（状态=2 已审批待出库 或 状态=3 部分出库） */
    @Select("SELECT COUNT(*) FROM erp_sale_order WHERE tenant_id = #{tenantId} AND status IN (2, 3) AND deleted = 0")
    int countPendingProcess(@Param("tenantId") Long tenantId);

    /** 查询今日销售总额 */
    @Select("SELECT COALESCE(SUM(amount), 0) FROM erp_sale_order_item i INNER JOIN erp_sale_order o ON o.id = i.order_id WHERE o.tenant_id = #{tenantId} AND o.order_date::date = CURRENT_DATE AND o.deleted = 0")
    java.math.BigDecimal sumTodaySalesAmount(@Param("tenantId") Long tenantId);

    /** 查询本月销售总额 */
    @Select("SELECT COALESCE(SUM(amount), 0) FROM erp_sale_order_item i INNER JOIN erp_sale_order o ON o.id = i.order_id WHERE o.tenant_id = #{tenantId} AND EXTRACT(YEAR FROM o.order_date) = EXTRACT(YEAR FROM CURRENT_DATE) AND EXTRACT(MONTH FROM o.order_date) = EXTRACT(MONTH FROM CURRENT_DATE) AND o.deleted = 0")
    java.math.BigDecimal sumMonthSalesAmount(@Param("tenantId") Long tenantId);

    /** 查询指定日期范围的每日销售趋势 */
    @Select("SELECT DATE(o.order_date) as day, COALESCE(SUM(i.amount), 0) as amount FROM erp_sale_order o INNER JOIN erp_sale_order_item i ON o.id = i.order_id WHERE o.tenant_id = #{tenantId} AND o.order_date >= #{startDate} AND o.order_date < #{endDate} AND o.deleted = 0 GROUP BY DATE(o.order_date) ORDER BY day")
    List<Map<String, Object>> selectDailySalesTrend(@Param("tenantId") Long tenantId, @Param("startDate") String startDate, @Param("endDate") String endDate);

    /** 更新已出库数量 */
    @Update("UPDATE erp_sale_order_item SET shipped_quantity_detail = COALESCE(shipped_quantity_detail, 0) + #{quantity}, unshipped_quantity = COALESCE(unshipped_quantity, 0) - #{quantity}, update_time = NOW() WHERE id = #{id}")
    int updateShippedQuantity(@Param("id") Long id, @Param("quantity") java.math.BigDecimal quantity);

    /**
     * 按「出库明细绝对值合计」回写订单头履约量与状态（对标 SAP 交货状态、Odoo qty_delivered）。
     *
     * <p>状态只对已审批及之后的订单生效：草稿(0)/待审批(1)/交易完成(5)/已取消(6) 保持原状，
     * 避免出库动作把未审批或已关闭的订单改回 2/3/4。</p>
     */
    @Update("UPDATE erp_sale_order SET "
            + "  shipped_quantity = #{shippedQuantity}, "
            + "  unshipped_quantity = #{unshippedQuantity}, "
            + "  status = CASE WHEN status IN (0, 1, 5, 6) THEN status ELSE #{status} END, "
            + "  update_time = NOW() "
            + "WHERE id = #{id} AND deleted = 0")
    int updateFulfillment(@Param("id") Long id,
                          @Param("shippedQuantity") java.math.BigDecimal shippedQuantity,
                          @Param("unshippedQuantity") java.math.BigDecimal unshippedQuantity,
                          @Param("status") Integer status);
}
