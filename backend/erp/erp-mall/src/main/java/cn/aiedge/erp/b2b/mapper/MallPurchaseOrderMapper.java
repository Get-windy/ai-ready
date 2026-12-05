package cn.aiedge.erp.b2b.mapper;

import cn.aiedge.erp.b2b.model.MallPurchaseOrder;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface MallPurchaseOrderMapper extends BaseMapper<MallPurchaseOrder> {

    /**
     * 平台侧待确认订单：跨租户读取，必须显式忽略租户插件。
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM mall_purchase_order WHERE deleted = 0 AND status = 0 "
            + "ORDER BY create_time DESC")
    List<MallPurchaseOrder> selectPendingIgnoreTenant();

    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM mall_purchase_order WHERE id = #{id} AND deleted = 0")
    MallPurchaseOrder selectByIdIgnoreTenant(@Param("id") Long id);
}
