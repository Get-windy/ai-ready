package cn.aiedge.erp.fixedasset.print;

import cn.aiedge.erp.fixedasset.repository.FixedAssetDisposalRepository;
import cn.aiedge.erp.fixedasset.repository.FixedAssetInventoryRepository;
import cn.aiedge.erp.fixedasset.repository.FixedAssetPurchaseRepository;
import cn.aiedge.erp.fixedasset.repository.FixedAssetTransferRepository;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 固定资产次级单据打印装配器登记表。
 *
 * <p>pageCode 与前端 ListDialog 打印按钮显式指定的编码一致，均不含 `/`
 * （业务级接口把它当路径段）。</p>
 */
@Configuration
public class FixedAssetPrintProvidersConfig {

    @Bean
    PrintDataProvider fixedAssetDisposalPrintProvider(FixedAssetDisposalRepository repository,
                                                      ObjectMapper objectMapper) {
        return new FixedAssetDocPrintDataProvider(
                "fixed-asset-disposal", repository, "disposalNo", objectMapper);
    }

    @Bean
    PrintDataProvider fixedAssetTransferPrintProvider(FixedAssetTransferRepository repository,
                                                      ObjectMapper objectMapper) {
        return new FixedAssetDocPrintDataProvider(
                "fixed-asset-transfer", repository, "transferNo", objectMapper);
    }

    @Bean
    PrintDataProvider fixedAssetInventoryPrintProvider(FixedAssetInventoryRepository repository,
                                                       ObjectMapper objectMapper) {
        return new FixedAssetDocPrintDataProvider(
                "fixed-asset-inventory", repository, "inventoryNo", objectMapper);
    }

    @Bean
    PrintDataProvider fixedAssetPurchasePrintProvider(FixedAssetPurchaseRepository repository,
                                                      ObjectMapper objectMapper) {
        return new FixedAssetDocPrintDataProvider(
                "fixed-asset-purchase", repository, "purchaseNo", objectMapper);
    }
}
