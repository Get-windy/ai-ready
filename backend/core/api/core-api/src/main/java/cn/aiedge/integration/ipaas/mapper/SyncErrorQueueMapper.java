package cn.aiedge.integration.ipaas.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 错误队列（{@code sync_dead_letter}）的读与人工处置。
 *
 * <p>与旧 {@code SyncDeadLetterMapper} 的分工：那边的 {@code requeue} 把
 * {@code next_retry_at} 写成 {@code NULL}（引擎把 NULL 视作「立刻可重投」），
 * 本批契约要求写成 {@code now()} 并清空 {@code resolved_at}；两边语义等价但 SQL 不同，
 * 为了**不改旧接口**，新的处置语句放在这里。</p>
 *
 * <p><b>每句 SQL 都显式带 {@code tenant_id}</b>：手写 SQL 不被插件改写，
 * 而「重投/忽略别人的死信」比只读更危险 —— 一条 update 就能让别人的失败记录被清掉。</p>
 *
 * <p>返回 {@code Map} 而不是实体：错误队列要返回 {@code payload}（jsonb）、
 * 还要兼容 {@code error_type / resolved_by} 这类后加列，用列投影 + 别名最直观，
 * 也免去为「jsonb 里可能出现的任意结构」建 DTO。</p>
 */
@Mapper
public interface SyncErrorQueueMapper {

    /**
     * 分页查询（{@code limit/offset} 在服务层换算）。
     *
     * <p>所有条件都是可选的、用 {@code null} 表示「不过滤」；排序固定
     * {@code created_at DESC, id DESC}（最近失败的排前面，与旧页一致）。</p>
     */
    @Select("<script>"
            + "SELECT id, tenant_id, config_id, job_id, bill_type, page_no, bill_id, "
            + "error_type, error_message, error_detail, payload::text AS payload, attempts, status, "
            + "created_at, last_attempt_at, next_retry_at, resolved_at, resolved_by, fingerprint "
            + "FROM sync_dead_letter WHERE tenant_id = #{tenantId} "
            + "<if test='status != null and status != \"\"'> AND status = #{status} </if>"
            + "<if test='configId != null'> AND config_id = #{configId} </if>"
            + "<if test='billType != null and billType != \"\"'> AND bill_type = #{billType} </if>"
            + "ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}"
            + "</script>")
    List<Map<String, Object>> selectPage(@Param("tenantId") Long tenantId,
                                         @Param("status") String status,
                                         @Param("configId") Long configId,
                                         @Param("billType") String billType,
                                         @Param("limit") long limit,
                                         @Param("offset") long offset);

    /** 与 {@link #selectPage} 同条件的总数（分页必须用同一套条件，否则 total 与 records 对不上）。 */
    @Select("<script>"
            + "SELECT COUNT(*) FROM sync_dead_letter WHERE tenant_id = #{tenantId} "
            + "<if test='status != null and status != \"\"'> AND status = #{status} </if>"
            + "<if test='configId != null'> AND config_id = #{configId} </if>"
            + "<if test='billType != null and billType != \"\"'> AND bill_type = #{billType} </if>"
            + "</script>")
    long countPage(@Param("tenantId") Long tenantId,
                   @Param("status") String status,
                   @Param("configId") Long configId,
                   @Param("billType") String billType);

    /**
     * 人工重投：置回 {@code pending}、{@code next_retry_at = now()}、清 {@code resolved_at}。
     *
     * <p>刻意<b>不</b>重置 {@code attempts}：那是引擎的失败账（也是 {@code dead} 判定的依据），
     * 人工重投只负责「让它重新排队」，不该把历史抹掉。</p>
     */
    @Update("UPDATE sync_dead_letter SET status = 'pending', next_retry_at = now(), resolved_at = NULL "
            + "WHERE id = #{id} AND tenant_id = #{tenantId}")
    int retry(@Param("id") Long id, @Param("tenantId") Long tenantId);

    /**
     * 人工忽略：置 {@code resolved} 并留痕（谁、什么时候）。
     *
     * <p>忽略 ≠ 删除：行留在库里，后续有人问「这条为什么没同步成功」时还能查到原因。</p>
     */
    @Update("UPDATE sync_dead_letter SET status = 'resolved', resolved_at = now(), resolved_by = #{userId} "
            + "WHERE id = #{id} AND tenant_id = #{tenantId}")
    int ignore(@Param("id") Long id, @Param("tenantId") Long tenantId, @Param("userId") Long userId);
}
