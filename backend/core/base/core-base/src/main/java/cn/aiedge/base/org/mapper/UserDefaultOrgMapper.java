package cn.aiedge.base.org.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 「用户默认组织」查询（B7-2）—— 写路径取默认单据组织用。
 *
 * <p>表 {@code sys_user_org} 带 {@code tenant_id} 且不在租户忽略清单内，因此本查询由租户插件
 * 自动补上 {@code tenant_id = <会话租户>}：**先租户、后组织**，不可能读到别的租户的授权行。
 * 故此处**不手写** tenant 条件（手写反而会与插件口径漂移）。</p>
 *
 * <p>放在 core-base 而不是 core-api 的 {@code cn.aiedge.org}：{@code erp-sales} 等业务模块只依赖
 * core-base（core-api 反向依赖它们），写路径的默认组织解析属于跨模块公共能力，必须在 core-base 才能被复用。</p>
 */
@Mapper
public interface UserDefaultOrgMapper {

    /**
     * 取某用户在同租户内的默认组织（每个用户至多一个，V11.621.0 部分唯一索引兜底）。
     *
     * @return 默认组织 id；未设默认组织时为 null
     */
    @Select("SELECT org_id FROM sys_user_org "
            + "WHERE user_id = #{userId} AND is_default = 1 AND deleted = 0 "
            + "ORDER BY id LIMIT 1")
    Long selectDefaultOrgId(@Param("userId") Long userId);
}
