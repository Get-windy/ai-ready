package cn.aiedge.org.service.impl;

import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.service.InternalSettlementPriceService;
import cn.aiedge.org.service.SysOrgService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 内部结算价服务实现（B7-3）。
 *
 * <p>四种策略：{@code COST}（默认）/ {@code COST_PLUS} / {@code MARKET} / {@code MANUAL}。
 * 未知取值与组织缺失一律**回落到默认的成本价口径**（保守：不加价、不虚增税负），
 * 但**成本单价本身缺失时返回 null** —— 绝不凭空造一个价。</p>
 *
 * @author AI-Ready Team
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InternalSettlementPriceServiceImpl implements InternalSettlementPriceService {

    public static final String MODE_COST = "COST";
    public static final String MODE_COST_PLUS = "COST_PLUS";
    public static final String MODE_MARKET = "MARKET";
    public static final String MODE_MANUAL = "MANUAL";

    private static final int SCALE = 2;

    private final SysOrgService sysOrgService;

    @Override
    public BigDecimal resolveUnitPrice(Long sellerOrgId, BigDecimal costUnitPrice, BigDecimal marketUnitPrice) {
        SysOrg seller = sellerOrgId != null ? sysOrgService.getById(sellerOrgId) : null;
        String mode = resolveMode(seller);

        switch (mode) {
            case MODE_MANUAL:
                // 手工指定：不由系统算 ⇒ 由单据上人工填，返回 null 而不是造一个价
                return null;
            case MODE_MARKET:
                return scale(marketUnitPrice);
            case MODE_COST_PLUS: {
                if (costUnitPrice == null) {
                    // 无成本单价 ⇒ 无从加成，交回人工（不瞎算）
                    return null;
                }
                BigDecimal rate = seller != null && seller.getInternalMarkupRate() != null
                        ? seller.getInternalMarkupRate() : BigDecimal.ZERO;
                return scale(costUnitPrice.multiply(BigDecimal.ONE.add(rate)));
            }
            case MODE_COST:
            default:
                // 默认口径：成本价。未知取值也回落到这里（保守，不加价）
                return scale(costUnitPrice);
        }
    }

    /** 取策略；组织缺失 / 未配置 / 取值非法一律回落到默认的成本价口径。 */
    private String resolveMode(SysOrg seller) {
        if (seller == null || seller.getInternalPriceMode() == null || seller.getInternalPriceMode().isBlank()) {
            return MODE_COST;
        }
        return seller.getInternalPriceMode().trim().toUpperCase();
    }

    private BigDecimal scale(BigDecimal v) {
        return v == null ? null : v.setScale(SCALE, RoundingMode.HALF_UP);
    }
}
