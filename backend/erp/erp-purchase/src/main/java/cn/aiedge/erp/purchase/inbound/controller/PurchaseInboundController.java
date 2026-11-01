package cn.aiedge.erp.purchase.inbound.controller;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.purchase.inbound.dto.PurchaseInboundCreateDTO;
import cn.aiedge.erp.purchase.inbound.dto.PurchaseInboundItemDTO;
import cn.aiedge.erp.purchase.inbound.dto.PurchaseInboundQuery;
import cn.aiedge.erp.purchase.inbound.dto.PurchaseInboundVO;
import cn.aiedge.erp.purchase.inbound.entity.PurchaseInbound;
import cn.aiedge.erp.purchase.inbound.entity.PurchaseInboundItem;
import cn.aiedge.erp.purchase.inbound.enums.InboundStatus;
import cn.aiedge.erp.purchase.inbound.mapper.PurchaseInboundMapper;
import cn.aiedge.erp.purchase.inbound.service.PurchaseInboundService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Slf4j
@RestController
@RequestMapping("/api/erp/purchase/inbound")
@RequiredArgsConstructor
@Tag(name = "采购入库管理", description = "采购入库单创建、审批、收货、质检、入库等操作")
public class PurchaseInboundController {

    private final PurchaseInboundService purchaseInboundService;
    private final PurchaseInboundMapper purchaseInboundMapper;
    /** 单据归属权限判定（查看他人草稿/非草稿）。 */
    private final DocOwnershipGuard docOwnershipGuard;

    @SaCheckPermission("purchase:inbound:list")
    @GetMapping("/page")
    @Operation(summary = "分页查询入库单")
    public Page<PurchaseInboundVO> page(@Parameter(description = "查询条件") @ModelAttribute PurchaseInboundQuery query) {
        Page<PurchaseInbound> page = purchaseInboundService.pageList(query);
        Page<PurchaseInboundVO> voPage = new Page<>(query.getPageNum(), query.getPageSize(), page.getTotal());
        voPage.setRecords(page.getRecords().stream().map(this::convertToVO).collect(Collectors.toList()));
        return voPage;
    }

    @SaCheckPermission("purchase:inbound:list")
    @GetMapping("/next-no")
    @Operation(summary = "生成下一入库单号")
    public String nextNo() {
        return purchaseInboundService.generateInboundNo();
    }

    /**
     * 状态机全表：每个状态允许哪些操作。
     *
     * <p><b>为什么要有这个端点</b>（对标销售出库单的样板 / ql361 的 {@code getstatusforbilloperation}）：
     * 按钮可用性此前散落在前端 `v-if`、前端 `lockWhen`、后端 Service 三处，各自演化 ⇒
     * 出过"按钮还在、点了报错"与"按钮没了、接口还能调"两种偏差。
     * 列表页**一次拉取本表**，再按行状态本地判断，按钮显隐从此只有一个来源。</p>
     *
     * <p>为什么不做成"逐行返回能力"：列表一页 20~100 行，逐行请求会变成 N+1。
     * 单张单据的能力见 {@code GET /{id}/capabilities}（详情/表单页用）。</p>
     */
    @SaCheckPermission("purchase:inbound:list")
    @GetMapping("/status-machine")
    @Operation(summary = "入库单状态机（状态 × 允许操作），前端按钮显隐的唯一来源")
    public Map<String, Object> statusMachine() {
        return cn.aiedge.erp.purchase.inbound.capabilities.InboundCapability.statusMachine();
    }

    /** 单张入库单当前可执行的操作（详情/表单页用；列表页请用 /status-machine 避免 N+1） */
    @SaCheckPermission("purchase:inbound:detail")
    @GetMapping("/{id}/capabilities")
    @Operation(summary = "当前单据可执行的操作（can 集合）")
    public Map<String, Object> capabilities(@PathVariable Long id) {
        PurchaseInbound inbound = purchaseInboundService.getById(id);
        if (inbound == null) {
            throw BusinessException.notFound("入库单不存在");
        }
        assertCanView(inbound);
        return cn.aiedge.erp.purchase.inbound.capabilities.InboundCapability.of(inbound.getStatus());
    }

