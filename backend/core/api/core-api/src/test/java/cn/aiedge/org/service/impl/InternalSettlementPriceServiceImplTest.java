package cn.aiedge.org.service.impl;

import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.service.SysOrgService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

/**
 * {@link InternalSettlementPriceServiceImpl} 纯 Mockito 单测（B7-3 法人间内部交易）。
 *
 * <p>钉死四件事：① 默认口径 = **成本价**（未配 / 组织缺失 / 取值非法都回落它）；
 * ② COST_PLUS 按加成率算并保留 2 位；③ MARKET 取市场价；
 * ④ **MANUAL 或缺所需单价时返回 null** —— 由人工填，绝不瞎造一个价。</p>
 */
@ExtendWith(MockitoExtension.class)
class InternalSettlementPriceServiceImplTest {

    @Mock
    private SysOrgService sysOrgService;

    private InternalSettlementPriceServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new InternalSettlementPriceServiceImpl(sysOrgService);
    }

    @Test
    @DisplayName("未配策略 ⇒ 默认成本价（并保留 2 位小数，HALF_UP）")
    void defaultModeIsCost() {
        when(sysOrgService.getById(10L)).thenReturn(org(null, null));

        BigDecimal price = service.resolveUnitPrice(10L, new BigDecimal("12.345"), new BigDecimal("99.00"));

        assertEquals(new BigDecimal("12.35"), price);
    }

    @Test
    @DisplayName("COST_PLUS ⇒ 成本 × (1 + 加成率)")
    void costPlusAppliesRate() {
        when(sysOrgService.getById(10L)).thenReturn(org("COST_PLUS", new BigDecimal("0.10")));

        BigDecimal price = service.resolveUnitPrice(10L, new BigDecimal("12.00"), null);

        assertEquals(new BigDecimal("13.20"), price);
    }

    @Test
    @DisplayName("COST_PLUS 但加成率为 null ⇒ 按 0 加成（等于成本价），不报错")
    void costPlusWithNullRateIsZeroMarkup() {
        when(sysOrgService.getById(10L)).thenReturn(org("COST_PLUS", null));

        assertEquals(new BigDecimal("12.00"), service.resolveUnitPrice(10L, new BigDecimal("12.00"), null));
    }

    @Test
    @DisplayName("MARKET ⇒ 取市场单价")
    void marketUsesMarketPrice() {
        when(sysOrgService.getById(10L)).thenReturn(org("MARKET", null));

        assertEquals(new BigDecimal("99.00"), service.resolveUnitPrice(10L, new BigDecimal("12.00"), new BigDecimal("99.00")));
    }

    @Test
    @DisplayName("MANUAL ⇒ 返回 null（由单据人工填，系统不造价）")
    void manualReturnsNull() {
        when(sysOrgService.getById(10L)).thenReturn(org("MANUAL", null));

        assertNull(service.resolveUnitPrice(10L, new BigDecimal("12.00"), new BigDecimal("99.00")));
    }

    @Test
    @DisplayName("COST_PLUS 但成本单价缺失 ⇒ null（无从加成，交回人工）")
    void costPlusWithoutCostReturnsNull() {
        when(sysOrgService.getById(10L)).thenReturn(org("COST_PLUS", new BigDecimal("0.10")));

        assertNull(service.resolveUnitPrice(10L, null, null));
    }

    @Test
    @DisplayName("未知策略取值 ⇒ 回落到成本价（保守口径）")
    void unknownModeFallsBackToCost() {
        when(sysOrgService.getById(10L)).thenReturn(org("SOMETHING_ELSE", new BigDecimal("9.99")));

        assertEquals(new BigDecimal("12.00"), service.resolveUnitPrice(10L, new BigDecimal("12.00"), new BigDecimal("99.00")));
    }

    @Test
    @DisplayName("调出法人组织不存在 ⇒ 回落到成本价（不阻断、不瞎造）")
    void missingOrgFallsBackToCost() {
        when(sysOrgService.getById(10L)).thenReturn(null);

        assertEquals(new BigDecimal("12.00"), service.resolveUnitPrice(10L, new BigDecimal("12.00"), new BigDecimal("99.00")));
    }

    @Test
    @DisplayName("组织ID为空 ⇒ 回落成本价，且不查库")
    void nullOrgIdFallsBackToCost() {
        assertEquals(new BigDecimal("12.00"), service.resolveUnitPrice(null, new BigDecimal("12.00"), null));
    }

    @Test
    @DisplayName("成本单价缺失（COST）⇒ null，绝不凭空造价")
    void costWithoutCostReturnsNull() {
        when(sysOrgService.getById(10L)).thenReturn(org("COST", null));

        assertNull(service.resolveUnitPrice(10L, null, new BigDecimal("99.00")));
    }

    private SysOrg org(String mode, BigDecimal markupRate) {
        SysOrg o = new SysOrg();
        o.setId(10L);
        o.setOrgType("COMPANY");
        o.setIsLegalEntity(1);
        o.setInternalPriceMode(mode);
        o.setInternalMarkupRate(markupRate);
        return o;
    }
}
