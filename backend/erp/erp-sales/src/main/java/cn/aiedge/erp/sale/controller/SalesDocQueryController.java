package cn.aiedge.erp.sale.controller;

import cn.aiedge.base.security.DocOwnershipGuard;
import cn.aiedge.erp.sale.dto.UnifiedSalesDocQueryDTO;
import cn.aiedge.erp.sale.dto.UnifiedSalesDocumentDTO;
import cn.aiedge.erp.sale.entity.SaleOrder;
import cn.aiedge.erp.sale.outbound.entity.SaleOutbound;
import cn.aiedge.erp.sale.outbound.enums.OutboundStatus;
import cn.aiedge.erp.sale.returnDoc.entity.SaleReturnDoc;
import cn.aiedge.erp.sale.saleexchange.entity.SaleExchange;
import cn.aiedge.erp.sale.service.ISaleOrderService;
import cn.aiedge.erp.sale.outbound.service.SaleOutboundService;
import cn.aiedge.erp.sale.service.ISaleReturnDocService;
import cn.aiedge.erp.sale.service.ISaleExchangeService;
import cn.aiedge.erp.sale.service.UnifiedSalesDocQueryService;
import cn.dev33.satoken.annotation.SaCheckLogin;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 销售单据查询控制器
 * 提供统一的销售单据查询接口
 */
@RestController
@RequestMapping("/api/sales/doc-query")
@SaCheckLogin
public class SalesDocQueryController {

    @Autowired
    private UnifiedSalesDocQueryService unifiedSalesDocQueryService;

    @Autowired
    private ISaleOrderService saleOrderService;

    @Autowired
    private SaleOutboundService saleOutboundService;

    @Autowired
    private ISaleReturnDocService saleReturnDocService;

    @Autowired
    private ISaleExchangeService saleExchangeService;

    /** 单据归属权限：统一改备注也是「修改草稿」，需与他人草稿编辑同口径。 */
    @Autowired
    private DocOwnershipGuard docOwnershipGuard;

    /**
     * 统一销售单据分页查询接口
     * @param queryDTO 查询参数
     * @return 分页结果
     */
    @SaCheckPermission("sale:doc-query:list")
    @GetMapping("/page")
    public Page<UnifiedSalesDocumentDTO> unifiedPage(UnifiedSalesDocQueryDTO queryDTO) {
        // 设置默认分页参数
        if (queryDTO.getCurrent() == null || queryDTO.getCurrent() <= 0) {
            queryDTO.setCurrent(1L);
        }
        if (queryDTO.getSize() == null || queryDTO.getSize() <= 0) {
            queryDTO.setSize(10L);
        }

        return unifiedSalesDocQueryService.unifiedPage(queryDTO);
    }

    /** 整单备注最大长度（erp_sale_order / erp_sale_outbound / erp_sale_exchange.remark 为 varchar(500)） */
    private static final int REMARK_MAX_LENGTH = 500;

    /**
     * 更新单据整单备注
     *
     * <p>只更新 remark 列（不整行覆盖），避免把并发的其它字段修改回滚。</p>
     *
     * @param docType 单据类型 (SALE_ORDER/OUTBOUND/RETURN/EXCHANGE)
     * @param id 单据ID
     * @param body 请求体 { remark: "备注内容" }
     */
    @SaCheckPermission("sale:doc-query:update")
    @PutMapping("/{docType}/{id}/remark")
    public Map<String, Object> updateRemark(
            @PathVariable String docType,
            @PathVariable Long id,
            @RequestBody Map<String, String> body) {
        String remark = body.get("remark");
        if (remark == null) {
            remark = "";
        }
        if (remark.length() > REMARK_MAX_LENGTH) {
            return Map.of("success", false,
                    "message", "整单备注超长，最多 " + REMARK_MAX_LENGTH + " 个字符");
        }

        boolean updated;
        switch (docType) {
            case "SALE_ORDER": {
                SaleOrder order = saleOrderService.getById(id);
                if (order == null) {
                    return Map.of("success", false, "message", "单据不存在或已删除");
                }
                // 整单备注原先零状态校验 = 给已过账/已完成单据开了一个绕过表单 lockWhen 的写入口。
                // 口径：备注放行「草稿(0)/待审批(1)」，比整单修改（仅草稿，SaleOrderServiceImpl.updateOrder）宽一档 ——
                // 备注不参与审批判断，单据在途时补一句说明是正常业务；status >= 2 一律禁止。
                if (order.getStatus() != null && order.getStatus() > 1) {
                    return Map.of("success", false, "message", "只有草稿或待审批状态的销售订单可以修改备注");
                }
                // 单据归属：他人草稿/单据默认不可改
                if (!docOwnershipGuard.canEditDraft(order.getCreateBy())) {
                    return Map.of("success", false, "message", "无权修改他人的单据");
                }
                updated = saleOrderService.update(new UpdateWrapper<SaleOrder>()
                        .eq("id", id).set("remark", remark));
                break;
            }
            case "OUTBOUND": {
                SaleOutbound outbound = saleOutboundService.getById(id);
                if (outbound == null) {
                    return Map.of("success", false, "message", "单据不存在或已删除");
                }
                // 口径与 SaleOutboundServiceImpl.updateOutbound 一致：只有草稿可改。
                if (!OutboundStatus.DRAFT.getCode().equals(outbound.getStatus())) {
                    return Map.of("success", false, "message", "只有草稿状态的出库单可以修改备注");
                }
                if (!docOwnershipGuard.canEditDraft(outbound.getCreateBy())) {
                    return Map.of("success", false, "message", "无权修改他人的草稿");
                }
                updated = saleOutboundService.update(new UpdateWrapper<SaleOutbound>()
                        .eq("id", id).set("remark", remark));
                break;
            }
            case "RETURN": {
                SaleReturnDoc returnDoc = saleReturnDocService.getById(id);
                if (returnDoc == null) {
                    return Map.of("success", false, "message", "单据不存在或已删除");
                }
                // 口径与 SaleReturnDocServiceImpl.updateReturnDoc 一致：只有草稿可改。
                if (!Integer.valueOf(0).equals(returnDoc.getStatus())) {
                    return Map.of("success", false, "message", "只有草稿状态的退货单可以修改备注");
                }
                if (!docOwnershipGuard.canEditDraft(returnDoc.getCreateBy())) {
                    return Map.of("success", false, "message", "无权修改他人的草稿");
                }
                updated = saleReturnDocService.update(new UpdateWrapper<SaleReturnDoc>()
                        .eq("id", id).set("remark", remark));
                break;
            }
            case "EXCHANGE": {
                SaleExchange exchange = saleExchangeService.getById(id);
                if (exchange == null) {
                    return Map.of("success", false, "message", "单据不存在或已删除");
                }
                // 口径与 SaleExchangeServiceImpl.updateExchange 一致：只有草稿可改。
                if (!Integer.valueOf(0).equals(exchange.getStatus())) {
                    return Map.of("success", false, "message", "只有草稿状态的换货单可以修改备注");
                }
                if (!docOwnershipGuard.canEditDraft(exchange.getCreateBy())) {
                    return Map.of("success", false, "message", "无权修改他人的草稿");
                }
                updated = saleExchangeService.update(new UpdateWrapper<SaleExchange>()
                        .eq("id", id).set("remark", remark));
                break;
            }
            default:
                throw new IllegalArgumentException("不支持的单据类型: " + docType);
        }

        return Map.of("success", updated, "message", updated ? "更新成功" : "更新失败");
    }
}