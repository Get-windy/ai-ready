package cn.aiedge.tenant.mapper;

import cn.aiedge.tenant.model.AiTokenOrder;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface AiTokenOrderMapper extends BaseMapper<AiTokenOrder> {

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM tenant_ai_token_order WHERE id = #{id} AND deleted = 0")
    AiTokenOrder selectByIdIgnoreTenant(@Param("id") Long id);

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM tenant_ai_token_order WHERE status = 0 AND deleted = 0 "
            + "ORDER BY create_time DESC")
    List<AiTokenOrder> selectPendingIgnoreTenant();
}
