package cn.aiedge.integration.mapper;

import cn.aiedge.integration.model.SyncFieldMapping;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 同步字段映射 Mapper
 *
 * <p><b>⚠️ 本表在 {@code IGNORE_TENANT_TABLES} 清单里</b>（保留原因见 MyBatisPlusConfig）：
 * 平台通用映射落 {@code tenant_id = 0}，租户自有映射落本租户。因此插件不会自动注入条件，
 * <b>每条 SQL 都必须显式写租户谓词</b>：</p>
 * <ul>
 *   <li>读：{@code tenant_id = #{tenantId} OR tenant_id = 0}（通用 + 本租户）；</li>
 *   <li>写/删：只允许 {@code tenant_id = #{tenantId}} —— 平台通用行对租户只读，
 *       防止某个租户把全平台共用映射删掉。</li>
 * </ul>
 */
@Mapper
public interface SyncFieldMappingMapper extends BaseMapper<SyncFieldMapping> {

    /**
     * 根据配置ID和单据类型查询启用的字段映射（本租户 + 平台通用）
     */
    @Select("SELECT * FROM sync_field_mapping WHERE source_config_id = #{configId} AND bill_type = #{billType} "
            + "AND status = 1 AND deleted = 0 AND (tenant_id = #{tenantId} OR tenant_id = 0) "
            + "ORDER BY sort_order ASC")
    List<SyncFieldMapping> selectByConfigAndBillType(@Param("configId") Long configId,
                                                     @Param("billType") String billType,
                                                     @Param("tenantId") Long tenantId);

    /**
     * 根据配置ID查询所有字段映射（本租户 + 平台通用）
     */
    @Select("SELECT * FROM sync_field_mapping WHERE source_config_id = #{configId} AND deleted = 0 "
            + "AND (tenant_id = #{tenantId} OR tenant_id = 0) ORDER BY bill_type, sort_order ASC")
    List<SyncFieldMapping> selectByConfigId(@Param("configId") Long configId,
                                            @Param("tenantId") Long tenantId);

    /**
     * 按 id 取一条（本租户 + 平台通用），用于详情/更新的越权检查。
     */
    @Select("SELECT * FROM sync_field_mapping WHERE id = #{id} AND deleted = 0 "
            + "AND (tenant_id = #{tenantId} OR tenant_id = 0) LIMIT 1")
    SyncFieldMapping selectVisibleById(@Param("id") Long id, @Param("tenantId") Long tenantId);

    /**
     * 按 id 取一条**本租户自有**记录（平台通用行不算），用于更新/删除的归属校验。
     */
    @Select("SELECT * FROM sync_field_mapping WHERE id = #{id} AND deleted = 0 "
            + "AND tenant_id = #{tenantId} LIMIT 1")
    SyncFieldMapping selectOwnedById(@Param("id") Long id, @Param("tenantId") Long tenantId);

    /**
     * 根据配置ID删除本租户的所有字段映射（批量清理）。
     * <p>⚠️ 只删本租户：平台通用行（tenant_id=0）不在清理范围内。</p>
     */
    @Delete("DELETE FROM sync_field_mapping WHERE source_config_id = #{configId} AND tenant_id = #{tenantId}")
    int deleteByConfigId(@Param("configId") Long configId, @Param("tenantId") Long tenantId);
}
