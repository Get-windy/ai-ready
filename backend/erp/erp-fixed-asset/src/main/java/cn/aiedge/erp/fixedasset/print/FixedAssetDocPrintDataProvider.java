package cn.aiedge.erp.fixedasset.print;

import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 固定资产次级单据（处置/调拨/盘点/购置申请）的通用装配器。
 *
 * <p>这几张单据都是「JPA 单表 + 无明细子表 + 有一个单号字段」，字段名等于实体属性名。
 * 与其为每个单据抄一遍，不如把差异收敛成三个参数：pageCode、仓储、单号字段。</p>
 */
public class FixedAssetDocPrintDataProvider implements PrintDataProvider {

    private final String pageCode;
    private final JpaRepository<?, Long> repository;
    private final String docNoField;
    private final ObjectMapper objectMapper;

    public FixedAssetDocPrintDataProvider(String pageCode,
                                          JpaRepository<?, Long> repository,
                                          String docNoField,
                                          ObjectMapper objectMapper) {
        this.pageCode = pageCode;
        this.repository = repository;
        this.docNoField = docNoField;
        this.objectMapper = objectMapper;
    }

    @Override
    public String pageCode() {
        return pageCode;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        Object doc = repository.findById(documentId).orElse(null);
        if (doc == null) {
            return null;
        }
        Map<String, Object> data = objectMapper.convertValue(doc, new TypeReference<Map<String, Object>>() {
        });
        PrintDocumentOwnership.assertCanPrint(pageCode,
                data.get("createdBy"),
                PrintDocumentOwnership.isDraftStatus(data.get("status")));
        data.put("createBy", data.get("createdBy"));
        data.put("items", List.of());
        return data;
    }

    @Override
    public String documentNo(Long documentId) {
        return repository.findById(documentId)
                .map(doc -> objectMapper.convertValue(doc, new TypeReference<Map<String, Object>>() {
                }))
                .map(this::docNoOf)
                .orElse(null);
    }

    private String docNoOf(Map<String, Object> data) {
        Object value = data.get(docNoField);
        return value == null ? null : String.valueOf(value);
    }

    @Override
    public Map<String, Object> sample() {
        List<?> docs;
        try {
            docs = repository.findAll(PageRequest.of(0, 1)).getContent();
        } catch (Exception e) {
            return null;
        }
        if (docs.isEmpty()) {
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>(objectMapper.convertValue(
                docs.get(0), new TypeReference<Map<String, Object>>() {
                }));
        data.put("items", List.of());
        return data;
    }
}