    @SaCheckPermission("purchase:inbound:detail")
    @GetMapping("/{id}")
    @Operation(summary = "获取入库单详情")
    public PurchaseInboundVO getById(@PathVariable Long id) {
        PurchaseInbound inbound = purchaseInboundService.getById(id);
        if (inbound == null) {
            throw new RuntimeException("入库单不存在");
        }
        assertCanView(inbound);
        PurchaseInboundVO vo = convertToVO(inbound);
        vo.setItems(purchaseInboundService.getItems(id));
        return vo;
    }

    /** 详情查看的单据归属校验：他人草稿需 doc:draft:view-others，他人非草稿需 doc:view-others。 */
    private void assertCanView(PurchaseInbound inbound) {
        boolean draft = InboundStatus.DRAFT.getCode().equals(inbound.getStatus());
        if (!docOwnershipGuard.canViewDoc(inbound.getCreateBy(), draft)) {
            throw BusinessException.forbidden("无权查看他人的单据");
        }
    }

    @SaCheckPermission("purchase:inbound:list")
    @GetMapping("/{id}/items")
    @Operation(summary = "获取入库明细")
    public List<PurchaseInboundItem> getItems(@PathVariable Long id) {
        // 明细与主详情同口径
        PurchaseInbound inbound = purchaseInboundService.getById(id);
        if (inbound == null) {
            throw BusinessException.notFound("入库单不存在");
        }
        assertCanView(inbound);
        return purchaseInboundService.getItems(id);
    }

    @SaCheckPermission("purchase:inbound:detail")
    @GetMapping("/supplier/{supplierId}")
    @Operation(summary = "获取供应商的入库单列表")
    public List<PurchaseInboundVO> listBySupplierId(@PathVariable Long supplierId) {
        return purchaseInboundService.listBySupplierId(supplierId).stream()
                .map(this::convertToVO).collect(Collectors.toList());
    }

    @SaCheckPermission("purchase:inbound:detail")
    @GetMapping("/order/{orderId}")
    @Operation(summary = "获取订单的入库单列表")
    public List<PurchaseInboundVO> listByOrderId(@PathVariable Long orderId) {
        return purchaseInboundService.listByOrderId(orderId).stream()
                .map(this::convertToVO).collect(Collectors.toList());
    }

