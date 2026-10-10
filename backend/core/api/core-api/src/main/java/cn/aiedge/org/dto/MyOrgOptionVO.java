package cn.aiedge.org.dto;

import lombok.Data;

/**
 * 「我的组织」下拉选项（B7-2）。
 *
 * <p>给业务页面（如销售订单列表筛选、单据头选组织）用的**轻量**选项：只含选择器需要的字段，
 * 且**只需登录**即可读取（不对业务操作员要求 {@code tenant-admin:org:*} 管理权限）。
 * 可见范围 = 当前用户在 {@code sys_user_org} 里被授权的组织（设计书 §10.5 第 3 点：
 * 「能选哪些法人取决于用户被授权哪些法人」）。</p>
 */
@Data
public class MyOrgOptionVO {

    /** 组织 id（sys_org.id） */
    private Long id;

    /** 组织名称 */
    private String name;

    /** 组织编码 */
    private String code;

    /** 组织类型（COMPANY/BRANCH/STORE/WAREHOUSE/DEPT） */
    private String orgType;

    /** 是否为该用户的默认组织 */
    private Boolean isDefault;
}
