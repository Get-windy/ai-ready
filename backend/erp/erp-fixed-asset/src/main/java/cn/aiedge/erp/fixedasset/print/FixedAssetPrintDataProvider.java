package cn.aiedge.erp.fixedasset.print;

import cn.aiedge.erp.fixedasset.model.FixedAsset;
import cn.aiedge.erp.fixedasset.repository.FixedAssetRepository;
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
 * 固定资产卡片打印装配器。
 *
 * <p>固定资产是 JPA 实体，通用装配器（MyBatis-Plus）用不上，手写一份。
 * pageCode {@code fixed-asset-doc} 与前端打印按钮显式指定的编码一致；
 * 列表页的结果集打印另有编码，两者不共用模板。</p>
 */
@Component
@RequiredArgsConstructor
public class FixedAssetPrintDataProvider implements PrintDataProvider {

    public static final String PAGE_CODE = "fixed-asset-doc";

    private final FixedAssetRepository assetRepository;
    private final ObjectMapper objectMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        FixedAsset asset = assetRepository.findById(documentId).orElse(null);
        if (asset == null) {
            return null;
        }
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, asset.getCreatedBy(),
                PrintDocumentOwnership.isDraftStatus(asset.getStatus()));
        return assemble(asset);
    }

    private Map<String, Object> assemble(FixedAsset asset) {
        Map<String, Object> data = new LinkedHashMap<>(objectMapper.convertValue(
                asset, new TypeReference<Map<String, Object>>() {
                }));
        data.put("createBy", asset.getCreatedBy());
        data.put("items", List.of());
        return data;
    }

    @Override
    public String documentNo(Long documentId) {
        return assetRepository.findById(documentId).map(FixedAsset::getAssetCode).orElse(null);
    }

    @Override
    public Map<String, Object> sample() {
        List<FixedAsset> docs;
        try {
            docs = assetRepository.findAll(PageRequest.of(0, 1)).getContent();
        } catch (Exception e) {
            return null;
        }
        return docs.isEmpty() ? null : assemble(docs.get(0));
    }
}
