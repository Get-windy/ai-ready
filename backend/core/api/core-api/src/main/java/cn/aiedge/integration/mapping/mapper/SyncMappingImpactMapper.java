package cn.aiedge.integration.mapping.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 映射「发布影响面」只读 Mapper（表 {@code sync_records}）。
 *
 * <p>要在发布映射前回答一个问题：<b>这套映射一动，会影响本租户多少张单据？</b>
 * {@code sync_records} 是同步引擎拉取时落下的**源端原始列表行**（JSONB），
 * 一个 (租户, 源单) 一行，是本地唯一能按单据类型精确计数的台账。</p>
 *
 * <p><b>⚠️ 只读</b>：本接口不做任何写操作；也不给 {@code sync_records} 建实体
 * （引擎表，字段随源端变化，实体化只会制造无谓的迁移负担）。</p>
 *
 * <p><b>租户口径</b>：{@code tenant_id} 是数据归属列，由服务层传**会话租户**
 * （平台通用方案同样用当前租户 —— 平台方案的映射作用于各租户自己的数据）。
 * 本表不在 {@code IGNORE_TENANT_TABLES} 的白名单语义里，插件不会替我们注入条件，
 * 所以每条 SQL 都显式写 {@code r.tenant_id = #{tenantId}}。</p>
 */
@Mapper
public interface SyncMappingImpactMapper {

    /**
     * 统计某租户下、某映射方案**覆盖到的** {@code sync_records} 行数（按单据类型分组）。
     *
     * <p>「覆盖到」= 单据类型既在 {@code sync_records} 里有数据，
     * 又在该方案**已发布**的映射行里登记过（{@code sync_field_mapping}）。
     * 方案里还没写映射的单据类型不计入 —— 否则发布这个方案根本影响不到那些数据，
     * 数字会虚高。</p>
     *
     * <p>方案按 {@code profile_code} 关联（{@code sync_data_source.mapping_profile}
     * 存的就是方案编码），只看 {@code deleted = 0 AND mapping_status = 'PUBLISHED'} 的行。
     * 基础资料在 {@code sync_records} 里存成 {@code master:<kind>}，映射行统称
     * {@code master}，所以这里额外允许 {@code m.bill_type = 'master'} 匹配 {@code master:%}。</p>
     *
     * @param tenantId    会话租户
     * @param sourceType  外部系统类型（如 ql361）；为空时不限
     * @param profileCode 映射方案编码（{@code default} = 平台通用那套）
     * @param billType    只统计该单据类型；为空时统计该方案覆盖的全部类型
     * @return 每行 {@code {billType, records}}（{@code records} 为 bigint）
     */
    @Select("SELECT r.bill_type AS \"billType\", count(*) AS \"records\" "
            + "FROM sync_records r "
            + "WHERE r.tenant_id = #{tenantId} "
            + "AND (#{billType} IS NULL OR r.bill_type = #{billType}) "
            + "AND EXISTS (SELECT 1 FROM sync_field_mapping m "
            + "  WHERE m.profile_code = #{profileCode} "
            + "    AND m.deleted = 0 "
            + "    AND m.mapping_status = 'PUBLISHED' "
            + "    AND (#{sourceType} IS NULL OR m.source_type = #{sourceType}) "
            + "    AND (m.bill_type = r.bill_type "
            + "         OR (m.bill_type = 'master' AND r.bill_type LIKE 'master:%'))) "
            + "GROUP BY r.bill_type "
            + "ORDER BY r.bill_type")
    List<Map<String, Object>> countRecordsByProfile(@Param("tenantId") Long tenantId,
                                                    @Param("sourceType") String sourceType,
                                                    @Param("profileCode") String profileCode,
                                                    @Param("billType") String billType);

    /**
     * 某方案在 {@code sync_records} 里**确实有存量数据**的单据类型。
     *
     * <p>用途：方案里通常登记了十几个单据类型，但该租户实际同步过的可能只有几个；
     * 只报「有数据且被本方案覆盖」的那些，影响估算才有意义；同时它天然给出
     * 「传进来的 billType 是否属于这个方案」的答案（不属于 ⇒ 结果为空）。</p>
     */
    @Select("SELECT DISTINCT r.bill_type "
            + "FROM sync_records r "
            + "WHERE r.tenant_id = #{tenantId} "
            + "AND (#{billType} IS NULL OR r.bill_type = #{billType}) "
            + "AND EXISTS (SELECT 1 FROM sync_field_mapping m "
            + "  WHERE m.profile_code = #{profileCode} "
            + "    AND m.deleted = 0 "
            + "    AND m.mapping_status = 'PUBLISHED' "
            + "    AND (m.bill_type = r.bill_type "
            + "         OR (m.bill_type = 'master' AND r.bill_type LIKE 'master:%'))) "
            + "ORDER BY r.bill_type")
    List<String> selectBillTypesWithRecords(@Param("tenantId") Long tenantId,
                                            @Param("profileCode") String profileCode,
                                            @Param("billType") String billType);
}
