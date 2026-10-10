package cn.aiedge.erp.pricing.engine;

/**
 * 规则动作枚举（B-1）：闭集，可由配置校验，杜绝表达式/脚本注入面。
 */
public enum PricingActionType {

    /** 固定价：actionValue 即最终单价，不依赖基准价 */
    FIXED_PRICE,
    /** 折扣率：基准价 × (1 - actionValue%) */
    DISCOUNT_RATE,
    /** 直减额：基准价 - actionValue */
    DISCOUNT_AMOUNT,
    /** 加价率：基准价 × (1 + actionValue%) */
    MARKUP,
    /** 取整：基准价四舍五入到 actionValue 的倍数（缺省步长 1） */
    ROUND;

    public static boolean isValid(String raw) {
        if (raw == null) {
            return false;
        }
        for (PricingActionType type : values()) {
            if (type.name().equals(raw.trim())) {
                return true;
            }
        }
        return false;
    }
}
