package cn.aiedge.integration.mapper;

import cn.aiedge.integration.model.SyncSchemaDrift;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 源端字段漂移 Mapper（{@code sync_schema_drift}）。
 *
 * <p>表由引擎写（巡检发现漂移时 upsert）；Java 管理端原先**只读**，
 * 现已补一个受控的写动作 —— {@link #resolve}（「标记已处理」），只改 {@code resolved} 一列。</p>
 *
 * <p>所有语句手写 SQL 并**显式**带 {@code tenant_id = #{tenantId}}：漂移行带着「这个租户的源端
 * 有哪些字段我们没接」，属于租户内信息，不能跨租户可见；写那条更是 ——
 * 一条 update 就能把别的租户的待处理漂移标成「已处理」（等于让它再也不出现在列表里）。</p>
 */
@Mapper
public interface SyncSchemaDriftMapper extends BaseMapper<SyncSchemaDrift> {

    /**
     * 漂移列表（按最近发现倒序分页）。
     *
     * <p>返回 {@code Map} 而不是实体：{@code old_type / new_type} 是引擎后来加的列，
     * 而**线上库可能还没跑那条迁移** —— 老库上 {@code SELECT *} 拿不到它们，
     * 但这种「列为空」不该变成一次 500（管理端要能看清已有的漂移）。
     * 所以这里显式列投影：再用 {@code to_jsonb(t) ->> 'new_type'} 取值，
     * 列不存在时按 {@code NULL} 处理（PostgreSQL 里对不存在的键取 {@code ->>} 是安全的），
     * 新老库一套 SQL 都能跑。</p>
     *
     * @param tenantId   会话租户（必填）
     * @param sourceType 只看某个来源；{@code null}/空 = 全部来源
     * @param resolved   只看已处理(true)/未处理(false)；{@code null} = 不过滤
     * @param offset     偏移量
     * @param limit      每页条数（调用方已归一化）
     */
    @Select("<script>"
            + "SELECT t.id, t.tenant_id, t.source_type, t.bill_type, t.field_name, t.change_type, "
            + "t.sample_value, t.resolved, t.first_seen, t.last_seen, "
            + "to_jsonb(t) ->> 'old_type' AS old_type, to_jsonb(t) ->> 'new_type' AS new_type "
            + "FROM sync_schema_drift t WHERE t.tenant_id = #{tenantId} "
            + "<if test='sourceType != null and !sourceType.isEmpty()'> AND t.source_type = #{sourceType} </if>"
            + "<if test='resolved != null'> AND COALESCE(t.resolved, false) = #{resolved} </if>"
            + "ORDER BY t.last_seen DESC NULLS LAST, t.id DESC "
            + "LIMIT #{limit} OFFSET #{offset}"
            + "</script>")
    List<Map<String, Object>> selectDriftPage(@Param("tenantId") Long tenantId,
                                              @Param("sourceType") String sourceType,
                                              @Param("resolved") Boolean resolved,
                                              @Param("offset") long offset,
                                              @Param("limit") long limit);

    /** 与 {@link #selectDriftPage} 同条件的总行数 */
    @Select("<script>"
            + "SELECT COUNT(1) FROM sync_schema_drift WHERE tenant_id = #{tenantId} "
            + "<if test='sourceType != null and !sourceType.isEmpty()'> AND source_type = #{sourceType} </if>"
            + "<if test='resolved != null'> AND COALESCE(resolved, false) = #{resolved} </if>"
            + "</script>")
    long countDrift(@Param("tenantId") Long tenantId,
                    @Param("sourceType") String sourceType,
                    @Param("resolved") Boolean resolved);

    /**
     * 标记漂移已处理 / 撤销处理（{@code resolved} 只改这一列）。
     *
     * <p>为什么只改一列：漂移行是引擎巡检的事实记录（{@code first_seen / last_seen /
     * sample_value}），人工处理的全部语义就是「我看到并处理过了，别再催我」——
     * 多改任何一列都会让下一次巡检的 upsert 与它打架。</p>
     *
     * <p>返回更新行数：0 只有一种含义 —— 这条漂移不存在、或不属于当前会话租户
     * （调用方据此回「不存在」而不是假装成功）。</p>
     *
     * @param tenantId 会话租户（**必填**，手写 SQL 不会被租户插件改写）
     * @param id       漂移行 id
     * @param resolved true = 已处理，false = 撤销
     */
    @Update("UPDATE sync_schema_drift SET resolved = #{resolved} "
            + "WHERE id = #{id} AND tenant_id = #{tenantId}")
    int resolve(@Param("tenantId") Long tenantId,
                @Param("id") Long id,
                @Param("resolved") Boolean resolved);
}
