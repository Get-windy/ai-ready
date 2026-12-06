package cn.aiedge.integration.mapping.mapper;

import cn.aiedge.integration.mapping.entity.SyncMappingAudit;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 映射方案发布/回滚审计 Mapper。
 *
 * <p>写入只用 BaseMapper 的 {@code insert}（审计**只增不改**，因此不提供 update/delete 的便捷方法）。
 * {@code diff_jsonb} 由 {@code MapJsonbTypeHandler} 按 jsonb 发送。</p>
 *
 * <p>⚠️ 本表需登记在 {@code MyBatisPlusConfig.IGNORE_TENANT_TABLES}（{@code tenant_id} 是数据归属列，
 * 不是会话过滤列）；本接口的查询都按 {@code profile_id} 过滤，调用方必须先用
 * {@code SyncMappingV2ServiceImpl#requireVisibleProfile} 校验方案可见性。</p>
 */
@Mapper
public interface SyncMappingAuditMapper extends BaseMapper<SyncMappingAudit> {

    /**
     * 某方案的全部审计行，按时间倒序（同秒内按 id 倒序，保证顺序稳定）。
     *
     * <p>归属校验是调用方的责任 —— 与 {@code SyncMappingRevisionMapper#selectVersions} 同口径。</p>
     */
    default List<SyncMappingAudit> selectByProfile(Long profileId) {
        return selectList(Wrappers.<SyncMappingAudit>lambdaQuery()
                .eq(SyncMappingAudit::getProfileId, profileId)
                .orderByDesc(SyncMappingAudit::getCreateTime)
                .orderByDesc(SyncMappingAudit::getId));
    }

    /**
     * 某方案审计行的**分页**读法（管理端「映射审计」列表用）。
     *
     * <p>为什么另起方法而不是给 {@link #selectByProfile} 加参数：那个方法已有调用方且语义是
     * 「全量倒序」，改动它的签名等于把不要分页的地方也拖进来。这里用 LIMIT/OFFSET 显式分页，
     * 与全仓其它手写分页（{@code IpaasPaging}）口径一致。</p>
     *
     * <p>排序键与 {@link #selectByProfile} 保持一致（时间倒序、同秒按 id 倒序），
     * 否则「翻页时同一行出现两次/漏掉一行」会在前端表现为列表抖动。</p>
     *
     * <p>⚠️ 归属校验仍是调用方的责任：本表不按 tenant_id 过滤（那是数据归属列，
     * 0 = 平台通用方案），调用方必须先校验方案可见性。</p>
     */
    default List<SyncMappingAudit> selectByProfilePage(Long profileId, long offset, long limit) {
        return selectList(Wrappers.<SyncMappingAudit>lambdaQuery()
                .eq(SyncMappingAudit::getProfileId, profileId)
                .orderByDesc(SyncMappingAudit::getCreateTime)
                .orderByDesc(SyncMappingAudit::getId)
                .last("LIMIT " + Math.max(0, limit) + " OFFSET " + Math.max(0, offset)));
    }

    /** 某方案审计行总数（与 {@link #selectByProfilePage} 同条件，供分页回执用） */
    default long countByProfile(Long profileId) {
        Long count = selectCount(Wrappers.<SyncMappingAudit>lambdaQuery()
                .eq(SyncMappingAudit::getProfileId, profileId));
        return count == null ? 0L : count;
    }
}
