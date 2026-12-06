package cn.aiedge.integration.mapper;

import cn.aiedge.integration.model.SyncConfigAudit;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 同步配置变更审计 Mapper（{@code sync_config_audit}）。
 *
 * <p>写入只用 BaseMapper 的 {@code insert}（审计**只增不改**，因此不提供 update/delete 的便捷方法）。
 * 读取走下面的分页查询，SQL 里**显式**带 {@code tenant_id = #{tenantId}} ——
 * 审计行带着「谁在什么时候把同步阶段改了」，跨租户可见就是泄漏；这里不依赖租户插件兜底
 * （手写 SQL 的注入行为历史上不稳，见 {@code MyBatisPlusConfig} 里那段「手写 SQL / CTE 不生效」的注记）。</p>
 */
@Mapper
public interface SyncConfigAuditMapper extends BaseMapper<SyncConfigAudit> {

    /**
     * 某配置（或整租户）的变更审计，按时间倒序分页。
     *
     * @param tenantId 会话租户（必填，调用方不能省）
     * @param configId 只看这条配置；{@code null} = 本租户全部配置
     * @param offset   偏移量
     * @param limit    每页条数（调用方已归一化到合法区间）
     */
    @Select(
            "<script>"
                    + "SELECT * FROM sync_config_audit WHERE tenant_id = #{tenantId} "
                    + "<if test='configId != null'> AND config_id = #{configId} </if>"
                    + "ORDER BY create_time DESC NULLS LAST, id DESC "
                    + "LIMIT #{limit} OFFSET #{offset}"
                    + "</script>")
    List<SyncConfigAudit> selectAuditPage(@Param("tenantId") Long tenantId,
                                          @Param("configId") Long configId,
                                          @Param("offset") long offset,
                                          @Param("limit") long limit);

    /** 与 {@link #selectAuditPage} 同条件的总行数 */
    @Select(
            "<script>"
                    + "SELECT COUNT(1) FROM sync_config_audit WHERE tenant_id = #{tenantId} "
                    + "<if test='configId != null'> AND config_id = #{configId} </if>"
                    + "</script>")
    long countAudit(@Param("tenantId") Long tenantId, @Param("configId") Long configId);

    /**
     * 按 id 取所属租户（供「查到了就核对归属」用）。
     *
     * <p>为什么需要它：审计列表可以按 {@code configId} 过滤，而 configId 是前端传来的 ——
     * 拿别的租户的 configId 来查，也不该把「这个配置在这个租户下没有任何审计」与
     * 「这个配置根本不属于你」混为一谈（前者合法，后者应当明确拒绝）。</p>
     */
    @Select("SELECT tenant_id FROM sync_data_source WHERE id = #{configId}")
    Long selectConfigTenantId(@Param("configId") Long configId);
}
