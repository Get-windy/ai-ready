package cn.aiedge.partner.mapper;

import cn.aiedge.partner.entity.PartnerUser;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PartnerUserMapper extends BaseMapper<PartnerUser> {

    @Select("SELECT * FROM partner_user WHERE username = #{username} AND deleted = 0 LIMIT 1")
    PartnerUser selectByUsername(@Param("username") String username);
}
