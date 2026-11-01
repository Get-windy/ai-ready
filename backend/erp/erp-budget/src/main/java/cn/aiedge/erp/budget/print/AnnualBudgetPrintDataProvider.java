package cn.aiedge.erp.budget.print;

import cn.aiedge.erp.budget.model.AnnualBudget;
import cn.aiedge.erp.budget.model.BudgetItem;
import cn.aiedge.erp.budget.repository.AnnualBudgetRepository;
import cn.aiedge.erp.budget.repository.BudgetItemRepository;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 年度预算单（预算编制单）打印数据装配器 —— **手写**，因为预算模块是 JPA，用不上通用装配器。
 *
 * <p>通用装配器 {@code GenericPrintDataProvider} 走 MyBatis-Plus 的 {@code BaseMapper}；
 * 而预算模块的 {@code AnnualBudget} / {@code BudgetItem} 是 JPA {@code @Entity} +
 * {@code JpaRepository}（表 {@code annual_budget} / {@code budget_item}），两套持久化栈不通。
 * 这正好合业界那条「取数逻辑放模型层、模板只管画」的路子：装配器直接问仓储要数据。</p>
 *
 * <p>字段名**就是模型属性名**（Jackson 转换），模板照着写；明细行的行号取 {@code sortOrder}
 * （预算明细没有 line_no 列）。</p>
 */
@Component
@RequiredArgsConstructor
public class AnnualBudgetPrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="finance-budget-plan">} 一致；不能含 `/`（它是路径段） */
    public static final String PAGE_CODE = "finance-budget-plan";

    private final AnnualBudgetRepository annualBudgetRepository;
    private final BudgetItemRepository budgetItemRepository;
    private final ObjectMapper objectMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        AnnualBudget doc = annualBudgetRepository.findById(documentId).orElse(null);
        if (doc == null) {
            return null;
        }
        // 单据归属 + 草稿打印校验：预算状态用小写 draft，由工具类统一识别；不通过抛 403
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, doc.getCreatedBy(),
                PrintDocumentOwnership.isDraftStatus(doc.getStatus()));
        return assemble(doc);
    }

    /**
     * 组装打印数据包（不做归属校验）。
     *
     * <p>采样单独走这里：设计器字段清单只取字段结构，样例单据可能属于他人，
     * 不能因为「没有打印他人单据权限」就让整个字段清单 403。</p>
     */
    private Map<String, Object> assemble(AnnualBudget doc) {
        Long documentId = doc.getId();
        Map<String, Object> data = new LinkedHashMap<>(toMap(doc));
        // 归属人字段与实体一致（BaseEntity.createdBy），供模板与后续权限判定使用
        data.put("createBy", doc.getCreatedBy());

        List<Map<String, Object>> rows = new ArrayList<>();
        int fallbackLineNo = 1;
        for (BudgetItem item : budgetItemRepository.findByBudgetIdOrderBySortOrderAsc(documentId)) {
            Map<String, Object> row = new LinkedHashMap<>(toMap(item));
            // 行号：预算明细用 sortOrder，为空时按顺序补
            row.put("lineNo", item.getSortOrder() != null ? item.getSortOrder() : fallbackLineNo);
            fallbackLineNo++;
            rows.add(row);
        }
        data.put("items", rows);
        return data;
    }

    @Override
    public String documentNo(Long documentId) {
        return annualBudgetRepository.findById(documentId).map(AnnualBudget::getBudgetNo).orElse(null);
    }

    /**
     * 给模板设计器采样字段结构：取一条真实年度预算单，复用 {@link #assemble(AnnualBudget)} 的拼装逻辑。
     *
     * <p>预算模块是 JPA、没有 mapper，这里用「取第一条」的最小查询拿到真实单据，
     * 再交给 {@link #assemble(AnnualBudget)} 装配 —— 明细（items）也随之带出，字段名/类型与真实打印一致。
     * <b>刻意不走 {@link #load(Long)}</b>：样例单据可能属于他人，归属校验不应拦住字段清单。
     * 不加期间/状态等业务过滤：样例只要一条能代表字段结构的单据即可。只取字段名与类型，值不下发。</p>
     *
     * <p>空库或取数异常时返回 null，由上层显示「暂无字段清单」，这属于正常分支。</p>
     */
    @Override
    public Map<String, Object> sample() {
        List<AnnualBudget> docs;
        try {
            docs = annualBudgetRepository.findAll(PageRequest.of(0, 1)).getContent();
        } catch (Exception e) {
            return null;
        }
        if (docs.isEmpty()) {
            return null;
        }
        return assemble(docs.get(0));
    }

    private Map<String, Object> toMap(Object bean) {
        return objectMapper.convertValue(bean, new TypeReference<Map<String, Object>>() {
        });
    }
}
