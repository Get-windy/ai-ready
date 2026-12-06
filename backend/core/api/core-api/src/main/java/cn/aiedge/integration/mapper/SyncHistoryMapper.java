package cn.aiedge.integration.mapper;

import cn.aiedge.integration.model.SyncHistory;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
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
     *
     * <p>老调用口径，保留不动：{@code GET /api/v1/sync-history/config/{configId}} 不带任何筛选参数时
     * 走这条（「最近 50 条」），与改造前的行为逐字一致。</p>
     */
    @Select("SELECT * FROM sync_history WHERE tenant_id = #{tenantId} AND config_id = #{configId} "
            + "ORDER BY start_time DESC LIMIT 50")
    List<SyncHistory> selectByConfigId(@Param("tenantId") Long tenantId, @Param("configId") Long configId);

    /**
     * 查询本租户所有同步历史（最近100条）
     */
    @Select("SELECT * FROM sync_history WHERE tenant_id = #{tenantId} ORDER BY start_time DESC LIMIT 100")
    List<SyncHistory> selectRecent(@Param("tenantId") Long tenantId);

    /**
     * 按配置 + 可选条件分页查询同步历史（限本租户）。
     *
     * <p>四个条件互不牵连、都允许为空（{@code null} = 不过滤），用动态 SQL 拼：
     * 手写语句里绝不能用字符串拼接取值，一律走 {@code #{}} 占位（否则 status / billType
     * 就成了注入口）。</p>
     *
     * <ul>
     *   <li>{@code from}：{@code start_time >= from}（**闭**区间左端，含当刻）</li>
     *   <li>{@code to}：{@code start_time < to}（**开**区间右端 —— 调用方传「次日 00:00」时，
     *       当天的记录全部包含在内，不会出现「选到 10-18 却少了 10-18 当天」这种经典偏差）</li>
     *   <li>{@code status}：running / success / failed / partial / cancelled / skipped</li>
     *   <li>{@code billType}：单据类型编码（601 等）；基础资料行是 {@code master:xxx}</li>
     * </ul>
     *
     * <p>{@code tenantId} 与 {@code configId} 是**常量条件**（不由前端控制），必须同时在场：
     * 只有 tenant 会被「猜 config_id」绕过、只有 config 则跨租户可见。</p>
     */
    @Select("<script>"
            + "SELECT * FROM sync_history WHERE tenant_id = #{tenantId} AND config_id = #{configId} "
            + "<if test='from != null'> AND start_time &gt;= #{from} </if>"
            + "<if test='to != null'> AND start_time &lt; #{to} </if>"
            + "<if test='status != null and !status.isEmpty()'> AND status = #{status} </if>"
            + "<if test='billType != null and !billType.isEmpty()'> AND bill_type = #{billType} </if>"
            + "ORDER BY start_time DESC, id DESC "
            + "LIMIT #{limit} OFFSET #{offset}"
            + "</script>")
    List<SyncHistory> selectByConfigPage(@Param("tenantId") Long tenantId,
                                         @Param("configId") Long configId,
                                         @Param("from") LocalDateTime from,
                                         @Param("to") LocalDateTime to,
                                         @Param("status") String status,
                                         @Param("billType") String billType,
                                         @Param("limit") long limit,
                                         @Param("offset") long offset);

    /**
     * 与 {@link #selectByConfigPage} **逐字同条件**的总行数。
     *
     * <p>条件必须与列表查询共用一套，否则会出现「total=37 但只有 12 条」这种
     * 前端翻页翻到空白页的经典错位。</p>
     */
    @Select("<script>"
            + "SELECT COUNT(1) FROM sync_history WHERE tenant_id = #{tenantId} AND config_id = #{configId} "
            + "<if test='from != null'> AND start_time &gt;= #{from} </if>"
            + "<if test='to != null'> AND start_time &lt; #{to} </if>"
            + "<if test='status != null and !status.isEmpty()'> AND status = #{status} </if>"
            + "<if test='billType != null and !billType.isEmpty()'> AND bill_type = #{billType} </if>"
            + "</script>")
    long countByConfig(@Param("tenantId") Long tenantId,
                       @Param("configId") Long configId,
                       @Param("from") LocalDateTime from,
                       @Param("to") LocalDateTime to,
                       @Param("status") String status,
                       @Param("billType") String billType);
}
