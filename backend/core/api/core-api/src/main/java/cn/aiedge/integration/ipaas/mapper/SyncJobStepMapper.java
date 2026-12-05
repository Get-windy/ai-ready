package cn.aiedge.integration.ipaas.mapper;

import cn.aiedge.integration.ipaas.entity.SyncJobStep;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 运行步骤 Mapper（{@code sync_history} 的只读切片，见 {@link SyncJobStep}）。
 *
 * <p>手写 SQL **必须显式带 {@code tenant_id}**：插件只改写 MyBatis-Plus 生成的语句，
 * 手写的它一概不管。同步历史里有源系统账号与单据量，跨租户可见即是泄漏
 * （与 {@code SyncHistoryMapper} 同一口径）。</p>
 */
@Mapper
public interface SyncJobStepMapper extends BaseMapper<SyncJobStep> {

    /**
     * 某次运行下的全部步骤（按开始时间升序 —— 读的人是按「先跑了哪类」来对照的）。
     *
     * <p>引擎在 {@code job_context} 里补写 {@code job_id}，所以正常的运行都能查到；
     * 引擎版本较旧（没有回填 {@code job_id}）时本列表会是空的，由服务层回退到
     * 「同配置 + 时间窗内的历史行」并注明（见 {@code SyncIpaasServiceImpl#getJob}）。</p>
     */
    @Select("SELECT * FROM sync_history WHERE tenant_id = #{tenantId} AND job_id = #{jobId} "
            + "ORDER BY start_time ASC, id ASC")
    List<SyncJobStep> selectByJobId(@Param("tenantId") Long tenantId, @Param("jobId") String jobId);
}
