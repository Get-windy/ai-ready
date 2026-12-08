package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.base.audit.FieldChangeAuditRecorder;
import cn.aiedge.base.audit.FieldChangeDiff;
import cn.aiedge.erp.stock.controller.initial.InitialStockDTO;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockLog;
import cn.aiedge.erp.stock.entity.Warehouse;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockLogMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.mapper.WarehouseMapper;
import cn.aiedge.erp.stock.service.StockService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 库存管理ServiceImpl
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Transactional(rollbackFor = Exception.class)
@Service
public class StockServiceImpl extends ServiceImpl<StockMapper, Stock> implements StockService {

    @Autowired
    private StockMapper stockMapper;

    /** 用于补齐库存行的展示快照列（商品名/编码/单位）——见 {@link #fillSnapshot} */
    @Autowired
    private ProductMapper productMapper;

    /** 用于补齐库存行的展示快照列（仓库名）——见 {@link #fillSnapshot} */
    @Autowired
    private WarehouseMapper warehouseMapper;

    /**
     * 库存变动流水（表 {@code erp_stock_log}，迁移 V11.603.0）。
     *
     * <p>本类是 **erp_stock 的唯一写入口**，所以流水只在这里写一次、五个写方法共用同一个 helper
     * —— 这样"改了库存却没有流水"在结构上不可能发生（而不是靠每个调用方自觉）。</p>
     */
    @Autowired
    private StockLogMapper stockLogMapper;

    /**
     * 绝对量写入后通知下游（wms 库位账平衡行）重算。
     * 事件类在 core-base ⇒ erp-stock 只发布、**不依赖 wms**；监听器在 wms 侧。
     *
     * @see cn.aiedge.common.event.StockAbsoluteSetEvent
     */
    @Autowired
    private org.springframework.context.ApplicationEventPublisher applicationEventPublisher;

    /**
     * 年度关账判定 —— **复用财务期初同一套口径**，不在这里重写一遍「该年度是否已全部关账」。
     *
     * <p>用 {@link org.springframework.beans.factory.ObjectProvider} 容忍"财务模块未部署"：
     * 拿不到实现时不做拦截（与改造前行为一致）。绝不因为一个跨模块依赖缺失就让库存期初录不进去 ——
     * 这是本仓既有的可选依赖写法（对照 `BusinessAccountingServiceImpl` 对 `TradeCreditTermProvider` 的用法）。</p>
     */
    @Autowired
    private org.springframework.beans.factory.ObjectProvider<cn.aiedge.erp.finance.initial.service.InitialFinanceService> initialFinanceServiceProvider;

    /**
     * 默认库存预警阈值（从配置文件读取）
     */
    @Value("${stock.alert.low-stock-threshold:10}")
    private Integer defaultLowStockThreshold;

    /** 字段级变更留痕（审计 B5）：把数量/单价的 before-after 写进 sys_oper_log.diff_data */
    @Autowired
    private FieldChangeAuditRecorder fieldChangeAuditRecorder;

    /** 库存需要留痕的字段（审计 B5，刻意只覆盖数量与单价） */
    private static final String[] AUDITED_FIELDS = {"quantity", "availableQuantity", "unitPrice"};

    @Override
    public Stock getStockDetail(Long productId, Long warehouseId) {
        QueryWrapper<Stock> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("product_id", productId)
                .eq("warehouse_id", warehouseId)
                .eq("deleted", 0);
        return this.getOne(queryWrapper);
    }

    /**
     * 悲观锁读取库存行（{@code SELECT ... FOR UPDATE}）——**只用于写路径**。
     *
     * <p><b>为什么必须加（审计 A1，2026-10-01）</b>：本类所有变更都是
     * 「读出数量 → 加减 → updateById」。没有行锁时两个并发请求会各自读到同一份旧值、
     * 各写各的：后写者的 UPDATE 覆盖先写者的结果（经典 lost update），
     * 表现为库存少扣 / 超卖，而且**没有任何报错**。</p>
     *
     * <p>口径与 WMS 轨的 {@code InventoryServiceImpl#selectForUpdate} 一致（那里一直是这么做的）；
     * 本次把 ERP 轨的仓库级汇总账补齐到同一水位。行锁只在事务内有效，
     * 本类方法均标注了 {@code @Transactional}。</p>
     *
     * <p>行不存在时返回 null（首笔入库需要 insert），此时并发插入由
     * {@code uk_erp_stock_tenant_product_warehouse} 部分唯一索引兜底，不会插出重复行。</p>
     */
    private Stock selectForUpdate(Long productId, Long warehouseId) {
        QueryWrapper<Stock> qw = new QueryWrapper<>();
        qw.eq("product_id", productId)
                .eq("warehouse_id", warehouseId)
                .eq("deleted", 0)
                .last("FOR UPDATE");
        return this.getOne(qw, false);
    }

