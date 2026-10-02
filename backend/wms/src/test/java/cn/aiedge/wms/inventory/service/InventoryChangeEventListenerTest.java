package cn.aiedge.wms.inventory.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.erp.stock.service.StockService;
import cn.aiedge.erp.stock.service.StockService.StockChangeContext;
import cn.aiedge.wms.exception.WmsBusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 库存变动分流的单测（L0-2，2026-10-02）。
 *
 * <p>验收判据就一条：<b>租户开没开 WMS，决定库存变动写哪本账</b> ——
 * 没开 WMS 的租户必须走 ERP 直写（{@link StockService}），
 * 绝不能再去碰 WMS 库位账（那正是「未开 WMS 的租户出库必失败」的根因）。</p>
 *
 * <p>另外覆盖两条「失败方向」：租户上下文取不到、读开通记录抛异常时，
 * 都必须判为「未开通 WMS」→ 走 ERP 直写（ERP 账是权威且永不缺席的那本；
 * 反向误判会让非 WMS 租户开单直接失败）。</p>
 */
@ExtendWith(MockitoExtension.class)
class InventoryChangeEventListenerTest {

    private static final Long TENANT = 2104228493089542145L;

    @Mock
    private InventoryService inventoryService;
    @Mock
    private StockService stockService;
    @Mock
    private ModuleEntitlementResolver entitlementResolver;
    @Mock
    private SecurityContext securityContext;

    @InjectMocks
    private InventoryChangeEventListener listener;

    private static InventoryChangeEvent inbound(BigDecimal qty, BigDecimal unitPrice) {
        return new InventoryChangeEvent(InventoryChangeEvent.ChangeType.INCREASE, 9001L, 77L, null, null,
                qty, "purchase_inbound", 5001L, "CGRK-001", 3L, "tester", unitPrice);
    }

    private static InventoryChangeEvent outbound(BigDecimal qty) {
        return new InventoryChangeEvent(InventoryChangeEvent.ChangeType.DECREASE, 9001L, 77L, null, null,
                qty, "sale_outbound", 6001L, "XSCK-001", 3L, "tester", null);
    }

    @Test
    @DisplayName("未开通 WMS 的租户：入库走 ERP 直写，成本一并入账，不碰 WMS 库位账")
    void routesInboundToErpWhenWmsNotOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("sale", "purchase", "warehouse"));
        when(stockService.increaseStock(eq(9001L), eq(77L), eq(new BigDecimal("12")), eq(new BigDecimal("8.5")),
                any(StockChangeContext.class))).thenReturn(true);

        listener.onInventoryChange(inbound(new BigDecimal("12"), new BigDecimal("8.5")));

        verify(stockService).increaseStock(eq(9001L), eq(77L), eq(new BigDecimal("12")), eq(new BigDecimal("8.5")),
                any(StockChangeContext.class));
        verifyNoInteractions(inventoryService);
    }

    @Test
    @DisplayName("开通 WMS 的租户：入库仍走 WMS 库位账（并带成本），不直写 ERP")
    void routesInboundToWmsWhenWmsOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(1L);
        when(entitlementResolver.tenantModuleCodes(1L)).thenReturn(Set.of("warehouse", "wms"));
        when(entitlementResolver.isModuleOpen(Set.of("warehouse", "wms"), "wms")).thenReturn(true);

        listener.onInventoryChange(inbound(new BigDecimal("12"), new BigDecimal("8.5")));

        verify(inventoryService).increase(eq(9001L), eq(77L), isNull(), isNull(), eq(new BigDecimal("12")),
                anyString(), eq("purchase_inbound"), eq(5001L), eq("CGRK-001"), eq(3L), eq("tester"),
                eq(new BigDecimal("8.5")));
        verifyNoInteractions(stockService);
    }

    @Test
    @DisplayName("未开通 WMS 的租户：出库走 ERP 直写（这就是「库存记录不存在，无法扣减」的修复点）")
    void routesOutboundToErpWhenWmsNotOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("warehouse", "sale"));
        when(stockService.decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class))).thenReturn(true);

        listener.onInventoryChange(outbound(new BigDecimal("3")));

        verify(stockService).decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class));
        verifyNoInteractions(inventoryService);
    }

    @Test
    @DisplayName("ERP 轨库存不足时抛业务异常，绝不静默放过（否则单据显示成功而库存不动）")
    void throwsWhenErpDecreaseFails() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("warehouse", "sale"));
        when(stockService.decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class))).thenReturn(false);

        WmsBusinessException ex = assertThrows(WmsBusinessException.class,
                () -> listener.onInventoryChange(outbound(new BigDecimal("3"))));
        assertTrue(ex.getMessage().contains("XSCK-001"),
                "异常消息要带上单据号，便于定位: " + ex.getMessage());
    }

    @Test
    @DisplayName("取不到租户上下文：判为未开通 WMS，走 ERP 直写")
    void fallsBackToErpWhenTenantUnknown() {
        when(securityContext.getCurrentTenantId()).thenReturn(null);
        when(stockService.decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class))).thenReturn(true);

        listener.onInventoryChange(outbound(new BigDecimal("3")));

        verify(stockService).decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class));
        verifyNoInteractions(inventoryService);
    }

    @Test
    @DisplayName("读租户开通记录异常：退回 ERP 直写，不把异常抛给业务方")
    void fallsBackToErpWhenModuleLookupFails() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenThrow(new IllegalStateException("db down"));
        when(stockService.decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class))).thenReturn(true);

        assertDoesNotThrow(() -> listener.onInventoryChange(outbound(new BigDecimal("3"))));

        verify(stockService).decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class));
        verifyNoInteractions(inventoryService);
    }

    @Test
    @DisplayName("数量为 0 的事件不产生任何库存动作（也不去查模块门）")
    void ignoresZeroQuantity() {
        listener.onInventoryChange(outbound(BigDecimal.ZERO));

        verifyNoInteractions(inventoryService);
        verify(securityContext, never()).getCurrentTenantId();
    }

    @Test
    @DisplayName("开通 WMS 的租户出库：走 WMS 库位账（decrease 只收增减量，不带成本）")
    void routesOutboundToWmsWhenWmsOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(1L);
        when(entitlementResolver.tenantModuleCodes(1L)).thenReturn(Set.of("wms"));
        when(entitlementResolver.isModuleOpen(Set.of("wms"), "wms")).thenReturn(true);

        listener.onInventoryChange(outbound(new BigDecimal("3")));

        verify(inventoryService).decrease(eq(9001L), eq(77L), isNull(), isNull(), eq(new BigDecimal("3")),
                anyString(), eq("sale_outbound"), eq(6001L), eq("XSCK-001"), eq(3L), eq("tester"));
        verifyNoInteractions(stockService);
    }

    @Test
    @DisplayName("模块码带后缀（wms:xxx）也算开通 —— 与 ModuleEntitlementResolver.isModuleOpen 的历史口径一致")
    void treatsPrefixedModuleCodeAsOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("warehouse", "wms:inventory"));
        when(entitlementResolver.isModuleOpen(Set.of("warehouse", "wms:inventory"), "wms")).thenReturn(true);

        listener.onInventoryChange(outbound(new BigDecimal("3")));

        verify(inventoryService).decrease(anyLong(), anyLong(), isNull(), isNull(), any(), anyString(),
                anyString(), anyLong(), anyString(), anyLong(), anyString());
        verifyNoInteractions(stockService);
    }
}
