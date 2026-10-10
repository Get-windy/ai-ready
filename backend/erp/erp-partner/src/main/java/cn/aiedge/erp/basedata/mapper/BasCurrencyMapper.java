package cn.aiedge.erp.basedata.mapper;

import cn.aiedge.erp.basedata.entity.BasCurrency;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 币种档案 Mapper（{@code bas_currency}）。
 */
@Mapper
public interface BasCurrencyMapper extends BaseMapper<BasCurrency> {

    /**
     * 引用保护：该币种编码被汇率档案引用的行数（作为源币种或目标币种）。
     *
     * <p>{@code bas_exchange_rate} 是当前唯一真实引用 {@code bas_currency.code} 的表，
     * 故删除币种前必须查它；查询由租户拦截器自动带上本租户条件。
     */
    @Select("SELECT COUNT(*) FROM bas_exchange_rate "
            + "WHERE (from_code = #{code} OR to_code = #{code}) AND deleted = 0")
    Long countUsedByCode(@Param("code") String code);
}