    @Override
    public boolean increaseStock(Long productId, Long warehouseId, java.math.BigDecimal quantity,
                                 java.math.BigDecimal unitPrice, StockChangeContext context) {
        if (quantity == null || quantity.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }

        Stock stock = selectForUpdate(productId, warehouseId);
        if (stock == null) {
            // 如果库存记录不存在，创建新的库存记录
            stock = new Stock();
            stock.setProductId(productId);
            stock.setWarehouseId(warehouseId);
            stock.setQuantity(quantity);
            stock.setAvailableQuantity(quantity);
            stock.setFrozenQuantity(BigDecimal.ZERO);
            // 首笔入库：成本单价直接取本次核定成本（调用方没给成本时留空，不用 0 冒充 ——
            // 「没给」与「明确给了 0」是两回事，后者同样是有效输入）
            if (unitPrice != null) {
                stock.setUnitPrice(unitPrice);
            }
            // 本方法只收 id（调用方如 wms 的 ERP 轨镜像无从传名称）⇒ 快照必须自己查档案补
            fillSnapshot(stock);
            boolean created = this.save(stock);
            if (created) {
                recordStockLog(stock, "INCREASE", quantity, BigDecimal.ZERO, BigDecimal.ZERO,
                        BigDecimal.ZERO, BigDecimal.ZERO, unitPrice, context);
            }
            return created;
        } else {
            // 审计 B5：写库前抓旧值（stock 会被原地修改）
            Map<String, Object> beforeSnapshot = FieldChangeDiff.capture(stock, AUDITED_FIELDS);
            // 更新现有库存
            BigDecimal oldQty = stock.getQuantity() != null ? stock.getQuantity() : BigDecimal.ZERO;
            BigDecimal oldAvail = stock.getAvailableQuantity() != null ? stock.getAvailableQuantity() : BigDecimal.ZERO;
            BigDecimal oldPrice = stock.getUnitPrice() != null ? stock.getUnitPrice() : BigDecimal.ZERO;
            BigDecimal newQuantity = oldQty.add(quantity);
            BigDecimal newAvailableQuantity = stock.getAvailableQuantity().add(quantity);
            stock.setQuantity(newQuantity);
            stock.setAvailableQuantity(newAvailableQuantity);
            // 移动加权平均成本：新单价 = (旧数量×旧单价 + 本次数量×本次单价) ÷ 新数量。
            // 只有本次带了成本才重算 —— 否则保留原单价，避免用 0 稀释已算对的平均成本（审计 A2）。
            // ⚠️ 判据是 unitPrice != null（而不是 "> 0"）：调用方明确给的 0 也要参与加权
            //    （例如无偿受赠/盘盈按 0 成本入账），而"没给"与"给了 0"是两回事。
            if (unitPrice != null && newQuantity.signum() > 0) {
                if (oldQty.signum() > 0) {
                    stock.setUnitPrice(oldQty.multiply(oldPrice).add(quantity.multiply(unitPrice))
                            .divide(newQuantity, 4, RoundingMode.HALF_UP));
                } else {
                    stock.setUnitPrice(unitPrice);
                }
            }
            // 顺带自愈历史空快照行（已完整的行不查库、不改值）
            fillSnapshot(stock);
            boolean updated = this.updateById(stock);
            if (updated) {
                recordStockFieldChange(stock, beforeSnapshot);
                recordStockLog(stock, "INCREASE", quantity, oldQty, oldAvail,
                        newQuantity, newAvailableQuantity, unitPrice, context);
            }
            return updated;
        }
    }

    /**
     * 记录库存行数量/单价的变更（before/after → {@code sys_oper_log.diff_data}）。
     */
    private void recordStockFieldChange(Stock stock, Map<String, Object> before) {
        recordStockFieldChange(stock, before, "StockServiceImpl.increaseStock");
    }

    /**
     * 记录库存行数量/单价的变更（before/after → {@code sys_oper_log.diff_data}）。
     *
     * @param method 触发方法名，写进留痕便于区分是"事件式入库"还是"绝对量调整"
     */
    private void recordStockFieldChange(Stock stock, Map<String, Object> before, String method) {
        try {
            Map<String, Object> after = FieldChangeDiff.capture(stock, AUDITED_FIELDS);
            String diff = FieldChangeDiff.diffJson(before, after, AUDITED_FIELDS);
            fieldChangeAuditRecorder.recordFieldChange("库存", "变动",
                    method, "erp_stock",
                    stock.getId() != null ? String.valueOf(stock.getId()) : null, diff);
        } catch (Exception e) {
            log.warn("记录库存字段变更失败: stockId={}", stock.getId(), e);
        }
    }

