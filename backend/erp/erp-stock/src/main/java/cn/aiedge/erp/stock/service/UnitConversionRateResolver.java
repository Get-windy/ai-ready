package cn.aiedge.erp.stock.service;

import cn.aiedge.erp.stock.entity.ProductUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/**
 * 单据行「多单位换算率快照」解析器（审计 A7）。
 *
 * <p>换算率的唯一权威来源是商品档案 {@code erp_product_unit.conversion_rate}
 * （相对基本单位 = 1 的倍数）。但**历史单据不得按当前档案率重算**：
 * 档案率被改动后，若查询期再回读档案，旧单据的数量/金额换算会跟着变，账实不符且不可追溯。</p>
 *
 * <p>因此统一口径：</p>
 * <ul>
 *   <li><b>写</b>：建单/改单时调用本解析器，把「当时的」档案率写死到单据行的
 *       {@code conversion_rate} 快照列；</li>
 *   <li><b>读</b>：重算/打印/查询历史单据一律读快照列，**不回读档案**；
 *       快照为 NULL（历史行）时退回旧口径（解析 {@code conversion_relation} 文本）。</li>
 * </ul>
 *
 * <p>解析不出来时返回 {@code null}（不猜）：商品不存在、商品无单位行、
 * 单据行的计价单位在档案里找不到对应单位行，都会返回 null，让调用方保持快照为空。</p>
 */
@Service
@RequiredArgsConstructor
public class UnitConversionRateResolver {

    private final ProductUnitService productUnitService;

    /**
     * 解析「商品 + 单位名」在**当前档案**下的换算率，供建单/改单写入快照。
     *
     * @param productId 商品ID，为空返回 null
     * @param unitName  单据行的计价单位名（对应 {@code erp_product_unit.unit_name}），
     *                  为空时取基本单位
     * @return 换算率（相对基本单位的倍数）；无法解析返回 null
     */
    public BigDecimal resolveRate(Long productId, String unitName) {
        if (productId == null) {
            return null;
        }
        List<ProductUnit> units = productUnitService.getByProductId(productId);
        if (units == null || units.isEmpty()) {
            return null;
        }
        ProductUnit baseUnit = null;
        for (ProductUnit u : units) {
            if (u.getIsBaseUnit() != null && u.getIsBaseUnit() == 1) {
                baseUnit = u;
                break;
            }
        }
        if (baseUnit == null) {
            baseUnit = units.get(0);
        }

        String target = unitName == null ? null : unitName.trim();
        if (target == null || target.isEmpty()) {
            return normalize(baseUnit.getConversionRate());
        }
        for (ProductUnit u : units) {
            if (u.getUnitName() != null && target.equals(u.getUnitName().trim())) {
                return normalize(u.getConversionRate());
            }
        }
        // 档案里没有该单位行 —— 不猜，留空由读取侧退回旧口径
        return null;
    }

    /** 单位行的换算率缺失时按基本单位口径取 1，避免把 NULL 当成 0 参与乘法。 */
    private BigDecimal normalize(BigDecimal rate) {
        return rate != null ? rate : BigDecimal.ONE;
    }
}
