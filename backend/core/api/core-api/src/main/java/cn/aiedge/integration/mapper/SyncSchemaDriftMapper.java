package cn.aiedge.integration.mapper;

import cn.aiedge.integration.model.SyncSchemaDrift;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 源端字段漂移 Mapper（{@code sync_schema_drift}）。
 *
 * <p>表由引擎写（巡检发现漂移时 upsert）、Java 管理端**只读** —— 因此这里只有查询，没有写方法。
 * 两个查询手写 SQL 并**显式**带 {@code tenant_id = #{tenantId}}：漂移行带着「这个租户的源端
 * 有哪些字段我们没接」，属于租户内信息，不能跨租户可见。</p>
 */
@Mapper
public interface SyncSchemaDriftMapper extends BaseMapper<SyncSchemaDrift> {

    /**
     * 漂移列表（按最近发现倒序分页）。
     *
     * @param tenantId   会话租户（必填）
     * @param sourceType 只看某个来源；{@code null}/空 = 全部来源
     * @param resolved   只看已处理(true)/未处理(false)；{@code null} = 不过滤
     * @param offset     偏移量
     * @param limit      每页条数（调用方已归一化）
     */
    @Select("<script>"
            + "SELECT * FROM sync_schema_drift WHERE tenant_id = #{tenantId} "
            + "<if test='sourceType != null and !sourceType.isEmpty()'> AND source_type = #{sourceType} </if>"
            + "<if test='resolved != null'> AND COALESCE(resolved, false) = #{resolved} </if>"
            + "ORDER BY last_seen DESC NULLS LAST, id DESC "
            + "LIMIT #{limit} OFFSET #{offset}"
            + "</script>")
    List<SyncSchemaDrift> selectDriftPage(@Param("tenantId") Long tenantId,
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
}