    /**
     * 追加一条库存变动流水（表 {@code erp_stock_log}，迁移 V11.603.0）。
     *
     * <p><b>为什么集中在这一个 helper</b>：本类是 {@code erp_stock} 的唯一写入口，
     * 流水只由这一个方法落库、被 5 个写方法共用 —— 这样"改了库存却没有流水"
     * 在结构上不可能发生（而不是靠每个调用方自觉，本仓被这类"自觉"咬过多次）。</p>
     *
     * <p><b>为什么不 try/catch 兜住（与上面的字段留痕刻意不同）</b>：流水与库存变动在
     * **同一个事务**里，而 PG 中一条语句报错会 **abort 整个事务**（catch 兜不住）。
     * 所以"吞掉流水异常、照常提交库存"是做不到的假象 —— 真这么做只会在 commit 时
     * 报一个更难懂的错。这里让异常正常抛出，语义明确：<b>流水写不进去，这次库存变动就不算数</b>。</p>
     *
     * <p>{@code tenantId} **不在这里赋值**：由多租户拦截器在 insert 时盖章
     * （口径见记忆「写入路径租户盖章的真实机制」）。落库后必须回查一次确认，
     * 否则会得到"写入成功但按租户查 0 条"的静默故障。</p>
     *
     * @param qty      变动量（恒为正；为 0 时不记流水）
     * @param context  来源上下文，可为 null
     */
    private void recordStockLog(Stock stock, String changeType, BigDecimal qty,
                                BigDecimal beforeQty, BigDecimal beforeAvail,
                                BigDecimal afterQty, BigDecimal afterAvail,
                                BigDecimal unitPrice, StockChangeContext context) {
        if (stock == null || stock.getProductId() == null || stock.getWarehouseId() == null
                || qty == null || qty.signum() == 0) {
            return;
        }
        StockChangeContext ctx = context == null ? StockChangeContext.empty() : context;
        LocalDateTime now = LocalDateTime.now();
        StockLog entry = new StockLog()
                .setProductId(stock.getProductId())
                .setProductCode(stock.getProductCode())
                .setProductName(stock.getProductName())
                .setWarehouseId(stock.getWarehouseId())
                .setWarehouseName(stock.getWarehouseName())
                .setChangeType(changeType)
                .setQuantity(qty)
                .setBeforeQuantity(beforeQty)
                .setAfterQuantity(afterQty)
                .setBeforeAvailable(beforeAvail)
                .setAfterAvailable(afterAvail)
                .setUnitPrice(unitPrice)
                .setSourceType(ctx.sourceType())
                .setSourceId(ctx.sourceId())
                .setSourceItemId(ctx.sourceItemId())
                .setSourceNo(ctx.sourceNo())
                .setOrgId(cn.aiedge.base.org.OrgContextHolder.get())
                .setTraceId(ctx.traceId())
                .setOperatorId(ctx.operatorId())
                .setOperatorName(ctx.operatorName())
                .setDeleted(0)
                .setCreateTime(now)
                .setUpdateTime(now);
        stockLogMapper.insert(entry);
    }

    @Override
    public boolean decreaseStock(Long productId, Long warehouseId, java.math.BigDecimal quantity,
                                 StockChangeContext context) {
        if (quantity == null || quantity.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }

        Stock stock = selectForUpdate(productId, warehouseId);
        if (stock == null || stock.getAvailableQuantity().compareTo(quantity) < 0) {
            return false; // 库存不足
        }

        BigDecimal beforeQty = stock.getQuantity();
        BigDecimal beforeAvail = stock.getAvailableQuantity();
        BigDecimal newQuantity = beforeQty.subtract(quantity);
        BigDecimal newAvailableQuantity = beforeAvail.subtract(quantity);
        stock.setQuantity(newQuantity);
        stock.setAvailableQuantity(newAvailableQuantity);
        boolean updated = this.updateById(stock);
        if (updated) {
            recordStockLog(stock, "DECREASE", quantity, beforeQty, beforeAvail,
                    newQuantity, newAvailableQuantity, null, context);
        }
        return updated;
    }

    @Override
    public boolean recordStockIn(Stock movement, StockChangeContext context) {
        if (movement == null || movement.getQuantity() == null
                || movement.getQuantity().compareTo(BigDecimal.ZERO) <= 0
                || movement.getProductId() == null || movement.getWarehouseId() == null) {
            return false;
        }
        Long productId = movement.getProductId();
        Long warehouseId = movement.getWarehouseId();
        BigDecimal qty = movement.getQuantity();
        // ⚠️ 成本为 null 的语义是「无可靠成本，不参与移动加权」，**绝不能按 0 兜底**——
        //    0 会把已算对的加权均价直接稀释成错数（审计 R6，与 InventoryChangeEvent 的 null 语义一致）。
        BigDecimal cost = movement.getUnitPrice();

        QueryWrapper<Stock> qw = new QueryWrapper<>();
        qw.eq("product_id", productId)
                .eq("warehouse_id", warehouseId)
                .eq("deleted", 0);
        if (StringUtils.hasText(movement.getBatchNo())) qw.eq("batch_no", movement.getBatchNo());
        if (movement.getValidityDate() != null) qw.eq("validity_date", movement.getValidityDate());
        // 行锁：本方法要按「旧数量 × 旧单价 + 本次数量 × 本次单价」重算移动加权平均单价，
        // 读改写之间若被并发插入/更新打断，算出的单价会丢掉对方的成本（审计 A1）。
        qw.last("FOR UPDATE");
        Stock exist = this.getOne(qw, false);

        if (exist == null) {
            Stock s = new Stock();
            s.setProductId(productId);
            s.setProductCode(movement.getProductCode());
            s.setProductName(movement.getProductName());
            s.setWarehouseId(warehouseId);
            s.setWarehouseName(movement.getWarehouseName());
            s.setQuantity(qty);
            s.setAvailableQuantity(qty);
            s.setFrozenQuantity(BigDecimal.ZERO);
            s.setUnit(movement.getUnit());
            s.setUnitPrice(cost);
            s.setBatchNo(movement.getBatchNo());
            s.setProductionDate(movement.getProductionDate());
            s.setValidityDate(movement.getValidityDate());
            s.setIsInitial(0);
            // 调用方漏传的名称/编码/单位在这里兜住（单据传了的以单据为准）
            fillSnapshot(s);
            boolean created = this.save(s);
            if (created) {
                recordStockLog(s, "INCREASE", qty, BigDecimal.ZERO, BigDecimal.ZERO,
                        qty, qty, cost, context);
            }
            return created;
        }

        BigDecimal oldQty = exist.getQuantity() != null ? exist.getQuantity() : BigDecimal.ZERO;
        BigDecimal oldPrice = exist.getUnitPrice();
        BigDecimal newQty = oldQty.add(qty);
        // 移动加权平均成本核定：新单价 = (旧数量×旧单价 + 本次数量×核定单价) / 新数量
        // cost == null（本次无可靠成本）⇒ 保持原单价不动，不参与加权（审计 R6）。
        BigDecimal newPrice = oldPrice;
        if (cost != null) {
            if (oldQty.signum() > 0 && oldPrice != null) {
                BigDecimal totalCost = oldQty.multiply(oldPrice).add(qty.multiply(cost));
                if (totalCost.signum() > 0 && newQty.signum() > 0) {
                    newPrice = totalCost.divide(newQty, 4, RoundingMode.HALF_UP);
                } else {
                    newPrice = cost;
                }
            } else {
                newPrice = cost;
            }
        }
        exist.setQuantity(newQty);
        BigDecimal oldAvail = exist.getAvailableQuantity() != null ? exist.getAvailableQuantity() : BigDecimal.ZERO;
        exist.setAvailableQuantity(oldAvail.add(qty));
        exist.setUnitPrice(newPrice);
        if (exist.getProductCode() == null) exist.setProductCode(movement.getProductCode());
        if (exist.getProductName() == null) exist.setProductName(movement.getProductName());
        if (exist.getUnit() == null) exist.setUnit(movement.getUnit());
        // 仓库名等仍未补齐的列回档案取（历史空快照行在此自愈）
        fillSnapshot(exist);
        boolean updated = this.updateById(exist);
        if (updated) {
            recordStockLog(exist, "INCREASE", qty, oldQty, oldAvail,
                    newQty, oldAvail.add(qty), cost, context);
        }
        return updated;
    }

