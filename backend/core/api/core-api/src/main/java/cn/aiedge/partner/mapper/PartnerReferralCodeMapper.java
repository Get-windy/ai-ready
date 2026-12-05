package cn.aiedge.partner.mapper;

import cn.aiedge.partner.entity.PartnerReferralCode;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PartnerReferralCodeMapper extends BaseMapper<PartnerReferralCode> {

    @Select("SELECT * FROM partner_referral_code WHERE code = #{code} AND deleted = 0 LIMIT 1")
    PartnerReferralCode selectByCode(@Param("code") String code);
}