    @SaCheckPermission("purchase:inbound:create")
    @PostMapping
    @Operation(summary = "创建入库单")
    public PurchaseInboundVO create(@RequestBody PurchaseInboundCreateDTO dto) {
        PurchaseInbound inbound = new PurchaseInbound();
        BeanUtils.copyProperties(dto, inbound);
        // 租户取会话，不能写死：写死 1 会让租户 2 新建的单据落成租户 1（自己查不到、还污染别人）
        inbound.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());
        inbound.setCreateBy(StpUtil.getLoginIdAsLong());
        List<PurchaseInboundItem> items = null;
        if (dto.getItems() != null) {
            items = dto.getItems().stream().map(itemDTO -> {
                PurchaseInboundItem item = new PurchaseInboundItem();
                BeanUtils.copyProperties(itemDTO, item);
                return item;
            }).collect(Collectors.toList());
        }
        PurchaseInbound created = purchaseInboundService.createInbound(inbound, items);
        return convertToVO(created);
    }

    @SaCheckPermission("purchase:inbound:create")
    @PostMapping("/from-order/{orderId}")
    @Operation(summary = "从采购订单创建入库单")
    public PurchaseInboundVO createFromOrder(@PathVariable Long orderId) {
        PurchaseInbound inbound = purchaseInboundService.createFromOrder(orderId);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:update")
    @PutMapping("/{id}")
    @Operation(summary = "更新入库单")
    public PurchaseInboundVO update(@PathVariable Long id, @RequestBody PurchaseInboundCreateDTO dto) {
        PurchaseInbound inbound = new PurchaseInbound();
        BeanUtils.copyProperties(dto, inbound);
        List<PurchaseInboundItem> items = null;
        if (dto.getItems() != null) {
            items = dto.getItems().stream().map(itemDTO -> {
                PurchaseInboundItem item = new PurchaseInboundItem();
                BeanUtils.copyProperties(itemDTO, item);
                return item;
            }).collect(Collectors.toList());
        }
        PurchaseInbound updated = purchaseInboundService.updateInbound(id, inbound, items);
        return convertToVO(updated);
    }

    @SaCheckPermission("purchase:inbound:submit")
    @PostMapping("/{id}/submit")
    @Operation(summary = "提交审批")
    public PurchaseInboundVO submitForApproval(@PathVariable Long id) {
        PurchaseInbound inbound = purchaseInboundService.submitForApproval(id);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:approve")
    @PostMapping("/{id}/approve")
    @Operation(summary = "审批通过")
    public PurchaseInboundVO approve(@PathVariable Long id, @RequestParam(required = false) String note) {
        Long approverId = StpUtil.getLoginIdAsLong();
        PurchaseInbound inbound = purchaseInboundService.approve(id, approverId, note);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:approve")
    @PostMapping("/{id}/reject")
    @Operation(summary = "审批拒绝")
    public PurchaseInboundVO reject(@PathVariable Long id, @RequestParam String reason) {
        PurchaseInbound inbound = purchaseInboundService.reject(id, reason);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:update")
    @PostMapping("/{id}/receive")
    @Operation(summary = "收货")
    public PurchaseInboundVO receive(@PathVariable Long id) {
        Long receiverId = StpUtil.getLoginIdAsLong();
        PurchaseInbound inbound = purchaseInboundService.receive(id, receiverId);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:update")
    @PostMapping("/{id}/items/{itemId}/receive")
    @Operation(summary = "收货明细处理")
    public PurchaseInboundItem receiveItem(
            @PathVariable Long itemId,
            @RequestParam BigDecimal inboundQuantity,
            @RequestParam(required = false) String qualityNote) {
        return purchaseInboundService.receiveItem(itemId, inboundQuantity, qualityNote);
    }

    @SaCheckPermission("purchase:inbound:update")
    @PostMapping("/{id}/quality-check")
    @Operation(summary = "质检")
    public PurchaseInboundVO qualityCheck(@PathVariable Long id, @RequestParam String result) {
        Long checkerId = StpUtil.getLoginIdAsLong();
        PurchaseInbound inbound = purchaseInboundService.qualityCheck(id, checkerId, result);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:confirm")
    @PostMapping("/{id}/warehouse-confirm")
    @Operation(summary = "确认入库")
    public PurchaseInboundVO confirmWarehouse(
            @PathVariable Long id,
            @RequestBody(required = false) List<PurchaseInboundItem> serialPayload) {
        Long confirmerId = StpUtil.getLoginIdAsLong();
        // 明细表没有 serial_no 列：序列号列表由确认入库请求再次携带（只需 id/lineNo + serialNos）。
        // 未携带时序列号商品会在 SerialCaptureService 中被「序列号必填」拦截（整单回滚）。
        PurchaseInbound inbound = purchaseInboundService.confirmWarehouse(id, confirmerId, serialPayload);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:complete")
    @PostMapping("/{id}/complete")
    @Operation(summary = "完成入库")
    public PurchaseInboundVO complete(@PathVariable Long id) {
        PurchaseInbound inbound = purchaseInboundService.complete(id);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:cancel")
    @PostMapping("/{id}/cancel")
    @Operation(summary = "取消入库")
    public PurchaseInboundVO cancel(@PathVariable Long id, @RequestParam String reason) {
        PurchaseInbound inbound = purchaseInboundService.cancel(id, reason);
        return convertToVO(inbound);
    }

    @SaCheckPermission("purchase:inbound:delete")
    @DeleteMapping("/batch")
    @Operation(summary = "批量删除入库单（逐个校验状态，仅草稿可删）")
    public boolean batchDelete(@RequestBody List<Long> ids) {
        // 原先直接 removeBatchByIds：绕过状态校验，已入库/已完成单据也能被删且明细不级联
        return purchaseInboundService.deleteInbounds(ids);
    }

    @SaCheckPermission("purchase:inbound:export")
    @GetMapping("/export")
    @Operation(summary = "导出入库单列表")
    public List<PurchaseInbound> export(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "供应商ID") @RequestParam(required = false) Long supplierId,
            @Parameter(description = "订单ID") @RequestParam(required = false) Long orderId,
            @Parameter(description = "仓库ID") @RequestParam(required = false) Long warehouseId,
            @Parameter(description = "状态") @RequestParam(required = false) Integer status) {
        return purchaseInboundService.exportList(keyword, supplierId, orderId, warehouseId, status);
    }

    @SaCheckPermission("purchase:inbound:import")
    @PostMapping("/import")
    @Operation(summary = "批量导入入库单")
    public ApiResponse<Map<String, Object>> importOrders(@RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        return ApiResponse.ok(purchaseInboundService.importOrders(file));
    }

    @SaCheckPermission("purchase:inbound:print")
    @PostMapping("/batch-print")
    @Operation(summary = "批量打印入库单")
    public ApiResponse<Void> batchPrint(@RequestBody Map<String, Object> params) {
        @SuppressWarnings("unchecked")
        List<Number> rawIds = (List<Number>) params.get("ids");
        List<Long> ids = rawIds != null ? rawIds.stream().map(Number::longValue).toList() : List.of();
        String template = params.get("template") != null ? params.get("template").toString() : "default";
        purchaseInboundService.batchPrint(ids, template);
        return ApiResponse.ok("打印完成", null);
    }

    @SaCheckPermission("purchase:inbound:update")
    @PostMapping("/{id}/items")
    @Operation(summary = "添加入库明细")
    public PurchaseInboundItem addItem(@PathVariable Long id, @RequestBody PurchaseInboundItemDTO dto) {
        PurchaseInboundItem item = new PurchaseInboundItem();
        BeanUtils.copyProperties(dto, item);
        return purchaseInboundService.addItem(id, item);
    }

    @SaCheckPermission("purchase:inbound:update")
    @PutMapping("/{id}/items/{itemId}")
    @Operation(summary = "更新入库明细")
    public PurchaseInboundItem updateItem(@PathVariable Long itemId, @RequestBody PurchaseInboundItemDTO dto) {
        PurchaseInboundItem item = new PurchaseInboundItem();
        BeanUtils.copyProperties(dto, item);
        return purchaseInboundService.updateItem(itemId, item);
    }

    @SaCheckPermission("purchase:inbound:delete")
    @DeleteMapping("/{id}/items/{itemId}")
    @Operation(summary = "删除入库明细")
    public void removeItem(@PathVariable Long itemId) {
        purchaseInboundService.removeItem(itemId);
    }

    @SaCheckPermission("purchase:inbound:view")
    @GetMapping("/statistics")
    @Operation(summary = "入库统计")
    public ApiResponse<Map<String, Object>> statistics() {
        Map<String, Object> stats = new HashMap<>();
        for (InboundStatus status : InboundStatus.values()) {
            stats.put(status.getDesc(), purchaseInboundService.lambdaQuery()
                    .eq(PurchaseInbound::getStatus, status.getCode())
                    .eq(PurchaseInbound::getDeleted, 0)
                    .count());
        }
        stats.put("totalInboundAmount", purchaseInboundMapper.sumInboundAmount(1L));
        return ApiResponse.ok(stats);
    }

    private PurchaseInboundVO convertToVO(PurchaseInbound inbound) {
        PurchaseInboundVO vo = new PurchaseInboundVO();
        BeanUtils.copyProperties(inbound, vo);
        for (InboundStatus status : InboundStatus.values()) {
            if (status.getCode().equals(inbound.getStatus())) {
                vo.setStatusDesc(status.getDesc());
                break;
            }
        }
        return vo;
    }
}