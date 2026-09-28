package cn.aiedge.erp.supplier.mapper;

import cn.aiedge.erp.supplier.model.entity.SupplierPerformanceEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 绩效 Mapper（表 {@code biz_party_performance}，由 erp_supplier_performance 改名，V11.543.0）。
 *
 * <p>语义列已由 {@code supplier_id} 改为 {@code party_id}；
 * {@code tenant_id} 已由 varchar 改为 BIGINT ⇒ 参数类型随之为 {@code Long}
 * （否则租户拦截器注入 Long 会撞「operator does not exist: character varying = bigint」）。
 */
@Mapper
public interface SupplierPerformanceMapper extends BaseMapper<SupplierPerformanceEntity> {

    @Select("SELECT * FROM biz_party_performance WHERE tenant_id = #{tenantId} AND party_id = #{partyId} AND deleted = 0 ORDER BY evaluation_date DESC")
    List<SupplierPerformanceEntity> findBySupplierId(@Param("tenantId") Long tenantId, @Param("partyId") Long partyId);

    @Select("SELECT * FROM biz_party_performance WHERE tenant_id = #{tenantId} AND party_id = #{partyId} AND evaluation_period = #{period} AND deleted = 0 ORDER BY evaluation_date DESC LIMIT 1")
    SupplierPerformanceEntity findLatestByPeriod(@Param("tenantId") Long tenantId, @Param("partyId") Long partyId, @Param("period") String period);

    @Select("SELECT * FROM biz_party_performance WHERE tenant_id = #{tenantId} AND evaluation_date BETWEEN #{startDate} AND #{endDate} AND deleted = 0")
    List<SupplierPerformanceEntity> findByDateRange(@Param("tenantId") Long tenantId, @Param("startDate") LocalDateTime startDate, @Param("endDate") LocalDateTime endDate);

    @Select("SELECT AVG(comprehensive_score) FROM biz_party_performance WHERE tenant_id = #{tenantId} AND party_id = #{partyId} AND deleted = 0")
    Double getAverageScore(@Param("tenantId") Long tenantId, @Param("partyId") Long partyId);
}
