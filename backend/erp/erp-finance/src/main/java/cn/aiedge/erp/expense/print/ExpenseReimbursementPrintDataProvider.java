package cn.aiedge.erp.expense.print;

import cn.aiedge.erp.expense.model.ExpenseApplication;
import cn.aiedge.erp.expense.model.ExpenseItem;
import cn.aiedge.erp.expense.model.ExpenseReimbursement;
import cn.aiedge.erp.expense.model.enumeration.ExpenseStatus;
import cn.aiedge.erp.expense.repository.ExpenseApplicationRepository;
import cn.aiedge.erp.expense.repository.ExpenseItemRepository;
import cn.aiedge.erp.expense.repository.ExpenseReimbursementRepository;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 费用报销单打印装配器。
 *
 * <p>报销单自身字段较少（金额、收款账户、状态），申请人/部门/费用明细都在关联的
 * 申请单上。这里把申请单作为 {@code application} 子对象一并下发，并把常用字段
 * 补到顶层，模板既能直接引用 {@code applicantName}，也能用 {@code application.purpose}。</p>
 */
@Component
@RequiredArgsConstructor
public class ExpenseReimbursementPrintDataProvider implements PrintDataProvider {

    public static final String PAGE_CODE = "expense-reimbursement";

    private final ExpenseReimbursementRepository reimbursementRepository;
    private final ExpenseApplicationRepository applicationRepository;
    private final ExpenseItemRepository itemRepository;
    private final ObjectMapper objectMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        ExpenseReimbursement reimbursement = reimbursementRepository.findById(documentId).orElse(null);
        if (reimbursement == null) {
            return null;
        }
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, reimbursement.getCreatedBy(),
                reimbursement.getStatus() == ExpenseStatus.DRAFT);
        return assemble(reimbursement);
    }

    private Map<String, Object> assemble(ExpenseReimbursement reimbursement) {
        Map<String, Object> data = new LinkedHashMap<>(objectMapper.convertValue(
                reimbursement, new TypeReference<Map<String, Object>>() {
                }));
        data.put("createBy", reimbursement.getCreatedBy());

        List<Map<String, Object>> rows = new ArrayList<>();
        ExpenseApplication application = reimbursement.getApplicationId() == null
                ? null
                : applicationRepository.findById(reimbursement.getApplicationId()).orElse(null);

        if (application != null) {
            Map<String, Object> appData = objectMapper.convertValue(
                    application, new TypeReference<Map<String, Object>>() {
                    });
            data.put("application", appData);
            // 只补顶层缺失字段，不覆盖报销单自身的金额/状态/申请人
            copyIfAbsent(data, appData, "applicantName", "departmentName", "expenseTypeDesc",
                    "purpose", "description", "applyDate", "currency");

            for (ExpenseItem item : itemRepository.findByExpenseApplicationId(application.getId())) {
                Map<String, Object> row = objectMapper.convertValue(
                        item, new TypeReference<Map<String, Object>>() {
                        });
                row.remove("expenseApplication");
                rows.add(row);
            }
            rows.sort(Comparator.comparingInt((Map<String, Object> row) ->
                    row.get("sequenceNumber") == null ? 0 : ((Number) row.get("sequenceNumber")).intValue()));
        }

        data.put("items", rows);
        return data;
    }

    private void copyIfAbsent(Map<String, Object> target, Map<String, Object> source, String... keys) {
        for (String key : keys) {
            if (target.get(key) == null && source.get(key) != null) {
                target.put(key, source.get(key));
            }
        }
    }

    @Override
    public String documentNo(Long documentId) {
        return reimbursementRepository.findById(documentId)
                .map(ExpenseReimbursement::getVoucherNo)
                .orElse(null);
    }

    @Override
    public Map<String, Object> sample() {
        List<ExpenseReimbursement> docs;
        try {
            docs = reimbursementRepository.findAll(PageRequest.of(0, 1)).getContent();
        } catch (Exception e) {
            return null;
        }
        return docs.isEmpty() ? null : assemble(docs.get(0));
    }
}
