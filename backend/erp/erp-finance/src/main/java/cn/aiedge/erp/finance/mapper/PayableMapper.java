package cn.aiedge.erp.finance.mapper;

import cn.aiedge.erp.finance.model.entity.Payable;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 应付账款Mapper接口
 */
@Mapper
public interface PayableMapper extends BaseMapper<Payable> {

    /**
     * 根据供应商ID查询
     */
    @Select("SELECT * FROM finance_payable WHERE supplier_id = #{supplierId} AND deleted_flag = 0")
    List<Payable> findBySupplierId(String supplierId);

    /**
     * 应付账龄分桶聚合（在数据库内完成分组，避免把整表读进内存）。
     *
     * <p>口径与 {@code PayableServiceImpl#getAgingAnalysis} 原实现一致：
     * 排除已核销、到期日为空、尚未到期（{@code due_date > CURRENT_DATE}）的记录。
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
            FROM finance_payable
            WHERE deleted_flag = 0
              AND status <> 'written_off'
              AND due_date IS NOT NULL
              AND due_date <= CURRENT_DATE
            GROUP BY 1
            """)
    List<java.util.Map<String, Object>> agingBuckets();

    /**
     * 根据状态查询
     */
    @Select("SELECT * FROM finance_payable WHERE status = #{status} AND deleted_flag = 0")
    List<Payable> findByStatus(String status);

    /**
     * 查询到期日之前的记录
     */
    @Select("SELECT * FROM finance_payable WHERE due_date < #{dueDate} AND deleted_flag = 0")
    List<Payable> findByDueDateBefore(@Param("dueDate") LocalDate dueDate);

    /**
     * 根据来源业务类型和ID查询
     */
    @Select("SELECT * FROM finance_payable WHERE source_type = #{sourceType} AND source_id = #{sourceId} AND deleted_flag = 0")
    Optional<Payable> findBySourceTypeAndSourceId(@Param("sourceType") String sourceType, @Param("sourceId") Long sourceId);
}
