package cn.aiedge.erp.expense.print;

import cn.aiedge.erp.expense.model.ExpenseApplication;
import cn.aiedge.erp.expense.model.ExpenseItem;
import cn.aiedge.erp.expense.model.enumeration.ExpenseStatus;
import cn.aiedge.erp.expense.repository.ExpenseApplicationRepository;
import cn.aiedge.erp.expense.repository.ExpenseItemRepository;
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
 * 费用申请单打印装配器。
 *
 * <p>费用模块是 JPA（{@code ExpenseApplication} + {@code JpaRepository}），
 * 通用装配器只支持 MyBatis-Plus，所以手写一份。</p>
 *
 * <p>pageCode {@code expense-application} 与前端 PrintButton 显式指定的编码一致，
 * 不能含 `/`（业务级接口把它当路径段）。</p>
 */
@Component
@RequiredArgsConstructor
public class ExpenseApplicationPrintDataProvider implements PrintDataProvider {

    public static final String PAGE_CODE = "expense-application";

    private final ExpenseApplicationRepository applicationRepository;
    private final ExpenseItemRepository itemRepository;
    private final ObjectMapper objectMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        ExpenseApplication application = applicationRepository.findById(documentId).orElse(null);
        if (application == null) {
            return null;
        }
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, application.getCreatedBy(),
                application.getStatus() == ExpenseStatus.DRAFT);
        return assemble(application);
    }

    private Map<String, Object> assemble(ExpenseApplication application) {
        Map<String, Object> data = new LinkedHashMap<>(objectMapper.convertValue(
                application, new TypeReference<Map<String, Object>>() {
                }));
        data.put("createBy", application.getCreatedBy());

        List<Map<String, Object>> rows = new ArrayList<>();
        for (ExpenseItem item : itemRepository.findByExpenseApplicationId(application.getId())) {
            Map<String, Object> row = objectMapper.convertValue(item, new TypeReference<Map<String, Object>>() {
            });
            // 明细里的 expenseApplication 是完整实体对象，打印用不到且体积大
            row.remove("expenseApplication");
            rows.add(row);
        }
        rows.sort(Comparator.comparingInt((Map<String, Object> row) ->
                row.get("sequenceNumber") == null ? 0 : ((Number) row.get("sequenceNumber")).intValue()));
        data.put("items", rows);
        return data;
    }

    @Override
    public String documentNo(Long documentId) {
        return applicationRepository.findById(documentId).map(ExpenseApplication::getApplicationCode).orElse(null);
    }

    /** 设计器字段采样：只给结构，不做归属校验 */
    @Override
    public Map<String, Object> sample() {
        List<ExpenseApplication> docs;
        try {
            docs = applicationRepository.findAll(PageRequest.of(0, 1)).getContent();
        } catch (Exception e) {
            return null;
        }
        return docs.isEmpty() ? null : assemble(docs.get(0));
    }
}
