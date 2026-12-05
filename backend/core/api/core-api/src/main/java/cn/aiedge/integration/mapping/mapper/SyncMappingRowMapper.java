package cn.aiedge.integration.mapping.mapper;

import cn.aiedge.integration.mapping.entity.SyncMappingRow;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 映射行 Mapper（表 {@code sync_field_mapping}）。
 *
 * <p><b>⚠️ 本表在 {@code IGNORE_TENANT_TABLES} 里</b>：{@code tenant_id} 是**数据归属列**
 * （0 = 平台通用方案的行），不是「按会话租户过滤」的隔离列 ⇒ 插件不会自动注入条件，
 * <b>每条 SQL 都必须显式写谓词</b>：</p>
 * <ul>
 *   <li>读：由调用方传入**已解析并校验过归属**的 {@code profileId}（{@code SyncMappingServiceImpl} 负责判定
 *       「本租户方案 / 平台通用方案 / 否则 404」）—— 按 {@code profile_id} 过滤即等价于按归属过滤；</li>
 *   <li>写/删：同样只按 {@code profile_id}，归属校验在服务层完成，不会跨方案越界。</li>
 * </ul>
 *
 * <p>所有删除都是**物理删**（与旧 {@code SyncMappingServiceImpl#deleteByConfigId} 一致）：
 * 草稿经常被「整批替换」，软删会把 {@code deleted=1} 的行越积越多，
 * 而唯一索引 {@code uk_*} 与统计口径都只认 {@code deleted=0}，留着没有信息价值。
 * （旧接口 {@code DELETE} 走的逻辑删仍是逻辑删，本类不去动它。）</p>
 */
@Mapper
public interface SyncMappingRowMapper extends BaseMapper<SyncMappingRow> {

    /** 某方案某状态（DRAFT/PUBLISHED）的全部行，按单据类型 + 作用域 + 排序 */
    @Select("SELECT * FROM sync_field_mapping WHERE profile_id = #{profileId} AND deleted = 0 "
            + "AND mapping_status = #{mappingStatus} ORDER BY bill_type, scope, sort_order, id")
    List<SyncMappingRow> selectByProfileAndStatus(@Param("profileId") Long profileId,
                                                  @Param("mappingStatus") String mappingStatus);

    /** 某方案某单据类型某状态的行 */
    @Select("SELECT * FROM sync_field_mapping WHERE profile_id = #{profileId} AND deleted = 0 "
            + "AND mapping_status = #{mappingStatus} "
            + "AND (#{billType} IS NULL OR bill_type = #{billType}) "
            + "ORDER BY scope, sort_order, id")
    List<SyncMappingRow> selectByProfileBillTypeAndStatus(@Param("profileId") Long profileId,
                                                          @Param("billType") String billType,
                                                          @Param("mappingStatus") String mappingStatus);

    /** 物理删除某方案某单据类型某状态的行 */
    @Delete("DELETE FROM sync_field_mapping WHERE profile_id = #{profileId} AND mapping_status = #{mappingStatus} "
            + "AND (#{billType} IS NULL OR bill_type = #{billType})")
    int deleteByProfileBillTypeAndStatus(@Param("profileId") Long profileId,
                                         @Param("billType") String billType,
                                         @Param("mappingStatus") String mappingStatus);

    /** 物理删除某方案某状态的全部行（重建草稿 / 发布时用） */
    @Delete("DELETE FROM sync_field_mapping WHERE profile_id = #{profileId} AND mapping_status = #{mappingStatus}")
    int deleteByProfileAndStatus(@Param("profileId") Long profileId,
                                 @Param("mappingStatus") String mappingStatus);

    /**
     * 目标字段影响面：统计引用某目标字段的**已发布**行，按方案分组。
     *
     * <p>返回 {@code profile_id / bill_type / rows} 三列由服务层聚合（不在此处做 GROUP BY
     * 的字符串拼接，避免不同数据库方言差异）。</p>
     */
    @Select("SELECT profile_id AS \"profileId\", bill_type AS \"billType\", count(*) AS \"rows\" "
            + "FROM sync_field_mapping WHERE target_field = #{targetField} AND deleted = 0 "
            + "AND mapping_status = 'PUBLISHED' AND profile_id IS NOT NULL "
            + "GROUP BY profile_id, bill_type")
    List<Map<String, Object>> selectImpactByTargetField(@Param("targetField") String targetField);
}
