package cn.aiedge.dashboard.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 工作台（仪表盘）的聚合查询。
 *
 * <h3>为什么单独一个 Mapper 而不是散落在各业务模块</h3>
 * <p>工作台要的是**跨模块的同口径对照**（销售额 vs 采购额 vs 毛利）。分散定义时
 * 四处查询的时间口径、状态过滤、金额列各写各的，KPI 之间就不可比 ——
 * 这正是改造前的现状（今日销售额按销售订单算、采购额按"本月"算、利润硬编码）。
 * 集中在这里，口径只写一次、一处可审。</p>
 *
 * <h3>三条口径（都是刻意的，改之前先看这里）</h3>
 * <ol>
 *   <li><b>销售额/毛利取「销售出库」，不取销售订单</b>：本项目的毛利就落在
 *       {@code erp_sale_outbound_item.gross_profit} 上（审计 A3 修的就是它），
 *       收入与毛利同源才可比；销售订单只有"下单额"，没有成本。
 *       收入列取 {@code line_amount}（与 T4 实跑验证过的
 *       {@code gross_profit = line_amount − cost_amount} 一致）。</li>
 *   <li><b>时间轴一律用各表的<u>业务日期</u>列，不用 {@code create_time}</b>（2026-10-05 纠正）：
 *       {@code create_time} 是"这行数据写进我们库的时间"，而本系统有**外链同步**批量导入历史单据 ——
 *       导入那一刻 {@code create_time} 全变成"今天"，于是「今日销售额」会把**全部历史**统计进来
 *       （实测 4000 多万，而真实值应接近 0）。
 *       <p>⚠️ 本条曾**相反**：原注释以"同步进来的业务日期落在 2022~2023，按今日筛会恒为空"为由
 *       改用 {@code create_time}。那是**用导入时间掩盖"当天确实没有销售"** —— 恒为空才是正确答案。
 *       各表的业务日期列：{@code erp_sale_outbound→outbound_date}、{@code erp_sale_order→order_date}、
 *       {@code erp_purchase_order→order_date}、{@code erp_sale_return_doc→order_date}、
 *       {@code erp_receipt→receipt_date}。</li>
 *   <li><b>采购额口径与采购分析页保持一致</b>：{@code total_amount} 列、{@code deleted=0} + 业务日期区间。</li>
 * </ol>
 *
 * <p>状态过滤：销售出库排除 {@code status = 12}（已取消，见 {@code OutboundStatus}）。
 * 采购订单不额外过滤状态 —— 与采购统计页口径一致。</p>
 */
@Mapper
public interface DashboardMapper {

    // ══════════════════ 汇总 ══════════════════

