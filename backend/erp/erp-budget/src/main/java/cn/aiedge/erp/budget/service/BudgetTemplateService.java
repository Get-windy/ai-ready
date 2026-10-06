package cn.aiedge.erp.budget.service;

import cn.aiedge.erp.budget.dto.BudgetTemplateDTO;

import java.util.List;
import java.util.Map;

public interface BudgetTemplateService {

    BudgetTemplateDTO create(BudgetTemplateDTO dto);

    BudgetTemplateDTO update(Long id, BudgetTemplateDTO dto);

    void delete(Long id);

    BudgetTemplateDTO getById(Long id);

    /** 分页查询（pageNum/pageSize 均为 1 基，与本仓其它分页接口口径一致） */
    Map<String, Object> page(String keyword, Integer fiscalYear, String status, int pageNum, int pageSize);

    BudgetTemplateDTO publish(Long id);

    List<BudgetTemplateDTO> listByFiscalYear(Integer fiscalYear);

    void batchDelete(List<Long> ids);

    List<BudgetTemplateDTO> exportList(String keyword, Integer fiscalYear, String status);
}