    @Override
    public boolean recordStockOut(Stock movement, StockChangeContext context) {
        if (movement == null || movement.getQuantity() == null
                || movement.getQuantity().compareTo(BigDecimal.ZERO) <= 0
                || movement.getProductId() == null || movement.getWarehouseId() == null) {
            return false;
        }
        Long productId = movement.getProductId();
        Long warehouseId = movement.getWarehouseId();
        BigDecimal qty = movement.getQuantity();

        QueryWrapper<Stock> qw = new QueryWrapper<>();
        qw.eq("product_id", productId)
                .eq("warehouse_id", warehouseId)
                .eq("deleted", 0);
        if (StringUtils.hasText(movement.getBatchNo())) qw.eq("batch_no", movement.getBatchNo());
        // 行锁：出库是「查可用量 → 判断够不够 → 扣减」的读改写，
        // 不加锁时两个并发出库会各自读到同一份可用量、都判定"够"，双双扣减 ⇒ 超卖（审计 A1）
        qw.last("FOR UPDATE");
        Stock exist = this.getOne(qw, false);
        if (exist == null) return false;

        BigDecimal avail = exist.getAvailableQuantity() != null ? exist.getAvailableQuantity() : BigDecimal.ZERO;
        if (avail.compareTo(qty) < 0) return false; // 库存不足
        BigDecimal beforeQty = exist.getQuantity();
        BigDecimal newQty = beforeQty.subtract(qty);
        BigDecimal newAvail = avail.subtract(qty);
        exist.setQuantity(newQty);
        exist.setAvailableQuantity(newAvail);
        boolean updated = this.updateById(exist);
        if (updated) {
            recordStockLog(exist, "DECREASE", qty, beforeQty, avail, newQty, newAvail, null, context);
        }
        return updated;
    }

    @Override
    public boolean freezeStock(Long productId, Long warehouseId, java.math.BigDecimal quantity) {
        if (quantity == null || quantity.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }

        Stock stock = selectForUpdate(productId, warehouseId);
        if (stock == null || stock.getAvailableQuantity().compareTo(quantity) < 0) {
            return false; // 可用库存不足
        }

        BigDecimal newAvailableQuantity = stock.getAvailableQuantity().subtract(quantity);
        BigDecimal newFrozenQuantity = stock.getFrozenQuantity().add(quantity);
        stock.setAvailableQuantity(newAvailableQuantity);
        stock.setFrozenQuantity(newFrozenQuantity);
        return this.updateById(stock);
    }

    @Override
    public boolean unfreezeStock(Long productId, Long warehouseId, java.math.BigDecimal quantity) {
        if (quantity == null || quantity.compareTo(BigDecimal.ZERO) <= 0) {
            return false;
        }

        Stock stock = selectForUpdate(productId, warehouseId);
        if (stock == null || stock.getFrozenQuantity().compareTo(quantity) < 0) {
            return false; // 冻结库存不足
        }

        BigDecimal newAvailableQuantity = stock.getAvailableQuantity().add(quantity);
        BigDecimal newFrozenQuantity = stock.getFrozenQuantity().subtract(quantity);
        stock.setAvailableQuantity(newAvailableQuantity);
        stock.setFrozenQuantity(newFrozenQuantity);
        return this.updateById(stock);
    }

    @Override
    public boolean checkStock(Long productId, Long warehouseId, java.math.BigDecimal actualQuantity) {
        // 盘点与"外部镜像调整"是同一件事的两个入口 ⇒ 统一委托 adjustToAbsolute，
        // 绝不在这里再留第二套"置绝对量"的写法（双实现 = 双口径，本仓被咬过多次）。
        return adjustToAbsolute(productId, warehouseId, actualQuantity) != null;
    }

