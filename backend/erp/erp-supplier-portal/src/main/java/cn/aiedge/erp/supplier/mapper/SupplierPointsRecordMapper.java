package cn.aiedge.erp.supplier.mapper;

import cn.aiedge.erp.supplier.model.entity.SupplierPointsRecordEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.List;

/**
 * 积分流水 Mapper（表 {@code biz_party_points_record}，由 erp_supplier_points_record 改名，V11.543.0）。
 *
 * <p>⚠️ 原实现有两类硬缺陷，本次一并修正（否则查询必抛 SQL 异常、页面 500）：
 *   ① 引用了**不存在的列** {@code create_time} / {@code points} / {@code points_type} ——
 *      真库列名是 {@code record_date} / {@code points_amount} / {@code record_type}（建表即如此）；
 *   ② {@code tenant_id} 是 varchar 而参数按字符串比对，租户拦截器注入的却是 Long（类型不匹配）
 *      —— 表已改 BIGINT，参数类型随之改为 Long。
 */
@Mapper
public interface SupplierPointsRecordMapper extends BaseMapper<SupplierPointsRecordEntity> {

    @Select("SELECT * FROM biz_party_points_record WHERE tenant_id = #{tenantId} AND party_id = #{partyId} AND deleted = 0 ORDER BY record_date DESC")
    List<SupplierPointsRecordEntity> findBySupplierId(@Param("tenantId") Long tenantId, @Param("partyId") Long partyId);

    /** 累计获得积分（按变动方向：points_amount > 0） */
    @Select("SELECT COALESCE(SUM(points_amount), 0) FROM biz_party_points_record WHERE tenant_id = #{tenantId} AND party_id = #{partyId} AND points_amount > 0 AND deleted = 0")
    BigDecimal getTotalEarnedPoints(@Param("tenantId") Long tenantId, @Param("partyId") Long partyId);

    /** 累计消耗积分（按变动方向：points_amount < 0，返回绝对值） */
    @Select("SELECT COALESCE(ABS(SUM(points_amount)), 0) FROM biz_party_points_record WHERE tenant_id = #{tenantId} AND party_id = #{partyId} AND points_amount < 0 AND deleted = 0")
    BigDecimal getTotalConsumedPoints(@Param("tenantId") Long tenantId, @Param("partyId") Long partyId);
}
