package cn.aiedge.wms.check.service.impl;

import cn.aiedge.wms.entity.WmsCheckTask;
import cn.aiedge.wms.entity.WmsCheckResult;
import cn.aiedge.wms.entity.WmsInventory;
import cn.aiedge.wms.enums.WmsTaskStatus;
import cn.aiedge.wms.exception.WmsBusinessException;
import cn.aiedge.wms.check.mapper.WmsCheckTaskMapper;
import cn.aiedge.wms.check.mapper.WmsCheckResultMapper;
import cn.aiedge.wms.check.service.CheckService;
import cn.aiedge.wms.inventory.service.InventoryService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class CheckServiceImpl implements CheckService {

    private final WmsCheckTaskMapper taskMapper;
    private final WmsCheckResultMapper resultMapper;
    /** 盘点差异的库存调整入口（提交盘点时按差异增减）。 */
    private final InventoryService inventoryService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveTask(WmsCheckTask task) {
        return taskMapper.insert(task) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateTask(WmsCheckTask task) {
        return taskMapper.updateById(task) > 0;
    }

    @Override
    public WmsCheckTask getTaskById(Long id) {
        return taskMapper.selectById(id);
    }

    @Override
    public Page<WmsCheckTask> pageTask(Page<WmsCheckTask> page, WmsCheckTask query) {
        LambdaQueryWrapper<WmsCheckTask> wrapper = new LambdaQueryWrapper<>();
        if (query != null) {
            if (query.getId() != null) {
                wrapper.eq(WmsCheckTask::getId, query.getId());
            }
            if (query.getTaskNo() != null) {
                wrapper.like(WmsCheckTask::getTaskNo, query.getTaskNo());
            }
            if (query.getWarehouseId() != null) {
                wrapper.eq(WmsCheckTask::getWarehouseId, query.getWarehouseId());
            }
            if (query.getCheckType() != null) {
                wrapper.eq(WmsCheckTask::getCheckType, query.getCheckType());
            }
            if (query.getScopeType() != null) {
                wrapper.eq(WmsCheckTask::getScopeType, query.getScopeType());
            }
            if (query.getStatus() != null) {
                wrapper.eq(WmsCheckTask::getStatus, query.getStatus());
            }
        }
        wrapper.orderByDesc(WmsCheckTask::getId);
        return taskMapper.selectPage(page, wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeTask(Long id) {
        return taskMapper.deleteById(id) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveResult(WmsCheckResult result) {
        return resultMapper.insert(result) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateResult(WmsCheckResult result) {
        return resultMapper.updateById(result) > 0;
    }

    @Override
    public List<WmsCheckResult> listByTaskId(Long taskId) {
        LambdaQueryWrapper<WmsCheckResult> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(WmsCheckResult::getTaskId, taskId);
        wrapper.orderByAsc(WmsCheckResult::getLineNo);
        return resultMapper.selectList(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WmsCheckResult recordScan(Long taskId, String barcode, BigDecimal actualQuantity, String locationCode) {
        WmsCheckTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "盘点");
        if (task.getStatus() == null
                || (task.getStatus() != WmsTaskStatus.PENDING && task.getStatus() != WmsTaskStatus.IN_PROGRESS)) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.IN_PROGRESS);
        }
        if (barcode == null || barcode.isBlank()) {
            throw new WmsBusinessException("商品条码不能为空");
        }
        BigDecimal actual = actualQuantity == null ? BigDecimal.ZERO : actualQuantity;
        if (actual.signum() < 0) {
            throw new WmsBusinessException("实盘数量不能为负数");
        }
        // PDA 直接进扫码页时任务可能还是待盘点，这里顺手推进到盘点中，避免提交时被状态门禁挡回
        if (task.getStatus() == WmsTaskStatus.PENDING) {
            task.setStatus(WmsTaskStatus.IN_PROGRESS);
            taskMapper.updateById(task);
        }

        List<WmsCheckResult> existing = listByTaskId(taskId);
        WmsCheckResult row = existing.stream()
                .filter(r -> barcode.equals(r.getProductCode())
                        && (locationCode == null || locationCode.isBlank()
                            || locationCode.equals(r.getLocationCode())))
                .findFirst()
                .orElse(null);

        // 已有清单行的商品信息可能不全（如只下发了编码），缺商品/账面量时再从库存补齐
        WmsInventory anchor = null;
        if (row == null || row.getProductId() == null || row.getBookQuantity() == null) {
            WmsInventory query = new WmsInventory();
            query.setWarehouseId(task.getWarehouseId());
            query.setProductCode(barcode);
            // 库存查询的 productCode 是 like 条件，这里再收紧成精确匹配，避免 P001 命中 P0012
            List<WmsInventory> rows = inventoryService.pageInventory(new Page<>(1, 200), query).getRecords()
                    .stream().filter(r -> barcode.equals(r.getProductCode())).toList();
            if (locationCode != null && !locationCode.isBlank()) {
                rows = rows.stream().filter(r -> locationCode.equals(r.getLocationCode())).toList();
            }
            if (rows.isEmpty()) {
                if (row == null) {
                    throw new WmsBusinessException("商品[" + barcode + "]在仓库内无库存记录，不在本次盘点范围");
                }
            } else {
                if (rows.size() > 1) {
                    log.warn("盘点扫码命中多条库存行: taskId={}, barcode={}, rows={}，取数量最大的一行作为盘点锚点",
                            taskId, barcode, rows.size());
                }
                anchor = rows.stream()
                        .max(Comparator.comparing(r -> r.getQuantity() == null ? BigDecimal.ZERO : r.getQuantity()))
                        .orElse(rows.get(0));
            }
        }

        if (row == null) {
            row = new WmsCheckResult();
            row.setTaskId(taskId);
            row.setLineNo(existing.stream().map(WmsCheckResult::getLineNo)
                    .filter(Objects::nonNull).max(Integer::compareTo).orElse(0) + 1);
            row.setCheckStatus(0);
            row.setProductCode(barcode);
        }
        if (anchor != null) {
            if (row.getProductId() == null) row.setProductId(anchor.getProductId());
            if (row.getProductCode() == null) row.setProductCode(anchor.getProductCode());
            if (row.getProductName() == null) row.setProductName(anchor.getProductName());
            if (row.getProductSpec() == null) row.setProductSpec(anchor.getProductSpec());
            if (row.getProductUnit() == null) row.setProductUnit(anchor.getProductUnit());
            if (row.getLocationId() == null) row.setLocationId(anchor.getLocationId());
            if (row.getLocationCode() == null) row.setLocationCode(anchor.getLocationCode());
            if (row.getBatchNo() == null) row.setBatchNo(anchor.getBatchNo());
            if (row.getUnitCost() == null) row.setUnitCost(anchor.getUnitCost());
        }
        BigDecimal book = row.getBookQuantity();
        if (book == null) {
            book = anchor != null && anchor.getQuantity() != null ? anchor.getQuantity() : BigDecimal.ZERO;
        }

        BigDecimal diff = actual.subtract(book);
        row.setBookQuantity(book);
        row.setActualQuantity(actual);
        row.setDiffQuantity(diff);
        row.setDiffType(diff.signum() == 0 ? 0 : diff.signum() > 0 ? 1 : 2);
        row.setCheckStatus(1); // 已盘点
        if (row.getId() == null) {
            resultMapper.insert(row);
        } else {
            resultMapper.updateById(row);
        }
        log.info("PDA盘点录入: taskId={}, product={}, book={}, actual={}, diff={}",
                taskId, row.getProductCode(), book, actual, diff);
        return row;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveDetails(Long taskId, List<WmsCheckResult> details) {
        WmsCheckTask task = taskMapper.selectById(taskId);
        if (task == null) throw WmsBusinessException.taskNotFound(taskId, "盘点");
        if (task.getStatus() != WmsTaskStatus.PENDING) {
            throw WmsBusinessException.invalidStatus(task.getTaskNo(), task.getStatus(), WmsTaskStatus.PENDING);
        }
        // 先删后插（逻辑删除旧明细）
        LambdaQueryWrapper<WmsCheckResult> delWrapper = new LambdaQueryWrapper<>();
        delWrapper.eq(WmsCheckResult::getTaskId, taskId);
        resultMapper.delete(delWrapper);
        int lineNo = 1;
        for (WmsCheckResult detail : details) {
            detail.setId(null);
            detail.setTaskId(taskId);
            detail.setLineNo(lineNo++);
            if (detail.getCheckStatus() == null) detail.setCheckStatus(0);
            resultMapper.insert(detail);
        }
        // 回写头表盘点项数
        task.setTotalItems(details.size());
        taskMapper.updateById(task);
        log.info("盘点明细保存: taskId={}, items={}", taskId, details.size());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void startCheck(Long taskId, Long userId, String userName) {
        WmsCheckTask task = taskMapper.selectById(taskId);
        if (task == null || task.getStatus() != WmsTaskStatus.PENDING) return;
        task.setStatus(WmsTaskStatus.IN_PROGRESS);
        task.setAssigneeId(userId);
        task.setAssigneeName(userName);
        taskMapper.updateById(task);
        log.info("盘点任务开始: taskId={}, userId={}", taskId, userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void submitResult(Long taskId, Long userId, String userName) {
        WmsCheckTask task = taskMapper.selectById(taskId);
        if (task == null || task.getStatus() != WmsTaskStatus.IN_PROGRESS) return;

        List<WmsCheckResult> results = listByTaskId(taskId);
        int checkedItems = 0;
        int diffItems = 0;
        for (WmsCheckResult r : results) {
            if (r.getActualQuantity() == null) {
                continue;
            }
            checkedItems++;
            BigDecimal book = r.getBookQuantity() != null ? r.getBookQuantity() : BigDecimal.ZERO;
            BigDecimal diff = r.getActualQuantity().subtract(book);
            r.setDiffQuantity(diff);
            r.setDiffType(diff.signum() == 0 ? 0 : diff.signum() > 0 ? 1 : 2);
            if (diff.signum() != 0) {
                diffItems++;
                if (r.getProductId() == null) {
                    throw new WmsBusinessException("盘点明细第" + r.getLineNo() + "行缺少商品，无法调整库存");
                }
                if (task.getWarehouseId() == null) {
                    throw new WmsBusinessException("盘点任务缺少仓库，无法调整库存");
                }
                String traceId = "CHECK-" + taskId;
                if (diff.signum() > 0) {
                    // 盘盈：按差异入库；成本取盘点行上的单位成本（没有就按 null，不按 0 参与加权）
                    inventoryService.increase(r.getProductId(), task.getWarehouseId(),
                            r.getLocationId(), r.getBatchNo(), diff, traceId,
                            "WMS_CHECK", taskId, task.getTaskNo(), userId, userName, r.getUnitCost());
                } else {
                    // 盘亏：按差异出库（走正常扣减，库存不足会拒绝并回滚整单）
                    inventoryService.decrease(r.getProductId(), task.getWarehouseId(),
                            r.getLocationId(), r.getBatchNo(), diff.negate(), traceId,
                            "WMS_CHECK", taskId, task.getTaskNo(), userId, userName);
                }
                r.setCheckStatus(3); // 已调整
                log.info("盘点差异调整库存: taskId={}, product={}, diff={}", taskId, r.getProductCode(), diff);
            } else if (r.getCheckStatus() == null || r.getCheckStatus() < 1) {
                r.setCheckStatus(1); // 已盘点
            }
            resultMapper.updateById(r);
        }

        task.setStatus(WmsTaskStatus.COMPLETED);
        task.setCheckedItems(checkedItems);
        task.setDiffItems(diffItems);
        task.setCheckerId(userId);
        task.setCheckerName(userName);
        taskMapper.updateById(task);
        log.info("盘点任务提交: taskId={}, userId={}, checked={}, diff={}", taskId, userId, checkedItems, diffItems);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void approveCheck(Long taskId, Long userId) {
        WmsCheckTask task = taskMapper.selectById(taskId);
        if (task == null || task.getStatus() != WmsTaskStatus.COMPLETED) return;
        task.setStatus(3); // 已审核 — WmsTaskStatus has no APPROVED, so keep as 3
        task.setApprovedBy(userId);
        task.setApprovedTime(LocalDateTime.now());
        taskMapper.updateById(task);
        log.info("盘点任务审核: taskId={}, userId={}", taskId, userId);
    }
}
