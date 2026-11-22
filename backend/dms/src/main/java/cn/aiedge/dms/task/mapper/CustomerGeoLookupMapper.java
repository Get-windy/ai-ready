package cn.aiedge.dms.task.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 配送任务的客户收货坐标查询（只读）
 *
 * <p>坐标是客户主数据的属性，DMS 侧只读引用（补录入口在《路线规划》的 {@code CustomerGeoMapper}）：
 * <ul>
 *   <li>主来源：{@code biz_party.latitude / longitude}（GCJ-02，配送域唯一消费方，见 delivery 包注释）；</li>
 *   <li>兜底：{@code party_address.latitude / longitude}（地址级坐标，优先收货地址 3，其次默认地址）；</li>
 *   <li>任务没存 {@code customer_id} 时，按 {@code order_no / source_bill_no} 回查销售出库单/销售订单
 *       的 {@code customer_id} 再取坐标。</li>
 * </ul>
 * 任何一环取不到就返回空，调用方保持 null —— 不造 0/0。</p>
 *
 * <p>⚠️ 多租户：客户档案 {@code biz_party} 含 {@code tenant_id = 0} 的全局数据（散客），
 * 且 {@code party / party_address} 是共享层表（无/恒 0 租户列）。交给租户插件注入会读不到这些行，
 * 故显式关闭插件，并在业务表（销售出库单/销售订单）上**自行写死当前租户**条件，避免越权。</p>
 */
@Mapper
public interface CustomerGeoLookupMapper {

    /**
     * 按客户ID批量取配送坐标（biz_party）。
     *
     * @param tenantId 当前租户；客户档案允许「当前租户 或 全局(0)」
     * @param ids      客户ID集合（非空，调用方保证）
     * @return 每行：party_id / latitude / longitude
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            <script>
            SELECT id AS party_id, latitude, longitude
              FROM biz_party
             WHERE deleted = 0
               AND (tenant_id = #{tenantId} OR tenant_id = 0)
               AND latitude IS NOT NULL AND longitude IS NOT NULL
               AND id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    List<Map<String, Object>> selectPartyGeo(@Param("tenantId") Long tenantId,
                                             @Param("ids") Collection<Long> ids);

    /**
     * 按往来单位批量取地址级坐标（party_address）：同一单位多地址时优先「收货(3)」→「默认」→ 最新一条。
     *
     * @param ids 往来单位ID集合（非空，调用方保证）
     * @return 每行：party_id / latitude / longitude
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            <script>
            SELECT DISTINCT ON (a.party_id) a.party_id, a.latitude, a.longitude
              FROM party_address a
             WHERE a.deleted = 0
               AND a.latitude IS NOT NULL AND a.longitude IS NOT NULL
               AND a.party_id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
             ORDER BY a.party_id, (a.address_type = 3) DESC NULLS LAST,
                      a.is_default DESC NULLS LAST, a.id DESC
            </script>
            """)
    List<Map<String, Object>> selectAddressGeo(@Param("ids") Collection<Long> ids);

    /**
     * 单据号 → 客户ID（任务未存 customer_id 时的兜底链路）。
     *
     * <p>销售出库单号与销售订单号共用一个入参集合：两者单号前缀不同，UNION 不会互相命中。</p>
     *
     * @param tenantId 当前租户（业务单严格等于当前租户）
     * @param billNos  单据号集合（非空，调用方保证）
     * @return 每行：bill_no / customer_id
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            <script>
            SELECT bill_no, customer_id FROM (
                SELECT o.outbound_no AS bill_no, o.customer_id
                  FROM erp_sale_outbound o
                 WHERE o.deleted = 0 AND o.tenant_id = #{tenantId}
                   AND o.outbound_no IN <foreach collection='billNos' item='no' open='(' separator=',' close=')'>#{no}</foreach>
                UNION ALL
                SELECT s.order_no AS bill_no, s.customer_id
                  FROM erp_sale_order s
                 WHERE s.deleted = 0 AND s.tenant_id = #{tenantId}
                   AND s.order_no IN <foreach collection='billNos' item='no' open='(' separator=',' close=')'>#{no}</foreach>
            ) t
             WHERE customer_id IS NOT NULL
            </script>
            """)
    List<Map<String, Object>> selectCustomerIdsByBillNos(@Param("tenantId") Long tenantId,
                                                         @Param("billNos") Collection<String> billNos);
}
