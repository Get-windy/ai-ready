package cn.aiedge.trade.mapper;

import cn.aiedge.trade.entity.ExternalSkuMapping;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 外部渠道商品/SKU 映射 Mapper。
 *
 * <p>tenant_id 由租户插件自动注入；无会话场景（定时同步）需由调用方先建立租户上下文。</p>
 */
@Mapper
public interface ExternalSkuMappingMapper extends BaseMapper<ExternalSkuMapping> {
}
