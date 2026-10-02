package cn.aiedge.wms.inventory.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 移动加权平均成本口径用例（V11.588.0 收尾，第二批整改指令 T3）。
 *
 * <p>对应验收项：「无价时保持原单价」—— WMS 收货明细取不到采购订单价时
 * （{@code ReceiptServiceImpl#resolveReceiptCost} 返回 null），库存数量照增、
 * **单价保持不动**，绝不按 0 参与加权（否则会把历史成本拉低成假数）。</p>
 *
 * <p>被测方法是纯函数，不依赖 Spring 上下文，因此直接以静态方法调用。</p>
 */
class InventoryCostTest {

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    @Test
    @DisplayName("无价时保持原单价（不按 0 加权）")
    void keepsOldPriceWhenInboundPriceIsNull() {
        // 旧：10 件 × 8.50；本次：5 件、无价 ⇒ 单价必须仍为 8.50
        assertEquals(0, bd("8.50").compareTo(
                InventoryServiceImpl.weightedAverageCost(bd("10"), bd("8.50"), bd("5"), null)));
    }

    @Test
    @DisplayName("无价且原单价也为空时仍为空（不伪造成本）")
    void staysNullWhenBothPricesMissing() {
        assertNull(InventoryServiceImpl.weightedAverageCost(bd("10"), null, bd("5"), null));
    }

    @Test
    @DisplayName("首笔入库（旧数量为 0）直接取本次价")
    void takesInboundPriceOnFirstReceipt() {
        assertEquals(0, bd("12.30").compareTo(
                InventoryServiceImpl.weightedAverageCost(bd("0"), null, bd("7"), bd("12.30"))));
    }

    @Test
    @DisplayName("正常加权平均：(10×8.50 + 5×10.00) / 15 = 9.00")
    void computesWeightedAverage() {
        assertEquals(0, bd("9.00").compareTo(
                InventoryServiceImpl.weightedAverageCost(bd("10"), bd("8.50"), bd("5"), bd("10.00"))));
    }

    @Test
    @DisplayName("加权结果按 4 位小数四舍五入")
    void roundsToFourDecimals() {
        // (3×1 + 1×1.00005) / 4 = 1.0000125 → 1.0000
        assertEquals(0, bd("1.0000").compareTo(
                InventoryServiceImpl.weightedAverageCost(bd("3"), bd("1"), bd("1"), bd("1.00005"))));
    }
}
