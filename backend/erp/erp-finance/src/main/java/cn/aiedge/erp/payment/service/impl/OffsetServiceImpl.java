package cn.aiedge.erp.payment.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.payment.entity.Offset;
import cn.aiedge.erp.payment.entity.OffsetItem;
import cn.aiedge.erp.payment.mapper.OffsetItemMapper;
import cn.aiedge.erp.payment.mapper.OffsetMapper;
import cn.aiedge.erp.payment.service.CapitalFlowService;
import cn.aiedge.erp.payment.service.OffsetService;
import cn.aiedge.erp.payment.service.integration.PaymentAccountingService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class OffsetServiceImpl extends ServiceImpl<OffsetMapper, Offset> implements OffsetService {

    /** 应收方向 */
    private static final String DIRECTION_RECEIVABLE = "receivable";
    /** 应付方向 */
    private static final String DIRECTION_PAYABLE = "payable";
    /** 明细允许的关联单据类型 */
    private static final Set<String> ALLOWED_REF_TYPES =
            Set.of("receipt", "payment", DIRECTION_RECEIVABLE, DIRECTION_PAYABLE);

    private final OffsetItemMapper offsetItemMapper;
    private final CapitalFlowService capitalFlowService;
    private final PaymentAccountingService paymentAccountingService;

    @Override
    public Offset getByOffsetNo(String offsetNo) {
        return lambdaQuery()
                .eq(Offset::getOffsetNo, offsetNo)
                .eq(Offset::getDeleted, 0)
                .one();
    }

    @Override
    public Page<Offset> pageList(String keyword, String partyType, Long partyId, String status, int pageNum, int pageSize) {
        LambdaQueryWrapper<Offset> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Offset::getDeleted, 0);
        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(Offset::getOffsetNo, keyword)
                    .or().like(Offset::getPartyName, keyword));
        }
        if (partyType != null && !partyType.isEmpty()) {
            wrapper.eq(Offset::getPartyType, partyType);
        }
        if (partyId != null) {
            wrapper.eq(Offset::getPartyId, partyId);
        }
        if (status != null && !status.isEmpty()) {
            wrapper.eq(Offset::getStatus, status);
        }
        wrapper.orderByDesc(Offset::getCreateTime).orderByDesc(Offset::getId);
        return page(new Page<>(pageNum, pageSize), wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Offset createOffset(Offset offset, List<OffsetItem> items) {
        if (items == null || items.isEmpty()) {
            throw BusinessException.badRequest("对冲明细不能为空");
        }

        // ── 明细逐条校验：direction / refType / refId 必须成套且相互一致 ────────────────
        // 口径：direction 决定该行属于应收侧还是应付侧；refType 必须与 direction 同侧：
        //   应收侧 → 收款单 receipt 或应收单 receivable；
        //   应付侧 → 付款单 payment 或应付单 payable。
        // refId 必须给出（没有它就无法在完成时定位具体单据做核销）。
        BigDecimal receivableSum = BigDecimal.ZERO;
        BigDecimal payableSum = BigDecimal.ZERO;
        for (int i = 0; i < items.size(); i++) {
            OffsetItem item = items.get(i);
            int lineNo = i + 1;
            if (item == null) {
                throw BusinessException.badRequest("第" + lineNo + "行对冲明细为空");
            }
            String direction = item.getDirection();
            String refType = item.getRefType();
            if (!DIRECTION_RECEIVABLE.equals(direction) && !DIRECTION_PAYABLE.equals(direction)) {
                throw BusinessException.badRequest(
                        "第" + lineNo + "行对冲方向无效（应为 receivable/payable）");
            }
            if (refType == null || !ALLOWED_REF_TYPES.contains(refType)) {
                throw BusinessException.badRequest(
                        "第" + lineNo + "行关联单据类型无效（应为 receipt/payment/receivable/payable）");
            }
            boolean directionMatchesRefType = DIRECTION_RECEIVABLE.equals(direction)
                    ? ("receipt".equals(refType) || DIRECTION_RECEIVABLE.equals(refType))
                    : ("payment".equals(refType) || DIRECTION_PAYABLE.equals(refType));
            if (!directionMatchesRefType) {
                throw BusinessException.badRequest(
                        "第" + lineNo + "行对冲方向(" + direction + ")与关联单据类型(" + refType + ")不一致");
            }
            if (item.getRefId() == null) {
                throw BusinessException.badRequest("第" + lineNo + "行关联单据ID不能为空");
            }
            if (item.getAmount() == null || item.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
                throw BusinessException.badRequest("第" + lineNo + "行对冲金额必须大于0");
            }
            if (DIRECTION_RECEIVABLE.equals(direction)) {
                receivableSum = receivableSum.add(item.getAmount());
            } else {
                payableSum = payableSum.add(item.getAmount());
            }
        }

        // ── 表头与明细一致性（等式口径，写死在此处）────────────────────────────────
        //   ① 应收方向明细金额合计 == receivableAmount
        //   ② 应付方向明细金额合计 == payableAmount
        //   ③ offsetAmount == min(receivableAmount, payableAmount)（双方实际对冲的净额）
        // ③ 是既有实体语义：offsetAmount 取两侧较小值，balanceAmount 为两侧差额（未对冲的余额）。
        if (offset.getReceivableAmount() == null || offset.getReceivableAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.badRequest("应收金额必须大于零");
        }
        if (offset.getPayableAmount() == null || offset.getPayableAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.badRequest("应付金额必须大于零");
        }
        if (receivableSum.compareTo(offset.getReceivableAmount()) != 0) {
            throw BusinessException.badRequest("应收方向明细合计 " + toPlain(receivableSum)
                    + " 与表头应收金额 " + toPlain(offset.getReceivableAmount()) + " 不一致");
        }
        if (payableSum.compareTo(offset.getPayableAmount()) != 0) {
            throw BusinessException.badRequest("应付方向明细合计 " + toPlain(payableSum)
                    + " 与表头应付金额 " + toPlain(offset.getPayableAmount()) + " 不一致");
        }
        BigDecimal offsetAmount = offset.getReceivableAmount().min(offset.getPayableAmount());
        if (offset.getOffsetAmount() != null && offset.getOffsetAmount().compareTo(offsetAmount) != 0) {
            throw BusinessException.badRequest("对冲金额应为应收与应付的较小值 " + toPlain(offsetAmount)
                    + "，当前传入 " + toPlain(offset.getOffsetAmount()));
        }
        BigDecimal balanceAmount = offset.getReceivableAmount().subtract(offset.getPayableAmount()).abs();

        offset.setOffsetNo(generateOffsetNo());
        offset.setOffsetAmount(offsetAmount);
        offset.setBalanceAmount(balanceAmount);
        offset.setOffsetDate(LocalDate.now());
        offset.setStatus("draft");
        save(offset);

        // Save offset items
        for (int i = 0; i < items.size(); i++) {
            OffsetItem item = items.get(i);
            item.setOffsetId(offset.getId());
            item.setLineNo(i + 1);
            offsetItemMapper.insert(item);
        }

        return offset;
    }

    private static String toPlain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Offset completeOffset(Long id) {
        Offset offset = getById(id);
        if (offset == null) {
            throw BusinessException.notFound("对冲单不存在");
        }
        if (!"draft".equals(offset.getStatus())) {
            throw BusinessException.badRequest("只有草稿状态的对冲单可以完成");
        }

        offset.setStatus("completed");
        updateById(offset);

        // Record capital flows for both sides
        capitalFlowService.recordOffsetFlow(offset);

        // 一张对冲单只开两张凭证（应收方向一张收款凭证、应付方向一张付款凭证）。
        // 不能复用 postReceiptVoucher/postPaymentVoucher：它们把「建凭证」与「核销一张单据」
        // 耦合在一个方法里，若按明细逐条调用会重复建凭证（N 条明细 → N 张凭证）。
        // 故拆成 createReceiptVoucher/createPaymentVoucher（只建凭证）+ writeOffReceivable/
        // writeOffPayable（按明细逐条核销）。
        try {
            paymentAccountingService.createReceiptVoucher(
                    offset.getId(),
                    offset.getOffsetNo(),
                    String.valueOf(offset.getPartyId()),
                    offset.getPartyName(),
                    offset.getOffsetAmount()
            );
        } catch (Exception e) {
            // 记账失败必须回滚，不允许「单据已提交、凭证缺失」的中间态（对齐 SAP 同一 LUW 语义）。
            log.error("创建对冲应收凭证失败，回滚本次操作: offsetNo={}", offset.getOffsetNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        try {
            paymentAccountingService.createPaymentVoucher(
                    offset.getId(),
                    offset.getOffsetNo(),
                    String.valueOf(offset.getPartyId()),
                    offset.getPartyName(),
                    offset.getOffsetAmount()
            );
        } catch (Exception e) {
            // 记账失败必须回滚，不允许「单据已提交、凭证缺失」的中间态（对齐 SAP 同一 LUW 语义）。
            log.error("创建对冲应付凭证失败，回滚本次操作: offsetNo={}", offset.getOffsetNo(), e);
            throw BusinessException.badRequest("记账失败，操作已回滚: " + e.getMessage());
        }

        // ── 按明细逐条核销 ────────────────────────────────────────────────────────
        // 兼容：历史草稿/API 单据可能没有明细。此时保持既有行为（只记账、不核销），
        // 记日志即可，不得抛错阻断历史单据。
        List<OffsetItem> items = offsetItemMapper.selectByOffsetId(offset.getId());
        if (items == null || items.isEmpty()) {
            log.warn("对冲单 {} 无明细，跳过逐条核销（兼容历史草稿/API 单据）", offset.getOffsetNo());
            return offset;
        }
        try {
            for (OffsetItem item : items) {
                // 只有直接指向应收/应付单（refType=receivable/payable 且带 refId）的明细才做核销；
                // 若明细引用的是收款/付款单（receipt/payment），其核销应在对应单据自身流程完成。
                if (DIRECTION_RECEIVABLE.equals(item.getDirection())
                        && DIRECTION_RECEIVABLE.equals(item.getRefType())
                        && item.getRefId() != null) {
                    paymentAccountingService.writeOffReceivable(item.getRefId(), item.getAmount());
                } else if (DIRECTION_PAYABLE.equals(item.getDirection())
                        && DIRECTION_PAYABLE.equals(item.getRefType())
                        && item.getRefId() != null) {
                    paymentAccountingService.writeOffPayable(item.getRefId(), item.getAmount());
                }
            }
        } catch (Exception e) {
            // 核销失败必须回滚整单（与「记账失败必须回滚」同一语义）：异常向上抛，
            // 由 @Transactional(rollbackFor = Exception.class) 回滚本单状态与资金流水。
            log.error("对冲单逐条核销失败，回滚本次操作: offsetNo={}", offset.getOffsetNo(), e);
            throw BusinessException.badRequest("核销失败，操作已回滚: " + e.getMessage());
        }

        return offset;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Offset cancelOffset(Long id, String reason) {
        Offset offset = getById(id);
        if (offset == null) {
            throw BusinessException.notFound("对冲单不存在");
        }
        if ("completed".equals(offset.getStatus())) {
            throw BusinessException.badRequest("已完成的对冲单不能取消");
        }

        offset.setStatus("cancelled");
        offset.setRemark(reason);
        updateById(offset);

        return offset;
    }

    @Override
    public List<OffsetItem> getItems(Long offsetId) {
        return offsetItemMapper.selectByOffsetId(offsetId);
    }

    @Override
    public String generateOffsetNo() {
        String prefix = "OF";
        String dateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        LambdaQueryWrapper<Offset> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(Offset::getOffsetNo, prefix + dateStr)
                .eq(Offset::getDeleted, 0)
                .orderByDesc(Offset::getOffsetNo)
                .last("LIMIT 1");
        Offset last = getOne(wrapper);
        int seq = 1;
        if (last != null) {
            String lastNo = last.getOffsetNo();
            seq = Integer.parseInt(lastNo.substring(lastNo.length() - 4)) + 1;
        }
        return prefix + dateStr + String.format("%04d", seq);
    }
}
