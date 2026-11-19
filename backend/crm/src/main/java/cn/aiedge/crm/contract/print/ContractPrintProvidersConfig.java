package cn.aiedge.crm.contract.print;

import cn.aiedge.crm.contract.mapper.ContractClauseMapper;
import cn.aiedge.crm.contract.mapper.ContractMapper;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.GenericPrintDataProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 合同打印装配器。
 *
 * <p>主表 {@code crm_contract} + 条款 {@code crm_contract_clause}（按 sort_order 排序）。
 * pageCode 用 {@code crm-contract-doc}：列表页的结果集打印已占用 {@code crm-contract}，
 * 单据模板与结果集模板共用同一 pageCode 会互相覆盖（项目既有守卫规则）。
 * 路径参数不能含 `/`。</p>
 */
@Configuration
public class ContractPrintProvidersConfig {

    @Bean
    PrintDataProvider crmContractPrintProvider(ContractMapper docMapper, ContractClauseMapper clauseMapper,
                                               ObjectMapper objectMapper) {
        return new GenericPrintDataProvider(
                "crm-contract-doc", docMapper, clauseMapper, "contract_id", "sort_order", objectMapper);
    }
}
