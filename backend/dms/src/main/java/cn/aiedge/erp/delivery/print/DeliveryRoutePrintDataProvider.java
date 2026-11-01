package cn.aiedge.erp.delivery.print;

import cn.aiedge.erp.delivery.entity.DeliveryRoute;
import cn.aiedge.erp.delivery.entity.RoutePoint;
import cn.aiedge.erp.delivery.mapper.DeliveryRouteMapper;
import cn.aiedge.erp.delivery.mapper.RoutePointMapper;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配送路线（线路列表）打印装配器 —— **手写**，因为它是两段式，通用装配器接不上。
 *
 * <p>{@code erp_delivery_route}（配送路线）与 {@code erp_route_point}（线路点位）**不是父子键**：
 * 点位挂在 {@code erp_route}（线路主档）上，配送路线只是引用了 {@code route_id}。
 * 通用装配器只会拿「单据自己的 id」去比对外键列，这里要先用**路线上的 route_id** 去取点位，
 * 所以手写这一层。</p>
 */
@Component
@RequiredArgsConstructor
public class DeliveryRoutePrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="dms-route-list">} 一致；不能含 `/` */
    public static final String PAGE_CODE = "dms-route-list";

    private final DeliveryRouteMapper routeMapper;
    private final RoutePointMapper routePointMapper;
    private final ObjectMapper objectMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        DeliveryRoute doc = routeMapper.selectById(documentId);
        if (doc == null) {
            return null;
        }
        // 归属校验：取到单头后、读点位前先拦一次，避免把他人单据的点位也查出来。
        // 状态枚举（PLANNING/READY/IN_PROGRESS/COMPLETED/CANCELLED）没有草稿态，故 draft 恒为 false。
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, doc.getCreateBy(), false);
        return assemble(doc);
    }

    /**
     * 只组装数据、不做归属校验（设计器字段采样用：采样单可能属于他人，值不下发）。
     */
    private Map<String, Object> assemble(DeliveryRoute doc) {
        Map<String, Object> data = new LinkedHashMap<>(toMap(doc));
        // toMap 已带 createBy，这里显式补一次，确保模板侧取归属字段稳定可见
        data.put("createBy", doc.getCreateBy());

        List<Map<String, Object>> rows = new ArrayList<>();
        if (doc.getRouteId() != null) {
            List<RoutePoint> points = routePointMapper.selectList(
                    new LambdaQueryWrapper<RoutePoint>()
                            .eq(RoutePoint::getRouteId, doc.getRouteId())
                            .orderByAsc(RoutePoint::getPointOrder));
            int fallbackLineNo = 1;
            for (RoutePoint point : points) {
                Map<String, Object> row = new LinkedHashMap<>(toMap(point));
                // 行号取 pointOrder（点位顺序），为空按顺序补
                row.put("lineNo", point.getPointOrder() != null ? point.getPointOrder() : fallbackLineNo);
                fallbackLineNo++;
                rows.add(row);
            }
        }
        data.put("items", rows);
        return data;
    }

    /**
     * 给模板设计器采样字段结构：取一条真实配送路线，复用 {@link #assemble(DeliveryRoute)}
     * 的拼装逻辑（不走归属校验：采样单可能属于他人，且值不下发）。
     *
     * <p>不另写一套字段拼装，字段名/类型直接来自真实打印数据包（点位明细由 assemble 内部
     * 按 route_id 取，这里同样能采到 items），设计器下拉才能和实际打印一一对上。
     * 只取字段名与类型，值不下发。</p>
     *
     * <p>空库或取数异常时返回 null，由上层显示「暂无字段清单」，这属于正常分支。</p>
     */
    @Override
    public Map<String, Object> sample() {
        List<DeliveryRoute> docs;
        try {
            docs = routeMapper.selectList(new QueryWrapper<DeliveryRoute>().last("limit 1"));
        } catch (Exception e) {
            return null;
        }
        if (docs.isEmpty()) {
            return null;
        }
        return assemble(docs.get(0));
    }

    @Override
    public String documentNo(Long documentId) {
        DeliveryRoute doc = routeMapper.selectById(documentId);
        return doc != null ? doc.getRouteCode() : null;
    }

    /**
     * 链路打印（页面自带 dataJson、不走 {@link #load(Long)}）时的归属查询。
     *
     * <p>只读配送路线单头，不查点位；查不到单据返回 null，由调用方按「无归属」放行。</p>
     */
    @Override
    public Long ownerId(Long documentId) {
        DeliveryRoute doc = routeMapper.selectById(documentId);
        return doc != null ? doc.getCreateBy() : null;
    }

    private Map<String, Object> toMap(Object bean) {
        return objectMapper.convertValue(bean, new TypeReference<Map<String, Object>>() {
        });
    }
}
