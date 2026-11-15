package cn.aiedge.erp.sale.returnDoc.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.sale.returnDoc.entity.SaleReturnDoc;
import cn.aiedge.erp.sale.returnDoc.entity.SaleReturnDocItem;
import cn.aiedge.erp.sale.returnDoc.mapper.SaleReturnDocItemMapper;
import cn.aiedge.erp.sale.returnDoc.mapper.SaleReturnDocMapper;
import cn.aiedge.erp.sale.returnDoc.service.SaleReturnDocService;
import cn.aiedge.erp.sale.salereturn.entity.SaleReturn;
import cn.aiedge.erp.sale.salereturn.entity.SaleReturnItem;
import cn.aiedge.erp.sale.salereturn.service.SaleReturnService;
import cn.aiedge.erp.sale.service.ISaleReturnDocService;
import cn.aiedge.erp.sale.service.integration.SalesAccountingService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import cn.dev33.satoken.stp.StpUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class SaleReturnDocServiceImpl extends ServiceImpl<SaleReturnDocMapper, SaleReturnDoc> implements SaleReturnDocService, ISaleReturnDocService {

    @Autowired
    private SaleReturnDocItemMapper saleReturnDocItemMapper;

    @Autowired
    private SaleReturnService saleReturnService;

    /**
     * 库存变动入口：只发布 `InventoryChangeEvent`（不直写 `erp_stock`）；
     * 走 WMS 库位账还是直写 ERP 账，由监听器按租户模块门分流（见 `InventoryChangeEvent`）。
     */
    @Autowired
    private ApplicationEventPublisher applicationEventPublisher;

    /** 商品批次/效期特性校验（仅正向退货入库；取消回冲不校验）。 */
    @Autowired
    private ProductFeatureValidator productFeatureValidator;

    /** 业财集成：退货单审核/取消生成冲销与回转凭证 */
    @Autowired
    private SalesAccountingService salesAccountingService;

    /** 单据归属权限（默认只看自己经手/无归属的历史单据）。 */
    @Autowired
    private DocOwnershipGuard docOwnershipGuard;

    /** 草稿状态值（与全表口径一致：0 草稿 / 1 待审核 / 2 已审核 / 3 已完成 / 4 已取消）。 */
    private static final int STATUS_DRAFT = 0;

    /**
     * 单据归属范围（销售退货单）。
     *
     * <p>默认只看自己经手/无归属（历史数据）的单据：他人草稿需要
     * {@code doc:draft:view-others}，他人非草稿需要 {@code doc:view-others}。</p>
     */
    private void applyDocOwnershipScope(LambdaQueryWrapper<SaleReturnDoc> wrapper) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            return;
        }
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            // create_by 为空的历史单据按「无归属」放行，避免权限上线后存量单据全部消失
            w.isNull(SaleReturnDoc::getCreateBy);
            if (me != null) {
                w.or().eq(SaleReturnDoc::getCreateBy, me);
            }
            if (viewOthersDraft) {
                w.or().eq(SaleReturnDoc::getStatus, STATUS_DRAFT);
            }
            if (viewOthers) {
                w.or().ne(SaleReturnDoc::getStatus, STATUS_DRAFT);
            }
        });
    }

    /**
     * 导出范围（销售退货单）：没有 {@code doc:export-others} 时，导出文件只包含
     * 本人经手或 {@code create_by} 为空的历史单据。
     *
     * <p>与查看范围是 AND 关系：查看他人单据的权限不能替代导出授权。</p>
     */
    private void applyDocExportScope(LambdaQueryWrapper<SaleReturnDoc> wrapper) {
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            w.isNull(SaleReturnDoc::getCreateBy);
            if (me != null) {
                w.or().eq(SaleReturnDoc::getCreateBy, me);
            }
        });
    }

    @Override
    public SaleReturnDoc getByReturnDocNo(String returnDocNo) {
        SaleReturnDoc returnDoc = this.lambdaQuery()
                .eq(SaleReturnDoc::getReturnDocNo, returnDocNo)
                .one();
        // 单号直查同样受归属约束，避免绕过列表直取他人单据
        if (returnDoc != null && !docOwnershipGuard.canViewDoc(returnDoc.getCreateBy(),
                Integer.valueOf(STATUS_DRAFT).equals(returnDoc.getStatus()))) {
            throw BusinessException.forbidden("无权查看他人的单据");
        }
        return returnDoc;
    }

    @Override
    public SaleReturnDoc getByIdWithItems(Long id) {
        SaleReturnDoc returnDoc = this.getById(id);
        if (returnDoc != null) {
            // 单据归属：他人草稿需 doc:draft:view-others，他人非草稿需 doc:view-others
            if (!docOwnershipGuard.canViewDoc(returnDoc.getCreateBy(),
                    Integer.valueOf(STATUS_DRAFT).equals(returnDoc.getStatus()))) {
                throw BusinessException.forbidden("无权查看他人的单据");
            }
            List<SaleReturnDocItem> items = getItems(id);
            returnDoc.setItems(items);
        }
        return returnDoc;
    }

    @Override
    public Page<SaleReturnDoc> pageList(int pageNum, int pageSize, String keyword, String customerName,
                                         String handlerName, String deptName, String warehouseName,
                                         String productName, String itemRemark, Integer status,
                                         String generateType, String settleStatus, Integer printCount,
                                         String startDate, String endDate, Long categoryId,
                                         String creatorName, String bookkeeperName, String auditorName, String submitBy,
                                         String productLineAttr, String remark, String summary,
                                         String deliveryMethod, Integer extNum1, Integer extNum2,
                                         String extText1, String extText2, String extText3,
                                         String contactName, String contactPhone, String contactAddress,
                                         String auditTime, String salesType, String receiverName,
                                         String logisticsCompany, String waybillNo, String region,
                                         Boolean showRedFlush) {
        LambdaQueryWrapper<SaleReturnDoc> wrapper = new LambdaQueryWrapper<>();
        // 单据归属：只允许看到自己经手/无归属的历史单据（他人单据按权限码放开）
        applyDocOwnershipScope(wrapper);
        // 红冲过滤：退货单的「红冲」即已取消(4)单据，默认不显示，勾选「显示红冲」才纳入
        wrapper.ne(!Boolean.TRUE.equals(showRedFlush), SaleReturnDoc::getStatus, 4);
        wrapper.like(keyword != null, SaleReturnDoc::getReturnDocNo, keyword)
                .like(customerName != null, SaleReturnDoc::getCustomerName, customerName)
                .like(handlerName != null, SaleReturnDoc::getHandlerName, handlerName)
                .like(deptName != null, SaleReturnDoc::getDeptName, deptName)
                .like(warehouseName != null, SaleReturnDoc::getWarehouseName, warehouseName)
                .eq(status != null, SaleReturnDoc::getStatus, status)
                .eq(generateType != null, SaleReturnDoc::getGenerateType, generateType)
                .eq(settleStatus != null, SaleReturnDoc::getSettleStatus, settleStatus)
                .ge(printCount != null, SaleReturnDoc::getPrintCount, printCount)
                .ge(startDate != null && !startDate.isEmpty(), SaleReturnDoc::getOrderDate, parseLocalDate(startDate))
                .le(endDate != null && !endDate.isEmpty(), SaleReturnDoc::getOrderDate, parseLocalDate(endDate))
                .like(creatorName != null, SaleReturnDoc::getCreatorName, creatorName)
                .like(bookkeeperName != null, SaleReturnDoc::getBookkeeperName, bookkeeperName)
                .like(auditorName != null, SaleReturnDoc::getAuditorName, auditorName)
                .eq(submitBy != null, SaleReturnDoc::getSubmitBy, submitBy)
                .eq(productLineAttr != null, SaleReturnDoc::getProductLineAttr, productLineAttr)
                .like(remark != null, SaleReturnDoc::getRemark, remark)
                .like(summary != null, SaleReturnDoc::getSummary, summary)
                .eq(deliveryMethod != null, SaleReturnDoc::getDeliveryMethod, deliveryMethod)
                .eq(extNum1 != null, SaleReturnDoc::getExtNum1, extNum1)
                .eq(extNum2 != null, SaleReturnDoc::getExtNum2, extNum2)
                .like(extText1 != null, SaleReturnDoc::getExtText1, extText1)
                .like(extText2 != null, SaleReturnDoc::getExtText2, extText2)
                .like(extText3 != null, SaleReturnDoc::getExtText3, extText3)
                .like(contactName != null, SaleReturnDoc::getContactName, contactName)
                .like(contactPhone != null, SaleReturnDoc::getContactPhone, contactPhone)
                .like(contactAddress != null, SaleReturnDoc::getContactAddress, contactAddress)
                .ge(auditTime != null && !auditTime.isEmpty(), SaleReturnDoc::getAuditTime, parseLocalDateTime(auditTime))
                .eq(salesType != null, SaleReturnDoc::getSalesType, salesType)
                .like(receiverName != null, SaleReturnDoc::getReceiverName, receiverName)
                .like(logisticsCompany != null, SaleReturnDoc::getLogisticsCompany, logisticsCompany)
                .like(waybillNo != null, SaleReturnDoc::getWaybillNo, waybillNo)
                .eq(region != null, SaleReturnDoc::getRegion, region)
                .orderByDesc(SaleReturnDoc::getCreateTime).orderByDesc(SaleReturnDoc::getId);
        // 明细维度条件（商品/明细备注/商品分类）：按明细表 EXISTS 下推，避免参数空转
        if (productName != null && !productName.isEmpty()) {
            wrapper.apply("EXISTS (SELECT 1 FROM erp_sale_return_doc_item i "
                    + "WHERE i.return_doc_id = erp_sale_return_doc.id AND i.deleted = 0 "
                    + "AND i.product_name LIKE CONCAT('%', {0}, '%'))", productName);
        }
        if (itemRemark != null && !itemRemark.isEmpty()) {
            wrapper.apply("EXISTS (SELECT 1 FROM erp_sale_return_doc_item i "
                    + "WHERE i.return_doc_id = erp_sale_return_doc.id AND i.deleted = 0 "
                    + "AND i.item_remark LIKE CONCAT('%', {0}, '%'))", itemRemark);
        }
        if (categoryId != null) {
            wrapper.apply("EXISTS (SELECT 1 FROM erp_sale_return_doc_item i "
                    + "JOIN erp_product p ON p.id = i.product_id "
                    + "WHERE i.return_doc_id = erp_sale_return_doc.id AND i.deleted = 0 AND p.category_id = {0})", categoryId);
        }
        return this.page(new Page<>(pageNum, pageSize), wrapper);
    }

    @Override
    public List<SaleReturnDoc> exportList(String keyword, String customerName, Integer status) {
        // 基础导出权是前提：没有 doc:export 时，连自己的单据也不允许导出
        if (!docOwnershipGuard.canExportBasic()) {
            throw BusinessException.forbidden("无权导出单据");
        }
        LambdaQueryWrapper<SaleReturnDoc> wrapper = new LambdaQueryWrapper<>();
        applyDocOwnershipScope(wrapper);
        // 导出范围：无 doc:export-others 时只导出本人/无归属单据（查看权限不放宽导出）
        if (!docOwnershipGuard.canExportOthers()) {
            applyDocExportScope(wrapper);
        }
        wrapper.like(keyword != null, SaleReturnDoc::getReturnDocNo, keyword)
                .like(customerName != null, SaleReturnDoc::getCustomerName, customerName)
                .eq(status != null, SaleReturnDoc::getStatus, status);
        // 无范围条件时全表导出：先 count 拦住超限，避免整表读进内存（阈值 50000，与全站 export 口径一致）
        long exportCount = count(wrapper);
        cn.aiedge.common.utils.BatchIds.requireInLimit(exportCount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) exportCount);
        wrapper.orderByDesc(SaleReturnDoc::getCreateTime).orderByDesc(SaleReturnDoc::getId);
        return this.baseMapper.selectList(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int batchApprove(List<Long> ids, String note) {
        int count = 0;
        for (Long id : ids) {
            try {
                approve(id, note);
                count++;
            } catch (RuntimeException e) {
                log.warn("批量审批跳过ID " + id + ": " + e.getMessage());
            }
        }
        return count;
    }

    @Override
    public List<SaleReturnDoc> listByCustomerId(Long customerId) {
        return this.lambdaQuery()
                .eq(SaleReturnDoc::getCustomerId, customerId)
                .orderByDesc(SaleReturnDoc::getCreateTime).orderByDesc(SaleReturnDoc::getId)
                .list();
    }

    @Override
    public String generateReturnDocNo() {
        // 后端号段：XSTHD-yyyyMMdd-0001，按当天已存在最大单号自增（去随机，避免撞唯一索引与不可读）
        String prefix = "XSTHD-" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + "-";
        String lastNo = this.baseMapper.selectLastReturnDocNo(prefix);
        int seq = 1;
        if (lastNo != null && lastNo.length() > prefix.length()) {
            try {
                seq = Integer.parseInt(lastNo.substring(prefix.length())) + 1;
            } catch (NumberFormatException e) {
                log.warn("历史单号后缀非数字，号段从1重新开始: " + lastNo);
            }
        }
        return prefix + String.format("%04d", seq);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDoc createReturnDoc(SaleReturnDoc returnDoc) {
        Long userId = StpUtil.getLoginIdAsLong();

        // 校验退货数量不超过退货申请数量
        if (returnDoc.getReturnApplyId() != null) {
            validateReturnApplyQuantities(returnDoc.getReturnApplyId(), returnDoc.getItems(), null);
        }

        // 租户从 Sa-Token Session 解析（StpUtil.getExtra 需 sa-token-jwt 插件）；
        // 上下文不可用时置空，由多租户拦截器在 insert 时统一注入
        returnDoc.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());
        // 单号来自后端号段 /next-no，前端原样传入则保留；未传时兜底自动生成
        if (returnDoc.getReturnDocNo() == null || returnDoc.getReturnDocNo().isBlank()) {
            returnDoc.setReturnDocNo(generateReturnDocNo());
        }
        // 保存草稿(0) / 直接提交审批(1)；进入审核中时记录提交人与提交时间
        Integer status = returnDoc.getStatus();
        if (status == null || (status != 0 && status != 1)) {
            status = 0;
        }
        returnDoc.setStatus(status);
        if (status == 1) {
            returnDoc.setSubmitBy(userId);
            returnDoc.setSubmitTime(LocalDateTime.now());
        }
        returnDoc.setCreateTime(LocalDateTime.now());
        returnDoc.setCreateBy(userId);
        if (!StringUtils.hasText(returnDoc.getCreatorName())) {
            returnDoc.setCreatorName(currentUserName());
        }
        this.save(returnDoc);

        // 保存明细
        if (returnDoc.getItems() != null && !returnDoc.getItems().isEmpty()) {
            for (int i = 0; i < returnDoc.getItems().size(); i++) {
                SaleReturnDocItem item = returnDoc.getItems().get(i);
                item.setTenantId(returnDoc.getTenantId());
                item.setReturnDocId(returnDoc.getId());
                item.setLineNo(i + 1);
                item.setCreateTime(LocalDateTime.now());
                item.setCreateBy(userId);
                saleReturnDocItemMapper.insert(item);
            }
        }

        calculateTotals(returnDoc.getId());

        // 返回落库后的完整单据（含明细与汇总金额），避免调用方拿到未回填的对象
        return this.getByIdWithItems(returnDoc.getId());
    }

    /** 当前操作员显示名（昵称 → 用户名 → 系统），避免会话缺字段时抛异常 */
    private String currentUserName() {
        try {
            if (StpUtil.isLogin()) {
                Object nickname = StpUtil.getSession().get("nickname");
                if (nickname != null && !nickname.toString().isBlank()) {
                    return nickname.toString();
                }
            }
        } catch (Exception ignored) {
            // 会话不可用时降级
        }
        String username = SecurityUtils.getCurrentUsername();
        return username != null && !username.isBlank() ? username : "系统";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDoc updateReturnDoc(SaleReturnDoc returnDoc) {
        SaleReturnDoc existing = this.getById(returnDoc.getId());
        if (existing == null) {
            throw BusinessException.badRequest("退货单不存在");
        }
        if (existing.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的退货单可以编辑");
        }
        // 他人草稿：默认不可改，需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(existing.getCreateBy())) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }

        // 校验退货数量不超过退货申请数量
        Long returnApplyId = returnDoc.getReturnApplyId() != null ? returnDoc.getReturnApplyId() : existing.getReturnApplyId();
        if (returnApplyId != null) {
            validateReturnApplyQuantities(returnApplyId, returnDoc.getItems(), returnDoc.getId());
        }

        returnDoc.setUpdateTime(LocalDateTime.now());
        returnDoc.setUpdateBy(StpUtil.getLoginIdAsLong());
        // 归属字段不接受前端改写，避免把单据「过户」给他人绕过归属校验
        returnDoc.setCreateBy(existing.getCreateBy());
        // 草稿编辑后直接提交：记录提交人与提交时间
        if (returnDoc.getStatus() != null && returnDoc.getStatus() == 1) {
            returnDoc.setSubmitBy(StpUtil.getLoginIdAsLong());
            returnDoc.setSubmitTime(LocalDateTime.now());
        }
        this.updateById(returnDoc);

        // 更新明细：先删除旧的，再插入新的
        saleReturnDocItemMapper.delete(
                new LambdaQueryWrapper<SaleReturnDocItem>()
                        .eq(SaleReturnDocItem::getReturnDocId, returnDoc.getId())
        );

        if (returnDoc.getItems() != null && !returnDoc.getItems().isEmpty()) {
            for (int i = 0; i < returnDoc.getItems().size(); i++) {
                SaleReturnDocItem item = returnDoc.getItems().get(i);
                item.setId(null);
                item.setTenantId(existing.getTenantId());
                item.setReturnDocId(returnDoc.getId());
                item.setLineNo(i + 1);
                item.setCreateTime(LocalDateTime.now());
                item.setCreateBy(StpUtil.getLoginIdAsLong());
                saleReturnDocItemMapper.insert(item);
            }
        }

        calculateTotals(returnDoc.getId());

        return this.getByIdWithItems(returnDoc.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDoc submitForApproval(Long returnDocId) {
        SaleReturnDoc returnDoc = this.getById(returnDocId);
        if (returnDoc == null) {
            throw BusinessException.badRequest("退货单不存在");
        }
        if (returnDoc.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的退货单可以提交审批");
        }
        // 提交他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(returnDoc.getCreateBy())) {
            throw BusinessException.forbidden("无权提交他人的草稿");
        }

        returnDoc.setStatus(1);
        returnDoc.setSubmitBy(StpUtil.getLoginIdAsLong());
        returnDoc.setSubmitTime(LocalDateTime.now());
        returnDoc.setUpdateTime(LocalDateTime.now());
        this.updateById(returnDoc);
        return returnDoc;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDoc approve(Long returnDocId, String note) {
        SaleReturnDoc returnDoc = this.getById(returnDocId);
        if (returnDoc == null) {
            throw BusinessException.badRequest("退货单不存在");
        }
        if (returnDoc.getStatus() != 1) {
            throw BusinessException.badRequest("只有待审批状态的退货单可以审批");
        }

        String operator = currentUserName();
        long auditorId = StpUtil.getLoginIdAsLong();
        LocalDateTime now = LocalDateTime.now();
        // 条件更新：并发重复审批只有一个事务能命中，避免重复入库/重复生成冲销凭证
        boolean approved = this.update(new LambdaUpdateWrapper<SaleReturnDoc>()
                .eq(SaleReturnDoc::getId, returnDocId)
                .eq(SaleReturnDoc::getStatus, 1)
                .set(SaleReturnDoc::getStatus, 2)
                .set(SaleReturnDoc::getApprovedBy, auditorId)
                .set(SaleReturnDoc::getApprovedTime, now)
                .set(SaleReturnDoc::getApprovedNote, note)
                .set(SaleReturnDoc::getAuditor, operator)
                .set(SaleReturnDoc::getAuditorId, auditorId)
                .set(SaleReturnDoc::getAuditorName, operator)
                .set(SaleReturnDoc::getAuditTime, now)
                .set(SaleReturnDoc::getUpdateTime, now));
        if (!approved) {
            throw BusinessException.badRequest("退货单已被他人审批，请刷新后重试");
        }
        returnDoc.setStatus(2);
        returnDoc.setApprovedBy(auditorId);
        returnDoc.setApprovedTime(now);
        returnDoc.setApprovedNote(note);
        returnDoc.setAuditor(operator);
        returnDoc.setAuditorId(auditorId);
        returnDoc.setAuditorName(operator);
        returnDoc.setAuditTime(now);
        returnDoc.setUpdateTime(now);

        // 审核通过即真实业务闭环：退货入库回写库存 + 生成冲销凭证
        // 幂等：bookkeepingTime 已存在说明已过账，跳过（重复审核已被状态机拦截）
        if (returnDoc.getBookkeepingTime() == null) {
            applyStockIncrease(returnDoc);
            String voucherNo = salesAccountingService.createSaleReturnDocVoucher(
                    returnDoc.getId(), returnDoc.getReturnDocNo(), returnDoc.getCustomerId(),
                    returnDoc.getCustomerName(), calcCostedAmount(returnDoc), calcCostAmount(returnDoc.getId()),
                    returnDoc.getOrgId());
            if (voucherNo != null && !voucherNo.isEmpty()) {
                returnDoc.setBookkeepingTime(LocalDateTime.now());
                returnDoc.setBookkeeperName(operator);
                this.updateById(returnDoc);
            }
        }

        // 收货确认：回写退货申请的 已收/未收 数量与状态（《物流退货收货》跟踪口径的唯一数据来源）
        writebackReturnApplyReceived(returnDoc.getReturnApplyId());

        return returnDoc;
    }

    /**
     * 审核通过后回写库存（退货入库增加）。
     * <p>发布 {@link InventoryChangeEvent}，由 WMS {@code InventoryService} 统一过账——
     * 库存唯一写入口，ERP 侧不直写 erp_stock。</p>
     */
    private void applyStockIncrease(SaleReturnDoc returnDoc) {
        if (returnDoc.getWarehouseId() == null) {
            throw BusinessException.badRequest("退货单未指定入库仓库，无法回写库存");
        }
        List<SaleReturnDocItem> items = getItems(returnDoc.getId());
        boolean anyApplied = false;
        // 单据内一次预取商品档案，避免逐行 N+1；校验在明细循环内、发事件前完成。
        java.util.Map<Long, Product> products = productFeatureValidator.prefetch(
                items.stream().map(SaleReturnDocItem::getProductId).toList());
        for (SaleReturnDocItem item : items) {
            BigDecimal qty = item.getReturnQuantity();
            if (item.getProductId() == null || qty == null || qty.signum() <= 0) {
                continue;
            }
            productFeatureValidator.validateStockMovement(
                    products.get(item.getProductId()), item.getBatchBarcode(),
                    item.getProductionDate() == null ? null : item.getProductionDate().toLocalDate(),
                    item.getExpiryDate() == null ? null : item.getExpiryDate().toLocalDate(),
                    "销售退货入库");
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    InventoryChangeEvent.ChangeType.INCREASE, item.getProductId(), returnDoc.getWarehouseId(), null,
                    item.getBatchBarcode(), qty, "SALE_RETURN_DOC", returnDoc.getId(), item.getId(),
                    returnDoc.getReturnDocNo(),
                    returnDoc.getHandlerId(), returnDoc.getHandlerName(),
                    // 退货入库按「原出库成本价」回层（明细的 ref_cost_price），
                    // 否则退货会把商品按 0 成本补回库存、稀释移动平均（审计 A2）
                    item.getRefCostPrice(),
                    item.getProductionDate() == null ? null : item.getProductionDate().toLocalDate(),
                    item.getExpiryDate() == null ? null : item.getExpiryDate().toLocalDate()));
            log.info("销售退货单审核触发库存入账: returnDocNo=" + returnDoc.getReturnDocNo()
                    + ", productId=" + item.getProductId() + ", qty=" + qty);
            anyApplied = true;
        }
        if (!anyApplied) {
            throw BusinessException.badRequest("退货单无有效退货明细，无法回写库存");
        }
    }

    /**
     * 取消已记账单据时冲回库存（与 {@link #applyStockIncrease} 对称）
     */
    private void applyStockDecrease(SaleReturnDoc returnDoc) {
        if (returnDoc.getWarehouseId() == null) {
            return;
        }
        for (SaleReturnDocItem item : getItems(returnDoc.getId())) {
            BigDecimal qty = item.getReturnQuantity();
            if (item.getProductId() == null || qty == null || qty.signum() <= 0) {
                continue;
            }
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    InventoryChangeEvent.ChangeType.DECREASE, item.getProductId(), returnDoc.getWarehouseId(), null,
                    item.getBatchBarcode(), qty, "SALE_RETURN_DOC_CANCEL", returnDoc.getId(), item.getId(),
                    returnDoc.getReturnDocNo(),
                    returnDoc.getHandlerId(), returnDoc.getHandlerName(),
                    // 取消回冲：只减数量，不动移动平均单价
                    null,
                    item.getProductionDate() == null ? null : item.getProductionDate().toLocalDate(),
                    item.getExpiryDate() == null ? null : item.getExpiryDate().toLocalDate()));
            log.info("销售退货单取消触发库存回冲: returnDocNo=" + returnDoc.getReturnDocNo()
                    + ", productId=" + item.getProductId() + ", qty=" + qty);
        }
    }

    /**
     * 退货记账金额（含税冲减额）：优先取本单金额，回退到折后金额/商品金额。
     * <p>与列表「本单金额」列口径一致，避免用明细裸乘口径导致与展示金额不符。</p>
     */
    private BigDecimal calcCostedAmount(SaleReturnDoc returnDoc) {
        BigDecimal amount = returnDoc.getBillAmount();
        if (amount == null || amount.signum() <= 0) {
            amount = returnDoc.getDiscountBillAmount();
        }
        if (amount == null || amount.signum() <= 0) {
            amount = returnDoc.getTotalAmount();
        }
        return amount;
    }

    /** 退货成本合计（明细参考成本金额之和），无成本数据时返回 null */
    private BigDecimal calcCostAmount(Long returnDocId) {
        BigDecimal cost = getItems(returnDocId).stream()
                .map(SaleReturnDocItem::getRefCostAmount)
                .filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return cost.signum() > 0 ? cost : null;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDoc reject(Long returnDocId, String reason) {
        SaleReturnDoc returnDoc = this.getById(returnDocId);
        if (returnDoc == null) {
            throw BusinessException.badRequest("退货单不存在");
        }
        if (returnDoc.getStatus() != 1) {
            throw BusinessException.badRequest("只有待审批状态的退货单可以拒绝");
        }

        LocalDateTime now = LocalDateTime.now();
        boolean rejected = this.update(new LambdaUpdateWrapper<SaleReturnDoc>()
                .eq(SaleReturnDoc::getId, returnDocId)
                .eq(SaleReturnDoc::getStatus, 1)
                .set(SaleReturnDoc::getStatus, 0)
                .set(SaleReturnDoc::getApprovedNote, reason)
                .set(SaleReturnDoc::getUpdateTime, now));
        if (!rejected) {
            throw BusinessException.badRequest("退货单已被他人处理，请刷新后重试");
        }
        returnDoc.setStatus(0);
        returnDoc.setApprovedNote(reason);
        returnDoc.setUpdateTime(now);
        return returnDoc;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDoc complete(Long returnDocId) {
        SaleReturnDoc returnDoc = this.getById(returnDocId);
        if (returnDoc == null) {
            throw BusinessException.badRequest("退货单不存在");
        }
        if (returnDoc.getStatus() != 2) {
            throw BusinessException.badRequest("只有已审批状态的退货单可以完成");
        }

        returnDoc.setStatus(3);
        returnDoc.setUpdateTime(LocalDateTime.now());
        this.updateById(returnDoc);
        return returnDoc;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDoc cancel(Long returnDocId, String reason) {
        SaleReturnDoc returnDoc = this.getById(returnDocId);
        if (returnDoc == null) {
            throw BusinessException.badRequest("退货单不存在");
        }
        if (returnDoc.getStatus() == 3) {
            throw BusinessException.badRequest("已完成的退货单不能取消");
        }
        if (returnDoc.getStatus() == 4) {
            throw BusinessException.badRequest("已取消的退货单不能重复取消");
        }

        // 已记账单据取消：冲回库存 + 生成反向凭证，保持账实一致
        if (returnDoc.getBookkeepingTime() != null) {
            applyStockDecrease(returnDoc);
            salesAccountingService.createSaleReturnDocReverseVoucher(
                    returnDoc.getId(), returnDoc.getReturnDocNo(), returnDoc.getCustomerId(),
                    returnDoc.getCustomerName(), calcCostedAmount(returnDoc), calcCostAmount(returnDoc.getId()),
                    returnDoc.getOrgId());
        }

        returnDoc.setStatus(4);
        // 取消原因写入内部备注：不覆盖用户录入的「单据备注」，避免取消动作造成备注数据丢失
        if (StringUtils.hasText(reason)) {
            String existing = returnDoc.getInternalNote();
            returnDoc.setInternalNote("取消原因：" + reason + (StringUtils.hasText(existing) ? "；" + existing : ""));
        }
        returnDoc.setUpdateTime(LocalDateTime.now());
        this.updateById(returnDoc);

        // 取消后重算退货申请收货进度（已取消单据不再计入已收数量，未收数量自动回升）
        writebackReturnApplyReceived(returnDoc.getReturnApplyId());

        return returnDoc;
    }

    @Override
    public List<SaleReturnDocItem> getItems(Long returnDocId) {
        return saleReturnDocItemMapper.selectList(
                new LambdaQueryWrapper<SaleReturnDocItem>()
                        .eq(SaleReturnDocItem::getReturnDocId, returnDocId)
                        .orderByAsc(SaleReturnDocItem::getLineNo)
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDocItem addItem(Long returnDocId, SaleReturnDocItem item) {
        SaleReturnDoc returnDoc = this.getById(returnDocId);
        if (returnDoc == null) {
            throw BusinessException.badRequest("退货单不存在");
        }
        if (returnDoc.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的退货单可以添加明细");
        }

        Long userId = StpUtil.getLoginIdAsLong();
        item.setTenantId(returnDoc.getTenantId());
        item.setReturnDocId(returnDocId);
        item.setCreateTime(LocalDateTime.now());
        item.setCreateBy(userId);
        saleReturnDocItemMapper.insert(item);

        calculateTotals(returnDocId);

        return item;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SaleReturnDocItem updateItem(Long itemId, SaleReturnDocItem item) {
        SaleReturnDocItem existing = saleReturnDocItemMapper.selectById(itemId);
        if (existing == null) {
            throw BusinessException.badRequest("退货明细不存在");
        }

        SaleReturnDoc returnDoc = this.getById(existing.getReturnDocId());
        if (returnDoc.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的退货单可以修改明细");
        }

        existing.setProductId(item.getProductId());
        existing.setProductName(item.getProductName());
        existing.setProductCode(item.getProductCode());
        existing.setReturnQuantity(item.getReturnQuantity());
        existing.setUnitPrice(item.getUnitPrice());
        existing.setLineAmount(item.getLineAmount());
        existing.setDiscountRate(item.getDiscountRate());
        existing.setDiscountedPrice(item.getDiscountedPrice());
        existing.setDiscountedAmount(item.getDiscountedAmount());
        existing.setWeight(item.getWeight());
        existing.setVolume(item.getVolume());
        existing.setIsGift(item.getIsGift());
        existing.setProductLineAttr(item.getProductLineAttr());
        existing.setRemark(item.getRemark());
        existing.setItemRemark(item.getItemRemark());
        existing.setUpdateTime(LocalDateTime.now());
        saleReturnDocItemMapper.updateById(existing);

        calculateTotals(existing.getReturnDocId());

        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeItem(Long itemId) {
        SaleReturnDocItem item = saleReturnDocItemMapper.selectById(itemId);
        if (item == null) {
            throw BusinessException.badRequest("退货明细不存在");
        }

        SaleReturnDoc returnDoc = this.getById(item.getReturnDocId());
        if (returnDoc.getStatus() != 0) {
            throw BusinessException.badRequest("只有草稿状态的退货单可以删除明细");
        }

        saleReturnDocItemMapper.deleteById(itemId);

        calculateTotals(item.getReturnDocId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteReturnDoc(Long returnDocId) {
        SaleReturnDoc returnDoc = this.getById(returnDocId);
        if (returnDoc == null) {
            throw BusinessException.notFound("退货单不存在");
        }
        // 只有草稿可删：单据一旦提交/审核，已经参与库存回减与应收冲销，删除即数据错乱
        if (!Integer.valueOf(0).equals(returnDoc.getStatus())) {
            throw BusinessException.badRequest(
                    "只有草稿状态的退货单才能删除，当前状态: " + statusText(returnDoc.getStatus()));
        }
        // 删除他人草稿等同于修改他人草稿
        if (!docOwnershipGuard.canEditDraft(returnDoc.getCreateBy())) {
            throw BusinessException.forbidden("无权删除他人的草稿");
        }
        // 级联软删明细，避免主表删除后留下孤儿明细
        LambdaQueryWrapper<SaleReturnDocItem> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SaleReturnDocItem::getReturnDocId, returnDocId);
        saleReturnDocItemMapper.delete(wrapper);
        removeById(returnDocId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteReturnDocs(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        for (Long id : ids) {
            deleteReturnDoc(id);
        }
        return true;
    }

    /** 删除失败文案里的状态描述（与前端 STATUS_MAP 同一口径） */
    private String statusText(Integer status) {
        if (status == null) {
            return "未知";
        }
        switch (status) {
            case 0: return "草稿";
            case 1: return "待审核";
            case 2: return "已审核";
            case 3: return "已完成";
            case 4: return "已取消";
            default: return "未知(" + status + ")";
        }
    }

    @Override
    public Page<Map<String, Object>> pageDetail(
            String keyword, Long customerId, Long warehouseId, Integer status,
            String returnDocNo, String productName, Long handlerId, String deptName,
            String settleStatus, String salesType, String productLineAttr,
            String itemRemark, String startDate, String endDate,
            int pageNum, int pageSize,
            String creatorName, String auditorName, String remark,
            Boolean isGift, String auditTime) {

        Page<Map<String, Object>> page = new Page<>(pageNum, pageSize);
        QueryWrapper<SaleReturnDoc> wrapper = new QueryWrapper<>();

        // 主表条件
        wrapper.eq("r.deleted", 0);
        // 单据归属（明细视图自定义 SQL，主表别名为 r）：与他人草稿/单据的权限口径与列表一致
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (!(viewOthers && viewOthersDraft)) {
            Long me = SecurityUtils.getCurrentUserId();
            wrapper.and(w -> {
                w.isNull("r.create_by");
                if (me != null) {
                    w.or().eq("r.create_by", me);
                }
                if (viewOthersDraft) {
                    w.or().eq("r.status", STATUS_DRAFT);
                }
                if (viewOthers) {
                    w.or().ne("r.status", STATUS_DRAFT);
                }
            });
        }
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.like("r.return_doc_no", keyword);
        }
        if (customerId != null) {
            wrapper.eq("r.customer_id", customerId);
        }
        if (warehouseId != null) {
            wrapper.eq("r.warehouse_id", warehouseId);
        }
        if (status != null) {
            wrapper.eq("r.status", status);
        }
        if (returnDocNo != null && !returnDocNo.isEmpty()) {
            wrapper.like("r.return_doc_no", returnDocNo);
        }
        if (handlerId != null) {
            wrapper.eq("r.handler_id", handlerId);
        }
        if (deptName != null && !deptName.isEmpty()) {
            wrapper.like("r.dept_name", deptName);
        }
        if (settleStatus != null && !settleStatus.isEmpty()) {
            wrapper.eq("r.settle_status", settleStatus);
        }
        if (salesType != null && !salesType.isEmpty()) {
            wrapper.eq("r.sales_type", salesType);
        }
        if (startDate != null && !startDate.isEmpty()) {
            wrapper.ge("r.order_date", parseLocalDate(startDate));
        }
        if (endDate != null && !endDate.isEmpty()) {
            wrapper.le("r.order_date", parseLocalDate(endDate));
        }
        if (creatorName != null && !creatorName.isEmpty()) {
            wrapper.like("r.creator_name", creatorName);
        }
        if (auditorName != null && !auditorName.isEmpty()) {
            wrapper.like("r.auditor_name", auditorName);
        }
        if (remark != null && !remark.isEmpty()) {
            wrapper.like("r.remark", remark);
        }
        if (auditTime != null && !auditTime.isEmpty()) {
            wrapper.ge("r.audit_time", parseLocalDateTime(auditTime));
        }

        // 明细表条件
        if (productName != null && !productName.isEmpty()) {
            wrapper.like("i.product_name", productName);
        }
        if (productLineAttr != null && !productLineAttr.isEmpty()) {
            wrapper.eq("i.product_line_attr", productLineAttr);
        }
        if (itemRemark != null && !itemRemark.isEmpty()) {
            wrapper.like("i.item_remark", itemRemark);
        }
        if (isGift != null) {
            wrapper.eq("i.is_gift", isGift);
        }

        // 排序
        return this.baseMapper.selectPageDetail(page, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void calculateTotals(Long returnDocId) {
        List<SaleReturnDocItem> items = getItems(returnDocId);

        BigDecimal totalQuantity = items.stream()
                .map(SaleReturnDocItem::getReturnQuantity)
                .filter(q -> q != null)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal totalAmount = items.stream()
                .map(i -> {
                    BigDecimal qty = i.getReturnQuantity() != null ? i.getReturnQuantity() : BigDecimal.ZERO;
                    BigDecimal price = i.getUnitPrice() != null ? i.getUnitPrice() : BigDecimal.ZERO;
                    return qty.multiply(price);
                })
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal totalWeight = items.stream()
                .map(SaleReturnDocItem::getWeight)
                .filter(w -> w != null)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal totalVolume = items.stream()
                .map(SaleReturnDocItem::getVolume)
                .filter(v -> v != null)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal discountBillAmount = items.stream()
                .map(i -> {
                    if (i.getDiscountedAmount() != null && i.getDiscountedAmount().compareTo(BigDecimal.ZERO) != 0) {
                        return i.getDiscountedAmount();
                    }
                    // 如果没有折后金额，用数量×折后单价
                    BigDecimal qty = i.getReturnQuantity() != null ? i.getReturnQuantity() : BigDecimal.ZERO;
                    BigDecimal discountedPrice = i.getDiscountedPrice() != null ? i.getDiscountedPrice() : i.getUnitPrice();
                    return qty.multiply(discountedPrice != null ? discountedPrice : BigDecimal.ZERO);
                })
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        SaleReturnDoc returnDoc = this.getById(returnDocId);
        if (returnDoc != null) {
            returnDoc.setTotalQuantity(totalQuantity);
            returnDoc.setReturnQuantityTotal(totalQuantity);
            returnDoc.setTotalAmount(totalAmount);
            returnDoc.setProductAmount(totalAmount);
            returnDoc.setBillAmount(totalAmount);
            returnDoc.setDiscountBillAmount(discountBillAmount);
            returnDoc.setTotalWeight(totalWeight);
            returnDoc.setTotalVolume(totalVolume);
            returnDoc.setProductLineCount(items.size());
            returnDoc.setUpdateTime(LocalDateTime.now());
            this.updateById(returnDoc);
        }
    }

    private java.sql.Timestamp parseLocalDate(String dateString) {
        if (dateString == null || dateString.isEmpty()) {
            return null;
        }
        try {
            return java.sql.Timestamp.valueOf(LocalDate.parse(dateString).atStartOfDay());
        } catch (DateTimeParseException e) {
            try {
                return java.sql.Timestamp.valueOf(LocalDateTime.parse(dateString));
            } catch (DateTimeParseException ex) {
                throw new IllegalArgumentException("Invalid date format: " + dateString + ". Expected format: yyyy-MM-dd or yyyy-MM-dd HH:mm:ss");
            }
        }
    }

    private java.sql.Timestamp parseLocalDateTime(String dateTimeString) {
        if (dateTimeString == null || dateTimeString.isEmpty()) {
            return null;
        }
        try {
            return java.sql.Timestamp.valueOf(LocalDateTime.parse(dateTimeString));
        } catch (DateTimeParseException e) {
            try {
                return java.sql.Timestamp.valueOf(LocalDate.parse(dateTimeString).atStartOfDay());
            } catch (DateTimeParseException ex) {
                throw new IllegalArgumentException("Invalid datetime format: " + dateTimeString + ". Expected format: yyyy-MM-dd HH:mm:ss");
            }
        }
    }

    /**
     * 校验退货单明细数量不超过退货申请单数量
     * 当退货单关联了退货申请时调用
     */
    private void validateReturnApplyQuantities(Long returnApplyId, List<SaleReturnDocItem> docItems, Long excludeDocId) {
        if (returnApplyId == null || docItems == null || docItems.isEmpty()) {
            return;
        }

        SaleReturn returnApply = saleReturnService.getById(returnApplyId);
        if (returnApply == null) {
            throw BusinessException.badRequest("关联的退货申请单不存在，ID: " + returnApplyId);
        }

        // 获取退货申请单明细
        List<SaleReturnItem> applyItems = saleReturnService.getItems(returnApplyId);
        if (applyItems == null || applyItems.isEmpty()) {
            return;
        }

        // 查询同一退货申请已关联的其他退货单明细数量（排除当前单据）
        LambdaQueryWrapper<SaleReturnDoc> existDocWrapper = new LambdaQueryWrapper<>();
        existDocWrapper.eq(SaleReturnDoc::getReturnApplyId, returnApplyId)
                .ne(excludeDocId != null, SaleReturnDoc::getId, excludeDocId);
        List<SaleReturnDoc> existDocs = this.list(existDocWrapper);

        // 统计已退货数量（按productId）
        Map<Long, BigDecimal> alreadyReturned = new java.util.HashMap<>();
        for (SaleReturnDoc existDoc : existDocs) {
            List<SaleReturnDocItem> existItems = getItems(existDoc.getId());
            for (SaleReturnDocItem item : existItems) {
                if (item.getProductId() != null && item.getReturnQuantity() != null) {
                    alreadyReturned.merge(item.getProductId(), item.getReturnQuantity(), BigDecimal::add);
                }
            }
        }

        // 校验每个明细行
        for (SaleReturnDocItem docItem : docItems) {
            if (docItem.getProductId() == null || docItem.getReturnQuantity() == null) {
                continue;
            }

            // 在退货申请明细中找到对应产品
            SaleReturnItem applyItem = applyItems.stream()
                    .filter(ai -> ai.getProductId() != null && ai.getProductId().equals(docItem.getProductId()))
                    .findFirst()
                    .orElse(null);

            if (applyItem == null || applyItem.getReturnQuantity() == null) {
                continue; // 申请单中没有该产品行，跳过
            }

            BigDecimal appliedQty = applyItem.getReturnQuantity();
            BigDecimal alreadyReturnedQty = alreadyReturned.getOrDefault(docItem.getProductId(), BigDecimal.ZERO);
            BigDecimal newReturnQty = docItem.getReturnQuantity();
            BigDecimal totalReturned = alreadyReturnedQty.add(newReturnQty);

            if (totalReturned.compareTo(appliedQty) > 0) {
                throw BusinessException.badRequest(String.format(
                        "商品 [%s] 退货数量 (%s) 超过退货申请数量 (%s)，已退货 %s",
                        docItem.getProductName(), totalReturned, appliedQty, alreadyReturnedQty));
            }
        }
    }

    /**
     * 收货确认回写退货申请（《物流退货收货》跟踪口径的唯一写入口）。
     * <p>汇总该申请下所有<b>已审批</b>退货单（status 2 已审批 / 3 已完成）的明细数量，
     * 按商品刷新申请明细与主表的 已收数量 / 未收数量，并推进全部收货的申请为「已完成」。
     * 退货单取消时同样调用此方法，已收数量随之下修、未收数量回升。</p>
     */
    private void writebackReturnApplyReceived(Long returnApplyId) {
        if (returnApplyId == null) {
            return;
        }

        LambdaQueryWrapper<SaleReturnDoc> docWrapper = new LambdaQueryWrapper<>();
        docWrapper.eq(SaleReturnDoc::getReturnApplyId, returnApplyId)
                .in(SaleReturnDoc::getStatus, 2, 3);
        List<SaleReturnDoc> relatedDocs = this.list(docWrapper);

        Map<Long, BigDecimal> receivedByProduct = new java.util.HashMap<>();
        for (SaleReturnDoc doc : relatedDocs) {
            for (SaleReturnDocItem item : getItems(doc.getId())) {
                if (item.getProductId() != null && item.getReturnQuantity() != null) {
                    receivedByProduct.merge(item.getProductId(), item.getReturnQuantity(), BigDecimal::add);
                }
            }
        }

        saleReturnService.writebackReceivedProgress(returnApplyId, receivedByProduct);
        log.info("退货申请 {} 收货回写：关联已审批退货单 {} 张，商品 {} 项",
                returnApplyId, relatedDocs.size(), receivedByProduct.size());
    }
}
