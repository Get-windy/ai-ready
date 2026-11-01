package cn.aiedge.erp.invoice.print;

import cn.aiedge.erp.invoice.model.entity.Invoice;
import cn.aiedge.erp.invoice.model.enums.InvoiceStatus;
import cn.aiedge.erp.invoice.repository.InvoiceRepository;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发票打印装配器 —— **手写**，因为发票是 JPA（{@code @Table(name="invoice")} + {@code JpaRepository}），
 * 通用装配器走的是 MyBatis-Plus 的 BaseMapper，两套持久化栈不通。
 *
 * <p>单表单据：{@code invoice_item} 在本库里没有对应的仓储（发票明细由申请单带出、
 * 库里目前也没有数据），所以只摊主表 —— 要打明细表时再补一个带明细的版本。</p>
 */
@Component
@RequiredArgsConstructor
public class InvoicePrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="finance-invoice">} 一致；不能含 `/` */
    public static final String PAGE_CODE = "finance-invoice";

    private final InvoiceRepository invoiceRepository;
    private final ObjectMapper objectMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        Invoice invoice = invoiceRepository.findById(documentId).orElse(null);
        if (invoice == null) {
            return null;
        }
        // 单据归属 + 草稿打印校验：他人单据需 print:others，草稿单需 print:draft；不通过抛 403
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, invoice.getCreatedBy(),
                invoice.getInvoiceStatus() == InvoiceStatus.DRAFT);
        return assemble(invoice);
    }

    /**
     * 组装打印数据包（不做归属校验）。
     *
     * <p>采样单独走这里：设计器字段清单只取字段结构，样例单据可能属于他人，
     * 不能因为「没有打印他人单据权限」就让整个字段清单 403。</p>
     */
    private Map<String, Object> assemble(Invoice invoice) {
        Map<String, Object> data = new LinkedHashMap<>(objectMapper.convertValue(
                invoice, new TypeReference<Map<String, Object>>() {
                }));
        // 归属人字段与实体一致（BaseEntity.createdBy），供模板与后续权限判定使用
        data.put("createBy", invoice.getCreatedBy());
        // 与其它装配器保持一致：没有明细也给空列表，模板可以统一按 items 写
        data.put("items", java.util.List.of());
        return data;
    }

    @Override
    public String documentNo(Long documentId) {
        return invoiceRepository.findById(documentId).map(Invoice::getInvoiceNumber).orElse(null);
    }

    /**
     * 给模板设计器采样字段结构：取一条真实发票，复用 {@link #assemble(Invoice)} 的拼装逻辑。
     *
     * <p>发票模块是 JPA、没有 mapper，这里用「取第一条」的最小查询拿到真实单据。
     * 不另写字段拼装逻辑，保证设计器给出的字段名/类型与实际打印完全一致。
     * <b>刻意不走 {@link #load(Long)}</b>：样例单据可能属于他人，归属校验不应拦住字段清单。
     * 只取字段名与类型，值不下发。</p>
     *
     * <p>空库或取数异常时返回 null，由上层显示「暂无字段清单」，这属于正常分支。</p>
     */
    @Override
    public Map<String, Object> sample() {
        List<Invoice> docs;
        try {
            docs = invoiceRepository.findAll(PageRequest.of(0, 1)).getContent();
        } catch (Exception e) {
            return null;
        }
        if (docs.isEmpty()) {
            return null;
        }
        return assemble(docs.get(0));
    }
}
