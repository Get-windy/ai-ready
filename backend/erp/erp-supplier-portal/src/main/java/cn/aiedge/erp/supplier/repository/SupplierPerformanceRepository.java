package cn.aiedge.erp.supplier.repository;

import cn.aiedge.erp.supplier.model.entity.SupplierPerformanceEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 绩效评估数据访问层（表 {@code biz_party_performance}，由 erp_supplier_performance 改名，V11.543.0）。
 *
 * <p>语义列 {@code supplier_id} → {@code party_id}；{@code tenant_id} 由 varchar 改 BIGINT
 * ⇒ 租户参数类型随之为 {@code Long}。
 */
@Mapper
public interface SupplierPerformanceRepository extends BaseMapper<SupplierPerformanceEntity> {

    /** 按往来单位查询绩效评估列表 */
    @Select("SELECT * FROM biz_party_performance WHERE party_id = #{partyId} AND tenant_id = #{tenantId} AND deleted = 0 ORDER BY evaluation_date DESC")
    List<SupplierPerformanceEntity> selectBySupplierId(@Param("partyId") Long partyId, @Param("tenantId") Long tenantId);

    /** 按往来单位 + 评估周期 + 评估类型查询绩效评估 */
    @Select("SELECT * FROM biz_party_performance WHERE party_id = #{partyId} AND evaluation_period = #{evaluationPeriod} AND evaluation_type = #{evaluationType} AND tenant_id = #{tenantId} AND deleted = 0")
    SupplierPerformanceEntity selectBySupplierIdAndPeriod(@Param("partyId") Long partyId, @Param("evaluationPeriod") String evaluationPeriod, @Param("evaluationType") Integer evaluationType, @Param("tenantId") Long tenantId);

    /** 查询往来单位最新绩效评估 */
    @Select("SELECT * FROM biz_party_performance WHERE party_id = #{partyId} AND tenant_id = #{tenantId} AND deleted = 0 ORDER BY evaluation_date DESC LIMIT 1")
    SupplierPerformanceEntity selectLatestBySupplierId(@Param("partyId") Long partyId, @Param("tenantId") Long tenantId);
}
