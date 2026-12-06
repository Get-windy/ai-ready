package cn.aiedge.integration.mapping.service;

import cn.aiedge.integration.mapping.dto.MappingDtos;

import java.util.List;
import java.util.Map;

/**
 * 外链同步字段映射 v2 服务（{@code /api/v1/sync-mapping/**} 的业务入口）。
 *
 * <p>旧接口 {@code /api/v1/sync-config/{configId}/field-mappings} 仍由
 * {@code SyncFieldMappingService} 提供且行为不变；本接口只承载 v2 的
 * 「方案 / 草稿 / 发布 / 回滚 / 值字典 / 字段目录 / 影响分析」。</p>
 */
public interface SyncMappingV2Service {

    // ══════════════════════════ 方案 ══════════════════════════

    /** 当前可见的方案：本租户自有 + 平台通用（{@code tenant_id=0} 且 default） */
    List<MappingDtos.ProfileVO> listProfiles(String sourceType);

    /** 新建方案（可从一个已有方案的已发布行复制草稿） */
    MappingDtos.ProfileVO createProfile(MappingDtos.ProfileCreateRequest request);

    /** 确保草稿存在（无草稿则从已发布行复制） */
    MappingDtos.ProfileVO ensureDraft(Long profileId);

    /** 发布：校验草稿 → 删旧 PUBLISHED → 草稿转 PUBLISHED → 版本+1 → 写快照 */
    MappingDtos.ProfileVO publish(Long profileId, String remark);

    /** 回滚：按某版本快照重建草稿并发布为新版本 */
    MappingDtos.ProfileVO rollback(Long profileId, Integer version);

    /** 方案的全部版本记录（新→旧） */
    List<MappingDtos.RevisionVO> listRevisions(Long profileId);

    /**
     * 方案发布/回滚**审计**记录（新→旧，分页）。
     *
     * <p>只读：审计行的写入在 {@link #publish} / {@link #rollback} 的发布流程里（本方法不碰写路径）。
     * 方案可见性校验与 {@link #listRevisions} 同口径 —— 平台通用方案（{@code tenant_id=0}
     * 且 {@code profile_code=default}）的审计对租户可读，别人的方案一律 404。</p>
     *
     * @return {@code records/total/current/size/pages} 五键固定结构（前端表格按这套读）
     */
    Map<String, Object> listAudits(Long profileId, Integer pageNum, Integer pageSize);

    // ══════════════════════════ 映射行 ══════════════════════════

    /** 查询映射行（{@code mappingStatus} 缺省取已发布；单据类型可空） */
    List<MappingDtos.MappingRowVO> listMappings(Long profileId, String billType, String mappingStatus);

    /** 批量保存草稿（按 profile + billType + DRAFT 全量替换） */
    List<MappingDtos.MappingRowVO> batchSave(Long profileId, MappingDtos.MappingBatchRequest request);

    /** 从预置模板初始化草稿 */
    List<MappingDtos.MappingRowVO> initTemplate(Long profileId, String billType);

    /** 校验映射行（无 ERROR 才允许发布） */
    List<MappingDtos.MappingIssue> validate(Long profileId, String billType);

    /** 用样例数据预览映射结果 */
    MappingDtos.PreviewResult preview(Long profileId, MappingDtos.PreviewRequest request);

    /** 导出（方案 + 单据类型 + 行） */
    MappingDtos.MappingExport export(Long profileId, String billType);

    /** 导入（写草稿） */
    List<MappingDtos.MappingRowVO> importRows(Long profileId, MappingDtos.MappingBatchRequest request);

    // ══════════════════════════ 值字典 ══════════════════════════

    List<MappingDtos.ValueMapVO> listValueMaps(String sourceType);

    MappingDtos.ValueMapVO createValueMap(MappingDtos.ValueMapRequest request);

    MappingDtos.ValueMapVO updateValueMap(Long id, MappingDtos.ValueMapRequest request);

    void deleteValueMap(Long id);

    // ══════════════════════════ 源字段目录 ══════════════════════════

    List<MappingDtos.SchemaFieldVO> listSchemaFields(String sourceType, String billType);

    /** 以「本次上报的清单」整体替换该 sourceType + billType 的目录，返回写入条数 */
    int refreshSchemaFields(MappingDtos.SchemaRefreshRequest request);

    // ══════════════════════════ 影响分析 ══════════════════════════

    /** 某目标字段被哪些方案/单据类型引用（已发布行为准） */
    MappingDtos.ImpactVO impact(String sourceType, String targetField);

    /**
     * 发布影响估算：该方案已发布的映射覆盖到**本租户多少存量单据**。
     *
     * <p>数据取自 {@code sync_records}（同步引擎的源端原始行台账），
     * 按单据类型分组统计；{@code billType} 非空时只算该类型。
     * 平台通用方案同样按**当前会话租户**统计 —— 映射是全租户共用，数据不是。</p>
     *
     * <p>只读：不影响发布 / 回滚流程。</p>
     */
    MappingDtos.ProfileImpactVO profileImpact(Long profileId, String billType);

    /** 供控制器/测试共用：解析后的字典（用于预览与校验） */
    Map<String, Map<String, Object>> resolveValueMaps(String sourceType);
}
