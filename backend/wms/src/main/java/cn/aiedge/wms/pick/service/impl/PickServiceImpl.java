package cn.aiedge.wms.pick.service.impl;

import cn.aiedge.base.sales.SaleOrderProvider;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.wms.entity.WmsPickWave;
import cn.aiedge.wms.entity.WmsPickTask;
import cn.aiedge.wms.entity.WmsPickDetail;
import cn.aiedge.wms.entity.WmsShipTask;
import cn.aiedge.wms.entity.WmsShipDetail;
import cn.aiedge.wms.enums.WmsTaskStatus;
import cn.aiedge.wms.exception.WmsBusinessException;
import cn.aiedge.wms.pick.mapper.WmsPickWaveMapper;
import cn.aiedge.wms.pick.mapper.WmsPickTaskMapper;
import cn.aiedge.wms.pick.dto.PickTaskQuery;
import cn.aiedge.wms.pick.dto.PickTaskDetailVO;
import cn.aiedge.wms.inventory.service.InventoryService;
import cn.aiedge.wms.pick.mapper.WmsPickDetailMapper;
import cn.aiedge.wms.pick.service.PickService;
import cn.aiedge.wms.ship.service.ShipService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import org.springframework.beans.BeanUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PickServiceImpl implements PickService {

    /** 拣货任务状态机：0待拣货 / 1拣货中 / 2已完成 / 3缺货 / 4已取消（区别于通用 WmsTaskStatus 的 3=已取消/4=异常） */
    private static final int TASK_CANCELLED = 4;
    /** 拣货缺货（3）：与已完成/已取消同属终态，不允许再改 */
    private static final int TASK_SHORTAGE = 3;
    /** 拣货单号前缀 */
    private static final String NO_PREFIX = "PK-";

    /**
     * 拣货任务状态文案.
     * <p>拣货单有独立状态机，禁止复用 {@link WmsTaskStatus#getText(int)}：通用口径 3=已取消/4=异常，
     * 而本状态机 3=缺货/4=已取消，混用会把「缺货」报成「已取消」、「已取消」报成「异常」。</p>
     */
    private static String taskStatusText(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case WmsTaskStatus.PENDING -> "待拣货";
            case WmsTaskStatus.IN_PROGRESS -> "拣货中";
            case WmsTaskStatus.COMPLETED -> "已完成";
            case TASK_SHORTAGE -> "缺货";
            case TASK_CANCELLED -> "已取消";
            default -> "未知";
        };
    }

    private final WmsPickWaveMapper waveMapper;
    private final WmsPickTaskMapper taskMapper;
    private final WmsPickDetailMapper detailMapper;
    private final InventoryService inventoryService;
    /** 拣货完成 → 自动生成发货任务（待办 #22），走发货侧统一的建单入口（含幂等与数量守护）。 */
    private final ShipService shipService;
    /**
     * 销售订单来源（core-base 契约、erp-sales 实现、**可选注入**）。
     * 未部署销售模块时 {@code getIfAvailable()} 返回 null ⇒ 无法按订单生单，降级为跳过并记 WARN，不让 WMS 启动失败。
     */
    private final ObjectProvider<SaleOrderProvider> saleOrderProvider;
    /** 取会话租户交给 provider 判归属（归属是 ERP 的职责，WMS 不自己比）。 */
    private final SecurityContext securityContext;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WmsPickWave createWave(List<Long> saleOrderIds) {
        WmsPickWave wave = new WmsPickWave();
        wave.setWaveNo("WV-" + System.currentTimeMillis());
        wave.setStatus(0); // 待分配
        wave.setWaveType(1); // 按单波次
        wave.setPriority(1); // 普通
        wave.setOrderCount(saleOrderIds.size());
        wave.setItemCount(0);
        wave.setTotalQuantity(java.math.BigDecimal.ZERO);
        wave.setPickedQuantity(java.math.BigDecimal.ZERO);
        wave.setRemark("由销售订单自动创建，订单数: " + saleOrderIds.size());
        waveMapper.insert(wave);
        log.info("创建拣货波次: waveId={}, waveNo={}, saleOrderIds={}", wave.getId(), wave.getWaveNo(), saleOrderIds);
        return wave;
    }

    /**
     * 按销售订单生成拣货波次、任务与明细（ERP 下达销售订单的**兜底/重放/外部系统入口**）。
     *
     * <p><b>数据来源</b>：经 core-base 的 {@link SaleOrderProvider#resolveForPick} 取「订单头 + 可拣货行」，
     * WMS 不直连 erp-sales；销售模块未部署时降级为不建单。真正的建单逻辑委托
     * {@link #createTasksFromBriefs}（全仓唯一实现）。</p>
     *
     * <p><b>主通道 vs 兜底</b>：ERP 审批通过的**主通道**是进程内事件
     * （{@code SaleOrderReadyForPickEvent} → {@code SaleOrderReadyForPickListener}），载荷自带订单数据、
     * 不经过本方法；本方法服务于 HTTP 兜底/重放/外部系统下达（{@code POST /api/wms/erp/sale-order}）。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<WmsPickTask> createTasksForOrders(List<Long> saleOrderIds) {
        List<WmsPickTask> created = new ArrayList<>();
        if (saleOrderIds == null || saleOrderIds.isEmpty()) {
            return created;
        }
        SaleOrderProvider provider = saleOrderProvider.getIfAvailable();
        if (provider == null) {
            log.warn("销售模块未部署（SaleOrderProvider 缺失）：无法按销售订单生成拣货任务，本次跳过");
            return created;
        }
        // 归属由 ERP 侧判：有会话带会话租户；机器对机器（无会话）时为 null，实现方不按租户过滤。
        List<SaleOrderProvider.SaleOrderPickBrief> orders =
                provider.resolveForPick(saleOrderIds, securityContext.getCurrentTenantId());
        // 未出现在解析结果里的就是"不存在/不属于当前租户"，单独提示便于现场定位。
        List<Long> resolvedIds = new ArrayList<>();
        for (SaleOrderProvider.SaleOrderPickBrief o : orders) {
            resolvedIds.add(o.id());
        }
        for (Long id : saleOrderIds) {
            if (id != null && !resolvedIds.contains(id)) {
                log.warn("销售订单[{}]不存在或不属于当前租户，跳过创建拣货任务", id);
            }
        }
        // 委托唯一建单实现。注意：本方法内部自调用同 Bean 方法**不走 Spring 代理**，故 HTTP 路径的这层委托
        // 仍在当前请求事务内执行；@Transactional(REQUIRES_NEW) 只对监听器经代理的外部调用生效
        // （见 createTasksFromBriefs 注释）。
        return createTasksFromBriefs(orders);
    }

    /**
     * 按已解析好的「订单头 + 可拣行」建单（**全仓唯一建单实现**，待办 #33）。
     *
     * <p><b>两条调用路径</b>：① ERP 审批通过事件的 WMS 监听器（主通道，直接带载荷、无竞态）；
     * ② {@link #createTasksForOrders}（HTTP 兜底通道，先经 provider 解析再委托本方法）。</p>
     *
     * <p><b>口径</b>：① 按仓库拆波次（一仓一波次，同仓订单共用）；② 一个订单一个任务；
     * ③ 明细逐行取「未出库量」，库位留空（拣货时才定）；④ 只对可拣货状态且存在未出库行的订单建单。
     * 状态不允许 / 无可拣明细 / 已存在未结束任务的订单跳过并记 WARN，不打断同批其它订单。</p>
     *
     * <p><b>幂等</b>：同一 {@code sourceOrderId} 已有未结束（待拣货/拣货中）的拣货任务时跳过 ——
     * 重放不能造出重复作业。</p>
     *
     * <p><b>为什么 REQUIRES_NEW</b>：监听器跑在 {@code SaleOrderServiceImpl.approve} 的调用链上（同线程），
     * 若共用同一事务，WMS 侧建单失败会把 ERP 审批事务标记为 rollback-only，监听器里的 catch 也救不回来
     * （待办 #29 的教训：{@code ProductPriceServiceImpl} 在只读事务里抛异常导致建单 500）。
     * 独立事务后，WMS 失败只回滚它自己，ERP 审批照常提交。</p>
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public List<WmsPickTask> createTasksFromBriefs(List<SaleOrderProvider.SaleOrderPickBrief> briefs) {
        List<WmsPickTask> created = new ArrayList<>();
        if (briefs == null || briefs.isEmpty()) {
            return created;
        }
        // 仓库 → 波次：一仓一波次；仓库为空时归入同一"未指定仓库"波次（null 键，LinkedHashMap 允许）。
        Map<Long, WmsPickWave> waveByWarehouse = new LinkedHashMap<>();
        for (SaleOrderProvider.SaleOrderPickBrief order : briefs) {
            // 幂等：同一来源订单已有未结束任务则跳过
            WmsPickTask open = taskMapper.selectOne(new LambdaQueryWrapper<WmsPickTask>()
                    .eq(WmsPickTask::getSourceOrderId, order.id())
                    .in(WmsPickTask::getStatus, WmsTaskStatus.PENDING, WmsTaskStatus.IN_PROGRESS)
                    .orderByDesc(WmsPickTask::getId).last("limit 1"));
            if (open != null) {
                log.warn("销售订单[{}]已存在未结束的拣货任务[{}]，跳过重复创建",
                        order.orderNo(), open.getTaskNo());
                continue;
            }
            if (!order.pickable()) {
                log.warn("销售订单[{}]状态为「{}」，不允许拣货，跳过创建拣货任务",
                        order.orderNo(), order.statusText());
                continue;
            }
            List<SaleOrderProvider.SaleOrderPickLine> lines = order.lines();
            if (lines == null || lines.isEmpty()) {
                log.warn("销售订单[{}]无可拣明细（已全部出库或无有效商品行），跳过创建拣货任务", order.orderNo());
                continue;
            }
            WmsPickWave wave = waveByWarehouse.get(order.warehouseId());
            if (wave == null) {
                wave = buildWaveForOrder(order.warehouseId(), order.warehouseName());
                waveMapper.insert(wave);
                waveByWarehouse.put(order.warehouseId(), wave);
            }
            // 任务：来源全部继承销售订单（sourceType=1 + sourceOrderId 是 #22 自动下推发货任务的前提）
            WmsPickTask task = new WmsPickTask();
            task.setTaskNo(generateNo());
            task.setWaveId(wave.getId());
            task.setSourceType(1); // 销售出库
            task.setSourceOrderId(order.id());
            task.setSourceOrderNo(order.orderNo());
            task.setWarehouseId(order.warehouseId());
            task.setWarehouseName(order.warehouseName());
            task.setCustomerId(order.customerId());
            task.setCustomerName(order.customerName());
            task.setStatus(WmsTaskStatus.PENDING);
            task.setPriority(1); // 普通
            task.setPickedQuantity(BigDecimal.ZERO);
            task.setExpectShipTime(order.expectedShipTime());
            task.setRemark("ERP销售订单[" + order.orderNo() + "]下达自动创建");
            BigDecimal total = BigDecimal.ZERO;
            int lineNo = 1;
            List<WmsPickDetail> details = new ArrayList<>();
            for (SaleOrderProvider.SaleOrderPickLine line : lines) {
                WmsPickDetail d = new WmsPickDetail();
                d.setLineNo(lineNo++);
                d.setProductId(line.productId());
                d.setProductCode(line.productCode());
                d.setProductName(line.productName());
                d.setProductSpec(line.productSpec());
                d.setProductUnit(line.productUnit());
                // 库位在拣货时才确定，这里留空（不能预占库位）
                d.setLocationId(null);
                d.setExpectedQuantity(line.pickableQuantity());
                d.setStatus(0); // 待拣货
                details.add(d);
                total = total.add(line.pickableQuantity());
            }
            task.setTotalItems(details.size());
            task.setTotalQuantity(total);
            taskMapper.insert(task);
            for (WmsPickDetail d : details) {
                d.setTaskId(task.getId());
                detailMapper.insert(d);
            }
            // 波次头累计真实填写（不再恒为 0），循环结束后统一回写
            wave.setOrderCount((wave.getOrderCount() == null ? 0 : wave.getOrderCount()) + 1);
            wave.setItemCount((wave.getItemCount() == null ? 0 : wave.getItemCount()) + details.size());
            wave.setTotalQuantity((wave.getTotalQuantity() == null ? BigDecimal.ZERO : wave.getTotalQuantity())
                    .add(total));
            created.add(task);
        }
        for (WmsPickWave wave : waveByWarehouse.values()) {
            waveMapper.updateById(wave);
        }
        log.info("按销售订单生成拣货任务: 请求订单数={}, 波次数={}, 任务数={}",
                briefs.size(), waveByWarehouse.size(), created.size());
        return created;
    }

    /** 按仓库构建待插入的波次头（一仓一波次），累计量由调用方随任务/明细递增。 */
    private WmsPickWave buildWaveForOrder(Long warehouseId, String warehouseName) {
        WmsPickWave wave = new WmsPickWave();
        wave.setWaveNo(generateWaveNo());
        wave.setWarehouseId(warehouseId);
        wave.setWarehouseName(warehouseName);
        wave.setStatus(0); // 待分配
        wave.setWaveType(1); // 按单波次
        wave.setPriority(1); // 普通
        wave.setOrderCount(0);
        wave.setItemCount(0);
        wave.setTotalQuantity(BigDecimal.ZERO);
        wave.setPickedQuantity(BigDecimal.ZERO);
        wave.setRemark("ERP销售订单下达自动创建");
        return wave;
    }

    /** 波次号：WV- + 年月日时分秒 + 4 位随机（避免同一毫秒内多次创建撞号）。 */
    private static String generateWaveNo() {
        return "WV-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveWave(WmsPickWave wave) {
        return waveMapper.insert(wave) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateWave(WmsPickWave wave) {
        WmsPickWave existing = waveMapper.selectById(wave.getId());
        if (existing == null) {
            throw new WmsBusinessException("拣货波次[" + wave.getId() + "]不存在");
        }
        // 终态波次不允许再改（原先无任何状态校验）
        if (existing.getStatus() != null
                && (existing.getStatus() == WmsTaskStatus.COMPLETED
                    || existing.getStatus() == WmsTaskStatus.CANCELLED)) {
            throw new WmsBusinessException("拣货波次[" + existing.getWaveNo() + "]已"
                    + WmsTaskStatus.getText(existing.getStatus()) + "，不能修改");
        }
        return waveMapper.updateById(wave) > 0;
    }

    @Override
    public WmsPickWave getWaveById(Long id) {
        return waveMapper.selectById(id);
    }

    @Override
    public Page<WmsPickWave> pageWave(Page<WmsPickWave> page, WmsPickWave query) {
        LambdaQueryWrapper<WmsPickWave> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            if (query.getId() != null) {
                wrapper.eq(WmsPickWave::getId, query.getId());
            }
            if (query.getWaveNo() != null) {
                wrapper.like(WmsPickWave::getWaveNo, query.getWaveNo());
            }
            if (query.getWarehouseId() != null) {
                wrapper.eq(WmsPickWave::getWarehouseId, query.getWarehouseId());
            }
            if (query.getStatus() != null) {
                wrapper.eq(WmsPickWave::getStatus, query.getStatus());
            }
            if (query.getPriority() != null) {
                wrapper.eq(WmsPickWave::getPriority, query.getPriority());
            }
            if (query.getWaveType() != null) {
                wrapper.eq(WmsPickWave::getWaveType, query.getWaveType());
            }
        }
        wrapper.orderByDesc(WmsPickWave::getId);
        return waveMapper.selectPage(page, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeWave(Long id) {
        WmsPickWave existing = waveMapper.selectById(id);
        if (existing == null) {
            throw new WmsBusinessException("拣货波次[" + id + "]不存在");
        }
        // 进行中/已完成的波次不能删除（原先直删）
        if (existing.getStatus() != null
                && (existing.getStatus() == WmsTaskStatus.IN_PROGRESS
                    || existing.getStatus() == WmsTaskStatus.COMPLETED)) {
            throw new WmsBusinessException("拣货波次[" + existing.getWaveNo() + "]已"
                    + WmsTaskStatus.getText(existing.getStatus()) + "，不能删除");
        }
        return waveMapper.deleteById(id) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveTask(WmsPickTask task) {
        return taskMapper.insert(task) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateTask(WmsPickTask task) {
        WmsPickTask existing = taskMapper.selectById(task.getId());
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(task.getId(), "拣货");
        }
        // 终态任务不允许再改（原先无任何状态校验：已完成/已取消的 WMS 任务照样能被改）。
        // 拣货单状态机 2已完成/3缺货/4已取消 均为终态：此处不能照抄通用枚举的 3=已取消 —— 本状态机 3 是「缺货」，
        // 「已取消」是 4，照抄会让已取消的拣货单可改。
        if (existing.getStatus() != null
                && (existing.getStatus() == WmsTaskStatus.COMPLETED
                    || existing.getStatus() == TASK_SHORTAGE
                    || existing.getStatus() == TASK_CANCELLED)) {
            throw new WmsBusinessException("拣货[" + existing.getTaskNo() + "]已"
                    + taskStatusText(existing.getStatus()) + "，不能修改");
        }
        // 禁止状态回退：新状态低于库内状态一律拒绝（0→1 前进不受影响；堵 1→0 这类由通用更新端点
        // POST /api/wms/pick/task/update 触发的悄悄回退）。
        if (task.getStatus() != null && existing.getStatus() != null && task.getStatus() < existing.getStatus()) {
            throw new WmsBusinessException("拣货[" + existing.getTaskNo() + "]当前为"
                    + taskStatusText(existing.getStatus()) + "，不允许回退为"
                    + taskStatusText(task.getStatus()));
        }
        return taskMapper.updateById(task) > 0;
    }

    @Override
    public WmsPickTask getTaskById(Long id) {
        return taskMapper.selectById(id);
    }

    @Override
    public Page<WmsPickTask> pageTask(Page<WmsPickTask> page, WmsPickTask query) {
        LambdaQueryWrapper<WmsPickTask> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            if (query.getId() != null) {
                wrapper.eq(WmsPickTask::getId, query.getId());
            }
            // 单号/来源单号关键字模糊（Controller 将 keyword 注入 taskNo 与 sourceOrderNo，or 匹配）
            boolean hasTaskNo = StringUtils.hasText(query.getTaskNo());
            boolean hasSourceOrderNo = StringUtils.hasText(query.getSourceOrderNo());
            if (hasTaskNo || hasSourceOrderNo) {
                wrapper.and(w -> {
                    if (hasTaskNo) w.like(WmsPickTask::getTaskNo, query.getTaskNo());
                    if (hasSourceOrderNo) w.like(WmsPickTask::getSourceOrderNo, query.getSourceOrderNo());
                });
            }
            if (query.getWaveId() != null) {
                wrapper.eq(WmsPickTask::getWaveId, query.getWaveId());
            }
            if (query.getSourceType() != null) {
                wrapper.eq(WmsPickTask::getSourceType, query.getSourceType());
            }
            if (query.getWarehouseId() != null) {
                wrapper.eq(WmsPickTask::getWarehouseId, query.getWarehouseId());
            }
            if (query.getStatus() != null) {
                wrapper.eq(WmsPickTask::getStatus, query.getStatus());
            }
        }
        wrapper.orderByDesc(WmsPickTask::getId);
        return taskMapper.selectPage(page, wrapper);
    }

    @Override
    public List<WmsPickTask> listByWaveId(Long waveId) {
        LambdaQueryWrapper<WmsPickTask> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsPickTask::getWaveId, waveId);
        wrapper.orderByDesc(WmsPickTask::getId);
        return taskMapper.selectList(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeTask(Long id) {
        WmsPickTask existing = taskMapper.selectById(id);
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(id, "拣货");
        }
        // 进行中/已完成的任务不能删除（原先直删：已完成任务也删得掉）
        if (existing.getStatus() != null
                && (existing.getStatus() == WmsTaskStatus.IN_PROGRESS
                    || existing.getStatus() == WmsTaskStatus.COMPLETED)) {
            throw new WmsBusinessException("拣货[" + existing.getTaskNo() + "]已"
                    + taskStatusText(existing.getStatus()) + "，不能删除");
        }
        return taskMapper.deleteById(id) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveDetail(WmsPickDetail detail) {
        return detailMapper.insert(detail) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateDetail(WmsPickDetail detail) {
        WmsPickDetail existing = detail.getId() == null ? null : detailMapper.selectById(detail.getId());
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(detail.getId(), "拣货明细");
        }
        // 明细行不能绕过主任务状态单独改：主任务为终态（2已完成/3缺货/4已取消）时，明细与 updateTask 同口径拒绝。
        WmsPickTask task = taskMapper.selectById(existing.getTaskId());
        if (task != null && task.getStatus() != null
                && (task.getStatus() == WmsTaskStatus.COMPLETED
                    || task.getStatus() == TASK_SHORTAGE
                    || task.getStatus() == TASK_CANCELLED)) {
            throw new WmsBusinessException("拣货[" + task.getTaskNo() + "]已"
                    + taskStatusText(task.getStatus()) + "，明细不能修改");
        }
        return detailMapper.updateById(detail) > 0;
    }

    @Override
    public WmsPickDetail getDetailById(Long id) {
        return detailMapper.selectById(id);
    }

    @Override
    public List<WmsPickDetail> listByTaskId(Long taskId) {
        LambdaQueryWrapper<WmsPickDetail> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsPickDetail::getTaskId, taskId);
        wrapper.orderByAsc(WmsPickDetail::getLineNo);
        return detailMapper.selectList(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveDetails(Long taskId, List<WmsPickDetail> details) {
        WmsPickTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "拣货");
        if (task.getStatus() != WmsTaskStatus.PENDING) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        // 先删后插（逻辑删除旧明细）
        LambdaQueryWrapper<WmsPickDetail> delWrapper = new LambdaQueryWrapper<>();
        delWrapper.eq(WmsPickDetail::getTaskId, taskId);
        detailMapper.delete(delWrapper);
        int lineNo = 1;
        BigDecimal totalQuantity = BigDecimal.ZERO;
        for (WmsPickDetail detail : details) {
            if (detail.getProductId() == null) {
                throw new WmsBusinessException("拣货明细第" + lineNo + "行请选择商品");
            }
            if (detail.getExpectedQuantity() == null || detail.getExpectedQuantity().signum() <= 0) {
                throw new WmsBusinessException("拣货明细第" + lineNo + "行应拣数量必须大于0");
            }
            detail.setId(null);
            detail.setTaskId(taskId);
            detail.setLineNo(lineNo++);
            if (detail.getStatus() == null) detail.setStatus(0);
            detailMapper.insert(detail);
            if (detail.getExpectedQuantity() != null) {
                totalQuantity = totalQuantity.add(detail.getExpectedQuantity());
            }
        }
        // 回写头表明细数/合计量
        task.setTotalItems(details.size());
        task.setTotalQuantity(totalQuantity);
        taskMapper.updateById(task);
        log.info("拣货明细保存: taskId={}, items={}, totalQuantity={}", taskId, details.size(), totalQuantity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void startPick(Long taskId, Long userId, String userName) {
        WmsPickTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "拣货");
        if (task.getStatus() != WmsTaskStatus.PENDING) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        task.setStatus(WmsTaskStatus.IN_PROGRESS);
        task.setAssigneeId(userId);
        task.setAssigneeName(userName);
        taskMapper.updateById(task);
        // 拣货开始：冻结明细应拣量（预留库存，防并发超拣；最终扣减由销售出库单 ship 统一执行）
        freezeTaskDetails(task, userId, userName);
        log.info("拣货任务开始: taskId={}, userId={}", taskId, userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmPickItem(Long detailId, BigDecimal pickedQuantity) {
        WmsPickDetail detail = detailMapper.selectById(detailId);
        if (detail == null) throw WmsBusinessException.taskNotFound(detailId);
        if (detail.getStatus() != 0) {
            throw new WmsBusinessException(String.format("拣货明细[%d]状态不允许操作，当前状态[%d]", detailId, detail.getStatus()));
        }
        // PDA 只做「扫码核对 + 确认」，通常不输入数量（传 0 或 null）：按应拣量确认。
        // 手输数量时不允许超过应拣量 —— 冻结只按应拣量预留，超拣会越过预留。
        BigDecimal expected = detail.getExpectedQuantity() != null ? detail.getExpectedQuantity() : BigDecimal.ZERO;
        BigDecimal picked = (pickedQuantity == null || pickedQuantity.signum() <= 0) ? expected : pickedQuantity;
        if (expected.signum() > 0 && picked.compareTo(expected) > 0) {
            throw new WmsBusinessException(String.format("拣货明细[%d]实拣数量[%s]不能大于应拣数量[%s]",
                    detailId, picked, expected));
        }
        detail.setPickedQuantity(picked);
        detail.setStatus(1); // 已拣货
        detailMapper.updateById(detail);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markShortage(Long detailId, BigDecimal shortageQuantity) {
        WmsPickDetail detail = detailMapper.selectById(detailId);
        if (detail == null) throw WmsBusinessException.taskNotFound(detailId);
        if (detail.getStatus() != 0) {
            throw new WmsBusinessException(String.format("拣货明细[%d]状态不允许操作，当前状态[%d]", detailId, detail.getStatus()));
        }
        BigDecimal expected = detail.getExpectedQuantity() != null ? detail.getExpectedQuantity() : BigDecimal.ZERO;
        if (shortageQuantity.compareTo(expected) > 0) {
            throw new WmsBusinessException(String.format("拣货明细[%d]缺货数量[%s]不能大于应拣数量[%s]", detailId, shortageQuantity, expected));
        }
        detail.setShortageQuantity(shortageQuantity);
        detail.setPickedQuantity(expected.subtract(shortageQuantity));
        detail.setStatus(2); // 缺货
        detailMapper.updateById(detail);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void completePick(Long taskId) {
        WmsPickTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "拣货");
        if (task.getStatus() != WmsTaskStatus.IN_PROGRESS) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.IN_PROGRESS);
        }
        task.setStatus(WmsTaskStatus.COMPLETED);
        taskMapper.updateById(task);
        // 拣货完成：**只释放冻结，不扣减**（2026-10-04 裁决书 §四-裁决2）。
        // 扣减唯一在出库过账（ERP 出库 ship()/confirmFromWms → postOutbound → DECREASE 事件）；
        // 本处若再 decrease，就会与发货/出库过账重复扣（原为全仓三个并行扣减点之一）。
        settleTaskDetails(task);
        // 拣货完成 → 自动生成发货任务（待办 #22），来源全部继承拣货任务，数量取实拣量。
        autoCreateShipTask(task);
        log.info("拣货任务完成: taskId={}", taskId);
    }

    /**
     * 拣货完成 → 生成发货任务（待办 #22）。
     *
     * <p>来源全部继承拣货任务、数量取<b>实拣量</b>（{@code pickedQuantity}，缺货行已由
     * {@code markShortage} 置为 expected − shortage，故同一字段即是实拣口径）。幂等由发货侧
     * {@code ShipService.createTaskFromSource} 按 pickTaskId 保证，同一拣货任务重复完成不会建出第二张。</p>
     *
     * <p><b>不建单的情形</b>（只记日志，不阻断拣货完成）：非销售出库来源（退货/调拨/盘亏的
     * sourceOrderId 指向别的单据，不适用销售发货）；缺 sourceOrderId（发货单建单会做来源校验，
     * 这里不绕过、也不硬造）；无有效实拣明细。</p>
     */
    private void autoCreateShipTask(WmsPickTask task) {
        // 仅销售出库（sourceType=1）下推发货任务；其余来源的单据语义不同，强建会被发货侧来源校验拒绝。
        if (task.getSourceType() == null || task.getSourceType() != 1) {
            log.info("拣货任务[{}]来源类型[{}]非销售出库，跳过自动生成发货任务", task.getTaskNo(), task.getSourceType());
            return;
        }
        if (task.getSourceOrderId() == null) {
            log.warn("拣货任务[{}]缺少来源销售订单ID，跳过自动生成发货任务"
                    + "（不绕过发货单的来源校验，请人工确认来源）", task.getTaskNo());
            return;
        }
        List<WmsPickDetail> pickDetails = listByTaskId(task.getId());
        List<WmsShipDetail> shipDetails = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        int lineNo = 1;
        for (WmsPickDetail p : pickDetails) {
            BigDecimal picked = p.getPickedQuantity();
            // 未拣/缺货为 0 的行不带入发货明细
            if (p.getProductId() == null || picked == null || picked.signum() <= 0) {
                continue;
            }
            WmsShipDetail d = new WmsShipDetail();
            d.setLineNo(lineNo++);
            d.setProductId(p.getProductId());
            d.setProductCode(p.getProductCode());
            d.setProductName(p.getProductName());
            d.setProductSpec(p.getProductSpec());
            d.setProductUnit(p.getProductUnit());
            d.setLocationId(p.getLocationId());
            d.setLocationCode(p.getLocationCode());
            d.setBatchNo(p.getBatchNo());
            d.setExpectedQuantity(picked); // 应发 = 实拣量
            d.setStatus(0);                // 待扫描
            shipDetails.add(d);
            total = total.add(picked);
        }
        if (shipDetails.isEmpty()) {
            log.warn("拣货任务[{}]无有效实拣明细，跳过自动生成发货任务", task.getTaskNo());
            return;
        }
        WmsShipTask shipTask = new WmsShipTask();
        shipTask.setPickTaskId(task.getId());
        shipTask.setSourceOrderId(task.getSourceOrderId());
        shipTask.setSourceOrderNo(task.getSourceOrderNo());
        shipTask.setWarehouseId(task.getWarehouseId());
        shipTask.setWarehouseName(task.getWarehouseName());
        shipTask.setCustomerId(task.getCustomerId());
        shipTask.setCustomerName(task.getCustomerName());
        shipTask.setStatus(WmsTaskStatus.PENDING);
        shipTask.setTotalItems(shipDetails.size());
        shipTask.setTotalQuantity(total);
        shipTask.setRemark("拣货任务[" + task.getTaskNo() + "]完成自动生成");
        WmsShipTask created = shipService.createTaskFromSource(shipTask, shipDetails);
        log.info("拣货完成自动生成发货任务: pickTaskId={}, shipTaskNo={}, items={}, total={}",
                task.getId(), created == null ? null : created.getTaskNo(), shipDetails.size(), total);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelTask(Long taskId, String reason) {
        WmsPickTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "拣货");
        if (task.getStatus() == WmsTaskStatus.COMPLETED || task.getStatus() == TASK_CANCELLED) {
            throw new WmsBusinessException(String.format("拣货任务[%s]当前状态[%s]不允许取消",
                    task.getTaskNo(), taskStatusText(task.getStatus())));
        }
        task.setStatus(TASK_CANCELLED);
        if (reason != null && !reason.isBlank()) {
            task.setRemark(reason);
        }
        taskMapper.updateById(task);
        // 作废：释放明细冻结库存（不扣减），避免库存被长期锁死
        settleTaskDetails(task);
        log.info("拣货任务取消: taskId={}, reason={}", taskId, reason);
    }

    // ══════════ 金标准查询 / 编号 ══════════

    @Override
    public String generateNo() {
        return NO_PREFIX + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
    }

    /** 从查询条件构建单据级过滤 wrapper（按单据/按明细共用） */
    private LambdaQueryWrapper<WmsPickTask> buildTaskWrapper(PickTaskQuery q) {
        LambdaQueryWrapper<WmsPickTask> wrapper = new LambdaQueryWrapper<>();
        if (q == null) return wrapper;
        // 关键字：单号/来源单号模糊（OR）
        if (StringUtils.hasText(q.getKeyword())) {
            String kw = q.getKeyword();
            wrapper.and(w -> w.like(WmsPickTask::getTaskNo, kw).or().like(WmsPickTask::getSourceOrderNo, kw));
        }
        if (StringUtils.hasText(q.getTaskNo()) && !StringUtils.hasText(q.getKeyword())) {
            wrapper.like(WmsPickTask::getTaskNo, q.getTaskNo());
        }
        if (StringUtils.hasText(q.getSourceOrderNo()) && !StringUtils.hasText(q.getKeyword())) {
            wrapper.like(WmsPickTask::getSourceOrderNo, q.getSourceOrderNo());
        }
        wrapper.like(StringUtils.hasText(q.getCustomerName()), WmsPickTask::getCustomerName, q.getCustomerName())
                .like(StringUtils.hasText(q.getWarehouseName()), WmsPickTask::getWarehouseName, q.getWarehouseName())
                .like(StringUtils.hasText(q.getRemark()), WmsPickTask::getRemark, q.getRemark())
                .eq(q.getWarehouseId() != null, WmsPickTask::getWarehouseId, q.getWarehouseId())
                .eq(q.getSourceType() != null, WmsPickTask::getSourceType, q.getSourceType())
                .eq(q.getStatus() != null, WmsPickTask::getStatus, q.getStatus())
                .eq(q.getPriority() != null, WmsPickTask::getPriority, q.getPriority());
        if (StringUtils.hasText(q.getDateStart())) {
            // 日期口径改用期望发货时间 expect_ship_time，不用导入时间 create_time
            wrapper.ge(WmsPickTask::getExpectShipTime, LocalDate.parse(q.getDateStart()).atStartOfDay());
        }
        if (StringUtils.hasText(q.getDateEnd())) {
            wrapper.le(WmsPickTask::getExpectShipTime, LocalDate.parse(q.getDateEnd()).plusDays(1).atStartOfDay());
        }
        wrapper.orderByDesc(WmsPickTask::getId);
        return wrapper;
    }

    @Override
    public Page<WmsPickTask> pageOrderByQuery(PickTaskQuery query) {
        return taskMapper.selectPage(new Page<>(query.getPageNum(), query.getPageSize()), buildTaskWrapper(query));
    }

    @Override
    public Page<PickTaskDetailVO> pageDetail(PickTaskQuery query) {
        // 1. 先取满足单据级过滤的任务ID集合
        LambdaQueryWrapper<WmsPickTask> docWrapper = buildTaskWrapper(query);
        docWrapper.select(WmsPickTask::getId);
        List<Long> taskIds = taskMapper.selectList(docWrapper).stream()
                .map(WmsPickTask::getId).collect(Collectors.toList());
        if (taskIds.isEmpty()) {
            return new Page<>(query.getPageNum(), query.getPageSize(), 0);
        }
        // 命中任务过多直接拒绝：下方按 taskIds 一次性 IN 再交给数据库分页，分页语义决定无法拆批；
        // PostgreSQL 的 PreparedStatement 参数上限是 65535，超限会抛 PSQLException
        cn.aiedge.common.utils.BatchIds.requireInLimit(taskIds.size());

        // 2. 明细过滤 + 分页
        LambdaQueryWrapper<WmsPickDetail> itemWrapper = new LambdaQueryWrapper<>();
        itemWrapper.in(WmsPickDetail::getTaskId, taskIds)
                .like(StringUtils.hasText(query.getProductName()), WmsPickDetail::getProductName, query.getProductName())
                .like(StringUtils.hasText(query.getLocationCode()), WmsPickDetail::getLocationCode, query.getLocationCode())
                .like(StringUtils.hasText(query.getItemRemark()), WmsPickDetail::getRemark, query.getItemRemark())
                .orderByAsc(WmsPickDetail::getLineNo);
        Page<WmsPickDetail> itemPage = detailMapper.selectPage(
                new Page<>(query.getPageNum(), query.getPageSize()), itemWrapper);

        // 3. 批量补齐单据级字段
        List<Long> pageTaskIds = itemPage.getRecords().stream()
                .map(WmsPickDetail::getTaskId).distinct().collect(Collectors.toList());
        Map<Long, WmsPickTask> taskMap = pageTaskIds.isEmpty() ? Map.of()
                : taskMapper.selectBatchIds(pageTaskIds).stream()
                        .collect(Collectors.toMap(WmsPickTask::getId, Function.identity()));

        List<PickTaskDetailVO> voList = new ArrayList<>();
        for (WmsPickDetail item : itemPage.getRecords()) {
            PickTaskDetailVO vo = new PickTaskDetailVO();
            BeanUtils.copyProperties(item, vo);
            WmsPickTask task = taskMap.get(item.getTaskId());
            if (task != null) {
                vo.setTaskNo(task.getTaskNo());
                vo.setSourceType(task.getSourceType());
                vo.setSourceOrderNo(task.getSourceOrderNo());
                vo.setCustomerName(task.getCustomerName());
                vo.setWarehouseId(task.getWarehouseId());
                vo.setWarehouseName(task.getWarehouseName());
                vo.setTaskStatus(task.getStatus());
                vo.setTotalQuantity(task.getTotalQuantity());
                vo.setPickedTotalQuantity(task.getPickedQuantity());
                vo.setCreateTime(task.getCreateTime());
            }
            voList.add(vo);
        }
        Page<PickTaskDetailVO> voPage = new Page<>(query.getPageNum(), query.getPageSize(), itemPage.getTotal());
        voPage.setRecords(voList);
        return voPage;
    }

    // ══════════ 库存冻结（拣货只用 freeze，最终扣减由销售出库单 ship 统一执行） ══════════

    /** 拣货开始：冻结任务明细应拣量 */
    private void freezeTaskDetails(WmsPickTask task, Long operatorId, String operatorName) {
        List<WmsPickDetail> details = listByTaskId(task.getId());
        for (WmsPickDetail d : details) {
            if (d.getProductId() == null || d.getExpectedQuantity() == null || d.getExpectedQuantity().signum() <= 0) continue;
            inventoryService.freeze(d.getProductId(), task.getWarehouseId(), d.getLocationId(), d.getBatchNo(),
                    d.getExpectedQuantity(), "PICK-" + task.getId(), "WMS_PICK", task.getId(), operatorId, operatorName);
        }
    }

    /**
     * 拣货完成/作废结算：**只释放预留，不扣减**（2026-10-04 裁决书 §四-裁决2）。
     *
     * <p>原实现在此按实拣量 {@code decrease} 并镜像 erp_stock —— 那是全仓三个并行扣减点之一
     * （另两个：WMS 发货确认、ERP 出库发货），同一笔出库会被扣多次。按裁决，拣货 = 预留（reserve），
     * 记账唯一由出库过账负责；故本方法退化为纯粹的"解冻"。</p>
     */
    private void settleTaskDetails(WmsPickTask task) {
        List<WmsPickDetail> details = listByTaskId(task.getId());
        for (WmsPickDetail d : details) {
            if (d.getProductId() == null || d.getExpectedQuantity() == null || d.getExpectedQuantity().signum() <= 0) continue;
            inventoryService.unfreeze(d.getProductId(), task.getWarehouseId(), d.getLocationId(), d.getBatchNo(),
                    d.getExpectedQuantity(), "PICK-" + task.getId(), "WMS_PICK", task.getId(), null, null);
        }
    }
}
