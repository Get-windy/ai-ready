package cn.aiedge.erp.finance.expensedoc.service.impl;

import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.erp.finance.expensedoc.dto.ExpenseDocItemVO;
import cn.aiedge.erp.finance.expensedoc.dto.ExpenseDocQuery;
import cn.aiedge.erp.finance.expensedoc.dto.ExpenseDocSaveDTO;
import cn.aiedge.erp.finance.expensedoc.dto.ExpenseDocVO;
import cn.aiedge.erp.finance.expensedoc.entity.ExpenseDoc;
import cn.aiedge.erp.finance.expensedoc.entity.ExpenseItem;
import cn.aiedge.erp.finance.expensedoc.mapper.ExpenseDocMapper;
import cn.aiedge.erp.finance.expensedoc.mapper.ExpenseItemMapper;
import cn.aiedge.erp.budget.dto.BudgetWritebackItem;
import cn.aiedge.erp.budget.dto.BudgetWritebackRequest;
import cn.aiedge.erp.budget.dto.BudgetWritebackResult;
import cn.aiedge.erp.budget.service.BudgetWritebackService;
import cn.aiedge.erp.finance.expensedoc.service.ExpenseDocService;
import cn.aiedge.erp.finance.dto.BusinessAccountingRequest;
import cn.aiedge.erp.finance.mapper.FinanceAccountMapper;
import cn.aiedge.erp.finance.model.entity.FinanceAccount;
import cn.aiedge.erp.finance.service.BusinessAccountingService;
import cn.aiedge.erp.finance.service.FinanceAccountService;
import cn.aiedge.erp.payment.entity.CapitalFlow;
import cn.aiedge.erp.payment.service.CapitalFlowService;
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
import java.util.ArrayList;
import java.util.List;

