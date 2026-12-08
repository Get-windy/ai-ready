package cn.aiedge.erp.finance.service.impl;

import cn.aiedge.erp.finance.mapper.FinanceAccountMapper;
import cn.aiedge.erp.finance.mapper.FinanceTransactionMapper;
import cn.aiedge.erp.finance.model.entity.FinanceAccount;
import cn.aiedge.erp.finance.model.entity.FinanceTransaction;
import cn.aiedge.erp.finance.service.FinanceTransactionService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 财务交易Service实现类
 */
@Slf4j
@Service
public class FinanceTransactionServiceImpl implements FinanceTransactionService {

    @Autowired
    private FinanceTransactionMapper financeTransactionMapper;

    @Autowired
    private FinanceAccountMapper financeAccountMapper;

    @Override
    public boolean createTransaction(FinanceTransaction transaction) {
        try {
            financeTransactionMapper.insert(transaction);
            return true;
        } catch (Exception e) {
            log.error("创建财务交易失败: transactionNo={}", transaction.getTransactionNo(), e);
            return false;
        }
    }

    @Override
    public List<FinanceTransaction> listTransactions(Integer transactionType, Integer status,
            LocalDateTime startDate, LocalDateTime endDate) {
        // 多个筛选条件必须同时生效（原 else-if 链会导致后传的条件被静默忽略）。
        return financeTransactionMapper.selectList(new LambdaQueryWrapper<FinanceTransaction>()
                .eq(transactionType != null, FinanceTransaction::getTransactionType, transactionType)
                .eq(status != null, FinanceTransaction::getStatus, status)
                .ge(startDate != null, FinanceTransaction::getTransactionTime, startDate)
                .le(endDate != null, FinanceTransaction::getTransactionTime, endDate)
                .orderByDesc(FinanceTransaction::getTransactionTime));
    }

    @Override
    public Object getTransactionStatistics(Integer bizType, String period) {
        // 在数据库内聚合，避免把整张交易表读进 JVM 再做多次 stream 过滤
        QueryWrapper<FinanceTransaction> wrapper = new QueryWrapper<>();
        wrapper.select(
                        "COUNT(*) AS total",
                        "COALESCE(SUM(CASE WHEN transaction_type = 1 THEN amount ELSE 0 END), 0) AS income",
                        "COALESCE(SUM(CASE WHEN transaction_type = 2 THEN amount ELSE 0 END), 0) AS expense")
                .eq(bizType != null, "biz_type", bizType);

        List<Map<String, Object>> rows = financeTransactionMapper.selectMaps(wrapper);
        Map<String, Object> row = rows.isEmpty() ? Map.of() : rows.get(0);

        long total = toLong(row.get("total"));
        double income = toDouble(row.get("income"));
        double expense = toDouble(row.get("expense"));

        return Map.of(
                "total", total,
                "income", income,
                "expense", expense,
                "net", income - expense
        );
    }

    private static long toLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static double toDouble(Object value) {
        return value instanceof Number n ? n.doubleValue() : 0D;
    }

    @Override
    public boolean approveTransaction(Long id, String approvedBy) {
        FinanceTransaction transaction = financeTransactionMapper.selectById(id);
        if (transaction == null) {
            return false;
        }
        transaction.setStatus(1);
        transaction.setApprovedBy(approvedBy);
        transaction.setApprovedAt(LocalDateTime.now());
        financeTransactionMapper.updateById(transaction);
        return true;
    }

    @Override
    public boolean revokeTransaction(Long id) {
        FinanceTransaction transaction = financeTransactionMapper.selectById(id);
        if (transaction == null) {
            return false;
        }
        transaction.setStatus(2);
        financeTransactionMapper.updateById(transaction);
        return true;
    }

    /**
     * 查询账户余额。
     *
     * <p><b>2026-09-23 修复</b>：原实现方法体只有 {@code return BigDecimal.ZERO;}，
     * 不查任何表 ⇒ 账户余额恒为 0（见 FINANCE_MODULE_AUDIT §2.4）。
     * 现取 {@code finance_account.balance}（由 {@code FinanceAccountService#updateAccountBalance}
     * 在收付款/提存等资金动作中维护）。</p>
     */
    @Override
    public BigDecimal getAccountBalance(Long accountId) {
        if (accountId == null) {
            return BigDecimal.ZERO;
        }
        FinanceAccount account = financeAccountMapper.selectById(accountId);
        return account != null && account.getBalance() != null ? account.getBalance() : BigDecimal.ZERO;
    }
}
