package cn.aiedge.erp.stock.service.impl;

import cn.aiedge.common.event.InventoryChangeEvent;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.service.ProductFeatureValidator;
import cn.aiedge.erp.stock.dto.StockTransferCreateDTO;
import cn.aiedge.erp.stock.dto.StockTransferItemDTO;
import cn.aiedge.erp.stock.dto.StockTransferItemVO;
import cn.aiedge.erp.stock.dto.StockTransferQuery;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.entity.Stock;
import cn.aiedge.erp.stock.entity.StockTransfer;
import cn.aiedge.erp.stock.entity.StockTransferItem;
import cn.aiedge.erp.stock.enums.StockTransferStatus;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import cn.aiedge.erp.stock.mapper.StockMapper;
import cn.aiedge.erp.stock.mapper.StockTransferItemMapper;
import cn.aiedge.erp.stock.mapper.StockTransferMapper;
import cn.aiedge.erp.stock.service.StockTransferService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class StockTransferServiceImpl extends ServiceImpl<StockTransferMapper, StockTransfer> implements StockTransferService {

    @Autowired
    private StockTransferItemMapper stockTransferItemMapper;

    @Autowired
    private ProductMapper productMapper;

    /** 库存行只读访问（取调出仓移动加权单价 + 调出前数量校验）；写一律走事件通道。 */
    @Autowired
    private StockMapper stockMapper;

    /** 库存变动唯一通道：发布 {@link InventoryChangeEvent}，由 wms 侧监听器过账（含 wms 库位账跟随）。 */
    @Autowired
    private ApplicationEventPublisher applicationEventPublisher;

    /** 商品批次/效期特性校验（调出侧完整校验，调入侧只要求批次号非空）。 */
    @Autowired
    private ProductFeatureValidator productFeatureValidator;

    private static boolean hasText(String s) {
        return s != null && !s.trim().isEmpty();
    }

    @Override
    public StockTransfer getByTransferNo(String transferNo) {
        return this.lambdaQuery()
                .eq(StockTransfer::getTransferNo, transferNo)
                .one();
    }

    @Override
    public Page<StockTransfer> pageList(StockTransferQuery q, Set<String> allowedWarehouseIds) {
        LambdaQueryWrapper<StockTransfer> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StockTransfer::getDeleted, 0);
        if (hasText(q.getKeyword())) {
            wrapper.and(w -> w.like(StockTransfer::getTransferNo, q.getKeyword())
                    .or().like(StockTransfer::getSourceBillNo, q.getKeyword())
                    .or().like(StockTransfer::getApplicantName, q.getKeyword()));
        }
        wrapper.like(hasText(q.getTransferNo()), StockTransfer::getTransferNo, q.getTransferNo());
        wrapper.like(hasText(q.getSourceBillNo()), StockTransfer::getSourceBillNo, q.getSourceBillNo());
        wrapper.like(hasText(q.getApplicantName()), StockTransfer::getApplicantName, q.getApplicantName());
        wrapper.like(hasText(q.getDepartmentName()), StockTransfer::getDepartmentName, q.getDepartmentName());
        wrapper.like(hasText(q.getCreateByName()), StockTransfer::getCreateByName, q.getCreateByName());
        wrapper.like(hasText(q.getPosterName()), StockTransfer::getPosterName, q.getPosterName());
        wrapper.like(hasText(q.getFromWarehouseName()), StockTransfer::getFromWarehouseName, q.getFromWarehouseName());
        wrapper.like(hasText(q.getToWarehouseName()), StockTransfer::getToWarehouseName, q.getToWarehouseName());
        wrapper.like(hasText(q.getRemark()), StockTransfer::getRemark, q.getRemark());
        wrapper.eq(q.getStatus() != null, StockTransfer::getStatus, q.getStatus());
        wrapper.eq(q.getTransferType() != null, StockTransfer::getTransferType, q.getTransferType());
        wrapper.eq(q.getFromWarehouseId() != null, StockTransfer::getFromWarehouseId, q.getFromWarehouseId());
        wrapper.eq(q.getToWarehouseId() != null, StockTransfer::getToWarehouseId, q.getToWarehouseId());
        wrapper.ge(q.getStartDate() != null, StockTransfer::getBillDate, q.getStartDate());
        wrapper.le(q.getEndDate() != null, StockTransfer::getBillDate, q.getEndDate());
        // 调拨数据权限：调出仓、调入仓至少一个在授权集合内（在 SQL 层过滤，保证分页 total 正确）
        applyTransferWarehouseScope(wrapper, allowedWarehouseIds);
        wrapper.orderByDesc(StockTransfer::getCreateTime).orderByDesc(StockTransfer::getId);
        return this.page(new Page<>(q.getPageNum(), q.getPageSize()), wrapper);
    }

    /**
     * 套用操作员的调拨仓库数据权限。
     *
     * <p>语义与 {@code UserDataScopeFilter} 保持一致：{@code null} 或空集合视为该维度未配置，不限制。
     * 配置了但集合里没有合法的仓库 id 时按「无可见单据」处理，避免权限配置异常反而放大可见范围。</p>
     */
    private void applyTransferWarehouseScope(LambdaQueryWrapper<StockTransfer> wrapper, Set<String> allowedWarehouseIds) {
        if (allowedWarehouseIds == null || allowedWarehouseIds.isEmpty()) {
            return;
        }
        List<Long> warehouseIds = allowedWarehouseIds.stream()
                .map(this::parseLongOrNull)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (warehouseIds.isEmpty()) {
            wrapper.apply("1 = 0");
            return;
        }
        // 调拨是「仓库 → 仓库」，任一端在授权范围内即可见
        wrapper.and(w -> w.in(StockTransfer::getFromWarehouseId, warehouseIds)
                .or().in(StockTransfer::getToWarehouseId, warehouseIds));
    }

    private Long parseLongOrNull(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public Page<StockTransferItemVO> pageDetail(StockTransferQuery q, Set<String> allowedWarehouseIds) {
        // 1. 先取满足单据级过滤的单据ID集合
        LambdaQueryWrapper<StockTransfer> docWrapper = new LambdaQueryWrapper<>();
        docWrapper.eq(StockTransfer::getDeleted, 0);
        if (hasText(q.getKeyword())) {
            docWrapper.and(w -> w.like(StockTransfer::getTransferNo, q.getKeyword())
                    .or().like(StockTransfer::getSourceBillNo, q.getKeyword())
                    .or().like(StockTransfer::getApplicantName, q.getKeyword()));
        }
        docWrapper.like(hasText(q.getTransferNo()), StockTransfer::getTransferNo, q.getTransferNo());
        docWrapper.like(hasText(q.getSourceBillNo()), StockTransfer::getSourceBillNo, q.getSourceBillNo());
        docWrapper.like(hasText(q.getApplicantName()), StockTransfer::getApplicantName, q.getApplicantName());
        docWrapper.like(hasText(q.getDepartmentName()), StockTransfer::getDepartmentName, q.getDepartmentName());
        docWrapper.like(hasText(q.getCreateByName()), StockTransfer::getCreateByName, q.getCreateByName());
        docWrapper.like(hasText(q.getPosterName()), StockTransfer::getPosterName, q.getPosterName());
        docWrapper.like(hasText(q.getFromWarehouseName()), StockTransfer::getFromWarehouseName, q.getFromWarehouseName());
        docWrapper.like(hasText(q.getToWarehouseName()), StockTransfer::getToWarehouseName, q.getToWarehouseName());
        docWrapper.like(hasText(q.getRemark()), StockTransfer::getRemark, q.getRemark());
        docWrapper.eq(q.getStatus() != null, StockTransfer::getStatus, q.getStatus());
        docWrapper.eq(q.getTransferType() != null, StockTransfer::getTransferType, q.getTransferType());
        docWrapper.eq(q.getFromWarehouseId() != null, StockTransfer::getFromWarehouseId, q.getFromWarehouseId());
        docWrapper.eq(q.getToWarehouseId() != null, StockTransfer::getToWarehouseId, q.getToWarehouseId());
        docWrapper.ge(q.getStartDate() != null, StockTransfer::getBillDate, q.getStartDate());
        docWrapper.le(q.getEndDate() != null, StockTransfer::getBillDate, q.getEndDate());
        // 明细列表按所属单据过滤，先收敛单据 ID 集合，明细分页的 total 随之正确
        applyTransferWarehouseScope(docWrapper, allowedWarehouseIds);
        docWrapper.select(StockTransfer::getId);
        List<StockTransfer> docs = this.list(docWrapper);
        List<Long> docIds = docs.stream().map(StockTransfer::getId).collect(Collectors.toList());
        if (docIds.isEmpty()) {
            return new Page<>(q.getPageNum(), q.getPageSize(), 0);
        }
        // 命中单据过多直接拒绝：下方按 docIds 一次性 IN 再交给数据库分页，分页语义决定无法拆批；
        // PostgreSQL 的 PreparedStatement 参数上限是 65535，超限会抛 PSQLException
        cn.aiedge.common.utils.BatchIds.requireInLimit(docIds.size());

        // 2. 明细过滤
        LambdaQueryWrapper<StockTransferItem> itemWrapper = new LambdaQueryWrapper<StockTransferItem>()
                .in(StockTransferItem::getTransferId, docIds)
                .like(hasText(q.getProductName()), StockTransferItem::getProductName, q.getProductName())
                .like(hasText(q.getItemRemark()), StockTransferItem::getRemark, q.getItemRemark())
                .orderByDesc(StockTransferItem::getCreateTime).orderByDesc(StockTransferItem::getId);
        Page<StockTransferItem> itemPage = stockTransferItemMapper.selectPage(
                new Page<>(q.getPageNum(), q.getPageSize()), itemWrapper);
        // 口味来自商品主数据，不落明细快照
        fillTaste(itemPage.getRecords());

        // 3. 批量补齐单据级字段
        List<Long> pageDocIds = itemPage.getRecords().stream()
                .map(StockTransferItem::getTransferId).distinct().collect(Collectors.toList());
        Map<Long, StockTransfer> docMap = pageDocIds.isEmpty() ? Map.of() :
                this.listByIds(pageDocIds).stream().collect(Collectors.toMap(StockTransfer::getId, Function.identity()));

        List<StockTransferItemVO> voList = new ArrayList<>();
        for (StockTransferItem item : itemPage.getRecords()) {
            StockTransferItemVO vo = new StockTransferItemVO();
            BeanUtils.copyProperties(item, vo);
            StockTransfer doc = docMap.get(item.getTransferId());
            if (doc != null) {
                vo.setBillDate(doc.getBillDate());
                vo.setTransferNo(doc.getTransferNo());
                vo.setStatus(doc.getStatus());
                vo.setTransferType(doc.getTransferType());
                vo.setFromWarehouseId(doc.getFromWarehouseId());
                vo.setFromWarehouseName(doc.getFromWarehouseName());
                vo.setToWarehouseId(doc.getToWarehouseId());
                vo.setToWarehouseName(doc.getToWarehouseName());
                vo.setHandlerName(doc.getHandlerName() != null ? doc.getHandlerName() : doc.getApplicantName());
                vo.setApplicationName(doc.getApplicantName());
                vo.setDepartmentName(doc.getDepartmentName());
                vo.setSourceBillNo(doc.getSourceBillNo());
                vo.setDocRemark(doc.getRemark());
                vo.setSummary(doc.getSummary());
                vo.setAttachment(doc.getAttachment());
                vo.setPosterName(doc.getPosterName());
                vo.setCreateByName(doc.getCreateByName());
                vo.setPosterTime(doc.getPosterTime());
                vo.setCreateTime(doc.getCreateTime());
                vo.setPrintCount(doc.getPrintCount());
            }
            voList.add(vo);
        }
        Page<StockTransferItemVO> voPage = new Page<>(q.getPageNum(), q.getPageSize(), itemPage.getTotal());
        voPage.setRecords(voList);
        return voPage;
    }

    @Override
    public StockTransfer getDetail(Long id) {
        return getDetail(id, null);
    }

    @Override
    public StockTransfer getDetail(Long id, Set<String> allowedWarehouseIds) {
        StockTransfer transfer = this.getById(id);
        if (transfer == null) {
            throw BusinessException.notFound("调拨单不存在");
        }
        // 按 ID 读取同样受调拨仓库数据权限约束，避免绕过列表直接拿到无权限单据
        if (!isTransferInScope(transfer, allowedWarehouseIds)) {
            throw BusinessException.forbidden("无权限访问该调拨单");
        }
        transfer.setExtInfo(null);
        transfer.setItems(getItems(id));
        return transfer;
    }

    @Override
    public Page<StockTransfer> pageList(String keyword, Long fromWarehouseId, Long toWarehouseId, Integer status, int pageNum, int pageSize) {
        StockTransferQuery q = new StockTransferQuery();
        q.setKeyword(keyword);
        q.setFromWarehouseId(fromWarehouseId);
        q.setToWarehouseId(toWarehouseId);
        q.setStatus(status);
        q.setPageNum(pageNum);
        q.setPageSize(pageSize);
        // 旧签名的调用方（暂无外部入口）不带数据权限上下文，按未配置放行
        return pageList(q, null);
    }

    @Override
    public List<StockTransfer> exportList(StockTransferQuery q, Set<String> allowedWarehouseIds) {
        LambdaQueryWrapper<StockTransfer> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StockTransfer::getDeleted, 0);
        wrapper.like(hasText(q.getKeyword()), StockTransfer::getTransferNo, q.getKeyword());
        wrapper.like(hasText(q.getTransferNo()), StockTransfer::getTransferNo, q.getTransferNo());
        wrapper.like(hasText(q.getSourceBillNo()), StockTransfer::getSourceBillNo, q.getSourceBillNo());
        wrapper.like(hasText(q.getApplicantName()), StockTransfer::getApplicantName, q.getApplicantName());
        wrapper.like(hasText(q.getDepartmentName()), StockTransfer::getDepartmentName, q.getDepartmentName());
        wrapper.like(hasText(q.getCreateByName()), StockTransfer::getCreateByName, q.getCreateByName());
        wrapper.like(hasText(q.getPosterName()), StockTransfer::getPosterName, q.getPosterName());
        wrapper.like(hasText(q.getFromWarehouseName()), StockTransfer::getFromWarehouseName, q.getFromWarehouseName());
        wrapper.like(hasText(q.getToWarehouseName()), StockTransfer::getToWarehouseName, q.getToWarehouseName());
        wrapper.like(hasText(q.getRemark()), StockTransfer::getRemark, q.getRemark());
        wrapper.eq(q.getStatus() != null, StockTransfer::getStatus, q.getStatus());
        wrapper.eq(q.getTransferType() != null, StockTransfer::getTransferType, q.getTransferType());
        wrapper.eq(q.getFromWarehouseId() != null, StockTransfer::getFromWarehouseId, q.getFromWarehouseId());
        wrapper.eq(q.getToWarehouseId() != null, StockTransfer::getToWarehouseId, q.getToWarehouseId());
        wrapper.ge(q.getStartDate() != null, StockTransfer::getBillDate, q.getStartDate());
        wrapper.le(q.getEndDate() != null, StockTransfer::getBillDate, q.getEndDate());
        // 导出与列表口径一致，避免「列表看不到、导出却能拿到」
        applyTransferWarehouseScope(wrapper, allowedWarehouseIds);
        wrapper.orderByDesc(StockTransfer::getCreateTime).orderByDesc(StockTransfer::getId);
        return this.baseMapper.selectList(wrapper);
    }

    @Override
    public List<StockTransfer> listByFromWarehouseId(Long warehouseId) {
        return this.lambdaQuery()
                .eq(StockTransfer::getFromWarehouseId, warehouseId)
                .orderByDesc(StockTransfer::getCreateTime).orderByDesc(StockTransfer::getId)
                .list();
    }

    @Override
    public List<StockTransfer> listByToWarehouseId(Long warehouseId) {
        return this.lambdaQuery()
                .eq(StockTransfer::getToWarehouseId, warehouseId)
                .orderByDesc(StockTransfer::getCreateTime).orderByDesc(StockTransfer::getId)
                .list();
    }

    @Override
    public String generateTransferNo() {
        String prefix = "DB";
        String dateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        LambdaQueryWrapper<StockTransfer> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(StockTransfer::getTransferNo, prefix + dateStr)
                .eq(StockTransfer::getDeleted, 0)
                .orderByDesc(StockTransfer::getTransferNo)
                .last("LIMIT 1");
        StockTransfer last = this.getOne(wrapper);
        int seq = 1;
        if (last != null && last.getTransferNo() != null && last.getTransferNo().length() >= prefix.length() + dateStr.length() + 1) {
            String lastNo = last.getTransferNo();
            seq = Integer.parseInt(lastNo.substring(lastNo.length() - 4)) + 1;
        }
        return prefix + dateStr + String.format("%04d", seq);
    }

    private StockTransferItem toItem(StockTransferItemDTO dto, Long tenantId, Long transferId, int lineNo) {
        StockTransferItem item = new StockTransferItem();
        BeanUtils.copyProperties(dto, item);
        item.setTenantId(tenantId);
        item.setTransferId(transferId);
        item.setLineNo(lineNo);
        item.setStatus(0);
        item.setCreateTime(LocalDateTime.now());
        calculateItemAmounts(item);
        return item;
    }

    private void calculateItemAmounts(StockTransferItem item) {
        BigDecimal qty = item.getQuantity() != null ? item.getQuantity() : BigDecimal.ZERO;
        BigDecimal unitCost = item.getUnitCost() != null ? item.getUnitCost() : BigDecimal.ZERO;
        BigDecimal transferPrice = item.getTransferPrice() != null ? item.getTransferPrice() : BigDecimal.ZERO;
        if (item.getCostAmount() == null) {
            item.setCostAmount(qty.multiply(unitCost));
        }
        if (item.getTransferAmount() == null) {
            item.setTransferAmount(qty.multiply(transferPrice));
        }
        BigDecimal costAmount = item.getCostAmount() != null ? item.getCostAmount() : BigDecimal.ZERO;
        BigDecimal transferAmount = item.getTransferAmount() != null ? item.getTransferAmount() : BigDecimal.ZERO;
        if (item.getTransferDiff() == null) {
            item.setTransferDiff(transferAmount.subtract(costAmount));
        }
        if (item.getLineAmount() == null) {
            item.setLineAmount(transferAmount);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransfer createTransfer(StockTransferCreateDTO dto) {
        Long tenantId = StpUtil.getLoginIdAsLong();
        StockTransfer transfer = new StockTransfer();
        BeanUtils.copyProperties(dto, transfer);
        transfer.setTenantId(tenantId);
        transfer.setTransferNo(generateTransferNo());
        transfer.setStatus(StockTransferStatus.DRAFT.getCode());
        transfer.setCreateTime(LocalDateTime.now());
        transfer.setCreateBy(tenantId);
        transfer.setApplicantId(dto.getApplicantId() != null ? dto.getApplicantId() : tenantId);
        if (dto.getApplicantName() == null) transfer.setApplicantName(transfer.getCreateByName());
        this.save(transfer);

        if (dto.getItems() != null && !dto.getItems().isEmpty()) {
            for (int i = 0; i < dto.getItems().size(); i++) {
                StockTransferItem item = toItem(dto.getItems().get(i), tenantId, transfer.getId(), i + 1);
                stockTransferItemMapper.insert(item);
            }
        }

        calculateTotals(transfer.getId());
        return this.getById(transfer.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransfer updateTransfer(Long transferId, StockTransferCreateDTO dto) {
        StockTransfer existing = this.getById(transferId);
        if (existing == null) {
            throw BusinessException.notFound("调拨单不存在");
        }
        if (existing.getStatus() != StockTransferStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的调拨单可以修改");
        }
        Long tenantId = existing.getTenantId() != null ? existing.getTenantId() : StpUtil.getLoginIdAsLong();
        StockTransfer update = new StockTransfer();
        BeanUtils.copyProperties(dto, update);
        update.setId(transferId);
        update.setTenantId(tenantId);
        update.setTransferNo(existing.getTransferNo());
        update.setStatus(existing.getStatus());
        update.setCreateTime(existing.getCreateTime());
        update.setCreateBy(existing.getCreateBy());
        this.updateById(update);

        // 全量替换明细
        stockTransferItemMapper.delete(new LambdaQueryWrapper<StockTransferItem>()
                .eq(StockTransferItem::getTransferId, transferId));
        if (dto.getItems() != null && !dto.getItems().isEmpty()) {
            for (int i = 0; i < dto.getItems().size(); i++) {
                StockTransferItem item = toItem(dto.getItems().get(i), tenantId, transferId, i + 1);
                stockTransferItemMapper.insert(item);
            }
        }

        calculateTotals(transferId);
        return this.getById(transferId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransfer submitForApproval(Long transferId) {
        StockTransfer transfer = this.getById(transferId);
        if (transfer == null) {
            throw BusinessException.notFound("调拨单不存在");
        }
        if (transfer.getStatus() != StockTransferStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的调拨单可以提交审批");
        }

        transfer.setStatus(StockTransferStatus.PENDING_APPROVAL.getCode());
        transfer.setUpdateTime(LocalDateTime.now());
        this.updateById(transfer);
        return transfer;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransfer approve(Long transferId, Long approverId, String note) {
        StockTransfer transfer = this.getById(transferId);
        if (transfer == null) {
            throw BusinessException.notFound("调拨单不存在");
        }
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(transfer.getExtInfo())) {
            throw BusinessException.badRequest("该调拨单来自外链同步，只读；请在源平台操作");
        }
        if (transfer.getStatus() != StockTransferStatus.PENDING_APPROVAL.getCode()) {
            throw BusinessException.badRequest("只有待审批状态的调拨单可以审批");
        }

        transfer.setStatus(StockTransferStatus.APPROVED.getCode());
        transfer.setApprovedBy(approverId);
        transfer.setApprovedTime(LocalDateTime.now());
        transfer.setApprovedNote(note);
        transfer.setUpdateTime(LocalDateTime.now());
        this.updateById(transfer);
        return transfer;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransfer reject(Long transferId, String reason) {
        StockTransfer transfer = this.getById(transferId);
        if (transfer == null) {
            throw BusinessException.notFound("调拨单不存在");
        }
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(transfer.getExtInfo())) {
            throw BusinessException.badRequest("该调拨单来自外链同步，只读；请在源平台操作");
        }
        if (transfer.getStatus() != StockTransferStatus.PENDING_APPROVAL.getCode()) {
            throw BusinessException.badRequest("只有待审批状态的调拨单可以拒绝");
        }

        transfer.setStatus(StockTransferStatus.REJECTED.getCode());
        transfer.setApprovedNote(reason);
        transfer.setUpdateTime(LocalDateTime.now());
        this.updateById(transfer);
        return transfer;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransfer execute(Long transferId) {
        StockTransfer transfer = this.getById(transferId);
        if (transfer == null) {
            throw BusinessException.notFound("调拨单不存在");
        }
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(transfer.getExtInfo())) {
            throw BusinessException.badRequest("该调拨单来自外链同步，只读；请在源平台操作");
        }
        if (transfer.getStatus() != StockTransferStatus.APPROVED.getCode()) {
            throw BusinessException.badRequest("只有已审批状态的调拨单可以执行");
        }

        List<StockTransferItem> items = getItems(transferId);
        Long userId = StpUtil.getLoginIdAsLong();

        // 批量预加载两个仓库的相关库存：原先每条明细 selectOne 两次，
        // N 条明细即 2N 次查询；现在一次批量查询 + 内存索引。
        Map<String, Stock> stockIndex = preloadStocks(
                items, transfer.getFromWarehouseId(), transfer.getToWarehouseId());
        // 单据内一次预取商品档案，避免逐行 N+1；校验在明细循环内、发事件前完成。
        Map<Long, Product> products = productFeatureValidator.prefetch(
                items.stream().map(StockTransferItem::getProductId).toList());

        for (StockTransferItem item : items) {
            Stock fromStock = stockIndex.get(stockKey(transfer.getFromWarehouseId(), item.getProductId()));

            // 调出前的账面数量校验保持不变（错误语义与改造前逐字一致）
            if (fromStock == null || fromStock.getQuantity().compareTo(item.getQuantity()) < 0) {
                throw BusinessException.badRequest("源仓库库存不足: " + item.getProductName());
            }

            // 成本口径（审计 A2）：调拨不改变存货价值 —— 调入仓的入库成本取
            // **调出仓该商品当时的移动加权单价**（erp_stock.unit_price）。必须在事件发布前读，
            // 取不到（无库存行 / 单价为空或 ≤0）传 null，交由 StockService 保持原单价，
            // 绝不按 0 参与移动加权（会把已算对的均价稀释成错数，见 InventoryChangeEvent#unitPrice）。
            BigDecimal inboundCost = movingUnitPrice(fromStock);

            String batchNo = item.getBatchNo() != null ? item.getBatchNo() : item.getBatchCode();
            java.time.LocalDate productionDate = item.getProductionDate() == null
                    ? null : item.getProductionDate().toLocalDate();
            java.time.LocalDate validityDate = item.getValidityDate() == null
                    ? null : item.getValidityDate().toLocalDate();
            Product product = products.get(item.getProductId());
            // 调出侧：完整校验批次号 + 效期；调入侧：批次号已确定，只要求批次号非空
            // （效期由同一批货带过来，允许为空，避免调入侧因日期缺失误拦）。
            productFeatureValidator.validateStockMovement(
                    product, batchNo, productionDate, validityDate, "调拨出库");
            productFeatureValidator.validateBatchNoRequired(product, batchNo, "调拨入库");

            // 调出仓 DECREASE：只减数量、不带成本（出库不重算单价）
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    InventoryChangeEvent.ChangeType.DECREASE, item.getProductId(),
                    transfer.getFromWarehouseId(), null,
                    batchNo, item.getQuantity(),
                    "STOCK_TRANSFER", transfer.getId(), item.getId(),
                    transfer.getTransferNo(), userId, null, null,
                    productionDate, validityDate));
            // 调入仓 INCREASE：带调出仓移动加权单价 —— 新建的调入行不再出现 unit_price 为空
            applicationEventPublisher.publishEvent(new InventoryChangeEvent(
                    InventoryChangeEvent.ChangeType.INCREASE, item.getProductId(),
                    transfer.getToWarehouseId(), null,
                    batchNo, item.getQuantity(),
                    "STOCK_TRANSFER", transfer.getId(), item.getId(),
                    transfer.getTransferNo(), userId, null, inboundCost,
                    productionDate, validityDate));

            // 本地索引同步减账：同一商品在本单里可有多行明细，后续行必须看到前面行已扣掉的量，
            // 才能与改造前"逐行写库后再查"的可见性一致（事件同步，DB 已减，这里只同步内存视图）。
            fromStock.setQuantity(fromStock.getQuantity().subtract(item.getQuantity()));

            item.setStatus(1);
            item.setUpdateTime(LocalDateTime.now());
            stockTransferItemMapper.updateById(item);
        }

        transfer.setStatus(StockTransferStatus.COMPLETED.getCode());
        transfer.setExecuteBy(userId);
        transfer.setExecuteTime(LocalDateTime.now());
        transfer.setUpdateTime(LocalDateTime.now());
        this.updateById(transfer);

        return transfer;
    }

    /** 库存索引键：仓库 + 商品 */
    private static String stockKey(Long warehouseId, Long productId) {
        return warehouseId + ":" + productId;
    }

    /**
     * 批量预加载两个仓库的相关库存行，建立 (仓库:商品) → 库存 的索引。
     *
     * <p>原实现逐条明细 selectOne 两次（源仓、目标仓），N 条明细就是 2N 次查询。</p>
     */
    private Map<String, Stock> preloadStocks(List<StockTransferItem> items,
                                             Long fromWarehouseId, Long toWarehouseId) {
        Map<String, Stock> index = new HashMap<>();
        Set<Long> productIds = items.stream()
                .map(StockTransferItem::getProductId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (productIds.isEmpty()) {
            return index;
        }
        List<Stock> stocks = stockMapper.selectList(new LambdaQueryWrapper<Stock>()
                .in(Stock::getWarehouseId, List.of(fromWarehouseId, toWarehouseId))
                .in(Stock::getProductId, productIds));
        for (Stock s : stocks) {
            index.put(stockKey(s.getWarehouseId(), s.getProductId()), s);
        }
        return index;
    }

    /**
     * 取库存行**当时的移动加权单价**；无库存行 / 单价为空 / ≤0 一律返回 null。
     *
     * <p>返回 null 而不是 0：0 是"明确按 0 成本入账"的有效输入，会被 StockService 拿去
     * 参与移动加权，把已算对的均价拉低 —— "拿不到成本"与"成本就是 0"是两回事
     * （语义见 {@link cn.aiedge.common.event.InventoryChangeEvent#unitPrice}）。</p>
     */
    private static BigDecimal movingUnitPrice(Stock stock) {
        if (stock == null || stock.getUnitPrice() == null || stock.getUnitPrice().signum() <= 0) {
            return null;
        }
        return stock.getUnitPrice();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransfer cancel(Long transferId, String reason) {
        StockTransfer transfer = this.getById(transferId);
        if (transfer == null) {
            throw BusinessException.notFound("调拨单不存在");
        }
        if (cn.aiedge.base.utils.SyncOriginMarker.isFromSync(transfer.getExtInfo())) {
            throw BusinessException.badRequest("该调拨单来自外链同步，只读；请在源平台操作");
        }
        if (transfer.getStatus() == StockTransferStatus.COMPLETED.getCode()) {
            throw BusinessException.badRequest("已完成的调拨单不能取消");
        }

        transfer.setStatus(StockTransferStatus.CANCELLED.getCode());
        transfer.setRemark(reason);
        transfer.setUpdateTime(LocalDateTime.now());
        this.updateById(transfer);
        return transfer;
    }

    @Override
    public List<StockTransferItem> getItems(Long transferId) {
        List<StockTransferItem> items = stockTransferItemMapper.selectList(
                new LambdaQueryWrapper<StockTransferItem>()
                        .eq(StockTransferItem::getTransferId, transferId)
                        .orderByAsc(StockTransferItem::getLineNo)
        );
        fillTaste(items);
        return items;
    }

    @Override
    public List<StockTransferItem> getItems(Long transferId, Set<String> allowedWarehouseIds) {
        if (allowedWarehouseIds != null && !allowedWarehouseIds.isEmpty()) {
            StockTransfer transfer = this.getById(transferId);
            // 单据不存在时保持原行为：返回空明细，不因权限判定改变「不存在」的响应
            if (transfer == null) {
                return new ArrayList<>();
            }
            if (!isTransferInScope(transfer, allowedWarehouseIds)) {
                throw BusinessException.forbidden("无权限访问该调拨单明细");
            }
        }
        return getItems(transferId);
    }

    @Override
    public boolean isTransferInScope(StockTransfer transfer, Set<String> allowedWarehouseIds) {
        // 该维度未配置 ⇒ 不限制（与 UserDataScopeFilter 的语义一致）
        if (allowedWarehouseIds == null || allowedWarehouseIds.isEmpty()) {
            return true;
        }
        if (transfer == null) {
            return false;
        }
        List<Long> warehouseIds = allowedWarehouseIds.stream()
                .map(this::parseLongOrNull)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        // 配置了但没有任何合法仓库 id ⇒ 视为无可见范围（与列表过滤的 1=0 口径一致）
        if (warehouseIds.isEmpty()) {
            return false;
        }
        // 调拨是「仓库 → 仓库」，调出仓、调入仓任一端命中即通过
        return warehouseIds.contains(transfer.getFromWarehouseId())
                || warehouseIds.contains(transfer.getToWarehouseId());
    }

    /** 口味来自 erp_product.taste，联表补齐到瞬态字段，避免明细表重复落快照。 */
    private void fillTaste(List<StockTransferItem> items) {
        if (items == null || items.isEmpty()) return;
        List<Long> ids = items.stream().map(StockTransferItem::getProductId)
                .filter(Objects::nonNull).distinct().collect(Collectors.toList());
        if (ids.isEmpty()) return;
        Map<Long, String> tasteMap = productMapper.selectByIds(ids).stream()
                .filter(p -> p.getId() != null && p.getTaste() != null)
                .collect(Collectors.toMap(Product::getId, Product::getTaste, (a, b) -> a));
        items.forEach(it -> it.setTaste(tasteMap.get(it.getProductId())));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransferItem addItem(Long transferId, StockTransferItem item) {
        StockTransfer transfer = this.getById(transferId);
        if (transfer == null) {
            throw BusinessException.notFound("调拨单不存在");
        }
        if (transfer.getStatus() != StockTransferStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的调拨单可以添加明细");
        }

        Long tenantId = StpUtil.getLoginIdAsLong();
        item.setTenantId(tenantId);
        item.setTransferId(transferId);
        item.setStatus(0);
        item.setCreateTime(LocalDateTime.now());
        stockTransferItemMapper.insert(item);

        calculateTotals(transferId);

        return item;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StockTransferItem updateItem(Long itemId, StockTransferItem item) {
        StockTransferItem existing = stockTransferItemMapper.selectById(itemId);
        if (existing == null) {
            throw BusinessException.notFound("调拨明细不存在");
        }

        StockTransfer transfer = this.getById(existing.getTransferId());
        if (transfer.getStatus() != StockTransferStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的调拨单可以修改明细");
        }

        existing.setProductId(item.getProductId());
        existing.setProductName(item.getProductName());
        existing.setProductCode(item.getProductCode());
        existing.setQuantity(item.getQuantity());
        existing.setUnitPrice(item.getUnitPrice());
        existing.setRemark(item.getRemark());
        existing.setUpdateTime(LocalDateTime.now());
        stockTransferItemMapper.updateById(existing);

        calculateTotals(existing.getTransferId());

        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeItem(Long itemId) {
        StockTransferItem item = stockTransferItemMapper.selectById(itemId);
        if (item == null) {
            throw BusinessException.notFound("调拨明细不存在");
        }

        StockTransfer transfer = this.getById(item.getTransferId());
        if (transfer.getStatus() != StockTransferStatus.DRAFT.getCode()) {
            throw BusinessException.badRequest("只有草稿状态的调拨单可以删除明细");
        }

        stockTransferItemMapper.deleteById(itemId);

        calculateTotals(item.getTransferId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void calculateTotals(Long transferId) {
        List<StockTransferItem> items = getItems(transferId);

        int totalItems = items.size();
        BigDecimal totalQuantity = items.stream()
                .map(i -> nvl(i.getQuantity())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalAmount = items.stream()
                .map(i -> nvl(i.getTransferAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalCostAmount = items.stream()
                .map(i -> nvl(i.getCostAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalTransferDiff = items.stream()
                .map(i -> nvl(i.getTransferDiff())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalWeight = items.stream()
                .map(i -> nvl(i.getWeight())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalVolume = items.stream()
                .map(i -> nvl(i.getVolume())).reduce(BigDecimal.ZERO, BigDecimal::add);

        StockTransfer transfer = this.getById(transferId);
        if (transfer == null) return;
        transfer.setTotalItems(totalItems);
        transfer.setTotalQuantity(totalQuantity);
        transfer.setTotalAmount(totalAmount);
        transfer.setTotalCostAmount(totalCostAmount);
        transfer.setTotalTransferDiff(totalTransferDiff);
        transfer.setTotalWeight(totalWeight);
        transfer.setTotalVolume(totalVolume);
        transfer.setUpdateTime(LocalDateTime.now());
        this.updateById(transfer);
    }

    private static BigDecimal nvl(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }
}