    /**
     * 一次扫描算出「今日 / 昨日 / 本月」的销售额与毛利（5 个值）。
     *
     * <p><b>为什么合并</b>：此前由「查 3 次区间销售 + 查 2 次区间毛利」共 5 次独立往返完成，
     * 而这 5 条 SQL 的 FROM / JOIN / WHERE 谓词**逐字相同**，只有聚合列与区间不同 ——
     * 等于把同一张出库明细（dev 库 34.6 万行）反复 JOIN 了 5 遍。工作台首屏
     * {@code /api/dashboard/stats} 因此在 2026-10-05 的日志里稳定 2.8~5.5s。
     * 合并后是 1 次扫描 + 条件聚合，其余口径不变。</p>
     *
     * <p><b>为什么外层 WHERE 的下界要取 monthStart 与 yesterdayStart 的更早者</b>：
     * 三个区间有 3 个不同下界，外层只能用一个下界兜住。若图省事直接写 {@code monthStart}，
     * 那么每月 1 号（昨日落在上月）的「昨日销售额」会先被外层条件滤掉、恒为 0 ——
     * 这正是合并这类条件聚合时最容易踩的错。故由调用方传入 {@code rangeStart = min(monthStart, yesterdayStart)}，
     * 该跨月边界已用真实库逐值对账验证（2026-10-14）。</p>
     *
     * <p>用 {@code SUM(...) FILTER (WHERE ...)} 而非 {@code SUM(CASE WHEN ...)}：不匹配的行不进聚合、
     * 结果为 NULL，语义更直白，也省掉 {@code ELSE 0}。</p>
     */
    @Select("SELECT "
            + " COALESCE(SUM(i.line_amount)  FILTER (WHERE o.outbound_date >= #{todayStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"todaySales\", "
            + " COALESCE(SUM(i.line_amount)  FILTER (WHERE o.outbound_date >= #{yesterdayStart} AND o.outbound_date < #{todayStart}),     0) AS \"yesterdaySales\", "
            + " COALESCE(SUM(i.line_amount)  FILTER (WHERE o.outbound_date >= #{monthStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"monthSales\", "
            + " COALESCE(SUM(i.gross_profit) FILTER (WHERE o.outbound_date >= #{todayStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"todayProfit\", "
            + " COALESCE(SUM(i.gross_profit) FILTER (WHERE o.outbound_date >= #{monthStart}     AND o.outbound_date < #{tomorrowStart}), 0) AS \"monthProfit\" "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status <> 12 "
            + "  AND o.outbound_date >= #{rangeStart} AND o.outbound_date < #{tomorrowStart}")
    Map<String, Object> sumSalesSnapshot(@Param("tenantId") Long tenantId,
                                         @Param("rangeStart") LocalDateTime rangeStart,
                                         @Param("todayStart") LocalDateTime todayStart,
                                         @Param("yesterdayStart") LocalDateTime yesterdayStart,
                                         @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                         @Param("monthStart") LocalDateTime monthStart);

    /**
     * 一次扫描算出「今日 / 昨日 / 本月」的采购额。
     *
     * <p><b>口径（2026-10-17 修正）</b>：与**采购分析页**一致，取
     * {@code erp_purchase_inbound}（采购入库）而非 {@code erp_purchase_order}。</p>
     *
     * <p>为什么必须改：本租户源端「采购订单」只有 10 条（504 同步结果 10/10），
     * 真实采购全部体现为**采购入库单**（5,213 条）；此前工作台按订单口径统计，
     * 于是「本月采购额 / 每日采购额」恒为 0，与实际严重不符（2026-10-17 用户实报）。
     * 状态口径沿用采购分析页的 {@code status IN (4,5,6,7,8,9)}（已审批及之后）。</p>
     */
    @Select("SELECT "
            + " COALESCE(SUM(o.total_amount) FILTER (WHERE o.inbound_date >= #{todayStart}     AND o.inbound_date < #{tomorrowStart}), 0) AS \"todayPurchase\", "
            + " COALESCE(SUM(o.total_amount) FILTER (WHERE o.inbound_date >= #{yesterdayStart} AND o.inbound_date < #{todayStart}),     0) AS \"yesterdayPurchase\", "
            + " COALESCE(SUM(o.total_amount) FILTER (WHERE o.inbound_date >= #{monthStart}     AND o.inbound_date < #{tomorrowStart}), 0) AS \"monthPurchase\" "
            + "FROM erp_purchase_inbound o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (4, 5, 6, 7, 8, 9) "
            + "  AND o.inbound_date >= #{rangeStart} AND o.inbound_date < #{tomorrowStart}")
    Map<String, Object> sumPurchaseSnapshot(@Param("tenantId") Long tenantId,
                                            @Param("rangeStart") LocalDateTime rangeStart,
                                            @Param("todayStart") LocalDateTime todayStart,
                                            @Param("yesterdayStart") LocalDateTime yesterdayStart,
                                            @Param("tomorrowStart") LocalDateTime tomorrowStart,
                                            @Param("monthStart") LocalDateTime monthStart);

