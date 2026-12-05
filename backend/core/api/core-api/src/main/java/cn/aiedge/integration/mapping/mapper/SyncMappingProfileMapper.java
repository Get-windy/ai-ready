package cn.aiedge.integration.mapping.mapper;

import cn.aiedge.integration.mapping.entity.SyncMappingProfile;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 映射方案 Mapper。
 *
 * <p>⚠️ {@code sync_mapping_profile} 在 {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES} 里 ——
 * 插件不会注入租户条件（{@code tenant_id} 是数据归属列：0 = 平台通用方案），
 * 因此**调用方必须显式**按 {@code tenant_id} 过滤，见 {@code SyncMappingServiceImpl}。</p>
 */
@Mapper
public interface SyncMappingProfileMapper extends BaseMapper<SyncMappingProfile> {
}
