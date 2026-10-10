package cn.aiedge.org.model;

import java.util.Arrays;

/**
 * 组织类型词表（B7-1）。
 *
 * <p>{@code COMPANY} 是「法人」的落点：只有它 {@code is_legal_entity = 1}，
 * 且其下所有组织通过 {@code sys_org.legal_entity_id} 归属到它。</p>
 */
public enum OrgType {

    /** 公司（法人主体） */
    COMPANY("公司(法人)"),
    /** 分公司 */
    BRANCH("分公司"),
    /** 门店 */
    STORE("门店"),
    /** 仓库 */
    WAREHOUSE("仓库"),
    /** 部门 */
    DEPT("部门");

    private final String label;

    OrgType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /**
     * 是否为「法人」类型。判定收敛到本方法一处，避免各处写 `"COMPANY".equals(...)` 漂移。
     */
    public boolean isLegalEntity() {
        return this == COMPANY;
    }

    /**
     * 编码是否合法（null / 空白 / 未收录一律视为非法）。
     */
    public static boolean isValid(String code) {
        if (code == null || code.isBlank()) {
            return false;
        }
        return Arrays.stream(values()).anyMatch(t -> t.name().equals(code.trim().toUpperCase()));
    }

    /**
     * 按编码取枚举；非法时返回 {@code null}（由调用方给出业务异常文案与上下文）。
     */
    public static OrgType fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim().toUpperCase();
        return Arrays.stream(values())
                .filter(t -> t.name().equals(normalized))
                .findFirst()
                .orElse(null);
    }
}
