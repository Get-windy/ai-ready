package cn.aiedge.erp.sale.service;

import cn.aiedge.erp.sale.dto.SaleLogisticsRemarkDTO;
import cn.aiedge.erp.sale.dto.SaleOrderDTO;
import cn.aiedge.erp.sale.dto.SaleOrderDetailDTO;
import cn.aiedge.erp.sale.dto.SaleOrderListDTO;
import cn.aiedge.erp.sale.dto.SaleOrderStatusDTO;
import cn.aiedge.erp.sale.entity.SaleOrder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.web.multipart.MultipartFile;

/**
 * 销售订单服务接口
 * 列表查询返回 SaleOrderListDTO (~20字段)
 * 详情查询返回 SaleOrderDetailDTO (含子表数据)
 */
public interface ISaleOrderService extends IService<SaleOrder> {

    /**
     * 分页查询订单（列表）。
     *
     * @param orgId 组织筛选（B7-2，页内）：非空时仅返回该组织的订单；null 表示「全部组织」（旧行为）
     * @param thirdPartyOrderNo 外部系统单号（AI 集成幂等键，形如 {@code WEX:SIM-xxx}），模糊匹配；null 表示不过滤
     */
    Page<SaleOrderListDTO> pageOrders(Page<SaleOrder> page, Long tenantId, String orderNo,
                                       Long customerId, Integer status, String startDate, String endDate,
                                       Long orgId, String thirdPartyOrderNo);

    /** 获取订单详情（含子表数据） */
    SaleOrderDetailDTO getOrderDetail(Long id);

    /**
     * 按外部系统单号精确查询（幂等回查）。
     *
     * <p>与人类/外部系统共用同一字段 {@code third_party_order_no}，
     * 不再区分 AI 专用的 source 前缀。无匹配或入参为空时返回 null。</p>
     */
    SaleOrder getByThirdPartyOrderNo(String thirdPartyOrderNo);

    /**
     * 按外部系统单号精确查询，兼容调用方显式传入 source。
     *
     * <p>新单据的 {@code third_party_order_no} 原样保存调用方单号；
     * 仅当原值查不到且 source 非空时，再按历史写法 {@code <source>:<no>} 回查一次。</p>
     */
    SaleOrder getByThirdPartyOrderNo(String thirdPartyOrderNo, String source);

    /** 订单状态快照（不加载子表，供外部系统轮询） */
    SaleOrderStatusDTO getOrderStatus(Long id);

    /** 自 since 之后有更新的订单（含状态变更），按更新时间倒序 */
    java.util.List<SaleOrderStatusDTO> listChangedSince(String since, Integer pageNum, Integer pageSize);

    /**
     * 报价（算价，不落单）。
     *
     * <p>服务端权威取价 + 促销/券计算，并返回信用快照；人类与 AI 共用同一标准入口。</p>
     */
    Map<String, Object> quote(SaleOrderDTO dto);

    /** 创建订单 */
    Long createOrder(SaleOrderDTO dto);

    /** 更新订单 */
    void updateOrder(SaleOrderDTO dto);

    /** 删除订单 */
    void deleteOrder(Long id);

    /** 提交审批 */
    void submitForApproval(Long id);

    /** 审批通过 */
    void approve(Long id, Long auditorId);

    /**
     * 审批通过（显式指定终审人姓名）：工作流回调等无 Sa-Token 会话的线程使用，
     * 避免 getCurrentUserName() 落"系统"；auditorName 为空时回退当前会话用户名
     */
    void approve(Long id, Long auditorId, String auditorName);

    /** 审批拒绝 */
    void reject(Long id, Long auditorId, String reason);

    /** 取消订单 */
    void cancelOrder(Long id, String reason);