    /**
     * 绝对量写入的**唯一实现**（第三种库存语义：外部镜像 / 手工调整 / 盘点实存）。
     *
     * <p>与事件式入口共用同一把锁（{@code SELECT ... FOR UPDATE}）与同一套乐观锁
     * （{@code Stock.version}），并按 {@link #AUDITED_FIELDS} 记 before/after 留痕。
     * 返回 {@code before/after/diff} 供调用方（库存调整单）落明细。</p>
     *
     * <p>写失败**不静默**：{@code updateById} 返回 0（乐观锁冲突 / 行不存在）时抛业务异常，
     * 而不是像旧实现那样直接把 false 交出去（审计 R3：updateById=0 静默）。</p>
     */
    @Override
    public StockAdjustResult adjustToAbsolute(Long productId, Long warehouseId, BigDecimal qtyAfter) {
        return adjustToAbsolute(productId, warehouseId, qtyAfter, null);
    }

    @Override
    public StockAdjustResult adjustToAbsolute(Long productId, Long warehouseId, BigDecimal qtyAfter,
                                              BigDecimal unitCost) {
        if (productId == null || warehouseId == null
                || qtyAfter == null || qtyAfter.compareTo(BigDecimal.ZERO) < 0) {
            return null;
        }

        Stock stock = selectForUpdate(productId, warehouseId);
        if (stock == null) {
            stock = new Stock();
            stock.setProductId(productId);
            stock.setWarehouseId(warehouseId);
            stock.setQuantity(qtyAfter);
            stock.setAvailableQuantity(qtyAfter);
            stock.setFrozenQuantity(BigDecimal.ZERO);
            // 外链镜像带来源成本价：数量与成本价必须同时落库，否则查库存只显示数量、成本全 0。
            if (unitCost != null) {
                stock.setUnitPrice(unitCost);
            }
            // 盘点/调整是「凭空建行」的高发路径（调用方只传 id）⇒ 必须补快照
            fillSnapshot(stock);
            if (!this.save(stock)) {
                throw cn.aiedge.common.exception.BusinessException.badRequest("库存调整写入失败（新建库存行未成功）");
            }
            // 流水：绝对量写入记为 ADJUST，变动量取目标量本身（新建行时从 0 起）
            recordStockLog(stock, "ADJUST", qtyAfter, BigDecimal.ZERO, BigDecimal.ZERO,
                    qtyAfter, qtyAfter, unitCost,
                    new StockChangeContext("STOCK_ADJUSTMENT", null, null, null, null, null, null));
            notifyAbsoluteSet(productId, warehouseId);
            return new StockAdjustResult(stock.getId(), BigDecimal.ZERO, qtyAfter, qtyAfter, true);
        }

        BigDecimal before = stock.getQuantity() != null ? stock.getQuantity() : BigDecimal.ZERO;
        BigDecimal frozen = stock.getFrozenQuantity() != null ? stock.getFrozenQuantity() : BigDecimal.ZERO;
        Map<String, Object> beforeSnapshot = FieldChangeDiff.capture(stock, AUDITED_FIELDS);

        stock.setQuantity(qtyAfter);
        stock.setAvailableQuantity(qtyAfter.subtract(frozen));
        if (unitCost != null) {
            stock.setUnitPrice(unitCost);
        }
        fillSnapshot(stock);

        if (!this.updateById(stock)) {
            // 乐观锁冲突 / 行已被删：明确失败，不静默返回 false
            throw cn.aiedge.common.exception.BusinessException.badRequest(
                    "库存调整失败：并发冲突或该库存行已不存在，请重试");
        }
        recordStockFieldChange(stock, beforeSnapshot, "StockServiceImpl.adjustToAbsolute");
        // 流水：ADJUST 的「变动量」取绝对值，方向由 before/after 的差表达
        recordStockLog(stock, "ADJUST", qtyAfter.subtract(before).abs(), before,
                beforeSnapshot.get("availableQuantity") instanceof BigDecimal ba ? ba : before,
                qtyAfter, qtyAfter.subtract(frozen), unitCost,
                new StockChangeContext("STOCK_ADJUSTMENT", null, null, null, null, null, null));
        notifyAbsoluteSet(productId, warehouseId);
        return new StockAdjustResult(stock.getId(), before, qtyAfter, qtyAfter.subtract(before), false);
    }

    /**
     * 绝对量写入后发事件，通知 wms 侧重算该「商品 × 仓库」的**库位账平衡行**
     * （不变式 {@code Σ wms_inventory = erp_stock} 靠它维持）。
     *
     * <p><b>为什么一处改就够</b>：{@code adjustToAbsolute} 是绝对量写入的**唯一实现**，
     * 盘点 {@link #checkStock} 与 sync-engine 镜像都委托它 ⇒ 三条路径一次覆盖。</p>
     *
     * <p><b>为什么在这里 catch</b>：发布（同步监听）若意外抛出，绝不能把刚写好的
     * {@code erp_stock} 一起回滚 —— 库位账是可选层，不该阻断基础库存写入。</p>
     */
    private void notifyAbsoluteSet(Long productId, Long warehouseId) {
        try {
            applicationEventPublisher.publishEvent(new cn.aiedge.common.event.StockAbsoluteSetEvent(
                    productId, warehouseId, "STOCK_ADJUSTMENT", null, null, null, null));
        } catch (Exception e) {
            log.error("发布 StockAbsoluteSetEvent 失败（erp_stock 已写入，库位账待对账）: productId={}, warehouseId={}",
                    productId, warehouseId, e);
        }
    }