/**
 * 费用单 Service实现
 *
 * P0 红线：费用记账必须经会计凭证（KJPZ-）入总账/明细账，严禁绕过凭证直改费用/往来余额；
 *         费用项明细必须有映射科目（借方），付款账户（贷方）映射资金类科目。
 * P1 守恒：本单金额 = Σ费用项金额 = Σ付款金额。
 * P1 预算：费用记账后按费用科目回写《预算执行》（已执行↑，超支转预警不阻断记账）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExpenseDocServiceImpl extends ServiceImpl<ExpenseDocMapper, ExpenseDoc> implements ExpenseDocService {

    private static final int STATUS_DRAFT = 0;
    private static final int STATUS_POSTED = 1;
    private static final int STATUS_CANCELLED = 2;
    /** 审批状态：1-审批中 3-审批驳回（P1 门控：审批中/已驳回不可记账） */
    private static final int APPROVAL_APPROVING = 1;
    private static final int APPROVAL_REJECTED = 3;
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    /** 费用科目兜底：管理费用 */
    private static final String SUBJECT_FEE = "6602";
    /** 资金类科目兜底：银行存款 */
    private static final String SUBJECT_BANK = "1002";
    /** 费用未付部分：其他应付款（与 AccountingSubjectRole.OTHER_PAYABLE 默认科目一致） */
    private static final String SUBJECT_OTHER_PAYABLE = "2241";

    private final ExpenseItemMapper expenseItemMapper;
    private final FinanceAccountMapper financeAccountMapper;
    private final FinanceAccountService financeAccountService;
    private final CapitalFlowService capitalFlowService;
    private final BusinessAccountingService businessAccountingService;
    private final BudgetWritebackService budgetWritebackService;
    /** 单据归属权限：默认只看自己经手的费用单 */
    private final DocOwnershipGuard docOwnershipGuard;

    @Override
    public Page<ExpenseDoc> pageQuery(ExpenseDocQuery query) {
        LambdaQueryWrapper<ExpenseDoc> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ExpenseDoc::getDeleted, 0);
        if (query == null) {
            query = new ExpenseDocQuery();
        }
        if (query.getDocNo() != null && !query.getDocNo().isEmpty()) {
            wrapper.like(ExpenseDoc::getDocNo, query.getDocNo());
        }
        if (query.getPartnerName() != null && !query.getPartnerName().isEmpty()) {
            wrapper.like(ExpenseDoc::getPartnerName, query.getPartnerName());
        }
        if (query.getHandlerName() != null && !query.getHandlerName().isEmpty()) {
            wrapper.like(ExpenseDoc::getHandlerName, query.getHandlerName());
        }
        if (query.getDeptName() != null && !query.getDeptName().isEmpty()) {
            wrapper.like(ExpenseDoc::getDeptName, query.getDeptName());
        }
        if (query.getCreatorName() != null && !query.getCreatorName().isEmpty()) {
            wrapper.like(ExpenseDoc::getCreatorName, query.getCreatorName());
        }
        if (query.getBookkeeperName() != null && !query.getBookkeeperName().isEmpty()) {
            wrapper.like(ExpenseDoc::getBookkeeperName, query.getBookkeeperName());
        }
        if (query.getPayAccountName() != null && !query.getPayAccountName().isEmpty()) {
            wrapper.like(ExpenseDoc::getPayAccountName, query.getPayAccountName());
        }
        if (query.getRemark() != null && !query.getRemark().isEmpty()) {
            wrapper.like(ExpenseDoc::getRemark, query.getRemark());
        }
        if (query.getSummary() != null && !query.getSummary().isEmpty()) {
            wrapper.like(ExpenseDoc::getSummary, query.getSummary());
        }
        if (query.getStatus() != null) {
            wrapper.eq(ExpenseDoc::getStatus, query.getStatus());
        }
        if (query.getExpenseType() != null) {
            wrapper.eq(ExpenseDoc::getExpenseType, query.getExpenseType());
        }
        if (query.getApprovalStatus() != null) {
            wrapper.eq(ExpenseDoc::getApprovalStatus, query.getApprovalStatus());
        }
        if (query.getDateStart() != null) {
            wrapper.ge(ExpenseDoc::getDocDate, query.getDateStart());
        }
        if (query.getDateEnd() != null) {
            wrapper.le(ExpenseDoc::getDocDate, query.getDateEnd());
        }
        if (query.getShowRed() != null && !query.getShowRed()) {
            wrapper.and(w -> w.isNull(ExpenseDoc::getRedFlag).or().eq(ExpenseDoc::getRedFlag, 0));
        }
        // 单据归属：默认只返回本人经手或无归属（历史）的费用单
        applyDocOwnershipScope(wrapper);
        wrapper.orderByDesc(ExpenseDoc::getDocDate).orderByDesc(ExpenseDoc::getDocNo);
        return page(new Page<>(query.getPageNum(), query.getPageSize()), wrapper);
    }

    @Override
    public Page<ExpenseDocItemVO> pageDetail(ExpenseDocQuery query) {
        if (query == null) {
            query = new ExpenseDocQuery();
        }
        // 明细 SQL 走注解查询，把归属条件作为参数带下去
        fillOwnershipScope(query);
        Page<ExpenseDocItemVO> page = new Page<>(query.getPageNum(), query.getPageSize());
        return baseMapper.pageDetail(page, query);
    }

    /** 单据归属范围（费用单列表）。 */
    private void applyDocOwnershipScope(LambdaQueryWrapper<ExpenseDoc> wrapper) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            return;
        }
        Long me = SecurityUtils.getCurrentUserId();
        wrapper.and(w -> {
            // create_by 为空的历史单据按「无归属」放行
            w.isNull(ExpenseDoc::getCreateBy);
            if (me != null) {
                w.or().eq(ExpenseDoc::getCreateBy, me);
            }
            if (viewOthersDraft) {
                w.or().eq(ExpenseDoc::getStatus, STATUS_DRAFT);
            }
            if (viewOthers) {
                w.or().ne(ExpenseDoc::getStatus, STATUS_DRAFT);
            }
        });
    }

    /** 把归属范围写入按明细分页的查询参数（由 Mapper 拼到 h.create_by 上）。 */
    private void fillOwnershipScope(ExpenseDocQuery query) {
        boolean viewOthers = docOwnershipGuard.canViewOthers();
        boolean viewOthersDraft = docOwnershipGuard.canViewOthersDraft();
        if (viewOthers && viewOthersDraft) {
            query.setOwnershipScoped(false);
            return;
        }
        query.setOwnershipScoped(true);
        query.setOwnershipUserId(SecurityUtils.getCurrentUserId());
        query.setOwnershipViewDraft(viewOthersDraft);
        query.setOwnershipViewOthers(viewOthers);
    }

    /** 是否草稿状态（费用单 0-草稿）。 */
    private boolean isDraft(ExpenseDoc doc) {
        return doc.getStatus() != null && doc.getStatus() == STATUS_DRAFT;
    }

    @Override
    public String generateDocNo() {
        String prefix = "YBFYD";
        String dateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        LambdaQueryWrapper<ExpenseDoc> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(ExpenseDoc::getDocNo, prefix + "-" + dateStr)
                .eq(ExpenseDoc::getDeleted, 0)
                .orderByDesc(ExpenseDoc::getDocNo)
                .last("LIMIT 1");
        ExpenseDoc last = getOne(wrapper);
        int seq = 1;
        if (last != null) {
            String lastNo = last.getDocNo();
            String tail = lastNo.substring(lastNo.lastIndexOf('-') + 1);
            try {
                seq = Integer.parseInt(tail) + 1;
            } catch (NumberFormatException e) {
                seq = 1;
            }
        }
        return prefix + "-" + dateStr + "-" + String.format("%03d", seq);
    }

    @Override
    public ExpenseDocVO getDetail(Long id) {
        ExpenseDoc doc = getById(id);
        if (doc == null) {
            throw new cn.aiedge.common.exception.BusinessException("费用单不存在");
        }
        // 单据归属：他人草稿需 doc:draft:view-others，他人非草稿需 doc:view-others
        if (!docOwnershipGuard.canViewDoc(doc.getCreateBy(), isDraft(doc))) {
            throw cn.aiedge.common.exception.BusinessException.forbidden("无权查看他人的单据");
        }
        ExpenseDocVO vo = new ExpenseDocVO();
        BeanUtils.copyProperties(doc, vo);
        vo.setItems(expenseItemMapper.selectList(new LambdaQueryWrapper<ExpenseItem>()
                .eq(ExpenseItem::getExpenseDocId, id)
                .eq(ExpenseItem::getDeleted, 0)
                .orderByAsc(ExpenseItem::getLineNo)));
        return vo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseDoc saveDraft(ExpenseDocSaveDTO dto) {
        ExpenseDoc doc;
        if (dto.getId() != null) {
            doc = getById(dto.getId());
            if (doc == null) {
                throw new cn.aiedge.common.exception.BusinessException("费用单不存在");
            }
            if (doc.getStatus() == STATUS_POSTED) {
                throw new cn.aiedge.common.exception.BusinessException("已记账的费用单不能修改");
            }
            if (approvalStatusOf(doc) == APPROVAL_APPROVING) {
                throw new cn.aiedge.common.exception.BusinessException("审批中的费用单不能修改，请先驳回或撤回审批");
            }
            // 他人草稿：默认不可改，需 doc:draft:edit-others
            if (!docOwnershipGuard.canEditDraft(doc.getCreateBy())) {
                throw cn.aiedge.common.exception.BusinessException.forbidden("无权修改他人的草稿");
            }
        } else {
            doc = new ExpenseDoc();
            doc.setDocNo(dto.getDocNo() != null && !dto.getDocNo().isEmpty() ? dto.getDocNo() : generateDocNo());
            // 新建单据盖章归属人，后续按 create_by 做归属隔离
            doc.setCreateBy(SecurityUtils.getCurrentUserId());
        }
        applyHeader(doc, dto);
        doc.setStatus(STATUS_DRAFT);
        doc.setTenantId(doc.getTenantId() != null ? doc.getTenantId() : 1L);
        doc.setPrintCount(doc.getPrintCount() != null ? doc.getPrintCount() : 0);
        // 落守恒字段（P1）：totalAmount = Σ费用项金额 = Σ付款金额
        BigDecimal itemTotal = sumItemAmounts(dto.getItems());
        BigDecimal payTotal = sumPayAmounts(dto);
        if (itemTotal.compareTo(payTotal) != 0) {
            throw new cn.aiedge.common.exception.BusinessException(
                    "金额不平衡：费用项合计(" + itemTotal + ")应等于付款合计(" + payTotal + ")");
        }
        doc.setTotalAmount(itemTotal);
        if (dto.getId() != null) {
            updateById(doc);
        } else {
            save(doc);
        }
        replaceItems(doc.getId(), dto.getItems());
        return doc;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseDoc update(ExpenseDocSaveDTO dto) {
        return saveDraft(dto);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseDoc confirm(Long id, Long operatorId, String operatorName) {
        ExpenseDoc doc = getById(id);
        if (doc == null) {
            throw new cn.aiedge.common.exception.BusinessException("费用单不存在");
        }
        if (doc.getStatus() == STATUS_POSTED) {
            return doc; // 幂等
        }
        if (doc.getStatus() == STATUS_CANCELLED) {
            throw new cn.aiedge.common.exception.BusinessException("已取消的费用单不能记账");
        }
        // 记账（提交）他人草稿需 doc:draft:edit-others
        if (isDraft(doc) && !docOwnershipGuard.canEditDraft(doc.getCreateBy())) {
            throw cn.aiedge.common.exception.BusinessException.forbidden("无权提交他人的草稿");
        }
        // P1 审批门控：审批中/已驳回的费用单禁止记账（与费用审批页共用一套状态）
        if (approvalStatusOf(doc) == APPROVAL_APPROVING) {
            throw new cn.aiedge.common.exception.BusinessException("费用单正在审批中，审批通过后方可记账");
        }
        if (approvalStatusOf(doc) == APPROVAL_REJECTED) {
            throw new cn.aiedge.common.exception.BusinessException("费用单已驳回，请修改后重新提交审批再记账");
        }
        // 重算金额守恒（P1）：费用项合计 = 付款合计 = 本单金额
        BigDecimal itemTotal = sumItems(id);
        BigDecimal payTotal = sumPayFromDoc(doc);
        if (itemTotal.compareTo(payTotal) != 0) {
            throw new cn.aiedge.common.exception.BusinessException(
                    "金额不平衡：费用项合计(" + itemTotal + ")应等于付款合计(" + payTotal + ")");
        }
        doc.setTotalAmount(itemTotal);
        doc.setBookkeeperId(operatorId);
        doc.setBookkeeperName(operatorName != null ? operatorName : doc.getCreatorName());
        doc.setBookkeepingTime(LocalDateTime.now());
        doc.setStatus(STATUS_POSTED);
        updateById(doc);

        // 动账户余额（P0：凭证为主手段，余额为资金账户展现）
        moveAccountBalances(doc);

        // 记资金流水
        recordExpenseFlows(doc);

        // 记账生成凭证（KJPZ-，P0 红线：必须经凭证）
        try {
            createVoucher(doc);
        } catch (Exception e) {
            log.error("费用记账创建凭证失败: docNo={}, error={}", doc.getDocNo(), e.getMessage(), e);
            throw new cn.aiedge.common.exception.BusinessException("记账失败：生成会计凭证异常:" + e.getMessage());
        }

        // P1 执行回写：按费用科目把已记账支出计入《预算执行》的「已执行」
        writeBackBudget(doc);
        return doc;
    }

    /**
     * P1 执行回写：费用记账后回写《预算执行》。
     *
     * <p>按「会计年度 + 部门 + 费用科目编码」匹配已审批/执行中的预算科目并计入已执行。
     * 超支不阻断记账（单据已完成记账），转为超支预警在《预算执行》呈现；
     * 未匹配到预算的科目记 warn 日志，便于后续接通预算。</p>
     */
    private void writeBackBudget(ExpenseDoc doc) {
        List<ExpenseItem> items = expenseItemMapper.selectList(new LambdaQueryWrapper<ExpenseItem>()
                .eq(ExpenseItem::getExpenseDocId, doc.getId())
                .eq(ExpenseItem::getDeleted, 0)
                .orderByAsc(ExpenseItem::getLineNo));
        if (items.isEmpty()) {
            return;
        }

        LocalDate execDate = doc.getDocDate() != null ? doc.getDocDate() : LocalDate.now();
        BudgetWritebackRequest request = new BudgetWritebackRequest();
        request.setSourceType("expense");
        request.setSourceNo(doc.getDocNo());
        request.setSourceId(doc.getId());
        request.setExecDate(execDate);
        request.setFiscalYear(execDate.getYear());
        request.setDepartmentId(doc.getDeptId() != null ? String.valueOf(doc.getDeptId()) : null);

        List<BudgetWritebackItem> lines = new ArrayList<>();
        for (ExpenseItem item : items) {
            BudgetWritebackItem line = new BudgetWritebackItem();
            line.setSubjectCode(item.getSubjectCode());
            line.setSubjectName(item.getSubjectName());
            line.setAmount(item.getAmount());
            lines.add(line);
        }
        request.setItems(lines);

        BudgetWritebackResult result = budgetWritebackService.consume(request);
        if (result.getSkippedCount() > 0 || result.getOverBudgetCount() > 0) {
            log.warn("费用记账预算回写：单号={} 匹配={} 未匹配={} 超支={} 说明={}",
                    doc.getDocNo(), result.getMatchedCount(), result.getSkippedCount(),
                    result.getOverBudgetCount(), result.getMessages());
        } else {
            log.info("费用记账预算回写：单号={} 匹配={} 金额={}",
                    doc.getDocNo(), result.getMatchedCount(), result.getTotalConsumed());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long id) {
        ExpenseDoc doc = getById(id);
        if (doc == null) {
            throw new cn.aiedge.common.exception.BusinessException("费用单不存在");
        }
        if (doc.getStatus() == STATUS_POSTED) {
            throw new cn.aiedge.common.exception.BusinessException("已记账的费用单不能取消");
        }
        // 取消他人草稿需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(doc.getCreateBy())) {
            throw cn.aiedge.common.exception.BusinessException.forbidden("无权取消他人的草稿");
        }
        doc.setStatus(STATUS_CANCELLED);
        updateById(doc);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void remove(Long id) {
        ExpenseDoc doc = getById(id);
        if (doc == null) {
            throw new cn.aiedge.common.exception.BusinessException("费用单不存在");
        }
        if (doc.getStatus() == STATUS_POSTED) {
            throw new cn.aiedge.common.exception.BusinessException("已记账的费用单不能删除");
        }
        // 删除他人草稿需 doc:draft:edit-others
        if (!docOwnershipGuard.canEditDraft(doc.getCreateBy())) {
            throw cn.aiedge.common.exception.BusinessException.forbidden("无权删除他人的草稿");
        }
        removeById(id);
    }

    // ── 内部方法 ──

    private void applyHeader(ExpenseDoc doc, ExpenseDocSaveDTO dto) {
        doc.setDocDate(dto.getDocDate() != null ? dto.getDocDate() : LocalDate.now());
        doc.setExpenseType(dto.getExpenseType() != null ? dto.getExpenseType() : 0);
        doc.setPartnerId(dto.getPartnerId());
        doc.setPartnerCode(dto.getPartnerCode());
        doc.setPartnerName(dto.getPartnerName());
        doc.setHandlerId(dto.getHandlerId());
        doc.setHandlerName(dto.getHandlerName());
        doc.setDeptId(dto.getDeptId());
        doc.setDeptName(dto.getDeptName());
        doc.setPayAccountId(dto.getPayAccountId());
        doc.setPayAccountName(dto.getPayAccountName());
        // 科目编码优先用调用方给的值：**同步过来的单据只有账户名、没有账户 id**
        //（ql361 的 afullname1 → pay_account_name），只靠 id 反查会把它整列丢掉。
        doc.setPaySubjectCode(pickSubjectCode(dto.getPaySubjectCode(), dto.getPayAccountId()));
        doc.setPayAmount(nvl(dto.getPayAmount()));
        doc.setPayAccount2Id(dto.getPayAccount2Id());
        doc.setPayAccount2Name(dto.getPayAccount2Name());
        doc.setPaySubjectCode2(pickSubjectCode(dto.getPaySubjectCode2(), dto.getPayAccount2Id()));
        doc.setPayAmount2(nvl(dto.getPayAmount2()));
        doc.setPayAccount3Id(dto.getPayAccount3Id());
        doc.setPayAccount3Name(dto.getPayAccount3Name());
        doc.setPaySubjectCode3(pickSubjectCode(dto.getPaySubjectCode3(), dto.getPayAccount3Id()));
        doc.setPayAmount3(nvl(dto.getPayAmount3()));
        doc.setPayAccount4Id(dto.getPayAccount4Id());
        doc.setPayAccount4Name(dto.getPayAccount4Name());
        doc.setPaySubjectCode4(pickSubjectCode(dto.getPaySubjectCode4(), dto.getPayAccount4Id()));
        doc.setPayAmount4(nvl(dto.getPayAmount4()));
        doc.setCreatorName(dto.getCreatorName());
        doc.setSummary(dto.getSummary());
        doc.setAttachment(dto.getAttachment());
        doc.setRemark(dto.getRemark());
    }

    /**
     * 解析付款账户对应的会计科目。
     *
     * <p><b>2026-09-23 修复</b>：此前 4 个付款账户的 paySubjectCode 一律写死 {@code 1002}（银行存款），
     * 不取账户真实科目 ⇒ 现金/其他资金账户付款也被记入「银行存款」，科目分类错误
     * （见 FINANCE_MODULE_AUDIT §2.4）。现取 {@code finance_account.subject_code}
     * （账户档案上已维护：库存现金=1001、基本户/一般户=1002），查不到才兜底 1002。</p>
     */
    /**
     * 付款账户的科目编码：**调用方给了就用它**，没给才按账户 id 反查。
     *
     * <p>为什么不能只反查：同步过来的费用单来自 ql361，那边只给账户名
     * （`afullname1`）与科目编码，**没有我们的 `finance_account` id** ⇒
     * 反查必然为空，账户科目就整列丢了。</p>
     */
    private String pickSubjectCode(String provided, Long accountId) {
        if (provided != null && !provided.isBlank()) {
            return provided;
        }
        return resolveAccountSubject(accountId);
    }

    private String resolveAccountSubject(Long accountId) {
        if (accountId == null) {
            return null;
        }
        FinanceAccount account = financeAccountMapper.selectById(accountId);
        if (account == null || account.getSubjectCode() == null || account.getSubjectCode().isBlank()) {
            return SUBJECT_BANK;
        }
        return account.getSubjectCode();
    }

    private void replaceItems(Long expenseDocId, List<ExpenseItem> items) {
        expenseItemMapper.delete(new LambdaQueryWrapper<ExpenseItem>().eq(ExpenseItem::getExpenseDocId, expenseDocId));
        if (items == null || items.isEmpty()) {
            return;
        }
        int line = 1;
        for (ExpenseItem item : items) {
            item.setId(null);
            item.setExpenseDocId(expenseDocId);
            item.setLineNo(line++);
            item.setSubjectCode(item.getSubjectCode() != null && !item.getSubjectCode().isEmpty()
                    ? item.getSubjectCode() : SUBJECT_FEE);
            expenseItemMapper.insert(item);
        }
    }

    private BigDecimal sumItemAmounts(List<ExpenseItem> items) {
        if (items == null) {
            return ZERO;
        }
        return items.stream().map(i -> nvl(i.getAmount())).reduce(ZERO, BigDecimal::add);
    }

    private BigDecimal sumPayAmounts(ExpenseDocSaveDTO dto) {
        return nvl(dto.getPayAmount()).add(nvl(dto.getPayAmount2()))
                .add(nvl(dto.getPayAmount3())).add(nvl(dto.getPayAmount4()));
    }

    private BigDecimal sumItems(Long expenseDocId) {
        List<ExpenseItem> items = expenseItemMapper.selectList(new LambdaQueryWrapper<ExpenseItem>()
                .eq(ExpenseItem::getExpenseDocId, expenseDocId)
                .eq(ExpenseItem::getDeleted, 0));
        return items.stream().map(i -> nvl(i.getAmount())).reduce(ZERO, BigDecimal::add);
    }

    private BigDecimal sumPayFromDoc(ExpenseDoc doc) {
        return nvl(doc.getPayAmount()).add(nvl(doc.getPayAmount2()))
                .add(nvl(doc.getPayAmount3())).add(nvl(doc.getPayAmount4()));
    }

    /** 动付款账户余额：付款账户1-4 余额各扣相应金额 */
    private void moveAccountBalances(ExpenseDoc doc) {
        decreaseBalance(doc.getPayAccountId(), doc.getPayAmount());
        decreaseBalance(doc.getPayAccount2Id(), doc.getPayAmount2());
        decreaseBalance(doc.getPayAccount3Id(), doc.getPayAmount3());
        decreaseBalance(doc.getPayAccount4Id(), doc.getPayAmount4());
    }

    private void decreaseBalance(Long accountId, BigDecimal amount) {
        if (accountId == null || nvl(amount).compareTo(ZERO) <= 0) {
            return;
        }
        financeAccountService.updateAccountBalance(accountId, nvl(amount).negate());
    }

    /** 记资金流水：每条付款账户一条 OUT */
    private void recordExpenseFlows(ExpenseDoc doc) {
        createFlow(doc, doc.getPayAccountId(), doc.getPayAccountName(), doc.getPayAmount(), 1);
        createFlow(doc, doc.getPayAccount2Id(), doc.getPayAccount2Name(), doc.getPayAmount2(), 2);
        createFlow(doc, doc.getPayAccount3Id(), doc.getPayAccount3Name(), doc.getPayAmount3(), 3);
        createFlow(doc, doc.getPayAccount4Id(), doc.getPayAccount4Name(), doc.getPayAmount4(), 4);
    }

    private void createFlow(ExpenseDoc doc, Long accountId, String accountName, BigDecimal amount, int idx) {
        if (accountId == null || nvl(amount).compareTo(ZERO) <= 0) {
            return;
        }
        CapitalFlow flow = new CapitalFlow();
        flow.setFlowType("EXPENSE_DOC");
        flow.setDirection("OUT");
        flow.setRefId(doc.getId());
        flow.setRefNo(doc.getDocNo());
        flow.setRefType("ExpenseDoc");
        flow.setAmount(nvl(amount));
        flow.setBusinessType("expense_doc_pay");
        flow.setOccurDate(LocalDateTime.now());
        flow.setRemark("费用支付" + idx + "(" + (accountName != null ? accountName : "") + ") - " + doc.getDocNo());
        capitalFlowService.createFlow(flow);
    }

    /**
     * 记账生成凭证（KJPZ-）：
     *  Dr 各费用项科目(费用明细金额, 兜底6602) / Cr 各付款账户科目(付款金额, 兜底1002)
     *  借贷平衡：Σ借 = Σ贷 = 本单金额。
     */
    /**
     * 批量补记入口：为已记账（status=1）但缺凭证的费用单补生成凭证。
     *
     * <p>凭证日期取单据的 {@code doc_date}（见 {@link #createVoucher}），
     * 不会把历史费用挤到补记当天。</p>
     *
     * <p>幂等由调用方（会计补记编排）按 {@code finance_voucher_item.source_type/source_id} 判断。</p>
     */
    public void repostVoucher(Long docId) {
        ExpenseDoc doc = getById(docId);
        if (doc == null) {
            throw cn.aiedge.common.exception.BusinessException.notFound("费用单不存在: " + docId);
        }
        createVoucher(doc);
    }

    private void createVoucher(ExpenseDoc doc) {
        BusinessAccountingRequest request = new BusinessAccountingRequest();
        request.setSourceType("EXPENSE_DOC");
        request.setSourceId(doc.getId());
        request.setSourceNo(doc.getDocNo());
        request.setAmount(nvl(doc.getTotalAmount()));
        request.setSummary("费用单 - " + doc.getDocNo());
        request.setVoucherDate(doc.getDocDate() != null ? doc.getDocDate() : LocalDate.now());

        List<BusinessAccountingRequest.AccountingRequestItem> items = new ArrayList<>();
        BigDecimal debitTotal = ZERO;

        // 借方：各费用项 → 费用科目
        List<ExpenseItem> itemList = expenseItemMapper.selectList(new LambdaQueryWrapper<ExpenseItem>()
                .eq(ExpenseItem::getExpenseDocId, doc.getId())
                .eq(ExpenseItem::getDeleted, 0)
                .orderByAsc(ExpenseItem::getLineNo));
        for (ExpenseItem item : itemList) {
            BigDecimal amt = nvl(item.getAmount());
            if (amt.compareTo(ZERO) <= 0) {
                continue;
            }
            BusinessAccountingRequest.AccountingRequestItem debit = new BusinessAccountingRequest.AccountingRequestItem();
            debit.setSummary(item.getExpenseName() != null ? item.getExpenseName() : "费用项");
            debit.setSubjectCode(item.getSubjectCode() != null && !item.getSubjectCode().isEmpty()
                    ? item.getSubjectCode() : SUBJECT_FEE);
            debit.setDebitAmount(amt);
            debit.setCreditAmount(ZERO);
            // 核算项：费用借方按单据部门/经手人归集，供辅助核算余额表按部门、职员维度分析
            debit.setAuxDept(doc.getDeptName());
            debit.setAuxStaff(doc.getHandlerName());
            items.add(debit);
            debitTotal = debitTotal.add(amt);
        }

        // 贷方：各付款账户 → 资金类科目
        BigDecimal creditTotal = ZERO;
        creditTotal = creditTotal.add(addCredit(items, doc.getPayAccountName(), doc.getPaySubjectCode(), doc.getPayAmount()));
        creditTotal = creditTotal.add(addCredit(items, doc.getPayAccount2Name(), doc.getPaySubjectCode2(), doc.getPayAmount2()));
        creditTotal = creditTotal.add(addCredit(items, doc.getPayAccount3Name(), doc.getPaySubjectCode3(), doc.getPayAmount3()));
        creditTotal = creditTotal.add(addCredit(items, doc.getPayAccount4Name(), doc.getPaySubjectCode4(), doc.getPayAmount4()));

        // 费用已发生但未付清：差额贷记「其他应付款」，不能直接判借贷不平。
        // 源系统允许部分付款（total_amount 2621 / pay_amount 621），这是正常的应付场景。
        BigDecimal unpaid = debitTotal.subtract(creditTotal);
        if (unpaid.signum() > 0) {
            BusinessAccountingRequest.AccountingRequestItem payable =
                    new BusinessAccountingRequest.AccountingRequestItem();
            payable.setSummary("未付费用");
            payable.setSubjectCode(SUBJECT_OTHER_PAYABLE);
            payable.setDebitAmount(ZERO);
            payable.setCreditAmount(unpaid);
            items.add(payable);
            creditTotal = creditTotal.add(unpaid);
        }
        if (debitTotal.compareTo(creditTotal) != 0) {
            throw new cn.aiedge.common.exception.BusinessException(
                    "凭证借贷不平衡：借方(" + debitTotal + ")应等于贷方(" + creditTotal + ")");
        }

        request.setItems(items);
        businessAccountingService.createVoucherFromBusiness(request);
    }

    private BigDecimal addCredit(List<BusinessAccountingRequest.AccountingRequestItem> items,
                                 String accountName, String subjectCode, BigDecimal amount) {
        BigDecimal amt = nvl(amount);
        if (amt.compareTo(ZERO) <= 0) {
            return ZERO;
        }
        BusinessAccountingRequest.AccountingRequestItem credit = new BusinessAccountingRequest.AccountingRequestItem();
        credit.setSummary(accountName != null ? accountName : "付款账户");
        credit.setSubjectCode(subjectCode != null && !subjectCode.isEmpty() ? subjectCode : SUBJECT_BANK);
        credit.setDebitAmount(ZERO);
        credit.setCreditAmount(amt);
        items.add(credit);
        return amt;
    }

    private BigDecimal nvl(BigDecimal v) {
        return v != null ? v : ZERO;
    }

    /** 审批状态：0-未提交 1-审批中 2-审批通过 3-审批驳回 */
    private int approvalStatusOf(ExpenseDoc doc) {
        return doc.getApprovalStatus() != null ? doc.getApprovalStatus() : 0;
    }
}
