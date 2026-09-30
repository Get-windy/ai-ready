package cn.aiedge.erp.invoice.print;

import cn.aiedge.erp.invoice.model.entity.Invoice;
import cn.aiedge.erp.invoice.repository.InvoiceRepository;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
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
        Map<String, Object> data = new LinkedHashMap<>(objectMapper.convertValue(
                invoice, new TypeReference<Map<String, Object>>() {
                }));
        // 与其它装配器保持一致：没有明细也给空列表，模板可以统一按 items 写
        data.put("items", java.util.List.of());
        return data;
    }

    @Override
    public String documentNo(Long documentId) {
        return invoiceRepository.findById(documentId).map(Invoice::getInvoiceNumber).orElse(null);
    }

    /**
     * 给模板设计器采样字段结构：取一条真实发票，原样走一遍 {@link #load(Long)}。
     *
     * <p>发票模块是 JPA、没有 mapper，这里用「取第一条」的最小查询拿到真实主键，
     * 不另写字段拼装逻辑，保证设计器给出的字段名/类型与实际打印完全一致。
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
        return load(docs.get(0).getId());
    }
}
