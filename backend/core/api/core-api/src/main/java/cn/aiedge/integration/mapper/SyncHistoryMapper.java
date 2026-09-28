package cn.aiedge.integration.mapper;

import cn.aiedge.integration.model.SyncHistory;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 同步历史 Mapper
 *
 * <p><b>⚠️ 手写 SQL 不会被多租户插件注入 tenant_id</b>（插件只改写 MP 生成的语句），
 * 所以下面每条查询都**显式**带 `tenant_id = #{tenantId}`。
 * 漏掉它 = 任意租户都能看到其它租户的同步历史（同步日志含外部账号、单据量等经营信息）。</p>
 */
@Mapper
public interface SyncHistoryMapper extends BaseMapper<SyncHistory> {

    /**
     * 根据配置ID查询同步历史（最近50条，限本租户）
     */
    @Select("SELECT * FROM sync_history WHERE tenant_id = #{tenantId} AND config_id = #{configId} "
            + "ORDER BY start_time DESC LIMIT 50")
    List<SyncHistory> selectByConfigId(@Param("tenantId") Long tenantId, @Param("configId") Long configId);

    /**
     * 查询本租户所有同步历史（最近100条）
     */
    @Select("SELECT * FROM sync_history WHERE tenant_id = #{tenantId} ORDER BY start_time DESC LIMIT 100")
    List<SyncHistory> selectRecent(@Param("tenantId") Long tenantId);
}
