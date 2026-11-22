package cn.aiedge.identity.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 统一登录入口的「身份发现」查询（匿名调用，无会话租户）。
 *
 * <p>只返回**数量**，不返回租户/店铺名称：手机号是个人信息，
 * 匿名接口暴露「这个号码属于谁」会被用来枚举。具体身份在认证通过后再展示。</p>
 */
@Mapper
public interface IdentityDiscoveryMapper {

    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT count(DISTINCT u.id)
            FROM sys_user u
            WHERE u.deleted = 0 AND u.status = 1
              AND length(regexp_replace(COALESCE(u.phone, ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
              AND regexp_replace(u.phone, '[^0-9]', '', 'g') = #{phone}
            """)
    int countStaff(@Param("phone") String phone);

    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT count(DISTINCT s.id)
            FROM shop_user s
            JOIN shop_user_tenant st ON st.shop_user_id = s.id
            WHERE s.deleted = 0 AND st.deleted = 0 AND st.status = 1 AND st.enabled = 1
              AND length(regexp_replace(COALESCE(s.phone, ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
              AND regexp_replace(s.phone, '[^0-9]', '', 'g') = #{phone}
            """)
    int countMall(@Param("phone") String phone);
}
