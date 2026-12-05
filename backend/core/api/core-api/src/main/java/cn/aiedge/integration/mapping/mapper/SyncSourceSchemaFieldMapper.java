package cn.aiedge.integration.mapping.mapper;

import cn.aiedge.integration.mapping.entity.SyncSourceSchemaField;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 源字段目录 Mapper。
 *
 * <p>⚠️ 在 {@code IGNORE_TENANT_TABLES} 里：{@code tenant_id} 是数据归属列（0 = 平台目录），
 * 读必须显式 {@code tenant_id IN (本租户, 0)}，写只允许本租户。</p>
 */
@Mapper
public interface SyncSourceSchemaFieldMapper extends BaseMapper<SyncSourceSchemaField> {
}
