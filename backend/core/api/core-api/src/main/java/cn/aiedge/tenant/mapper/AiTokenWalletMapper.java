package cn.aiedge.tenant.mapper;

import cn.aiedge.tenant.model.AiTokenWallet;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AiTokenWalletMapper extends BaseMapper<AiTokenWallet> {

    /** 原子扣减：余额不足时 0 行，消费不会扣成负数。 */
    @Update("UPDATE tenant_ai_token_wallet "
            + "SET balance_tokens = balance_tokens - #{tokens}, "
            + "    balance_amount = ((balance_tokens - #{tokens}) * #{pricePer1kFen}) / 1000, "
            + "    update_time = now() "
            + "WHERE tenant_id = #{tenantId} AND deleted = 0 AND balance_tokens >= #{tokens}")
    int deduct(@Param("tenantId") Long tenantId,
               @Param("tokens") long tokens,
               @Param("pricePer1kFen") long pricePer1kFen);

    /** 原子入账并刷新预警阈值。 */
    @Update("UPDATE tenant_ai_token_wallet "
            + "SET balance_tokens = balance_tokens + #{tokens}, "
            + "    balance_amount = ((balance_tokens + #{tokens}) * #{pricePer1kFen}) / 1000, "
            + "    last_recharge_tokens = #{tokens}, "
            + "    alert_threshold_tokens = GREATEST(alert_threshold_tokens, "
            + "        ((balance_tokens + #{tokens}) * #{alertPercent}) / 100), "
            + "    update_time = now() "
            + "WHERE tenant_id = #{tenantId} AND deleted = 0")
    int credit(@Param("tenantId") Long tenantId,
               @Param("tokens") long tokens,
               @Param("pricePer1kFen") long pricePer1kFen,
               @Param("alertPercent") int alertPercent);
}
