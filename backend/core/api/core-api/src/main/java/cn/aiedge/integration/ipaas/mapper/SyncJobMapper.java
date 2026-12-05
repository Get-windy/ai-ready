package cn.aiedge.integration.ipaas.mapper;

import cn.aiedge.integration.ipaas.entity.SyncJob;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 同步运行 Mapper（{@code sync_job}）。
 *
 * <p>全部走 {@link BaseMapper}（List/分页/insert），因此**租户条件由插件自动注入**；
 * 需要手写 SQL 的统计聚合刻意放在 {@link SyncJobStatsMapper}，那里显式带 {@code tenant_id}
 * （手写 SQL 不会被插件改写）。</p>
 */
@Mapper
public interface SyncJobMapper extends BaseMapper<SyncJob> {
}
