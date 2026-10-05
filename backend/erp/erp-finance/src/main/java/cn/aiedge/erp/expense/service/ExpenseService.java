package cn.aiedge.erp.expense.service;

import cn.aiedge.erp.expense.dto.ExpenseApplicationDTO;
import cn.aiedge.erp.expense.dto.ExpenseRequest;
import cn.aiedge.erp.expense.model.enumeration.ExpenseStatus;
import cn.aiedge.erp.expense.model.enumeration.ExpenseType;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public interface ExpenseService {
    
    ExpenseApplicationDTO applyExpense(ExpenseRequest request);
    
    ExpenseApplicationDTO getExpenseDetail(Long id);
    
    ExpenseApplicationDTO updateExpense(Long id, ExpenseRequest request);
    
    void deleteExpense(Long id);
    
    ExpenseApplicationDTO submitForApproval(Long id);
    
    ExpenseApplicationDTO approveExpense(Long id, String comment);
    
    ExpenseApplicationDTO rejectExpense(Long id, String reason);
    
    List<ExpenseApplicationDTO> getExpenseList(String applicantId, String departmentId,
                                                ExpenseStatus status, LocalDate startDate,
                                                LocalDate endDate, int page, int size);

    /**
     * 分页查询费用申请（返回 records/total，供前端分页组件使用）。
     *
     * <p>与 {@link #getExpenseList} 同口径，额外回传 total —— 否则前端拿不到总条数，
     * 分页（pageNum/pageSize）无法真正生效。</p>
     */
    Map<String, Object> getExpensePage(String applicantId, String departmentId,
                                       ExpenseStatus status, LocalDate startDate,
                                       LocalDate endDate, int page, int size);
    
    Map<String, Object> getExpenseStatistics(LocalDate startDate, LocalDate endDate,
                                              String departmentId, ExpenseType expenseType);

    ExpenseApplicationDTO withdrawApplication(Long id);
}