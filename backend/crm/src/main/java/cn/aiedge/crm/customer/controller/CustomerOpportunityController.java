package cn.aiedge.crm.customer.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.crm.customer.entity.CustomerOpportunity;
import cn.aiedge.crm.customer.service.CustomerOpportunityService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

@RestController
@RequestMapping("/api/crm/opportunity")
@Tag(name = "CRM商机管理", description = "商机管理、阶段推进、赢单输单")
@RequiredArgsConstructor
public class CustomerOpportunityController {
    
    private final CustomerOpportunityService customerOpportunityService;
    /** 删商机前查引用（报价单 / 合同挂在商机上）与级联软删跟进记录 */
    private final cn.aiedge.crm.quotation.mapper.QuotationMapper quotationMapper;
    private final cn.aiedge.crm.contract.mapper.ContractMapper contractMapper;
    private final cn.aiedge.crm.customer.mapper.CustomerFollowUpMapper customerFollowUpMapper;

    @Operation(summary = "分页查询商机列表")
    @SaCheckPermission("crm:opportunity:view")
    @GetMapping("/page")
    public Page<CustomerOpportunity> pageList(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "客户ID") @RequestParam(required = false) Long customerId,
            @Parameter(description = "商机阶段") @RequestParam(required = false) Integer opportunityStage,
            @Parameter(description = "状态") @RequestParam(required = false) Integer status,
            @Parameter(description = "销售人员ID") @RequestParam(required = false) Long salesPersonId,
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") int pageSize) {
        return customerOpportunityService.pageList(keyword, customerId, opportunityStage, status, salesPersonId, pageNum, pageSize);
    }
    
    @Operation(summary = "获取商机详情")
    @SaCheckPermission("crm:opportunity:view")
    @GetMapping("/{id}")
    public CustomerOpportunity getDetail(@PathVariable Long id) {
        // 空值语义与同模块其它控制器统一：不存在报 404，不再返回 200 + 空响应体
        CustomerOpportunity opportunity = customerOpportunityService.getById(id);
        if (opportunity == null) {
            throw BusinessException.notFound("商机不存在");
        }
        return opportunity;
    }
    
    @Operation(summary = "根据编码查询商机")
    @SaCheckPermission("crm:opportunity:view")
    @GetMapping("/code/{opportunityCode}")
    public CustomerOpportunity getByCode(@PathVariable String opportunityCode) {
        return customerOpportunityService.getByOpportunityCode(opportunityCode);
    }
    
    @Operation(summary = "创建商机")
    @SaCheckPermission("crm:opportunity:create")
    @PostMapping
    public CustomerOpportunity create(@RequestBody CustomerOpportunity opportunity) {
        opportunity.setOpportunityCode(customerOpportunityService.generateOpportunityCode());
        customerOpportunityService.save(opportunity);
        return opportunity;
    }
    
    @Operation(summary = "更新商机")
    @SaCheckPermission("crm:opportunity:edit")
    @PutMapping("/{id}")
    public CustomerOpportunity update(@PathVariable Long id, @RequestBody CustomerOpportunity opportunity) {
        CustomerOpportunity exist = customerOpportunityService.getById(id);
        if (exist == null) {
            throw BusinessException.notFound("商机不存在: " + id);
        }
        // ⚠️ 审计 11 模块 P1「绕过锁定的旁路入口」：通用 PUT 原先直通 updateById，
        //    于是「已赢单/已输单」这些终态可以通过它被改状态、改阶段、改成交金额 ——
        //    专用端点（win/lose/updateStage）的状态前置形同虚设。
        //    这里把"结果性字段"从通用编辑里摘掉：终态只允许改备注这类描述性字段。
        Integer status = exist.getStatus();
        if (status != null && (status == 2 || status == 3)) {
            opportunity.setStatus(null);
            opportunity.setStatusDesc(null);
            opportunity.setOpportunityStage(null);
            opportunity.setOpportunityStageDesc(null);
            opportunity.setProbability(null);
            opportunity.setActualAmount(null);
            opportunity.setActualCloseDate(null);
            opportunity.setLoseReason(null);
        }
        // 兜底：非终态(1=进行中)商机也不接受经通用 PUT 直接写成终态（2=赢单 / 3=输单）。
        // 原先的剥离只在"改前已是终态"时生效，于是进行中商机可以绕过 winOpportunity /
        // loseOpportunity 的业务处理（成交额、成交日期、概率清零、阶段落点）把状态一步写死。
        if (opportunity.getStatus() != null && (opportunity.getStatus() == 2 || opportunity.getStatus() == 3)) {
            throw BusinessException.badRequest("商机赢单/输单请使用「赢单」「输单」操作，不能通过通用编辑修改状态");
        }
        opportunity.setId(id);
        customerOpportunityService.updateById(opportunity);
        return customerOpportunityService.getById(id);
    }

    /**
     * 删除商机前置：有报价单/合同引用时拒绝；无引用则级联软删其跟进记录。
     *
     * <p>⚠️ 审计 11 模块 P1「删除不级联在 CRM 全域成立」：原实现直接 `removeById`，
     * 删完之后 `customer_follow_up.opportunity_id` 留下一批指向不存在商机的孤儿跟进，
     * 客户详情页的"跟进历史"会凭空少掉几条却查不出原因。</p>
     */
    private void assertDeletable(Long id) {
        Long quotations = quotationMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.quotation.entity.Quotation>()
                        .eq(cn.aiedge.crm.quotation.entity.Quotation::getOpportunityId, id));
        if (quotations != null && quotations > 0) {
            throw BusinessException.badRequest("该商机下还有 " + quotations + " 张报价单，不能删除");
        }
        Long contracts = contractMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.contract.entity.Contract>()
                        .eq(cn.aiedge.crm.contract.entity.Contract::getOpportunityId, id));
        if (contracts != null && contracts > 0) {
            throw BusinessException.badRequest("该商机下还有 " + contracts + " 份合同，不能删除");
        }
    }

    @Operation(summary = "删除商机")
    @SaCheckPermission("crm:opportunity:delete")
    @DeleteMapping("/{id}")
    public boolean delete(@PathVariable Long id) {
        assertDeletable(id);
        cascadeFollowUps(List.of(id));
        return customerOpportunityService.removeById(id);
    }

    @Operation(summary = "批量删除商机")
    @SaCheckPermission("crm:opportunity:delete")
    @DeleteMapping("/batch")
    public boolean batchDelete(@RequestBody List<Long> ids) {
        if (ids != null && !ids.isEmpty()) {
            ids.forEach(this::assertDeletable);
            cascadeFollowUps(ids);
        }
        return customerOpportunityService.removeBatchByIds(ids);
    }

    /** 级联软删该商机下的跟进记录（跟进是商机的附属记录，不是独立业务凭证） */
    private void cascadeFollowUps(List<Long> opportunityIds) {
        customerFollowUpMapper.delete(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.customer.entity.CustomerFollowUp>()
                        .in(cn.aiedge.crm.customer.entity.CustomerFollowUp::getOpportunityId, opportunityIds));
    }

    @Operation(summary = "导出商机列表")
    @SaCheckPermission("crm:opportunity:export")
    @GetMapping("/export")
    public List<CustomerOpportunity> export(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "客户ID") @RequestParam(required = false) Long customerId,
            @Parameter(description = "商机阶段") @RequestParam(required = false) Integer opportunityStage,
            @Parameter(description = "状态") @RequestParam(required = false) Integer status,
            @Parameter(description = "销售人员ID") @RequestParam(required = false) Long salesPersonId) {
        return customerOpportunityService.exportList(keyword, customerId, opportunityStage, status, salesPersonId);
    }

    @Operation(summary = "推进商机阶段")
    @SaCheckPermission("crm:opportunity:edit")
    @PostMapping("/{id}/advance")
    public CustomerOpportunity advanceStage(@PathVariable Long id) {
        return customerOpportunityService.advanceStage(id);
    }

    @Operation(summary = "跳转到指定阶段（商机看板拖拽改阶段）")
    @SaCheckPermission("crm:opportunity:edit")
    @PutMapping("/{id}/stage")
    public CustomerOpportunity updateStage(
            @PathVariable Long id,
            @Parameter(description = "目标阶段 1-5") @RequestParam Integer stage) {
        return customerOpportunityService.updateStage(id, stage);
    }
    
    @Operation(summary = "商机赢单")
    @SaCheckPermission("crm:opportunity:edit")
    @PostMapping("/{id}/win")
    public CustomerOpportunity winOpportunity(
            @PathVariable Long id,
            @Parameter(description = "实际金额") @RequestParam BigDecimal actualAmount) {
        return customerOpportunityService.winOpportunity(id, actualAmount);
    }
    
    @Operation(summary = "商机输单")
    @SaCheckPermission("crm:opportunity:edit")
    @PostMapping("/{id}/lose")
    public CustomerOpportunity loseOpportunity(
            @PathVariable Long id,
            @Parameter(description = "输单原因") @RequestParam String loseReason) {
        return customerOpportunityService.loseOpportunity(id, loseReason);
    }
    
    @Operation(summary = "查询客户的商机")
    @SaCheckPermission("crm:opportunity:view")
    @GetMapping("/customer/{customerId}")
    public List<CustomerOpportunity> listByCustomer(@PathVariable Long customerId) {
        return customerOpportunityService.listByCustomerId(customerId);
    }
    
    @Operation(summary = "查询销售人员的商机")
    @SaCheckPermission("crm:opportunity:view")
    @GetMapping("/salesPerson/{salesPersonId}")
    public List<CustomerOpportunity> listBySalesPerson(@PathVariable Long salesPersonId) {
        return customerOpportunityService.listBySalesPersonId(salesPersonId);
    }
    
    @Operation(summary = "商机统计")
    @SaCheckPermission("crm:opportunity:view")
    @GetMapping("/statistics")
    public Map<String, Object> getStatistics(
            @Parameter(description = "销售人员ID") @RequestParam(required = false) Long salesPersonId) {
        return customerOpportunityService.getOpportunityStatistics(salesPersonId);
    }
}