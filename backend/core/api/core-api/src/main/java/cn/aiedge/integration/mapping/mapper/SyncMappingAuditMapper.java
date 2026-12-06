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
}
