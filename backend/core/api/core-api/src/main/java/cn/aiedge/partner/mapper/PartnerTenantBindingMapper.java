package cn.aiedge.partner.mapper;

import cn.aiedge.partner.entity.PartnerTenantBinding;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PartnerTenantBindingMapper extends BaseMapper<PartnerTenantBinding> {

    @Select("SELECT * FROM partner_tenant_binding WHERE tenant_id = #{tenantId} AND deleted = 0 LIMIT 1")
    PartnerTenantBinding selectByTenantId(@Param("tenantId") Long tenantId);
}
