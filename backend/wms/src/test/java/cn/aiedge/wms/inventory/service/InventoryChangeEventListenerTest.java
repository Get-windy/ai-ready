package cn.aiedge.wms.inventory.service;

import cn.aiedge.base.security.ModuleEntitlementResolver;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.erp.batchsn.service.BatchLedgerService;
import cn.aiedge.erp.stock.service.StockService;
import cn.aiedge.erp.stock.service.StockService.StockChangeContext;
import cn.aiedge.wms.exception.WmsBusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 库存变动监听的单测（2026-10-02 用户裁定后重写）。
 *
 * <p>裁定后的过账模型是**固定两步**，不再是"按模块门二选一"：</p>
 * <ol>
 *   <li><b>必经 + 裁决</b>：先写 {@code erp_stock}（{@link StockService}），不足即拒单；</li>
 *   <li><b>可选 + 跟随</b>：租户开通 {@code wms} 时才让库位账按同一增量跟随
 *       （{@link InventoryService#rebalanceWarehouseLevelRow}）；跟不上只记 ERROR，<b>不阻断</b>。</li>
 * </ol>
 *
 * <p>验收判据三条：① 任何租户（开没开 wms）ERP 账都必须被写；
 * ② 只有开通 wms 的租户才额外跟随库位账，且跟的是**同一增量**（出库为负）；
 * ③ 库位账跟随失败或抛异常，单据都不能失败（ERP 账已完成）。</p>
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
    @Mock
    private BatchLedgerService batchLedgerService;

    @InjectMocks
    private InventoryChangeEventListener listener;

    private static InventoryChangeEvent inbound(BigDecimal qty, BigDecimal unitPrice) {
        return new InventoryChangeEvent(InventoryChangeEvent.ChangeType.INCREASE, 9001L, 77L, null, null,
                qty, "purchase_inbound", 5001L, 5101L, "CGRK-001", 3L, "tester", unitPrice, null, null);
    }

    private static InventoryChangeEvent outbound(BigDecimal qty) {
        return new InventoryChangeEvent(InventoryChangeEvent.ChangeType.DECREASE, 9001L, 77L, null, null,
                qty, "sale_outbound", 6001L, 6101L, "XSCK-001", 3L, "tester", null, null, null);
    }

    /** 本类用例里 ERP 账（第一步）一律成功；各用例只关心第二步与其失败方向。
     *  拆成入/出两个：MockitoExtension 默认 STRICT_STUBS，多余的打桩会直接判失败。 */
    private void stockOkInbound() {
        when(stockService.increaseStock(eq(9001L), eq(77L), any(), any(), any(StockChangeContext.class)))
                .thenReturn(true);
    }

    private void stockOkOutbound() {
        when(stockService.decreaseStock(eq(9001L), eq(77L), any(), any(StockChangeContext.class)))
                .thenReturn(true);
    }

    // ── 第一步：ERP 账必经（与是否开通 WMS 无关）──────────────────────────

    @Test
    @DisplayName("未开通 WMS：入库写 ERP 账（带成本），不碰库位账")
    void inboundWritesErpOnlyWhenWmsNotOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("sale", "purchase", "warehouse"));
        stockOkInbound();

        listener.onInventoryChange(inbound(new BigDecimal("12"), new BigDecimal("8.5")));

        verify(stockService).increaseStock(eq(9001L), eq(77L), eq(new BigDecimal("12")),
                eq(new BigDecimal("8.5")), any(StockChangeContext.class));
        verifyNoInteractions(inventoryService);
    }

    @Test
    @DisplayName("批次台账：明细行 ID 随事件原样传给 Entry（多行同批次不再误判重复）")
    void forwardsSourceItemIdToBatchLedger() {
        when(securityContext.getCurrentTenantId()).thenReturn(null);
        stockOkInbound();

        listener.onInventoryChange(inbound(new BigDecimal("12"), new BigDecimal("8.5")));

        ArgumentCaptor<BatchLedgerService.Entry> captor =
                ArgumentCaptor.forClass(BatchLedgerService.Entry.class);
        verify(batchLedgerService).applyInbound(captor.capture());
        assertEquals(5101L, captor.getValue().sourceItemId());
        assertEquals("purchase_inbound", captor.getValue().sourceType());
        assertEquals(5001L, captor.getValue().sourceId());
    }

    @Test
    @DisplayName("未开通 WMS：出库写 ERP 账（这就是「库存记录不存在，无法扣减」的修复点）")
    void outboundWritesErpOnlyWhenWmsNotOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("warehouse", "sale"));
        stockOkOutbound();

        listener.onInventoryChange(outbound(new BigDecimal("3")));

        verify(stockService).decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class));
        verifyNoInteractions(inventoryService);
    }

    @Test
    @DisplayName("ERP 轨库存不足：抛业务异常拒单，且不去动库位账")
    void throwsWhenErpDecreaseFails() {
        // 刻意不打桩租户上下文：第一步就抛了，第二步（库位账跟随）根本不会执行 ——
        // 打了桩反而会被 STRICT_STUBS 判为 UnnecessaryStubbing（这条也正是"拒单时不碰库位账"的证据）
        when(stockService.decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class))).thenReturn(false);

        WmsBusinessException ex = assertThrows(WmsBusinessException.class,
                () -> listener.onInventoryChange(outbound(new BigDecimal("3"))));
        assertTrue(ex.getMessage().contains("XSCK-001"),
                "异常消息要带上单据号，便于定位: " + ex.getMessage());
        verifyNoInteractions(inventoryService);
    }

    // ── 第二步：库位账跟随（只有开通 wms 才做）───────────────────────────

    @Test
    @DisplayName("开通 WMS：入库先写 ERP 账，再让库位账跟随同一增量（成本一并带过去）")
    void inboundFollowsUpWmsLedgerWhenWmsOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(1L);
        when(entitlementResolver.tenantModuleCodes(1L)).thenReturn(Set.of("warehouse", "wms"));
        when(entitlementResolver.isModuleOpen(Set.of("warehouse", "wms"), "wms")).thenReturn(true);
        stockOkInbound();

        listener.onInventoryChange(inbound(new BigDecimal("12"), new BigDecimal("8.5")));

        // 第一步照样走 ERP —— 开通 WMS 不等于把 ERP 账让出去
        verify(stockService).increaseStock(eq(9001L), eq(77L), eq(new BigDecimal("12")),
                eq(new BigDecimal("8.5")), any(StockChangeContext.class));
        // 第二步库位账按 ERP 派生重算（不传增量：派生结果与增量无关）
        verify(inventoryService).rebalanceWarehouseLevelRow(eq(9001L), eq(77L), anyString(),
                eq("purchase_inbound"), eq(5001L), eq("CGRK-001"), eq(3L), eq("tester"));
    }

    @Test
    @DisplayName("开通 WMS：出库先写 ERP 账，再让库位账跟随同一增量（出库为负）")
    void outboundFollowsUpWmsLedgerWhenWmsOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(1L);
        when(entitlementResolver.tenantModuleCodes(1L)).thenReturn(Set.of("wms"));
        when(entitlementResolver.isModuleOpen(Set.of("wms"), "wms")).thenReturn(true);
        stockOkOutbound();

        listener.onInventoryChange(outbound(new BigDecimal("3")));

        verify(stockService).decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class));
        verify(inventoryService).rebalanceWarehouseLevelRow(eq(9001L), eq(77L), anyString(),
                eq("sale_outbound"), eq(6001L), eq("XSCK-001"), eq(3L), eq("tester"));
    }

    @Test
    @DisplayName("模块码带后缀（wms:xxx）也算开通 —— 与 ModuleEntitlementResolver.isModuleOpen 的历史口径一致")
    void treatsPrefixedModuleCodeAsOpen() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenReturn(Set.of("warehouse", "wms:inventory"));
        when(entitlementResolver.isModuleOpen(Set.of("warehouse", "wms:inventory"), "wms")).thenReturn(true);
        stockOkOutbound();

        listener.onInventoryChange(outbound(new BigDecimal("3")));

        verify(inventoryService).rebalanceWarehouseLevelRow(anyLong(), anyLong(), anyString(),
                anyString(), anyLong(), anyString(), anyLong(), anyString());
    }

    // ── 第三步：库位账跟不上，单据必须照样成功（可选层不许阻断基础业务）──

    @Test
    @DisplayName("库位账跟随返回 false（无行/不足）：单据不失败，ERP 账保持已过账")
    void wmsFollowUpReturningFalseDoesNotBreakDocument() {
        when(securityContext.getCurrentTenantId()).thenReturn(1L);
        when(entitlementResolver.tenantModuleCodes(1L)).thenReturn(Set.of("warehouse", "wms"));
        when(entitlementResolver.isModuleOpen(Set.of("warehouse", "wms"), "wms")).thenReturn(true);
        stockOkOutbound();
        when(inventoryService.rebalanceWarehouseLevelRow(anyLong(), anyLong(), anyString(), anyString(),
                anyLong(), anyString(), anyLong(), anyString())).thenReturn(false);

        assertDoesNotThrow(() -> listener.onInventoryChange(outbound(new BigDecimal("3"))));

        verify(stockService).decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class));
    }

    @Test
    @DisplayName("库位账跟随抛异常：被吞掉并记 ERROR，单据不失败（「不断档」的关键用例）")
    void wmsFollowUpThrowingDoesNotBreakDocument() {
        when(securityContext.getCurrentTenantId()).thenReturn(1L);
        when(entitlementResolver.tenantModuleCodes(1L)).thenReturn(Set.of("warehouse", "wms"));
        when(entitlementResolver.isModuleOpen(Set.of("warehouse", "wms"), "wms")).thenReturn(true);
        stockOkOutbound();
        when(inventoryService.rebalanceWarehouseLevelRow(anyLong(), anyLong(), anyString(), anyString(),
                anyLong(), anyString(), anyLong(), anyString()))
                .thenThrow(new IllegalStateException("wms ledger down"));

        assertDoesNotThrow(() -> listener.onInventoryChange(outbound(new BigDecimal("3"))));

        verify(stockService).decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class));
    }

    // ── 失败方向：判不出租户 / 读开通记录异常 → 不做第二步，但 ERP 账照写 ──

    @Test
    @DisplayName("取不到租户上下文：照写 ERP 账，跳过库位账跟随")
    void skipsWmsFollowUpWhenTenantUnknown() {
        when(securityContext.getCurrentTenantId()).thenReturn(null);
        stockOkOutbound();

        listener.onInventoryChange(outbound(new BigDecimal("3")));

        verify(stockService).decreaseStock(eq(9001L), eq(77L), eq(new BigDecimal("3")),
                any(StockChangeContext.class));
        verifyNoInteractions(inventoryService);
    }

    @Test
    @DisplayName("读租户开通记录异常：照写 ERP 账，跳过库位账跟随，不把异常抛给业务方")
    void skipsWmsFollowUpWhenModuleLookupFails() {
        when(securityContext.getCurrentTenantId()).thenReturn(TENANT);
        when(entitlementResolver.tenantModuleCodes(TENANT)).thenThrow(new IllegalStateException("db down"));
        stockOkOutbound();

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
        verifyNoInteractions(stockService);
        verify(securityContext, never()).getCurrentTenantId();
    }
}