    /**
     * 「低库存预警」谓词（{@link #checkStockAlert()} 与 {@link #countStockAlerts()} 必须逐字一致）。
     *
     * <p>2026-11-15 收紧口径：原实现只判 {@code available_quantity < 阈值}，把三类"不该预警"的
     * 行也算进来，导致工作台预警数长期虚高：</p>
     * <ul>
     *   <li><b>负库存 / 0 库存</b>：负数是账实核对问题（另有对账入口），不是"该补货"；
     *       0 且无任何库存行的商品也不该重复提醒 —— 这里只取 {@code > 0}；</li>
     *   <li><b>已过期批次</b>：{@code validity_date} 已过的行不能再卖，预警无意义；</li>
     *   <li><b>停用商品</b>：{@code erp_product.status != '1'}（含逻辑删除）不该催补货。</li>
     * </ul>
     */
    private QueryWrapper<Stock> lowStockAlertWrapper(boolean ordered) {
        QueryWrapper<Stock> queryWrapper = new QueryWrapper<>();
        queryWrapper.gt("available_quantity", 0)
                .lt("available_quantity", defaultLowStockThreshold)
                .eq("deleted", 0)
                .and(w -> w.isNull("validity_date").or().ge("validity_date", java.time.LocalDate.now()))
                .exists("SELECT 1 FROM erp_product p WHERE p.id = erp_stock.product_id"
                        + " AND p.deleted = 0 AND p.status = '1'");
        if (ordered) {
            queryWrapper.orderByAsc("available_quantity");
        }
        return queryWrapper;
    }

    @Override
    public List<Stock> checkStockAlert() {
        return this.list(lowStockAlertWrapper(true));
    }

    @Override
    public long countStockAlerts() {
        // 与 checkStockAlert() 同一谓词，只是不在应用层把整表命中行拉回来数数（见接口注释）。
        // 不带 orderByAsc：计数用不上排序，带上反而可能诱使优化器多走一次排序。
        return this.count(lowStockAlertWrapper(false));
    }

    @Override
    public Stock getStockByProductId(Long productId) {
        QueryWrapper<Stock> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("product_id", productId)
                .eq("deleted", 0)
                .orderByDesc("create_time").orderByDesc("id")
                .last("LIMIT 1");
        return this.getOne(queryWrapper);
    }

    /**
     * 补齐库存行的**展示快照列**（`product_code` / `product_name` / `unit` / `warehouse_name`）。
     *
     * <p><b>为什么需要它（STK-BREAK-04，2026-09-21）</b>：`erp_stock` 有一组冗余的展示列
     * （商品名/编码、仓库名）。实测存量 4 行的这些列**全部为 NULL**，原因是写入口对调用方
     * 的"自觉"依赖不一致：`recordStockIn` / `saveInitialStock` 会带齐这些值（调用方
     * 如报溢单 {@code StockOverflowServiceImpl} 确实传了），而 `increaseStock` / `checkStock`
     * 只收 {@code productId + warehouseId + quantity} —— 调用方（如
     * {@code wms.InventoryServiceImpl} 的 ERP 轨镜像、盘点调整）**根本无从传入**，
     * 于是新建出来的行天然是空快照。</p>
     *
     * <p><b>口径</b>：只补**空**列，绝不覆盖调用方已给的值（调用方给的可能是单据当时的值，
     * 属权威值）。因此本方法对"已经完整的行"零成本（不查库、不改值），对历史 NULL 行则
     * 顺带**自愈**（下次该行被任何写路径碰过即补齐）。</p>
     *
     * <p>不处理 {@code supplier_id}/{@code supplier_name}：这两个值无法从商品/仓库档案推导，
     * 只能由单据传入，而当前**没有任何调用方传**（属功能缺口，不是本方法能兜的），
     * 已在 MASTER_TODO 登记。</p>
     */
    private void fillSnapshot(Stock stock) {
        if (stock == null) {
            return;
        }
        boolean needProduct = stock.getProductId() != null
                && (!StringUtils.hasText(stock.getProductCode())
                    || !StringUtils.hasText(stock.getProductName())
                    || !StringUtils.hasText(stock.getUnit()));
        if (needProduct) {
            Product product = productMapper.selectById(stock.getProductId());
            if (product != null) {
                if (!StringUtils.hasText(stock.getProductCode())) {
                    stock.setProductCode(product.getProductCode());
                }
                if (!StringUtils.hasText(stock.getProductName())) {
                    stock.setProductName(product.getProductName());
                }
                if (!StringUtils.hasText(stock.getUnit())) {
                    stock.setUnit(product.getUnit());
                }
            }
        }
        if (stock.getWarehouseId() != null && !StringUtils.hasText(stock.getWarehouseName())) {
            Warehouse warehouse = warehouseMapper.selectById(stock.getWarehouseId());
            if (warehouse != null) {
                stock.setWarehouseName(warehouse.getWarehouseName());
            }
        }
    }

