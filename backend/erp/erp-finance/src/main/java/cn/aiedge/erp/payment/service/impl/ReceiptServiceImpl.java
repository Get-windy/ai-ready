package cn.aiedge.erp.payment.service.impl;

import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.payment.dto.ReceiptItemDetailVO;
import cn.aiedge.erp.payment.entity.Receipt;
import cn.aiedge.erp.payment.entity.ReceiptItem;
import cn.aiedge.erp.payment.enums.ReceiptStatus;
import cn.aiedge.erp.payment.mapper.ReceiptItemMapper;
import cn.aiedge.erp.payment.mapper.ReceiptMapper;
import cn.aiedge.erp.payment.service.CapitalFlowService;
import cn.aiedge.erp.payment.service.ReceiptService;
import cn.aiedge.erp.payment.service.WriteOffService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReceiptServiceImpl extends ServiceImpl<ReceiptMapper, Receipt> implements ReceiptService {

    private final ReceiptItemMapper receiptItemMapper;
    private final CapitalFlowService capitalFlowService;
    private final WriteOffService writeOffService;
    /** 单据归属权限：默认只看自己经手的单据 */
    private final DocOwnershipGuard docOwnershipGuard;

    @Override
    public Receipt getByReceiptNo(String receiptNo) {
        return lambdaQuery()
                .eq(Receipt::getReceiptNo, receiptNo)
                .eq(Receipt::getDeleted, 0)
                .one();
    }

    @Override
    public Page<Receipt> pageList(String keyword, Long customerId, Long orderId, Integer status, String sourceType,
                                  String startDate, String endDate, String customerName, String handlerName,
                                  String departmentName, String creatorName, String bookkeeperName, String remark,
                                  int pageNum, int pageSize) {
        LambdaQueryWrapper<Receipt> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Receipt::getDeleted, 0);
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(Receipt::getReceiptNo, keyword)
                    .or().like(Receipt::getOrderNo, keyword)
                    .or().like(Receipt::getCustomerName, keyword));
        }
        if (customerId != null) {
            wrapper.eq(Receipt::getCustomerId, customerId);
        }
        if (orderId != null) {
            wrapper.eq(Receipt::getOrderId, orderId);
        }
        if (status != null) {
            wrapper.eq(Receipt::getStatus, status);
        }
        if (sourceType != null && !sourceType.isEmpty()) {
            wrapper.eq(Receipt::getSourceType, sourceType);
        }
        if (startDate != null && !startDate.isEmpty()) {
            wrapper.ge(Receipt::getReceiptDate, LocalDate.parse(startDate));
        }
        if (endDate != null && !endDate.isEmpty()) {
            wrapper.le(Receipt::getReceiptDate, LocalDate.parse(endDate));
        }
        if (customerName != null && !customerName.isEmpty()) {
            wrapper.like(Receipt::getCustomerName, customerName);
        }
        if (handlerName != null && !handlerName.isEmpty()) {
            wrapper.like(Receipt::getSalesPersonName, handlerName);
        }
        if (departmentName != null && !departmentName.isEmpty()) {
            wrapper.like(Receipt::getDepartmentName, departmentName);
        }
        if (creatorName != null && !creatorName.isEmpty()) {
            Long id = parseLongOrNull(creatorName);
            if (id != null) {
                wrapper.eq(Receipt::getCreateBy, id);
            }
        }
        if (bookkeeperName != null && !bookkeeperName.isEmpty()) {
            Long id = parseLongOrNull(bookkeeperName);
            if (id != null) {
                wrapper.eq(Receipt::getVerifiedBy, id);
            }
        }
        if (remark != null && !remark.isEmpty()) {
            wrapper.like(Receipt::getRemark, remark);
        }
        // 单据归属：默认只返回本人经手或无归属（历史）的收款单
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(Receipt::getCreateTime).orderByDesc(Receipt::getId);
        return page(new Page<>(pageNum, pageSize), wrapper);
    }

    @Override
    public Page<Receipt> pageListPending(String keyword, Long customerId, Long orderId, Integer status, String sourceType,
                                         String startDate, String endDate, String customerName, String handlerName,
                                         String departmentName, String creatorName, String bookkeeperName, String remark,
                                         String statuses, String receiptNo, String orderNo, String deliveryNo,
                                         String receiptAccount1, String receiptAccount2,
                                         int pageNum, int pageSize) {
        LambdaQueryWrapper<Receipt> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Receipt::getDeleted, 0);
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(Receipt::getReceiptNo, keyword)
                    .or().like(Receipt::getOrderNo, keyword)
                    .or().like(Receipt::getCustomerName, keyword));
        }
        if (customerId != null) {
            wrapper.eq(Receipt::getCustomerId, customerId);
        }
        if (orderId != null) {
            wrapper.eq(Receipt::getOrderId, orderId);
        }
        if (status != null) {
            wrapper.eq(Receipt::getStatus, status);
        }
        // 多状态（待核销/核销中等）→ IN 查询
        if (statuses != null && !statuses.isEmpty()) {
            List<Object> statusList = java.util.stream.Stream.of(statuses.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(Integer::valueOf)
                    .collect(Collectors.toList());
            if (!statusList.isEmpty()) {
                wrapper.in(Receipt::getStatus, statusList);
            }
        }
        if (sourceType != null && !sourceType.isEmpty()) {
            wrapper.eq(Receipt::getSourceType, sourceType);
        }
        if (startDate != null && !startDate.isEmpty()) {
            wrapper.ge(Receipt::getReceiptDate, LocalDate.parse(startDate));
        }
        if (endDate != null && !endDate.isEmpty()) {
            wrapper.le(Receipt::getReceiptDate, LocalDate.parse(endDate));
        }
        if (customerName != null && !customerName.isEmpty()) {
            wrapper.like(Receipt::getCustomerName, customerName);
        }
        if (handlerName != null && !handlerName.isEmpty()) {
            wrapper.like(Receipt::getSalesPersonName, handlerName);
        }
        if (departmentName != null && !departmentName.isEmpty()) {
            wrapper.like(Receipt::getDepartmentName, departmentName);
        }
        if (creatorName != null && !creatorName.isEmpty()) {
            Long id = parseLongOrNull(creatorName);
            if (id != null) {
                wrapper.eq(Receipt::getCreateBy, id);
            }
        }
        if (bookkeeperName != null && !bookkeeperName.isEmpty()) {
            Long id = parseLongOrNull(bookkeeperName);
            if (id != null) {
                wrapper.eq(Receipt::getVerifiedBy, id);
            }
        }
        if (remark != null && !remark.isEmpty()) {
            wrapper.like(Receipt::getRemark, remark);
        }
        if (receiptNo != null && !receiptNo.isEmpty()) {
            wrapper.like(Receipt::getReceiptNo, receiptNo);
        }
        if (orderNo != null && !orderNo.isEmpty()) {
            wrapper.like(Receipt::getOrderNo, orderNo);
        }
        if (deliveryNo != null && !deliveryNo.isEmpty()) {
            // 配送任务编号非收款单自身字段，暂不对账单过滤（数据链路拆分至配送模块）
            wrapper.eq(Receipt::getOrderNo, deliveryNo);
        }
        if (receiptAccount1 != null && !receiptAccount1.isEmpty()) {
            wrapper.and(w -> w.like(Receipt::getReceiptAccount1, receiptAccount1)
                    .or().like(Receipt::getReceiptAccount2, receiptAccount1)
                    .or().like(Receipt::getReceiptAccount3, receiptAccount1)
                    .or().like(Receipt::getReceiptAccount4, receiptAccount1));
        }
        if (receiptAccount2 != null && !receiptAccount2.isEmpty()) {
            wrapper.and(w -> w.like(Receipt::getReceiptAccount1, receiptAccount2)
                    .or().like(Receipt::getReceiptAccount2, receiptAccount2)
                    .or().like(Receipt::getReceiptAccount3, receiptAccount2)
                    .or().like(Receipt::getReceiptAccount4, receiptAccount2));
        }
        // 单据归属：默认只返回本人经手或无归属（历史）的收款单
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(Receipt::getCreateTime).orderByDesc(Receipt::getId);
        return page(new Page<>(pageNum, pageSize), wrapper);
    }

    @Override
    public Page<ReceiptItemDetailVO> pageDetail(Long receiptId, Long customerId, String keyword, Integer status,
                                                String tradeUnit, String sourceHandler, String settlementNo,
                                                String startDate, String endDate, int pageNum, int pageSize) {
        boolean hasReceiptFilter = receiptId != null || customerId != null || status != null
                || (startDate != null && !startDate.isEmpty()) || (endDate != null && !endDate.isEmpty());
        // 明细列表同样受单据归属约束：无筛选条件时也要先按归属圈定主单范围
        boolean ownershipScoped = needsDocOwnershipScope();
        List<Long> matchedReceiptIds = null;
        if (hasReceiptFilter || ownershipScoped) {
            LambdaQueryWrapper<Receipt> rw = new LambdaQueryWrapper<>();
            rw.eq(Receipt::getDeleted, 0);
            if (receiptId != null) rw.eq(Receipt::getId, receiptId);
            if (customerId != null) rw.eq(Receipt::getCustomerId, customerId);
            if (status != null) rw.eq(Receipt::getStatus, status);
            if (startDate != null && !startDate.isEmpty()) rw.ge(Receipt::getReceiptDate, LocalDate.parse(startDate));
            if (endDate != null && !endDate.isEmpty()) rw.le(Receipt::getReceiptDate, LocalDate.parse(endDate));
            applyDocOwnershipScope(rw);
            matchedReceiptIds = list(rw).stream().map(Receipt::getId).collect(Collectors.toList());
            if (matchedReceiptIds.isEmpty()) {
                return new Page<>(pageNum, pageSize, 0);
            }
            // 命中单据过多直接拒绝：下方按 matchedReceiptIds 一次性 IN 再交给数据库分页，分页语义决定无法拆批；
            // PostgreSQL 的 PreparedStatement 参数上限是 65535，超限会抛 PSQLException
            cn.aiedge.common.utils.BatchIds.requireInLimit(matchedReceiptIds.size());
        }
        LambdaQueryWrapper<ReceiptItem> iw = new LambdaQueryWrapper<>();
        iw.eq(ReceiptItem::getDeleted, 0);
        if (matchedReceiptIds != null) {
            iw.in(ReceiptItem::getReceiptId, matchedReceiptIds);
        }
        if (keyword != null && !keyword.isEmpty()) {
            iw.and(w -> w.like(ReceiptItem::getSettlementNo, keyword)
                    .or().like(ReceiptItem::getOrderNo, keyword)
                    .or().like(ReceiptItem::getInvoiceNo, keyword));
        }
        if (tradeUnit != null && !tradeUnit.isEmpty()) {
            iw.like(ReceiptItem::getTradeUnit, tradeUnit);
        }
        if (sourceHandler != null && !sourceHandler.isEmpty()) {
            iw.like(ReceiptItem::getSourceHandlerName, sourceHandler);
        }
        if (settlementNo != null && !settlementNo.isEmpty()) {
            iw.eq(ReceiptItem::getSettlementNo, settlementNo);
        }
        iw.orderByDesc(ReceiptItem::getCreateTime).orderByDesc(ReceiptItem::getId);
        Page<ReceiptItem> itemPage = receiptItemMapper.selectPage(new Page<>(pageNum, pageSize), iw);
        List<Long> ids = itemPage.getRecords().stream()
                .map(ReceiptItem::getReceiptId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        Map<Long, Receipt> receiptMap = ids.isEmpty()
                ? new HashMap<>()
                : listByIds(ids).stream().collect(Collectors.toMap(Receipt::getId, r -> r));
        List<ReceiptItemDetailVO> vos = itemPage.getRecords().stream().map(item -> {
            ReceiptItemDetailVO vo = new ReceiptItemDetailVO();
            BeanUtils.copyProperties(item, vo);
            Receipt r = receiptMap.get(item.getReceiptId());
            if (r != null) {
                vo.setReceiptDate(r.getReceiptDate());
                vo.setReceiptNo(r.getReceiptNo());
                vo.setReceiptStatus(r.getStatus());
                vo.setCustomerName(r.getCustomerName());
                vo.setHandlerName(r.getSalesPersonName());
                vo.setDeptName(r.getDepartmentName());
                vo.setCreatorName(r.getCreateBy() == null ? null : String.valueOf(r.getCreateBy()));
                vo.setBookkeeperName(r.getVerifiedBy() == null ? null : String.valueOf(r.getVerifiedBy()));
                vo.setAuditorName(r.getApprovedBy() == null ? null : String.valueOf(r.getApprovedBy()));
                vo.setDocRemark(r.getRemark());
                vo.setPrintCount(r.getPrintCount() == null ? 0 : r.getPrintCount());
                vo.setBookkeepingTime(r.getVerifiedTime() == null ? null : r.getVerifiedTime().toString());
            }
            return vo;
        }).collect(Collectors.toList());
        Page<ReceiptItemDetailVO> voPage = new Page<>(pageNum, pageSize, itemPage.getTotal());
        voPage.setRecords(vos);
        return voPage;
    }

    /**
     * 单据归属范围（收款单）。
     *
     * <p>默认只看本人/无归属（历史数据）的单据：他人草稿需要
     * {@code doc:draft:view-others}，他人非草稿需要 {@code doc:view-others}。
     * 两种权限都具备时不追加任何条件。</p>
     *
     * <p><b>「本人」有两个真实归属字段</b>：{@code create_by}（制单人）与
     * {@code sales_person_id}（单据经手业务员，移动端 ProfileController#id 口径）。
     * 收款单常由财务代录、或从订单生成，制单人并不是销售员，
     * 只看 {@code create_by} 会让销售员看不到自己的回款，故两者取「或」。
     * 不使用 {@code sales_person_name} 做匹配：昵称可由用户自行修改，按名字放行等于给出越权通道。</p>
     */
    private void applyDocOwnershipScope(LambdaQueryWrapper<Receipt> wrapper) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            return;
        }
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            // create_by 为空的历史单据按「无归属」放行，避免权限上线后存量单据全部消失
            w.isNull(Receipt::getCreateBy);
            if (me != null) {
                w.or().eq(Receipt::getCreateBy, me)
                        .or().eq(Receipt::getSalesPersonId, me);
            }
            if (viewOthersDraft) {
                w.or().eq(Receipt::getStatus, ReceiptStatus.DRAFT.getCode());
            }
            if (viewOthers) {
                w.or().ne(Receipt::getStatus, ReceiptStatus.DRAFT.getCode());
            }
        });
    }

    /** 当前用户是否需要追加归属范围条件；两种查看权限都具备时不限制。 */
    private boolean needsDocOwnershipScope() {
        return !(docOwnershipGuard.canViewOthers() && docOwnershipGuard.canViewOthersDraft());
    }

    @Override
    public String nextNo() {
        String prefix = "SKD-";
        String dateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        LambdaQueryWrapper<Receipt> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(Receipt::getReceiptNo, prefix + dateStr)
                .eq(Receipt::getDeleted, 0)
                .orderByDesc(Receipt::getReceiptNo)
                .last("LIMIT 1");
        Receipt lastReceipt = getOne(wrapper);
        int seq = 1;
        if (lastReceipt != null) {
            String lastNo = lastReceipt.getReceiptNo();
            String tail = lastNo.substring(lastNo.lastIndexOf('-') + 1);
            seq = parseTail(tail) + 1;
        }
        return prefix + dateStr + "-" + String.format("%03d", seq);
    }

    private Long parseLongOrNull(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private int parseTail(String tail) {
        try {
            return Integer.parseInt(tail);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public List<Receipt> listByCustomerId(Long customerId) {
        return filterVisible(baseMapper.selectByCustomerId(customerId));
    }

    @Override
    public List<Receipt> listByOrderId(Long orderId) {
        return filterVisible(baseMapper.selectByOrderId(orderId));
    }

    /** 按单据归属过滤：本人创建/本人经手（sales_person_id）放行，他人单据受 doc 查看权限约束。 */
    private List<Receipt> filterVisible(List<Receipt> receipts) {
        if (receipts == null || receipts.isEmpty()) {
            return receipts;
        }
        Long me = SecurityUtils.getCurrentUserId();
        return receipts.stream()
                .filter(r -> docOwnershipGuard.canViewDoc(r.getCreateBy(),
                                r.getStatus() != null && r.getStatus() == ReceiptStatus.DRAFT.getCode())
                        || (me != null && me.equals(r.getSalesPersonId())))
                .collect(Collectors.toList());
    }

    @Override
    public String generateReceiptNo() {
        String prefix = "RC";
        String dateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        LambdaQueryWrapper<Receipt> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(Receipt::getReceiptNo, prefix + dateStr)
                .eq(Receipt::getDeleted, 0)
                .orderByDesc(Receipt::getReceiptNo)
                .last("LIMIT 1");
        Receipt lastReceipt = getOne(wrapper);
        int seq = 1;
        if (lastReceipt != null) {
            String lastNo = lastReceipt.getReceiptNo();
            seq = Integer.parseInt(lastNo.substring(lastNo.length() - 4)) + 1;
        }
        return prefix + dateStr + String.format("%04d", seq);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt createReceipt(Receipt receipt, List<ReceiptItem> items) {
        receipt.setReceiptNo(generateReceiptNo());
        receipt.setStatus(ReceiptStatus.DRAFT.getCode());
        receipt.setReceiptDate(LocalDate.now());
        receipt.setReceiptType(1);
        receipt.setVerifiedAmount(BigDecimal.ZERO);
        receipt.setPendingAmount(receipt.getReceiptAmount());
        save(receipt);
        capitalFlowService.recordReceiptFlow(receipt);
        if (items != null && !items.isEmpty()) {
            for (int i = 0; i < items.size(); i++) {
                ReceiptItem item = items.get(i);
                item.setReceiptId(receipt.getId());
                item.setLineNo(i + 1);
                item.setTenantId(receipt.getTenantId());
                item.setVerifiedAmount(BigDecimal.ZERO);
                item.setVerifyStatus(0);
                receiptItemMapper.insert(item);
            }
        }
        calculateTotals(receipt.getId());
        return getById(receipt.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt createFromOrder(Long orderId) {
        Receipt receipt = new Receipt();
        receipt.setOrderId(orderId);
        receipt.setReceiptDate(LocalDate.now());
        receipt.setReceiptType(1);
        return createReceipt(receipt, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt createFromInvoice(Long invoiceId) {
        Receipt receipt = new Receipt();
        receipt.setInvoiceId(invoiceId);
        receipt.setReceiptDate(LocalDate.now());
        receipt.setReceiptType(1);
        return createReceipt(receipt, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt updateReceipt(Long receiptId, Receipt receipt, List<ReceiptItem> items) {
        Receipt existing = getById(receiptId);
        if (existing == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        if (existing.getStatus() != ReceiptStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的收款单可以修改");
        }
        // 他人草稿：默认不可改，需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(existing.getCreateBy())) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }
        receipt.setId(receiptId);
        receipt.setPendingAmount(receipt.getReceiptAmount());
        updateById(receipt);
        if (items != null) {
            List<ReceiptItem> existingItems = getItems(receiptId);
            for (ReceiptItem oldItem : existingItems) {
                receiptItemMapper.deleteById(oldItem.getId());
            }
            for (int i = 0; i < items.size(); i++) {
                ReceiptItem item = items.get(i);
                item.setReceiptId(receiptId);
                item.setLineNo(i + 1);
                item.setTenantId(existing.getTenantId());
                item.setVerifiedAmount(BigDecimal.ZERO);
                item.setVerifyStatus(0);
                receiptItemMapper.insert(item);
            }
        }
        calculateTotals(receiptId);
        return getById(receiptId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt submitForApproval(Long receiptId) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        if (receipt.getStatus() != ReceiptStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的收款单可以提交审批");
        }
        // 提交他人草稿需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(receipt.getCreateBy())) {
            throw BusinessException.forbidden("无权提交他人的草稿");
        }
        receipt.setStatus(ReceiptStatus.PENDING_APPROVAL.getCode());
        updateById(receipt);
        return receipt;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt approve(Long receiptId, Long approverId, String note) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        if (receipt.getStatus() != ReceiptStatus.PENDING_APPROVAL.getCode()) {
            throw BusinessException.badRequest("只有待审批状态的收款单可以审批");
        }
        receipt.setStatus(ReceiptStatus.APPROVED.getCode());
        receipt.setApprovedBy(approverId);
        receipt.setApprovedTime(LocalDateTime.now());
        receipt.setApprovedNote(note);
        updateById(receipt);
        return receipt;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt reject(Long receiptId, String reason) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        if (receipt.getStatus() != ReceiptStatus.PENDING_APPROVAL.getCode()) {
            throw BusinessException.badRequest("只有待审批状态的收款单可以拒绝");
        }
        receipt.setStatus(ReceiptStatus.DRAFT.getCode());
        receipt.setRemark(reason);
        updateById(receipt);
        return receipt;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt startVerify(Long receiptId) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        if (receipt.getStatus() != ReceiptStatus.APPROVED.getCode()) {
            throw BusinessException.badRequest("只有已审批状态的收款单可以开始核销");
        }
        receipt.setStatus(ReceiptStatus.VERIFYING.getCode());
        updateById(receipt);
        return receipt;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReceiptItem verifyItem(Long itemId, BigDecimal verifyAmount) {
        ReceiptItem item = receiptItemMapper.selectById(itemId);
        if (item == null) {
            throw BusinessException.notFound("核销明细不存在");
        }
        Receipt receipt = getById(item.getReceiptId());
        if (receipt.getStatus() != ReceiptStatus.VERIFYING.getCode()) {
            throw BusinessException.badRequest("只有核销中状态的收款单可以处理明细");
        }
        item.setVerifyAmount(verifyAmount);
        item.setVerifiedAmount(verifyAmount);
        item.setVerifyStatus(1);
        item.setVerifiedTime(LocalDateTime.now());
        item.setVerifiedBy(receipt.getCreateBy());
        receiptItemMapper.updateById(item);
        calculateTotals(item.getReceiptId());
        return receiptItemMapper.selectById(itemId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt completeVerify(Long receiptId) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        // 只有「核销中」可完成核销：原先任意状态都能直跳「已核销」，
        // 草稿/已取消的收款单也能被置成已核销，绕过 startVerify → verifyItem 的正常链路
        if (receipt.getStatus() != ReceiptStatus.VERIFYING.getCode()) {
            throw BusinessException.badRequest("只有核销中状态的收款单可以完成核销，当前状态: "
                    + receiptStatusText(receipt.getStatus()));
        }
        receipt.setStatus(ReceiptStatus.VERIFIED.getCode());
        receipt.setVerifiedBy(receipt.getCreateBy());
        receipt.setVerifiedTime(LocalDateTime.now());
        updateById(receipt);
        return receipt;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt complete(Long receiptId) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        if (receipt.getStatus() != ReceiptStatus.VERIFIED.getCode()) {
            throw BusinessException.badRequest("只有已核销状态的收款单可以完成");
        }
        receipt.setStatus(ReceiptStatus.COMPLETED.getCode());
        receipt.setCompletedBy(receipt.getCreateBy());
        receipt.setCompletedTime(LocalDateTime.now());
        updateById(receipt);
        capitalFlowService.recordReceiptFlow(receipt);
        return receipt;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt cancel(Long receiptId, String reason) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(receipt.getExtInfo())) {
            throw BusinessException.badRequest("该收款单来自外链同步，只读；取消请在源平台操作");
        }
        if (receipt.getStatus() == ReceiptStatus.COMPLETED.getCode()) {
            throw BusinessException.badRequest("已完成的收款单不能取消");
        }
        // 已核销的收款单不能直接取消：核销已经形成应收核销记录与资金流水，
        // 取消却不回滚它们 ⇒ 账上钱收了、单据却是取消态（原先只挡「已完成」）
        if (receipt.getStatus() == ReceiptStatus.VERIFIED.getCode()) {
            throw BusinessException.badRequest("已核销的收款单不能取消，请先处理核销记录");
        }
        if (receipt.getStatus() == ReceiptStatus.CANCELLED.getCode()) {
            throw BusinessException.badRequest("收款单已取消");
        }
        receipt.setStatus(ReceiptStatus.CANCELLED.getCode());
        receipt.setRemark(reason);
        updateById(receipt);
        capitalFlowService.recordReceiptFlow(receipt);
        return receipt;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void calculateTotals(Long receiptId) {
        BigDecimal verifiedAmount = receiptItemMapper.sumVerifiedAmountByReceiptId(receiptId);
        Receipt receipt = getById(receiptId);
        receipt.setVerifiedAmount(verifiedAmount != null ? verifiedAmount : BigDecimal.ZERO);
        receipt.setPendingAmount(receipt.getReceiptAmount().subtract(receipt.getVerifiedAmount()));
        updateById(receipt);
    }

    @Override
    public List<ReceiptItem> getItems(Long receiptId) {
        return receiptItemMapper.selectByReceiptId(receiptId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReceiptItem addItem(Long receiptId, ReceiptItem item) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        if (receipt.getStatus() != ReceiptStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的收款单可以添加明细");
        }
        // 修改他人草稿明细需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(receipt.getCreateBy())) {
            throw BusinessException.forbidden("无权修改他人的草稿");
        }
        List<ReceiptItem> existingItems = getItems(receiptId);
        item.setReceiptId(receiptId);
        item.setLineNo(existingItems.size() + 1);
        item.setTenantId(receipt.getTenantId());
        item.setVerifiedAmount(BigDecimal.ZERO);
        item.setVerifyStatus(0);
        receiptItemMapper.insert(item);
        calculateTotals(receiptId);
        return item;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeItem(Long itemId) {
        ReceiptItem item = receiptItemMapper.selectById(itemId);
        if (item == null) {
            throw BusinessException.notFound("核销明细不存在");
        }
        Receipt receipt = getById(item.getReceiptId());
        if (receipt.getStatus() != ReceiptStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的收款单可以删除明细");
        }
        // 删除他人草稿明细需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(receipt.getCreateBy())) {
            throw BusinessException.forbidden("无权删除他人的草稿");
        }
        receiptItemMapper.deleteById(itemId);
        calculateTotals(item.getReceiptId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Receipt writeOff(Long receiptId, BigDecimal amount) {
        Receipt receipt = getById(receiptId);
        if (receipt == null) {
            throw BusinessException.notFound("收款单不存在");
        }
        // ⚠️ 审计 04 模块 P2：原先只挡「已完成/已取消」——**草稿(0) / 待审批(1) 也能直接核销**，
        //    等于略过审批直接把钱抵掉。核销只应发生在「待核销(4)」与「核销中(5，部分核销后继续）」
        //    这两个已经审批过的状态（与 completeVerify 的前置口径一致）。
        if (receipt.getStatus() == null
                || (receipt.getStatus() != ReceiptStatus.PENDING_VERIFY.getCode()
                    && receipt.getStatus() != ReceiptStatus.VERIFYING.getCode())) {
            throw BusinessException.badRequest("只有「待核销 / 核销中」的收款单可以核销，当前状态: " + receipt.getStatus());
        }
        BigDecimal pending = receipt.getPendingAmount() != null ? receipt.getPendingAmount() : receipt.getReceiptAmount();
        if (amount.compareTo(pending) > 0) {
            throw BusinessException.badRequest("核销金额不能大于未核销金额");
        }
        receipt.setVerifiedAmount(receipt.getVerifiedAmount() != null
                ? receipt.getVerifiedAmount().add(amount) : amount);
        receipt.setPendingAmount(pending.subtract(amount));
        if (receipt.getPendingAmount().compareTo(BigDecimal.ZERO) == 0) {
            receipt.setStatus(ReceiptStatus.VERIFIED.getCode());
        }
        updateById(receipt);

        // 创建核销记录
        writeOffService.createReceiptWriteOff(
                receiptId, receipt.getReceiptNo(), null,
                receipt.getCustomerId(), receipt.getCustomerName(),
                receipt.getReceiptAmount(), amount, receipt.getPendingAmount());

        log.info("收款单核销成功: receiptId={}, amount={}", receiptId, amount);
        return receipt;
    }

    /** 状态码 → 中文描述（错误文案用） */
    private String receiptStatusText(Integer status) {
        if (status == null) {
            return "未知";
        }
        for (ReceiptStatus s : ReceiptStatus.values()) {
            if (s.getCode().equals(status)) {
                return s.getDesc();
            }
        }
        return "未知(" + status + ")";
    }
}