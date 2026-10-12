package cn.aiedge.integration.mapper;

import cn.aiedge.integration.model.SyncDeadLetter;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 同步死信 Mapper
 *
 * <p>与 {@link SyncHistoryMapper} 同口径：SQL 显式带 {@code tenant_id = #{tenantId}}。
 * 死信里带单据号与外部系统返回的错误明细，跨租户可见就是泄漏。</p>
 */
@Mapper
public interface SyncDeadLetterMapper extends BaseMapper<SyncDeadLetter> {

    /**
     * 按租户查死信（最近 N 条）。按 created_at 倒序 —— 最近失败的排前面，符合「先看新问题」的排查习惯。
     * 分页交给调用方：死信按 fingerprint 去重，行数天然受控。
     */
    @Select("SELECT * FROM sync_dead_letter WHERE tenant_id = #{tenantId} "
            + "ORDER BY created_at DESC LIMIT #{limit}")
    List<SyncDeadLetter> selectByTenant(@Param("tenantId") Long tenantId, @Param("limit") int limit);

    /** 按 id 取单条（同样带租户条件，用于重投前的归属校验） */
    @Select("SELECT * FROM sync_dead_letter WHERE id = #{id} AND tenant_id = #{tenantId}")
    SyncDeadLetter selectByIdScoped(@Param("id") Long id, @Param("tenantId") Long tenantId);

    /**
     * 重新入队：置回 pending、清空 next_retry_at。
     *
     * <p>这正是 sync-engine {@code core/dead_letter.py} 文件头写的人工干预方式
     * （「把某行的 status 改回 pending、next_retry_at 置空，即可让它重新入队」），
     * 其 {@code due_dead_letters()} 取的就是 {@code status='pending' AND (next_retry_at IS NULL OR next_retry_at <= now())}。</p>
     *
     * <p>刻意<b>不</b>重置 attempts：那是引擎的失败账，人工重投不该把历史抹掉；
     * 且 {@code dead} 行置回 pending 后即可重投，再失败也只是重新累加。</p>
     */
    @Update("UPDATE sync_dead_letter SET status = 'pending', next_retry_at = NULL "
            + "WHERE id = #{id} AND tenant_id = #{tenantId}")
    int requeue(@Param("id") Long id, @Param("tenantId") Long tenantId);
}
