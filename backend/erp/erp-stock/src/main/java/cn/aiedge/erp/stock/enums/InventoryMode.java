package cn.aiedge.erp.stock.enums;

import lombok.extern.slf4j.Slf4j;

import java.util.Locale;

/**
 * 库存管理模式
 * <p>
 * BATCH  - 批次管理（生产日期、有效期）
 * SERIAL - 序列号管理（一物一码）
 * SKU    - SKU管理（简单库存单位）
 *
 * <p><b>语义</b>：这里的模式是「<b>新建商品时的默认特性来源</b>」，不是库存行为的
 * 全局开关，也不会回溯修改已有商品。商品上的
 * {@code is_batch_managed / is_batch_expiry_managed / is_serial_managed}
 * 三个开关彼此独立，允许同一商品后来同时开启多个特性。</p>
 */
@Slf4j
public enum InventoryMode {

    BATCH,
    SERIAL,
    SKU;

    /**
     * 解析配置值；空值或非法值统一按 {@link #SKU} 处理。
     *
     * <p>非法值不能静默当成 BATCH：那会让租户在配置写错时，新建商品被意外打开
     * 批次/效期管理。这里退到「什么都不开」的 SKU 并记录 warning，便于发现配置错误。</p>
     */
    public static InventoryMode fromString(String value) {
        if (value == null || value.isBlank()) {
            return SKU;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            log.warn("inventory.mode 配置值非法: [{}]，按 SKU 处理", value);
            return SKU;
        }
    }
}
