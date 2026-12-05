package cn.aiedge.erp.b2b.mapper;

import cn.aiedge.erp.b2b.model.MallSubscription;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface MallSubscriptionMapper extends BaseMapper<MallSubscription> {

    /**
     * 到期提醒任务用：跨租户读取即将到期的订阅（无会话上下文，必须显式忽略租户插件）。
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM mall_subscription "
            + "WHERE deleted = 0 AND status = 1 AND plan_type <> 'ENTERPRISE' "
            + "AND expire_time IS NOT NULL "
            + "AND expire_time <= now() + make_interval(days => #{days}) "
            + "ORDER BY expire_time ASC")
    List<MallSubscription> selectExpiringIgnoreTenant(@Param("days") int days);

    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE mall_subscription SET last_reminder_date = #{date}, update_time = now() "
            + "WHERE id = #{id} AND deleted = 0")
    int markRemindedIgnoreTenant(@Param("id") Long id, @Param("date") LocalDate date);
}