    /**
     * 确认出库（订单级「拣完发货」）。
     *
     * <p>本方法只负责：① 解冻审批时冻结的库存；② 订单侧的数量/状态记账；
     * ③ 生成/定位销售出库单并**交给出库过账**（{@code SaleOutboundService#confirmFromWms}
     * → {@code postOutbound} → {@code InventoryChangeEvent} DECREASE）。</p>
     *
     * <p>库存的 erp_stock 扣减**不在这里直接执行** —— 唯一裁决点是出库过账，见
     * {@code docs/库存扣减点裁决书-20261004.md}。参数 {@code warehouseId} 仅在订单未指定
     * 仓库时作为解冻兜底；出库单仓库以订单头为准。</p>
     */
    void confirmShipment(Long id, Long warehouseId);

    /** 记录收款 */
    void recordPayment(Long id, BigDecimal amount);

    /** 获取待审批订单 */
    List<SaleOrderListDTO> getPendingOrders(Long tenantId);

    /** 生成订单号 */
    String generateOrderNo();

    /** 计算订单金额 */
    void calculateAmount(SaleOrderDTO dto);

    /** 导出销售订单列表 */
    List<SaleOrderListDTO> exportList(String keyword, Long customerId, Integer status);

    /** 获取订单统计数据 */
    Map<String, Object> getOrderStats(Long tenantId);

    // ═══ 订单处理中心 ═══

    /** 按单据tab分页查询 */
    Page<SaleOrderListDTO> orderCenterPageByDoc(Page<SaleOrder> page, Long tenantId, Map<String, Object> filters);

    /** 按时间tab分组统计 */
    List<Map<String, Object>> orderCenterGroupByDate(Long tenantId, Map<String, Object> filters);

    /** 按线路tab分组统计 */
    List<Map<String, Object>> orderCenterGroupByRoute(Long tenantId, Map<String, Object> filters);

    /** 按客户tab分组统计 */
    List<Map<String, Object>> orderCenterGroupByCustomer(Page<?> page, Long tenantId, Map<String, Object> filters);

    /** 订单履约tab列表 */
    Page<SaleOrderListDTO> orderCenterFulfillmentPage(Page<SaleOrder> page, Long tenantId, Map<String, Object> filters);

    /** 订单履约统计概览 */
    Map<String, Object> orderCenterFulfillmentOverview(Long tenantId, Map<String, Object> filters);

    /** 统计卡片 */
    Map<String, Object> orderCenterStats(Long tenantId, Map<String, Object> filters);

    /** 待审核列表 */
    Page<SaleOrderListDTO> pendingReviewPage(Page<SaleOrder> page, Long tenantId, Map<String, Object> filters);

    /** 拣货/发货列表 */
    Page<SaleOrderListDTO> pickingShippingPage(Page<SaleOrder> page, Long tenantId, Map<String, Object> filters);

    /** 拣货/发货列表合计（销售金额 / 商品数量，同一查询条件下的全量汇总） */
    Map<String, Object> pickingShippingSummary(Long tenantId, Map<String, Object> filters);

    /** 拣货完成：明细 picked_quantity 回写 + 主表汇总 */
    void completePicking(Long id);

    /** 批量拣货完成，返回成功单数 */
    int batchCompletePicking(List<Long> ids);

    /** 构建查询条件 */
    LambdaQueryWrapper<SaleOrder> buildQueryWrapper(Long tenantId, Map<String, Object> filters);

    /** 批量导入 */
    void batchImport(MultipartFile file) throws Exception;

    /** 批量增加打印次数 */
    void incrementPrintCount(List<Long> ids);

    /** 商品汇总查询 */
    List<Map<String, Object>> productSummary(Long tenantId, Map<String, Object> filters);

    /** 批量更新物流备注（旧口径：仅单据备注） */
    void batchUpdateLogisticsRemark(List<Long> ids, String remark);

    /**
     * 「物流/备注」批量更新（对齐 ql361 OrderRemarks 弹窗全字段；空值不改动）
     *
     * @return 实际更新的单据数
     */
    int batchUpdateLogistics(SaleLogisticsRemarkDTO dto);

    /** 获取客户信用信息 */
    Map<String, Object> getCustomerCreditInfo(Long customerId);

    /** 获取客户预收款/订金余额 */
    List<Map<String, Object>> getCustomerDepositBalance(Long customerId);
}