    /**
     * 保存期初库存（按「商品 + 仓库」幂等 upsert）
     * <p>
     * ⚠️ 历史实现（2026-09-18 修复）有两处缺陷：
     * ① **先 `remove(is_initial = 1)` 清空全部期初行再插入** —— 页面上「录入一条期初」会把其它商品/仓库
     *    已录的期初全部删掉（静默数据丢失）。现改为按 (productId, warehouseId) 判断：
     *    同商品同仓库已有期初行则更新，否则新增，实现幂等。
     * ② **显式 `setTenantId(0L)`** —— 多租户插件的 `ignoreInsert` 在「INSERT 列清单已含 tenant_id」时
     *    不再补列，此时租户值完全依赖手写值；虽然当前 `MetaObjectHandler.insertFill` 会按当前会话
     *    覆盖 tenantId（故历史行 tenant_id 实测为 1，未复现落 0），但显式写 0 属危险冗余，
     *    一旦填充链路被跳过即产生「保存成功却查不到」的跨租户脏数据。现交由租户链路统一注入。
     */
    @Override
    public void saveInitialStock(List<InitialStockDTO> initialStockList) {
        if (initialStockList == null || initialStockList.isEmpty()) {
            return;
        }
        for (InitialStockDTO dto : initialStockList) {
            // 关账保护：目标年度已全部关账（已月结）时不允许新增/覆盖期初（审计 08 模块 P1）。
            // 未指定年度时补**当前会计年**，这样"新录入的期初"天然带上年度，不会因为漏传而被放行。
            if (dto.getInitialPeriodYear() == null) {
                dto.setInitialPeriodYear(java.time.LocalDate.now().getYear());
            }
            assertInitialPeriodEditable(dto.getInitialPeriodYear());
            // 同商品 + 同仓库的**在世库存行**（唯一索引口径，而非只看 is_initial=1）→ 走更新
            Stock existingStock = findInitialStock(dto.getProductId(), dto.getWarehouseId());
            if (existingStock != null) {
                // ⚠️ 2026-10-01 审计 R1：原判据只看 is_initial = 1，与新加的唯一索引
                //    uk_erp_stock_tenant_product_warehouse（product_id, warehouse_id WHERE deleted=0）
                //    不是同一个键 —— 商品已有**日常库存行**时会判「不存在」→ INSERT → 撞索引 500。
                //    现按索引键取行；若取到的是日常行，既不 INSERT（撞索引）也不覆盖
                //    （会改掉真实台账），而是明确拒绝。「期初能否并进日常库存」属业务口径决策，未拍板不放行。
                if (existingStock.getIsInitial() == null || existingStock.getIsInitial() != 1) {
                    throw cn.aiedge.common.exception.BusinessException.badRequest(String.format(
                            "商品「%s」在仓库「%s」已有日常库存（账面数量 %s），不能重复录入期初；"
                                    + "期初仅用于开账前，如需调整库存请走出入库单据",
                            dto.getProductName() != null ? dto.getProductName() : dto.getProductId(),
                            dto.getWarehouseName() != null ? dto.getWarehouseName() : dto.getWarehouseId(),
                            existingStock.getQuantity()));
                }
                applyInitialStockFields(existingStock, dto);
                if (!this.updateById(existingStock)) {
                    throw cn.aiedge.common.exception.BusinessException.badRequest(
                            "期初库存已被并发修改，请刷新后重试");
                }
                notifyAbsoluteSet(dto.getProductId(), dto.getWarehouseId());
                continue;
            }

            Stock stock = new Stock();
            applyInitialStockFields(stock, dto);
            stock.setIsInitial(1); // 标记为期初库存
            stock.setFrozenQuantity(BigDecimal.ZERO); // 期初无冻结库存
            stock.setDeleted(0); // 未删除状态
            // 前端若只传了 id 没传名称，在这里回档案补齐 ——
            // 期初库存列表的「仓库」列（InitialStockQueryMapper:60）是**直接取快照**的，不补就是空白列
            fillSnapshot(stock);

            this.save(stock);
            notifyAbsoluteSet(dto.getProductId(), dto.getWarehouseId());
        }
    }

    @Override
    public void updateInitialStock(InitialStockDTO initialStockDTO) {
        if (initialStockDTO == null || initialStockDTO.getId() == null) {
            return;
        }
        // 更新指定的期初库存数据（只允许改期初行）
        Stock existingStock = this.getById(initialStockDTO.getId());
        if (existingStock == null || existingStock.getIsInitial() == null || existingStock.getIsInitial() != 1) {
            return;
        }
        // 关账保护：以**行上已有的年度**为准（不看请求体 —— 否则改个年度就能绕过锁定期）
        assertInitialPeriodEditable(existingStock.getInitialPeriodYear());
        // ⚠️ 用 LambdaUpdateWrapper 显式 set 每一列：MyBatis-Plus 的 updateById **忽略 null 字段**，
        //    会导致「清空生产日期 / 有效期至 / 备注」静默失效（改了等于没改）。
        //    这里 null 也会被写入，因此「清空」是本页可表达的语义。
        boolean updated = this.lambdaUpdate()
                .eq(Stock::getId, initialStockDTO.getId())
                // 乐观锁：链式 update 不经过 MyBatis-Plus 的 @Version 处理，须手工带期望版本并自增，
                // 否则这条旁路写者对 version 无影响 ⇒ 乐观锁形同虚设（2026-10-01 审计 R4）
                .eq(Stock::getVersion, existingStock.getVersion())
                .set(Stock::getProductId, initialStockDTO.getProductId())
                .set(Stock::getProductCode, initialStockDTO.getProductCode())
                .set(Stock::getProductName, initialStockDTO.getProductName())
                .set(Stock::getWarehouseId, initialStockDTO.getWarehouseId())
                .set(Stock::getWarehouseName, initialStockDTO.getWarehouseName())
                .set(Stock::getUnit, initialStockDTO.getUnit())
                .set(Stock::getQuantity, initialStockDTO.getQuantity())
                .set(Stock::getUnitPrice, initialStockDTO.getUnitPrice())
                // 期初数量全部计入可用数量（与新增口径一致）
                .set(Stock::getAvailableQuantity, initialStockDTO.getQuantity())
                .set(Stock::getProductionDate, initialStockDTO.getProductionDate())
                .set(Stock::getValidityDate, initialStockDTO.getValidityDate())
                .set(Stock::getRemark, initialStockDTO.getRemark())
                .set(Stock::getVersion, (existingStock.getVersion() == null ? 0 : existingStock.getVersion()) + 1)
                // updateTime 的自动填充只在 updateById 链路生效，此处手工补齐
                .set(Stock::getUpdateTime, LocalDateTime.now())
                .update();
        // 返回 0 行 = 版本已变（并发改动）或行已被删：静默成功会掩盖「单据走完、库存没动」（审计 R3）
        if (!updated) {
            throw cn.aiedge.common.exception.BusinessException.badRequest(
                    "期初库存更新失败：记录已被删除或正被他人修改，请刷新后重试（id=" + initialStockDTO.getId() + "）");
        }
    }

