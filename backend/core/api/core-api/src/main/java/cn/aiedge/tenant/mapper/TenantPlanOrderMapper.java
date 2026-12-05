package cn.aiedge.tenant.mapper;

import cn.aiedge.tenant.model.TenantPlanOrder;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface TenantPlanOrderMapper extends BaseMapper<TenantPlanOrder> {

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM tenant_plan_order WHERE deleted = 0 AND status = 0 ORDER BY create_time DESC")
    List<TenantPlanOrder> selectPendingIgnoreTenant();

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM tenant_plan_order WHERE id = #{id} AND deleted = 0")
    TenantPlanOrder selectByIdIgnoreTenant(@Param("id") Long id);

    /**
     * 指定租户在区间内已支付的档位订单实收合计（分）。
     *
     * <p>伙伴考核用：伙伴会话没有 tenantId，租户插件会注入 {@code tenant_id = null}，
     * 因此必须忽略插件并显式按目标租户过滤。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT COALESCE(SUM(price), 0) FROM tenant_plan_order
             WHERE deleted = 0 AND status = 1 AND order_type = 'PLAN'
               AND tenant_id = #{tenantId}
               AND confirmed_time >= #{start} AND confirmed_time < #{end}
            """)
    Long sumPaidPlanAmountIgnoreTenant(@Param("tenantId") Long tenantId,
                                       @Param("start") java.time.LocalDateTime start,
                                       @Param("end") java.time.LocalDateTime end);

    /**
     * 退款完成监听器更新订单状态：监听器运行在审批人的请求线程里，
     * 会话租户通常不是订单所属租户，普通 updateById 会被注入错误的 tenant_id（更新 0 行）。
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("""
            UPDATE tenant_plan_order
               SET status = #{status}, remark = #{remark}, update_time = now()
             WHERE id = #{id} AND deleted = 0
            """)
    int updateStatusIgnoreTenant(@Param("id") Long id,
                                 @Param("status") Integer status,
                                 @Param("remark") String remark);
}
