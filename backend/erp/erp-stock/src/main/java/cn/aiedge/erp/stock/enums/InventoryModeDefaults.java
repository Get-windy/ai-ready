package cn.aiedge.erp.stock.enums;

import cn.aiedge.erp.stock.entity.Product;

/**
 * 租户库存管理模式 → 新建商品默认特性的映射。
 *
 * <p><b>只作用于新建商品</b>：仅在商品字段为 {@code null}（调用方未显式传值）时填充，
 * 显式传入的 0/1 一律保留。update 路径不调用本类，因此不会回溯改写存量商品。</p>
 *
 * <p>三个特性开关 <b>彼此独立</b>，本类只提供默认值，不做互斥校验 ——
 * 例如租户默认 BATCH，调用方显式传 {@code isSerialManaged=1} 时，
 * 结果会同时开启批次与序列号，这是允许的。</p>
 */
public final class InventoryModeDefaults {

    private InventoryModeDefaults() {
    }

    /**
     * 按租户模式补齐商品的新建默认值。
     *
     * @param product   待新建的商品
     * @param modeValue sys_config 中的 {@code inventory.mode} 原始值（可为空）
     */
    public static void apply(Product product, String modeValue) {
        if (product == null) {
            return;
        }
        switch (InventoryMode.fromString(modeValue)) {
            case BATCH -> {
                fillIfNull(product, 1, 1, 0);
            }
            case SERIAL -> {
                fillIfNull(product, 0, 0, 1);
            }
            case SKU -> {
                fillIfNull(product, 0, 0, 0);
            }
            default -> {
                // 枚举已穷举，保留分支只为避免以后新增模式时静默漏配
            }
        }
    }

    /**
     * 仅在调用方未显式传值时填充，顺序为：效期/批次、批次、序列号。
     */
    private static void fillIfNull(Product product, int batchExpiryManaged,
                                   int batchManaged, int serialManaged) {
        if (product.getIsBatchExpiryManaged() == null) {
            product.setIsBatchExpiryManaged(batchExpiryManaged);
        }
        if (product.getIsBatchManaged() == null) {
            product.setIsBatchManaged(batchManaged);
        }
        if (product.getIsSerialManaged() == null) {
            product.setIsSerialManaged(serialManaged);
        }
    }
}