    /** 区间内销售订单额（下单口径，用于「实订金额」指标；与"实销"是两回事）。 */
    @Select("SELECT COALESCE(SUM(o.total_amount), 0) FROM erp_sale_order o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 "
            + "  AND o.order_date >= #{start} AND o.order_date < #{end}")
    BigDecimal sumSaleOrderAmount(@Param("tenantId") Long tenantId,
                                  @Param("start") LocalDateTime start,
                                  @Param("end") LocalDateTime end);

    /** 区间内销售退货额（退货单已审核=status 2 才算，草稿/待审不占用指标）。 */
    @Select("SELECT COALESCE(SUM(o.total_amount), 0) FROM erp_sale_return_doc o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status = 2 "
            + "  AND o.order_date >= #{start} AND o.order_date < #{end}")
    BigDecimal sumReturnAmount(@Param("tenantId") Long tenantId,
                               @Param("start") LocalDateTime start,
                               @Param("end") LocalDateTime end);

    /** 区间内回款额（收款单金额）。 */
    @Select("SELECT COALESCE(SUM(o.receipt_amount), 0) FROM erp_receipt o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 "
            + "  AND o.receipt_date >= #{start} AND o.receipt_date < #{end}")
    BigDecimal sumReceiptAmount(@Param("tenantId") Long tenantId,
                                @Param("start") LocalDateTime start,
                                @Param("end") LocalDateTime end);

    // ══════════════════ 计数 ══════════════════

    /** 客户总数（往来单位中带 CUSTOMER 角色的行；roles 是多值列，用 LIKE 命中）。 */
    @Select("SELECT COUNT(*) FROM biz_party p "
            + "WHERE p.tenant_id = #{tenantId} AND p.deleted = 0 AND p.roles LIKE '%CUSTOMER%'")
    long countCustomers(@Param("tenantId") Long tenantId);

    /**
     * 待发货单数（销售出库已审批但未发货：状态 3~9，见 {@code OutboundStatus}）。
     * 不含 0/1/2（还没审批完）与 10/11（已发货/已完成）。
     */
    @Select("SELECT COUNT(*) FROM erp_sale_outbound o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status BETWEEN 3 AND 9")
    long countPendingShip(@Param("tenantId") Long tenantId);

    /** 待收货单数（采购订单未收满）。 */
    @Select("SELECT COUNT(*) FROM erp_purchase_order o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 "
            + "  AND COALESCE(o.received_quantity, 0) < COALESCE(o.total_quantity, 0)")
    long countPendingReceive(@Param("tenantId") Long tenantId);

    // ══════════════════ 每日趋势 ══════════════════

    /**
     * 每日销售额 + 毛利；返回 [{day: LocalDate, amount: BigDecimal, profit: BigDecimal}]。
     *
     * <p>合并理由：销售额与毛利的 FROM / JOIN / WHERE / GROUP BY / ORDER BY **逐字相同**，
     * 只有聚合列不同 —— 此前是两次独立往返，把同一段出库明细扫两遍
     * （{@code /api/dashboard/trend} 在 2026-10-05 的日志里 1.6s）。</p>
     */
    @Select("SELECT DATE(o.outbound_date) AS day, "
            + "       COALESCE(SUM(i.line_amount), 0)  AS amount, "
            + "       COALESCE(SUM(i.gross_profit), 0) AS profit "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status <> 12 "
            + "  AND o.outbound_date >= #{start} AND o.outbound_date < #{end} "
            + "GROUP BY DATE(o.outbound_date) ORDER BY day")
    List<Map<String, Object>> selectDailySalesAndProfit(@Param("tenantId") Long tenantId,
                                                        @Param("start") LocalDateTime start,
                                                        @Param("end") LocalDateTime end);

