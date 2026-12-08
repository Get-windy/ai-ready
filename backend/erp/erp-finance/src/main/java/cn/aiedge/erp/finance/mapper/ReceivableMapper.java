package cn.aiedge.erp.finance.mapper;

import cn.aiedge.erp.finance.model.entity.Receivable;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 应收账款Mapper接口
 */
@Mapper
public interface ReceivableMapper extends BaseMapper<Receivable> {

    /**
     * 根据客户ID查询
     */
    @Select("SELECT * FROM finance_receivable WHERE customer_id = #{customerId} AND deleted_flag = 0")
    List<Receivable> findByCustomerId(String customerId);

    /**
     * 应收账龄分桶聚合（在数据库内完成分组，避免把整表读进内存）。
     *
     * <p>口径与 {@code ReceivableServiceImpl#getAgingAnalysis} 原实现一致：
     * 排除已核销、坏账、到期日为空、尚未到期（{@code due_date > CURRENT_DATE}）的记录。
     * 租户条件由 MyBatis-Plus 租户插件注入。</p>
     */
    @Select("""
            SELECT CASE
                     WHEN (CURRENT_DATE - due_date) <= 30 THEN '0-30天'
                     WHEN (CURRENT_DATE - due_date) <= 60 THEN '31-60天'
                     WHEN (CURRENT_DATE - due_date) <= 90 THEN '61-90天'
                     WHEN (CURRENT_DATE - due_date) <= 180 THEN '91-180天'
                     ELSE '180天以上'
                   END AS aging_period,
                   COUNT(*) AS cnt,
                   COALESCE(SUM(remaining_amount), 0) AS total_amount
            FROM finance_receivable
            WHERE deleted_flag = 0
              AND status NOT IN ('written_off', 'bad_debt')
              AND due_date IS NOT NULL
              AND due_date <= CURRENT_DATE
            GROUP BY 1
            """)
    List<java.util.Map<String, Object>> agingBuckets();

    /**
     * 根据状态查询
     */
    @Select("SELECT * FROM finance_receivable WHERE status = #{status} AND deleted_flag = 0")
    List<Receivable> findByStatus(String status);

    /**
     * 查询到期日之前的记录
     */
    @Select("SELECT * FROM finance_receivable WHERE due_date < #{dueDate} AND deleted_flag = 0")
    List<Receivable> findByDueDateBefore(@Param("dueDate") LocalDate dueDate);

    /**
     * 根据来源业务类型和ID查询
     */
    @Select("SELECT * FROM finance_receivable WHERE source_type = #{sourceType} AND source_id = #{sourceId} AND deleted_flag = 0")
    Optional<Receivable> findBySourceTypeAndSourceId(@Param("sourceType") String sourceType, @Param("sourceId") Long sourceId);

    /**
     * 根据来源业务类型和ID列表查询
     */
    @Select("<script>"
            + "SELECT * FROM finance_receivable WHERE source_type = #{sourceType} AND deleted_flag = 0 AND "
            + "<choose>"
            + "  <when test='sourceIds != null and sourceIds.size() > 0'>"
            + "    source_id IN <foreach collection='sourceIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "  </when>"
            + "  <otherwise>1 = 0</otherwise>"
            + "</choose>"
            + "</script>")
    List<Receivable> findBySourceTypeAndSourceIdIn(@Param("sourceType") String sourceType, @Param("sourceIds") List<Long> sourceIds);
}
