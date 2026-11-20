package cn.aiedge.erp.b2b.mapper;

import cn.aiedge.erp.b2b.model.MallPaymentRecord;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商城线下付款单 Mapper。
 *
 * <p>租户隔离由 {@code AiReadyTenantLineInnerInterceptor} 自动注入（表含 tenant_id，
 * 且未登记在忽略清单中），因此 {@code selectById} 在天生跨租户时查不到行。</p>
 */
@Mapper
public interface MallPaymentRecordMapper extends BaseMapper<MallPaymentRecord> {
}