    /**
     * 每日采购额；返回 [{day, amount}]。
     *
     * <p>与 KPI 及采购分析页同源：{@code erp_purchase_inbound} + {@code inbound_date}
     * + {@code status IN (4,5,6,7,8,9)}。不要改回 {@code erp_purchase_order} ——
     * 本租户源端的采购订单只有 10 条，会得到一条恒为 0 的曲线。</p>
     */
    @Select("SELECT DATE(o.inbound_date) AS day, COALESCE(SUM(o.total_amount), 0) AS amount "
            + "FROM erp_purchase_inbound o "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status IN (4, 5, 6, 7, 8, 9) "
            + "  AND o.inbound_date >= #{start} AND o.inbound_date < #{end} "
            + "GROUP BY DATE(o.inbound_date) ORDER BY day")
    List<Map<String, Object>> selectDailyPurchase(@Param("tenantId") Long tenantId,
                                                  @Param("start") LocalDateTime start,
                                                  @Param("end") LocalDateTime end);

    // ══════════════════ 排行（分析能力） ══════════════════
    // 三个排行同源同口径：销售出库明细 + 区间 outbound_date + 排除已取消。

    /** 商品销售排行：金额降序。 */
    @Select("SELECT i.product_id AS id, i.product_code AS code, i.product_name AS name, "
            + "       COALESCE(SUM(i.line_amount), 0) AS amount, "
            + "       COALESCE(SUM(i.outbound_quantity), 0) AS quantity "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status <> 12 "
            + "  AND o.outbound_date >= #{start} AND o.outbound_date < #{end} "
            + "GROUP BY i.product_id, i.product_code, i.product_name "
            + "ORDER BY amount DESC LIMIT #{limit}")
    List<Map<String, Object>> rankProducts(@Param("tenantId") Long tenantId,
                                           @Param("start") LocalDateTime start,
                                           @Param("end") LocalDateTime end,
                                           @Param("limit") int limit);

    /** 客户销售排行：金额降序。 */
    @Select("SELECT o.customer_id AS id, o.customer_name AS name, "
            + "       COALESCE(SUM(i.line_amount), 0) AS amount, "
            + "       COUNT(DISTINCT o.id) AS orders "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status <> 12 "
            + "  AND o.outbound_date >= #{start} AND o.outbound_date < #{end} "
            + "  AND o.customer_id IS NOT NULL "
            + "GROUP BY o.customer_id, o.customer_name "
            + "ORDER BY amount DESC LIMIT #{limit}")
    List<Map<String, Object>> rankCustomers(@Param("tenantId") Long tenantId,
                                            @Param("start") LocalDateTime start,
                                            @Param("end") LocalDateTime end,
                                            @Param("limit") int limit);

    /**
     * 员工业绩排行：金额降序。
     *
     * <p>取 {@code sales_person_id/name}（出库单上的业务员快照）。若该列为空则不出现在排行里
     * —— 不按 {@code create_by} 兜底：那会把"谁录入的"当成"谁做的业绩"，是两回事。</p>
     */
    @Select("SELECT o.sales_person_id AS id, o.sales_person_name AS name, "
            + "       COALESCE(SUM(i.line_amount), 0) AS amount, "
            + "       COUNT(DISTINCT o.id) AS orders "
            + "FROM erp_sale_outbound o "
            + "JOIN erp_sale_outbound_item i ON i.outbound_id = o.id AND i.deleted = 0 "
            + "WHERE o.tenant_id = #{tenantId} AND o.deleted = 0 AND o.status <> 12 "
            + "  AND o.outbound_date >= #{start} AND o.outbound_date < #{end} "
            + "  AND o.sales_person_id IS NOT NULL "
            + "GROUP BY o.sales_person_id, o.sales_person_name "
            + "ORDER BY amount DESC LIMIT #{limit}")
    List<Map<String, Object>> rankEmployees(@Param("tenantId") Long tenantId,
                                            @Param("start") LocalDateTime start,
                                            @Param("end") LocalDateTime end,
                                            @Param("limit") int limit);
}
