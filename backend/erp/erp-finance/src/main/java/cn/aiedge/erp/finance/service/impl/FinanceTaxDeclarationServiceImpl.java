package cn.aiedge.erp.finance.service.impl;

import cn.aiedge.erp.finance.mapper.FinanceTaxDeclarationMapper;
import cn.aiedge.erp.finance.model.entity.FinanceTaxDeclaration;
import cn.aiedge.erp.finance.service.FinanceTaxDeclarationService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * 税务申报Service实现类
 */
@Slf4j
@Service
public class FinanceTaxDeclarationServiceImpl implements FinanceTaxDeclarationService {

    @Autowired
    private FinanceTaxDeclarationMapper financeTaxDeclarationMapper;

    @Override
    public boolean createDeclaration(FinanceTaxDeclaration declaration) {
        try {
            financeTaxDeclarationMapper.insert(declaration);
            return true;
        } catch (Exception e) {
            log.error("创建税务申报失败: declarationNo={}", declaration.getDeclarationNo(), e);
            return false;
        }
    }

    @Override
    public List<FinanceTaxDeclaration> listDeclarations(Integer taxType,
            String declarationPeriod, Integer status) {
        // 多个筛选条件必须同时生效（原 else-if 链会导致后传的条件被静默忽略）。
        return financeTaxDeclarationMapper.selectList(new LambdaQueryWrapper<FinanceTaxDeclaration>()
                .eq(taxType != null, FinanceTaxDeclaration::getTaxType, taxType)
                .eq(declarationPeriod != null && !declarationPeriod.isBlank(),
                        FinanceTaxDeclaration::getDeclarationPeriod, declarationPeriod)
                .eq(status != null, FinanceTaxDeclaration::getStatus, status)
                .orderByDesc(FinanceTaxDeclaration::getDeclarationPeriod));
    }

    @Override
    public FinanceTaxDeclaration getDeclarationDetail(String declarationNo) {
        return financeTaxDeclarationMapper.findByDeclarationNo(declarationNo);
    }

    @Override
    public boolean updateDeclarationStatus(String declarationNo, Integer status) {
        FinanceTaxDeclaration declaration = financeTaxDeclarationMapper.findByDeclarationNo(declarationNo);
        if (declaration == null) {
            return false;
        }
        declaration.setStatus(status);
        financeTaxDeclarationMapper.updateById(declaration);
        return true;
    }

    @Override
    public Object getTaxPayableStatistics(String period) {
        // 按期间在数据库内聚合；period 为空时统计全部期间
        QueryWrapper<FinanceTaxDeclaration> wrapper = new QueryWrapper<>();
        wrapper.select(
                        "COALESCE(SUM(tax_amount), 0) AS total_tax",
                        "COALESCE(SUM(paid_amount), 0) AS paid_tax")
                .eq(StringUtils.hasText(period), "declaration_period", period);

        List<Map<String, Object>> rows = financeTaxDeclarationMapper.selectMaps(wrapper);
        Map<String, Object> row = rows.isEmpty() ? Map.of() : rows.get(0);

        double totalTax = toDouble(row.get("total_tax"));
        double paidTax = toDouble(row.get("paid_tax"));

        return Map.of(
                "totalTax", totalTax,
                "paidTax", paidTax,
                "unpaidTax", totalTax - paidTax
        );
    }

    private static double toDouble(Object value) {
        return value instanceof Number n ? n.doubleValue() : 0D;
    }
}