    @Override
    public boolean deleteInitialStock(Long id) {
        if (id == null) {
            return false;
        }
        // 只允许删除期初行：非期初的日常库存行不允许从本页删除（否则会破坏日常库存台账）
        Stock existingStock = this.getById(id);
        if (existingStock == null
                || existingStock.getIsInitial() == null
                || existingStock.getIsInitial() != 1) {
            return false;
        }
        // 关账保护：与新增/修改同口径 —— 已月结年度的期初不允许删（删掉等于凭空抹掉账实起点）
        assertInitialPeriodEditable(existingStock.getInitialPeriodYear());
        return this.removeById(id);
    }

    /**
     * 查询某商品在某仓库的**在世库存行**（未找到返回 null）。
     *
     * <p>⚠️ 判据必须与新加的唯一索引 {@code uk_erp_stock_tenant_product_warehouse}
     * （{@code tenant_id, product_id, warehouse_id WHERE deleted = 0}）**对齐**，
     * 而不是只看 {@code is_initial = 1}（2026-10-01 审计 R1）：
     * {@code erp_stock} 是「商品 × 仓库」的单行汇总账（{@code recordStockIn} 也按同一个键取行），
     * 期初行与日常行**不可能并存**。原先只查 is_initial = 1，遇到已有日常库存的商品会判
     * 「不存在」→ INSERT → 撞唯一索引 → 页面 500。</p>
     *
     * <p>逻辑删除由 {@code @TableLogic} 自动追加 {@code deleted = 0}，无需显式写。</p>
     */
    private Stock findInitialStock(Long productId, Long warehouseId) {
        if (productId == null || warehouseId == null) {
            return null;
        }
        return lambdaQuery()
                .eq(Stock::getProductId, productId)
                .eq(Stock::getWarehouseId, warehouseId)
                .last("ORDER BY id LIMIT 1")
                .one();
    }

    /**
     * 把 DTO 的期初字段写入库存实体（新增链路使用）
     */
    private void applyInitialStockFields(Stock stock, InitialStockDTO dto) {
        stock.setProductId(dto.getProductId());
        stock.setProductCode(dto.getProductCode());
        stock.setProductName(dto.getProductName());
        stock.setWarehouseId(dto.getWarehouseId());
        stock.setWarehouseName(dto.getWarehouseName());
        stock.setUnit(dto.getUnit());
        stock.setQuantity(dto.getQuantity());
        stock.setUnitPrice(dto.getUnitPrice());
        stock.setProductionDate(dto.getProductionDate());
        stock.setValidityDate(dto.getValidityDate());
        stock.setRemark(dto.getRemark());
        // 期初数量全部计入可用数量（期初不设冻结）
        stock.setAvailableQuantity(dto.getQuantity());
        // 归属年度：前端未传时保留原值（更新场景），新增场景由 saveInitialStock 兜底为当前会计年
        if (dto.getInitialPeriodYear() != null) {
            stock.setInitialPeriodYear(dto.getInitialPeriodYear());
        }
    }

    /**
     * 期初库存的**关账保护**（审计 08 模块 P1：已月结年度仍可改期初数量/单价）。
     *
     * <p>判定口径**不另立**：直接问财务的 {@code InitialFinanceService#periodStatus(year)} ——
     * 「该年度只要还有一个开启期间就允许；全部关闭（已月结）才禁止」，与财务期初页给出的
     * 提示语完全一致（"如需调整请先到《会计期间》开启对应期间"）。</p>
     *
     * <p>业界依据：金蝶「账户初始数据仅允许在启用期间录入或修改；如已完成结账，需先反结账至
     * 启用期间再操作」，且「只有出纳管理、库存管理都没结账才能编辑」；用友「已记账后不能改期初，
     * 要改须恢复记账到期初」。即：**期初的锁定点就是期间结账，库存与财务同受一套约束**。</p>
     *
     * <p>年度为空（存量数据）或财务模块不可用时**放行**：这是"宁可漏拦、不可误拦"的选择 ——
     * 期初录不进去是业务停顿，比少拦一次更难接受；且页面会在录入时补上年度。</p>
     */
    private void assertInitialPeriodEditable(Integer periodYear) {
        if (periodYear == null) {
            return;
        }
        cn.aiedge.erp.finance.initial.service.InitialFinanceService finance = initialFinanceServiceProvider.getIfAvailable();
        if (finance == null) {
            return;
        }
        cn.aiedge.erp.finance.initial.vo.PeriodStatusVO status = finance.periodStatus(periodYear);
        if (status != null && !status.isEditable()) {
            throw new cn.aiedge.common.exception.BusinessException(status.getReason());
        }
    }
}