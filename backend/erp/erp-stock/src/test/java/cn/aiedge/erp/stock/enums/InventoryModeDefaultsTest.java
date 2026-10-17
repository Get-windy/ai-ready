package cn.aiedge.erp.stock.enums;

import cn.aiedge.erp.stock.entity.Product;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 库存模式 → 新建商品默认特性的纯逻辑测试（不连库）。
 */
class InventoryModeDefaultsTest {

    @Test
    void batchModeShouldEnableBatchAndExpiryOnly() {
        Product product = new Product();

        InventoryModeDefaults.apply(product, "BATCH");

        assertEquals(1, product.getIsBatchExpiryManaged());
        assertEquals(1, product.getIsBatchManaged());
        assertEquals(0, product.getIsSerialManaged());
    }

    @Test
    void serialModeShouldEnableSerialOnly() {
        Product product = new Product();

        InventoryModeDefaults.apply(product, "SERIAL");

        assertEquals(0, product.getIsBatchExpiryManaged());
        assertEquals(0, product.getIsBatchManaged());
        assertEquals(1, product.getIsSerialManaged());
    }

    @Test
    void skuModeShouldDisableAllTracing() {
        Product product = new Product();

        InventoryModeDefaults.apply(product, "SKU");

        assertEquals(0, product.getIsBatchExpiryManaged());
        assertEquals(0, product.getIsBatchManaged());
        assertEquals(0, product.getIsSerialManaged());
    }

    @Test
    void explicitValuesShouldNeverBeOverwritten() {
        Product product = new Product();
        // 显式关闭批次/效期，但显式开启序列号：三个开关彼此独立
        product.setIsBatchExpiryManaged(0);
        product.setIsBatchManaged(0);
        product.setIsSerialManaged(1);

        InventoryModeDefaults.apply(product, "BATCH");

        assertEquals(0, product.getIsBatchExpiryManaged());
        assertEquals(0, product.getIsBatchManaged());
        assertEquals(1, product.getIsSerialManaged());
    }

    @Test
    void partialExplicitValuesShouldOnlyFillNulls() {
        Product product = new Product();
        product.setIsBatchManaged(0);

        InventoryModeDefaults.apply(product, "BATCH");

        assertEquals(1, product.getIsBatchExpiryManaged());
        assertEquals(0, product.getIsBatchManaged());
        assertEquals(0, product.getIsSerialManaged());
    }

    @Test
    void invalidOrEmptyModeShouldFallbackToSku() {
        Product invalid = new Product();
        InventoryModeDefaults.apply(invalid, "NOT_A_MODE");
        assertEquals(0, invalid.getIsBatchExpiryManaged());
        assertEquals(0, invalid.getIsBatchManaged());
        assertEquals(0, invalid.getIsSerialManaged());

        Product empty = new Product();
        InventoryModeDefaults.apply(empty, null);
        assertEquals(0, empty.getIsBatchExpiryManaged());
        assertEquals(0, empty.getIsBatchManaged());
        assertEquals(0, empty.getIsSerialManaged());
    }

    @Test
    void modeValueShouldBeCaseInsensitiveAndTrimmed() {
        Product product = new Product();

        InventoryModeDefaults.apply(product, "  serial  ");

        assertEquals(0, product.getIsBatchExpiryManaged());
        assertEquals(0, product.getIsBatchManaged());
        assertEquals(1, product.getIsSerialManaged());
    }
}
