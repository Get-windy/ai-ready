package cn.aiedge.partner.mapper;

import cn.aiedge.partner.entity.Partner;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PartnerMapper extends BaseMapper<Partner> {

    @Select("SELECT * FROM partner WHERE partner_code = #{code} AND deleted = 0")
    Partner selectByCode(@Param("code") String code);
}
