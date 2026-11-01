package cn.aiedge.dms.task.print;

import cn.aiedge.dms.task.entity.DmsTask;
import cn.aiedge.dms.task.entity.DmsTaskItem;
import cn.aiedge.dms.task.mapper.DmsTaskItemMapper;
import cn.aiedge.dms.task.mapper.DmsTaskMapper;
import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * 配送任务单打印数据装配器（pageCode = dispatch-task）。
 *
 * <p>字段名就是 {@code DmsTask / DmsTaskItem} 的属性名。这张单上要打的东西很杂
 * （客户/收货地址、骑手/车辆、金额与代收、箱数/退货、各节点时间），
 * 所以按业务分组平铺：收货信息 → 运力信息 → 数量金额 → 节点时间。
 *
 * <p>注意明细的数量/金额字段在这张实体上叫 {@code quantity / amount}，
 * 规格叫 {@code spec}（不是 specification）——跟各自实体走。</p>
 */
@Component
@RequiredArgsConstructor
public class DmsTaskPrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="dispatch-task">} 一致 */
    public static final String PAGE_CODE = "dispatch-task";

    private final DmsTaskMapper taskMapper;
    private final DmsTaskItemMapper itemMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        return load(PAGE_CODE, documentId);
    }

    /**
     * 供其他页面（如配送查询）复用同一套装配逻辑。
     *
     * <p>装配逻辑完全一致，仅归属校验的 pageCode 随调用方变化，
     * 这样 403 提示里显示的才是用户实际点的那个页面。</p>
     */
    public Map<String, Object> load(String pageCode, Long documentId) {
        DmsTask task = taskMapper.selectById(documentId);
        if (task == null) {
            return null;
        }
        // 归属校验：取到单头后、读明细前先拦一次，避免把他人单据的明细也查出来。
        // 本单状态枚举（0-待分配 … 8-异常）没有草稿态，0 不是草稿，故 draft 恒为 false。
        PrintDocumentOwnership.assertCanPrint(pageCode, task.getCreateBy(), false);
        return assemble(task);
    }

    /**
     * 只组装数据、不做归属校验。
     *
     * <p>给设计器字段采样用：采样取的是「任意一条」单据，可能不属于当前用户，
     * 且本方法不向调用方下发任何真实值，不应按单据归属拦截。</p>
     */
    private Map<String, Object> assemble(DmsTask task) {
        Long documentId = task.getId();
        List<DmsTaskItem> items = itemMapper.selectList(
                new LambdaQueryWrapper<DmsTaskItem>()
                        .eq(DmsTaskItem::getTaskId, documentId)
                        .orderByAsc(DmsTaskItem::getLineNo));
        if (items == null) {
            items = List.of();
        }

        Map<String, Object> data = new LinkedHashMap<>();
        // ── 单头 ──
        data.put("taskNo", task.getTaskNo());
        data.put("orderNo", task.getOrderNo());
        data.put("orderType", task.getOrderType());
        data.put("dispatchType", task.getDispatchType());
        data.put("status", task.getStatus());
        data.put("priority", task.getPriority());
        data.put("deliveryDate", task.getDeliveryDate());
        data.put("sourceBillNo", task.getSourceBillNo());
        data.put("sourceAddress", task.getSourceAddress());
        data.put("creatorName", task.getCreatorName());
        data.put("createBy", task.getCreateBy());
        data.put("createTime", task.getCreateTime());
        data.put("remark", task.getRemark());
        // ── 收货信息 ──
        data.put("customerName", task.getCustomerName());
        data.put("customerPhone", task.getCustomerPhone());
        data.put("customerAddress", task.getCustomerAddress());
        // ── 运力信息 ──
        data.put("riderName", task.getRiderName());
        data.put("riderPhone", task.getRiderPhone());
        data.put("deliverymanName", task.getDeliverymanName());
        data.put("vehicleName", task.getVehicleName());
        data.put("routeArea", task.getRouteArea());
        // ── 数量 / 金额 ──
        data.put("totalItems", task.getTotalItems());
        data.put("totalQuantity", task.getTotalQuantity());
        data.put("totalWeight", task.getTotalWeight());
        data.put("totalVolume", task.getTotalVolume());
        data.put("goodsAmount", task.getGoodsAmount());
        data.put("deliveryFee", task.getDeliveryFee());
        data.put("collectOnDelivery", task.getCollectOnDelivery());
        data.put("depositAmount", task.getDepositAmount());
        data.put("returnOrderCount", task.getReturnOrderCount());
        data.put("returnQuantity", task.getReturnQuantity());
        data.put("returnAmount", task.getReturnAmount());
        data.put("boxQuantity", task.getBoxQuantity());
        data.put("orderCount", task.getOrderCount());
        data.put("estimatedDistance", task.getEstimatedDistance());
        data.put("distanceKm", task.getDistanceKm());
        // ── 节点时间 ──
        data.put("deadlineTime", task.getDeadlineTime());
        data.put("dispatchTime", task.getDispatchTime());
        data.put("pickupTime", task.getPickupTime());
        data.put("deliveryTime", task.getDeliveryTime());
        data.put("completedTime", task.getCompletedTime());

        // ── 明细（行号为空时按顺序补）──
        List<Map<String, Object>> rows = new ArrayList<>(items.size());
        int fallbackLineNo = 1;
        for (DmsTaskItem item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("lineNo", item.getLineNo() != null ? item.getLineNo() : fallbackLineNo);
            row.put("productCode", item.getProductCode());
            row.put("productName", item.getProductName());
            row.put("spec", item.getSpec());
            row.put("unit", item.getUnit());
            row.put("quantity", item.getQuantity());
            row.put("unitPrice", item.getUnitPrice());
            row.put("amount", item.getAmount());
            row.put("weight", item.getWeight());
            row.put("volume", item.getVolume());
            row.put("remark", item.getRemark());
            rows.add(row);
            fallbackLineNo++;
        }
        data.put("items", rows);

        // ── 跨行汇总 ──
        data.put("totalLineAmount", sum(items, DmsTaskItem::getAmount));
        data.put("totalLineQuantity", sum(items, DmsTaskItem::getQuantity));
        return data;
    }

    /**
     * 给模板设计器采样字段结构：取一条真实配送任务，复用 {@link #assemble(DmsTask)} 的拼装逻辑
     * （不走归属校验：采样单可能属于他人，且值不下发）。
     *
     * <p>不另写一套字段拼装，字段名/类型直接来自真实打印数据包，
     * 设计器下拉里的字段才能和实际打印一一对上。只取字段名与类型，值不下发。</p>
     *
     * <p>空库或取数异常时返回 null，由上层显示「暂无字段清单」，这属于正常分支。</p>
     */
    @Override
    public Map<String, Object> sample() {
        List<DmsTask> docs;
        try {
            docs = taskMapper.selectList(new QueryWrapper<DmsTask>().last("limit 1"));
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
        DmsTask task = taskMapper.selectById(documentId);
        return task != null ? task.getTaskNo() : null;
    }

    /**
     * 链路打印（页面自带 dataJson、不走 {@link #load(Long)}）时的归属查询。
     *
     * <p>只读单据头，不查明细；查不到单据返回 null，由调用方按「无归属」放行。</p>
     */
    @Override
    public Long ownerId(Long documentId) {
        DmsTask task = taskMapper.selectById(documentId);
        return task != null ? task.getCreateBy() : null;
    }

    private BigDecimal sum(List<DmsTaskItem> items, Function<DmsTaskItem, BigDecimal> getter) {
        BigDecimal total = BigDecimal.ZERO;
        for (DmsTaskItem item : items) {
            BigDecimal value = getter.apply(item);
            if (Objects.nonNull(value)) {
                total = total.add(value);
            }
        }
        return total;
    }
}
