package cn.aiedge.partner.mapper;

import cn.aiedge.partner.entity.PartnerRule;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PartnerRuleMapper extends BaseMapper<PartnerRule> {

    /**
     * 取指定日期生效的规则：生效日不晚于业务日、且未失效，按生效日倒序取第一条。
     */
    @Select("""
            SELECT * FROM partner_rule
             WHERE partner_id = #{partnerId}
               AND deleted = 0 AND status = 1
               AND effective_from <= #{bizDate}
               AND (effective_to IS NULL OR effective_to >= #{bizDate})
             ORDER BY effective_from DESC, id DESC
             LIMIT 1
            """)
    PartnerRule selectEffective(@Param("partnerId") Long partnerId,
                                @Param("bizDate") java.time.LocalDate bizDate);
}
