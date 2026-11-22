package cn.aiedge.wms.ship.service.impl;

import cn.aiedge.base.sales.SaleOrderProvider;
import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.common.event.ShipConfirmedEvent;
import org.springframework.beans.factory.ObjectProvider;
import cn.aiedge.wms.entity.WmsShipTask;
import cn.aiedge.wms.entity.WmsShipDetail;
import cn.aiedge.wms.enums.WmsTaskStatus;
import cn.aiedge.wms.exception.WmsBusinessException;
import cn.aiedge.wms.inventory.service.InventoryService;
import cn.aiedge.wms.ship.mapper.WmsShipTaskMapper;
import cn.aiedge.wms.ship.mapper.WmsShipDetailMapper;
import cn.aiedge.wms.ship.service.ShipService;
import cn.aiedge.wms.ship.dto.ShipQuery;
import cn.aiedge.wms.ship.dto.WmsShipDetailPageVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ShipServiceImpl implements ShipService {

    private static final String SRC_SHIP = "WMS_SHIP";

    private final WmsShipTaskMapper taskMapper;
    private final WmsShipDetailMapper detailMapper;
    private final InventoryService inventoryService;
    /** 发货确认后发进程内事件，由 core-api 编排回写 ERP 出库单（不直连 erp-sales）。 */
    private final ApplicationEventPublisher applicationEventPublisher;
    /**
     * 销售订单来源校验（core-base 契约、erp-sales 实现、**可选注入**）。
     * 未部署销售模块时 {@code getIfAvailable()} 返回 null ⇒ 降级为只做非空校验，不让 WMS 启动失败。
     */
    private final ObjectProvider<SaleOrderProvider> saleOrderProvider;
    /** 取会话租户交给 provider 判归属（归属是 ERP 的职责，WMS 不自己比）。 */
    private final SecurityContext securityContext;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveTask(WmsShipTask task) {
        // 来源校验（2026-10-04 裁定）：sourceOrderId 从"可选文本"改为"建单即必填"。
        // 理由：它是出库过账的唯一去向（confirmFromWms 入参就是 saleOrderId）。在**建单侧**就挡，
        // 比等仓库现场干到"确认发货"才被拒更早暴露（现状：saveTask 从不校验来源，SH-TEST-0001 即合法输入）。
        // 存在性 / 租户归属 / 状态经 SaleOrderProvider（ObjectProvider 可选注入，WMS 不直连 erp-sales）；
        // 数量守护（第四层 · 已发累计 ≤ 订购量）见下方 assertNotOverShip，已于 2026-10-04 落地（待办 #20）。
        if (task.getSourceOrderId() == null) {
            throw new WmsBusinessException(
                    "发货单必须关联来源销售订单（只填「来源单号」文本不算）：请在表单选择来源销售订单后再保存");
        }
        // 存在性 / 归属 / 状态：跨模块经 core-base 的 SaleOrderProvider 查询（归属由 ERP 侧判，WMS 不自己比）。
        SaleOrderProvider provider = saleOrderProvider.getIfAvailable();
        if (provider != null) {
            Long tenantId = securityContext.getCurrentTenantId();
            if (provider.resolveForShip(task.getSourceOrderId(), tenantId) == null) {
                throw new WmsBusinessException(String.format(
                        "发货单的来源销售订单[id=%s]不可用于发货：可能不存在、不属于当前租户、"
                                + "或状态不是「待发货/部分发货」。请在表单重新选择来源销售订单",
                        task.getSourceOrderId()));
            }
        } else {
            log.warn("销售模块未部署（SaleOrderProvider 缺失）：发货单[{}]的来源只做了非空校验，"
                    + "未校验存在性/归属/状态", task.getTaskNo());
        }
        // 发货数量守护（待办 #20）：建单侧就挡。本次发货量取头表 totalQuantity（表单/下推带入）；
        // 为空说明调用方尚未确定量，由 saveDetails / confirmShip 在拿到明细后再挡（见两处）。
        assertNotOverShip(task.getSourceOrderId(), task.getTotalQuantity(), task.getId());
        return taskMapper.insert(task) > 0;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public WmsShipTask createTaskFromSource(WmsShipTask task, List<WmsShipDetail> details) {
        if (task == null) {
            throw new WmsBusinessException("下推发货任务失败：任务为空");
        }
        // ── 幂等：多判据并存（#22 拣货完成下推 / #23 ERP 出库单下达下推）──
        // 判据1（#22）：同一拣货任务只建一张。
        if (task.getPickTaskId() != null) {
            WmsShipTask existed = taskMapper.selectOne(new LambdaQueryWrapper<WmsShipTask>()
                    .eq(WmsShipTask::getPickTaskId, task.getPickTaskId())
                    .orderByDesc(WmsShipTask::getId).last("limit 1"));
            if (existed != null) {
                log.info("拣货任务[{}]已生成发货任务[{}]，跳过重复创建", task.getPickTaskId(), existed.getTaskNo());
                return existed;
            }
        } else if (StringUtils.hasText(task.getSourceOrderNo())) {
            // 判据2（#23）：同一出库单只建一张。出库单号落在 sourceOrderNo —— 一个销售订单可拆多张
            // 发货单（见发货单开发文档 §四-2），故**不能**只按 sourceOrderId 去重；已取消的允许重推。
            WmsShipTask existed = taskMapper.selectOne(new LambdaQueryWrapper<WmsShipTask>()
                    .eq(WmsShipTask::getSourceOrderNo, task.getSourceOrderNo())
                    .ne(WmsShipTask::getStatus, WmsTaskStatus.CANCELLED)
                    .orderByDesc(WmsShipTask::getId).last("limit 1"));
            if (existed != null) {
                log.info("出库单[{}]已推送到发货任务[{}]，跳过重复创建", task.getSourceOrderNo(), existed.getTaskNo());
                return existed;
            }
        }
        // 判据3（跨来源并发）：同一销售订单同时只允许一张未结束的发货任务。
        // 这既防「拣货完成下推」与「出库单下达下推」两条路径各建一张，又保留分批能力
        // —— 上一批发货任务完成/取消后才允许建下一批。
        if (task.getSourceOrderId() != null) {
            WmsShipTask open = taskMapper.selectOne(new LambdaQueryWrapper<WmsShipTask>()
                    .eq(WmsShipTask::getSourceOrderId, task.getSourceOrderId())
                    .in(WmsShipTask::getStatus, WmsTaskStatus.PENDING, WmsTaskStatus.IN_PROGRESS)
                    .orderByDesc(WmsShipTask::getId).last("limit 1"));
            if (open != null) {
                log.info("销售订单[{}]已存在未结束的发货任务[{}]，跳过重复下推（上一批完成后可再建）",
                        task.getSourceOrderId(), open.getTaskNo());
                return open;
            }
        }
        // 头表缺省值：单号、状态、明细数/合计量（明细量优先，供数量守护取数）
        if (!StringUtils.hasText(task.getTaskNo())) {
            task.setTaskNo(generateTaskNo());
        }
        if (task.getStatus() == null) {
            task.setStatus(WmsTaskStatus.PENDING);
        }
        BigDecimal detailTotal = sumExpectedQuantity(details);
        if (details != null && !details.isEmpty()) {
            task.setTotalItems(details.size());
            task.setTotalQuantity(detailTotal);
        }
        // 建单（内部含来源校验 + 数量守护 #20），再建明细
        saveTask(task);
        if (details != null && !details.isEmpty()) {
            int lineNo = 1;
            for (WmsShipDetail d : details) {
                d.setId(null);
                d.setShipId(task.getId());
                d.setLineNo(lineNo++);
                if (d.getStatus() == null) {
                    d.setStatus(0);
                }
                detailMapper.insert(d);
            }
            task.setTotalItems(details.size());
            task.setTotalQuantity(detailTotal);
            taskMapper.updateById(task);
        }
        log.info("发货任务已按来源生成: taskNo={}, pickTaskId={}, sourceOrderId={}, sourceOrderNo={}, items={}",
                task.getTaskNo(), task.getPickTaskId(), task.getSourceOrderId(), task.getSourceOrderNo(),
                details == null ? 0 : details.size());
        return task;
    }

    /** 生成发货任务单号（SH+年月日时分秒+4 位随机），调用方未给单号时使用。 */
    private static String generateTaskNo() {
        return "SH" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
    }

    /** 明细应发量合计（下推建单用）。 */
    private static BigDecimal sumExpectedQuantity(List<WmsShipDetail> details) {
        BigDecimal total = BigDecimal.ZERO;
        if (details != null) {
            for (WmsShipDetail d : details) {
                if (d.getExpectedQuantity() != null) {
                    total = total.add(d.getExpectedQuantity());
                }
            }
        }
        return total;
    }

    /**
     * 发货数量守护（待办 #20）：已发累计 + 在途发货任务 + 本次发货量 ≤ 订单订购量，容差 0（禁超发）。
     *
     * <p><b>口径：</b>允许分批发（订单有「部分发货」态），但绝不允许超发。已发累计取
     * {@code erp_sale_order.shipped_quantity}；在途取同来源、状态为待复核/复核中的发货任务合计
     * （它们尚未发货、也未被计入已发累计，不重复计算）；本次为待校验的发货量。</p>
     *
     * <p><b>取数未知时降级不误拦</b>：销售模块未部署、订单未带订购量、或来源为空时只记 WARN/直接放行，
     * 宁可漏挡也不要把正常发货卡死（真正的库存充足性仍由 confirmShip 的库位减量兜底）。</p>
     *
     * @param sourceOrderId 来源销售订单
     * @param thisQuantity  本次发货总量（头表合计 / 明细合计 / 确认量合计，视调用点而定）
     * @param selfTaskId    当前任务 id（计入在途时排除自身；新建时为 null）
     */
    private void assertNotOverShip(Long sourceOrderId, BigDecimal thisQuantity, Long selfTaskId) {
        if (sourceOrderId == null || thisQuantity == null || thisQuantity.signum() <= 0) {
            return;
        }
        SaleOrderProvider provider = saleOrderProvider.getIfAvailable();
        if (provider == null) {
            log.warn("发货数量守护：销售模块未部署，跳过订单[id={}]的超发校验", sourceOrderId);
            return;
        }
        SaleOrderProvider.SaleOrderBrief brief =
                provider.resolveForShip(sourceOrderId, securityContext.getCurrentTenantId());
        if (brief == null) {
            // 来源校验（存在性/归属/状态）已在 saveTask 入口挡过；此处多为订单已终态，跳过不误拦。
            log.warn("发货数量守护：销售订单[id={}]当前不可用于发货，跳过超发校验", sourceOrderId);
            return;
        }
        BigDecimal ordered = brief.orderedQuantity();
        if (ordered == null || ordered.signum() <= 0) {
            log.warn("发货数量守护：销售订单[{}]订购量未知，跳过超发校验", brief.orderNo());
            return;
        }
        BigDecimal shipped = brief.shippedQuantity() != null ? brief.shippedQuantity() : BigDecimal.ZERO;
        BigDecimal inFlight = sumOpenShipQuantity(sourceOrderId, selfTaskId);
        BigDecimal total = shipped.add(inFlight).add(thisQuantity);
        if (total.compareTo(ordered) > 0) {
            StringBuilder msg = new StringBuilder(String.format("订单 %s 已发 %s / 订购 %s",
                    brief.orderNo() != null ? brief.orderNo() : String.valueOf(sourceOrderId),
                    plain(shipped), plain(ordered)));
            if (inFlight.signum() > 0) {
                msg.append(String.format("（另有在途发货 %s）", plain(inFlight)));
            }
            msg.append(String.format("，本次 %s 件会造成超发，请核对发货数量", plain(thisQuantity)));
            throw new WmsBusinessException(msg.toString());
        }
    }

    /** 汇总同来源、未结束（待复核/复核中）发货任务的合计量；排除自身。 */
    private BigDecimal sumOpenShipQuantity(Long sourceOrderId, Long selfTaskId) {
        LambdaQueryWrapper<WmsShipTask> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsShipTask::getSourceOrderId, sourceOrderId)
                .in(WmsShipTask::getStatus, WmsTaskStatus.PENDING, WmsTaskStatus.IN_PROGRESS);
        if (selfTaskId != null) {
            wrapper.ne(WmsShipTask::getId, selfTaskId);
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (WmsShipTask t : taskMapper.selectList(wrapper)) {
            if (t.getTotalQuantity() != null) {
                sum = sum.add(t.getTotalQuantity());
            }
        }
        return sum;
    }

    /** 数量文案：去掉无意义的小数尾零，避免「8.0000」这类现场难读的展示。 */
    private static String plain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateTask(WmsShipTask task) {
        WmsShipTask existing = taskMapper.selectById(task.getId());
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(task.getId(), "发货");
        }
        // 终态任务不允许再改（原先无任何状态校验：已完成/已取消的 WMS 任务照样能被改）
        if (existing.getStatus() != null
                && (existing.getStatus() == WmsTaskStatus.COMPLETED
                    || existing.getStatus() == WmsTaskStatus.CANCELLED)) {
            throw new WmsBusinessException("发货[" + existing.getTaskNo() + "]已"
                    + WmsTaskStatus.getText(existing.getStatus()) + "，不能修改");
        }
        // 禁止状态回退：新状态低于库内状态一律拒绝。PDA 扫码写回与「开始/确认发货」全是前进，不受影响；
        // 堵的是通用更新端点（POST /api/wms/ship/task/update）把 status 悄悄写回更小值（如 1→0）—— 界面与接口的口径必须一致。
        if (task.getStatus() != null && existing.getStatus() != null && task.getStatus() < existing.getStatus()) {
            throw new WmsBusinessException("发货[" + existing.getTaskNo() + "]当前为"
                    + WmsTaskStatus.getText(existing.getStatus()) + "，不允许回退为"
                    + WmsTaskStatus.getText(task.getStatus()));
        }
        return taskMapper.updateById(task) > 0;
    }

    @Override
    public WmsShipTask getTaskById(Long id) {
        return taskMapper.selectById(id);
    }

    @Override
    public Page<WmsShipTask> pageTask(Page<WmsShipTask> page, WmsShipTask query) {
        LambdaQueryWrapper<WmsShipTask> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            if (query.getId() != null) {
                wrapper.eq(WmsShipTask::getId, query.getId());
            }
            // 单号/来源单号关键字模糊（Controller 将 keyword 注入 taskNo 与 sourceOrderNo，or 匹配）
            boolean hasTaskNo = StringUtils.hasText(query.getTaskNo());
            boolean hasSourceOrderNo = StringUtils.hasText(query.getSourceOrderNo());
            if (hasTaskNo || hasSourceOrderNo) {
                wrapper.and(w -> {
                    if (hasTaskNo) w.like(WmsShipTask::getTaskNo, query.getTaskNo());
                    if (hasSourceOrderNo) w.like(WmsShipTask::getSourceOrderNo, query.getSourceOrderNo());
                });
            }
            if (StringUtils.hasText(query.getCarrierName())) {
                wrapper.like(WmsShipTask::getCarrierName, query.getCarrierName());
            }
            if (query.getWarehouseId() != null) {
                wrapper.eq(WmsShipTask::getWarehouseId, query.getWarehouseId());
            }
            if (query.getStatus() != null) {
                wrapper.eq(WmsShipTask::getStatus, query.getStatus());
            }
            if (query.getPickTaskId() != null) {
                wrapper.eq(WmsShipTask::getPickTaskId, query.getPickTaskId());
            }
        }
        wrapper.orderByDesc(WmsShipTask::getId);
        return taskMapper.selectPage(page, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeTask(Long id) {
        WmsShipTask existing = taskMapper.selectById(id);
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(id, "发货");
        }
        // 进行中/已完成的任务不能删除（原先直删：已完成任务也删得掉）
        if (existing.getStatus() != null
                && (existing.getStatus() == WmsTaskStatus.IN_PROGRESS
                    || existing.getStatus() == WmsTaskStatus.COMPLETED)) {
            throw new WmsBusinessException("发货[" + existing.getTaskNo() + "]已"
                    + WmsTaskStatus.getText(existing.getStatus()) + "，不能删除");
        }
        return taskMapper.deleteById(id) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveDetail(WmsShipDetail detail) {
        return detailMapper.insert(detail) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateDetail(WmsShipDetail detail) {
        WmsShipDetail existing = detail.getId() == null ? null : detailMapper.selectById(detail.getId());
        if (existing == null) {
            throw WmsBusinessException.taskNotFound(detail.getId(), "发货明细");
        }
        // 明细行不能绕过主任务状态单独改：主任务已完成/已取消时，明细与 updateTask 同口径拒绝。
        WmsShipTask task = taskMapper.selectById(existing.getShipId());
        if (task != null && task.getStatus() != null
                && (task.getStatus() == WmsTaskStatus.COMPLETED
                    || task.getStatus() == WmsTaskStatus.CANCELLED)) {
            throw new WmsBusinessException("发货[" + task.getTaskNo() + "]已"
                    + WmsTaskStatus.getText(task.getStatus()) + "，明细不能修改");
        }
        return detailMapper.updateById(detail) > 0;
    }

    @Override
    public List<WmsShipDetail> listByShipId(Long shipId) {
        LambdaQueryWrapper<WmsShipDetail> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsShipDetail::getShipId, shipId);
        wrapper.orderByAsc(WmsShipDetail::getLineNo);
        return detailMapper.selectList(wrapper);
    }

    @Override
    public Page<WmsShipTask> queryPage(Page<WmsShipTask> page, ShipQuery query) {
        LambdaQueryWrapper<WmsShipTask> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            boolean kw = StringUtils.hasText(query.getKeyword());
            if (kw || StringUtils.hasText(query.getSourceOrderNo())) {
                wrapper.and(w -> {
                    if (kw) {
                        w.like(WmsShipTask::getTaskNo, query.getKeyword())
                                .or().like(WmsShipTask::getSourceOrderNo, query.getKeyword());
                    }
                    if (StringUtils.hasText(query.getSourceOrderNo())) {
                        w.like(WmsShipTask::getSourceOrderNo, query.getSourceOrderNo());
                    }
                });
            }
            if (query.getWarehouseId() != null) {
                wrapper.eq(WmsShipTask::getWarehouseId, query.getWarehouseId());
            }
            if (StringUtils.hasText(query.getWarehouseName())) {
                wrapper.like(WmsShipTask::getWarehouseName, query.getWarehouseName());
            }
            if (StringUtils.hasText(query.getCustomerName())) {
                wrapper.like(WmsShipTask::getCustomerName, query.getCustomerName());
            }
            if (StringUtils.hasText(query.getCarrierName())) {
                wrapper.like(WmsShipTask::getCarrierName, query.getCarrierName());
            }
            if (StringUtils.hasText(query.getTrackingNo())) {
                wrapper.like(WmsShipTask::getTrackingNo, query.getTrackingNo());
            }
            if (query.getStatus() != null) {
                wrapper.eq(WmsShipTask::getStatus, query.getStatus());
            }
            if (StringUtils.hasText(query.getStartDate())) {
                // 日期口径改用发货时间 ship_time，不用导入时间 create_time
                wrapper.ge(WmsShipTask::getShipTime, parseQueryDateTime(query.getStartDate(), false));
            }
            if (StringUtils.hasText(query.getEndDate())) {
                wrapper.lt(WmsShipTask::getShipTime, parseQueryDateTime(query.getEndDate(), true));
            }
        }
        wrapper.orderByDesc(WmsShipTask::getId);
        return taskMapper.selectPage(page, wrapper);
    }

    /**
     * 把查询里的日期串（前端传 `yyyy-MM-dd`，也容忍带时间）解析成 {@link LocalDateTime}。
     *
     * <p>⚠️ 直接把字符串交给 MyBatis-Plus 的 `ge/le`，绑定参数就是 **varchar**，
     * PostgreSQL 会报「操作符不存在: timestamp without time zone &gt;= character varying」
     * ⇒ 发货单列表（`/wms/ship/task/query`）一点就 500。
     * 其它模块的查询 DTO 用的是 {@code LocalDate} 再 `atStartOfDay()`，这里补上同样的类型转换。</p>
     *
     * @param endExclusive true=取**次日零点**（"止"日期的语义是含当天；调用方用 {@code lt} 作半开区间上界，
     *                     见 AI_DEVELOPER_RULES.md §12.2 —— 用 {@code <= 当日 23:59:59} 会漏掉带微秒的行）
     */
    private static LocalDateTime parseQueryDateTime(String raw, boolean endExclusive) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) {
            return null;
        }
        if (t.length() <= 10) {
            LocalDate d = LocalDate.parse(t, DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            return endExclusive ? d.plusDays(1).atStartOfDay() : d.atStartOfDay();
        }
        return LocalDateTime.parse(t.replace(' ', 'T'));
    }

    @Override
    public IPage<WmsShipDetailPageVO> pageDetail(IPage<WmsShipDetailPageVO> page, ShipQuery query) {
        return detailMapper.selectDetailPage(page, query);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveDetails(Long shipId, List<WmsShipDetail> details) {
        WmsShipTask task = taskMapper.selectById(shipId);
        if (task == null) throw WmsBusinessException.taskNotFound(shipId, "发货");
        if (task.getStatus() != WmsTaskStatus.PENDING) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        // 先删后插（逻辑删除旧明细）
        LambdaQueryWrapper<WmsShipDetail> delWrapper = new LambdaQueryWrapper<>();
        delWrapper.eq(WmsShipDetail::getShipId, shipId);
        detailMapper.delete(delWrapper);
        int lineNo = 1;
        BigDecimal totalQuantity = BigDecimal.ZERO;
        for (WmsShipDetail detail : details) {
            detail.setId(null);
            detail.setShipId(shipId);
            detail.setLineNo(lineNo++);
            if (detail.getStatus() == null) detail.setStatus(0);
            detailMapper.insert(detail);
            if (detail.getExpectedQuantity() != null) {
                totalQuantity = totalQuantity.add(detail.getExpectedQuantity());
            }
        }
        // 发货数量守护（待办 #20）：明细落定后按明细合计再挡一次（saveTask 时明细往往还没录）。
        assertNotOverShip(task.getSourceOrderId(), totalQuantity, shipId);
        // 回写头表明细数/合计量
        task.setTotalItems(details.size());
        task.setTotalQuantity(totalQuantity);
        taskMapper.updateById(task);
        log.info("发货明细保存: shipId={}, items={}, totalQuantity={}", shipId, details.size(), totalQuantity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void startShip(Long taskId, Long userId, String userName) {
        WmsShipTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "发货");
        if (task.getStatus() != WmsTaskStatus.PENDING) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        task.setStatus(WmsTaskStatus.IN_PROGRESS);
        task.setAssigneeId(userId);
        task.setAssigneeName(userName);
        taskMapper.updateById(task);
        log.info("发货任务开始: taskId={}, userId={}", taskId, userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void scanItem(Long detailId, BigDecimal scannedQuantity) {
        WmsShipDetail detail = detailMapper.selectById(detailId);
        if (detail == null) throw new WmsBusinessException("发货明细[" + detailId + "]不存在");
        // 允许在「待扫描(0) / 已扫描(1)」上继续扫：同一商品可能要扫多件，
        // 调用方（PDA）传入的是累计扫描量，重复扫描不能因为状态已变 1 就被拒。
        if (detail.getStatus() != null && detail.getStatus() == 2) {
            throw new WmsBusinessException("发货明细[" + detailId + "]已确认，不能再扫描");
        }
        detail.setScannedQuantity(scannedQuantity);
        detail.setStatus(1); // 已扫描
        detailMapper.updateById(detail);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void confirmShip(Long taskId) {
        WmsShipTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "发货");
        if (task.getStatus() != WmsTaskStatus.IN_PROGRESS) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.IN_PROGRESS);
        }
        List<WmsShipDetail> details = listByShipId(taskId);
        if (details.isEmpty()) {
            throw new WmsBusinessException("发货单[" + task.getTaskNo() + "]无发货明细，不能确认发货");
        }
        // 来源单校验（2026-10-04 裁定 a：拒绝，不回落镜像）。
        // sourceOrderId 是出库过账的**唯一去向** —— confirmFromWms 的入参就是 saleOrderId，
        // 没有它在协议层就没有东西可传。必须在**扣减之前**拒绝：否则 wms 库位已扣、erp 未减，
        // Σ 当场破（devdb 实测：无来源单直发 10 件 → erp 纹丝不动、wms 减 10、diff=10）。
        if (task.getSourceOrderId() == null) {
            throw new WmsBusinessException(String.format(
                    "发货单「%s」没有关联销售订单，无法过账库存。请先为它关联来源销售订单；"
                            + "若这是无来源的内部出库，请走「库存调整单」或「其他出库单」。",
                    task.getTaskNo()));
        }
        Long operatorId = task.getAssigneeId() != null ? task.getAssigneeId() : 0L;
        String operatorName = task.getAssigneeName() != null ? task.getAssigneeName() : "系统";
        String traceId = UUID.randomUUID().toString();
        // P2 强制校验：确认数量 > 0（可用量校验交给 decreaseOutboundForShip —— 它按
        // 「精确(库位+批次) → 仅库位 → 仓库级暂存桶」退化定位目标行后再判，避免期初只有仓库级行时误拒）
        BigDecimal confirmedTotal = BigDecimal.ZERO;
        for (WmsShipDetail d : details) {
            BigDecimal qty = d.getConfirmedQuantity() != null ? d.getConfirmedQuantity() : d.getScannedQuantity();
            if (qty == null || qty.compareTo(BigDecimal.ZERO) <= 0) {
                throw new WmsBusinessException("商品[" + d.getProductName() + "]确认数量必须大于0");
            }
            confirmedTotal = confirmedTotal.add(qty);
        }
        // 发货数量守护（待办 #20）：在物理扣减前用**实际确认量**再挡一次。
        // 理由：建单侧的 totalQuantity 是"计划量"，扫码复核后的确认量才是真正要出的量；
        // 二者不一致时（如拣货缺货后仍按原量确认）必须在库存动之前拦住超发。
        assertNotOverShip(task.getSourceOrderId(), confirmedTotal, task.getId());
        // 库位级**物理**扣减（不镜像 erp_stock；目标行逐级退化，回落时记 WARN）。
        // 与 ERP 严格分工：本处只动 wms_inventory 的分布；erp_stock 的记账由
        // confirmFromWms → postOutbound → DECREASE 事件唯一裁决（见 docs/库存扣减点裁决书-20261004.md §四）。
        for (WmsShipDetail d : details) {
            BigDecimal qty = d.getConfirmedQuantity() != null ? d.getConfirmedQuantity() : d.getScannedQuantity();
            inventoryService.decreaseOutboundForShip(d.getProductId(), task.getWarehouseId(), d.getLocationId(), d.getBatchNo(),
                    qty, traceId, SRC_SHIP, taskId, task.getTaskNo(), operatorId, operatorName);
        }
        task.setStatus(WmsTaskStatus.COMPLETED);
        task.setShipTime(LocalDateTime.now());
        taskMapper.updateById(task);
        // 回写 ERP：推进销售出库单并过账。走进程内事件由 core-api 编排，WMS 不直连 erp-sales。
        // sourceOrderId 非空已在上方入口处强制校验 ⇒ 此处必定有去向（不再有"跳过过账"的分支）。
        // 真正的幂等闸在 postOutbound（erp_sale_outbound.stock_posted），重复触发不会重复扣账。
        applicationEventPublisher.publishEvent(
                new ShipConfirmedEvent(task.getSourceOrderId(), task.getTaskNo()));
        log.info("发货确认完成(库位级物理减): taskId={}", taskId);
    }

    /**
     * 取消发货任务（待复核 0 / 复核中 1 可取消）。
     *
     * <p>库存侧无需回滚：确认发货前库存未发生任何变化 —— 拣货侧只冻结/解冻；物理出库与
     * erp 记账都发生在 {@link #confirmShip(Long)} → {@link cn.aiedge.common.event.ShipConfirmedEvent}
     * → ERP 出库过账（{@code postOutbound}）。本单不做前置冻结，冻结发生在拣货单侧。</p>
     * <p>⚠️ 2026-10-04 更正：原写「出库扣减的唯一入口是 confirmShip」——那是 L0 之前的旧口径，
     * 现已归一为「出库过账」唯一，见 docs/库存扣减点裁决书-20261004.md。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelShip(Long taskId, String reason) {
        WmsShipTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "发货");
        if (task.getStatus() != WmsTaskStatus.PENDING
                && task.getStatus() != WmsTaskStatus.IN_PROGRESS) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        task.setStatus(WmsTaskStatus.CANCELLED);
        task.setRemark(reason);
        taskMapper.updateById(task);
        log.info("发货任务取消: taskId={}, reason={}", taskId, reason);
    }
}
