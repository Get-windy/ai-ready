package cn.aiedge.partner.mapper;

import cn.aiedge.partner.entity.PartnerCommission;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface PartnerCommissionMapper extends BaseMapper<PartnerCommission> {

    @Select("""
            SELECT * FROM partner_commission
             WHERE order_id = #{orderId} AND deleted = 0
               AND commission_type <> 'REVERSAL'
            """)
    List<PartnerCommission> selectByOrderId(@Param("orderId") Long orderId);

    @Select("""
            SELECT COALESCE(SUM(commission_amount), 0) FROM partner_commission
             WHERE partner_id = #{partnerId} AND deleted = 0
               AND status IN (0, 1)
            """)
    Long sumUnsettled(@Param("partnerId") Long partnerId);
}
