package cn.aiedge.crm.customer.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.crm.customer.entity.Customer;
import cn.aiedge.crm.customer.entity.CustomerLead;
import cn.aiedge.crm.customer.service.CustomerLeadService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import cn.dev33.satoken.annotation.SaCheckPermission;

@RestController
@RequestMapping("/api/crm/lead")
@Tag(name = "CRM销售线索", description = "销售线索管理、转化")
@RequiredArgsConstructor
public class CustomerLeadController {
    
    private final CustomerLeadService customerLeadService;
    /** 删线索前查引用：线索下还挂着商机时不得删（商机是独立业务凭证） */
    private final cn.aiedge.crm.customer.mapper.CustomerOpportunityMapper customerOpportunityMapper;
    /** 线索删除时级联软删其跟进记录（跟进是线索的附属记录） */
    private final cn.aiedge.crm.customer.service.CustomerFollowUpService customerFollowUpService;

    /** 已转化（见 CustomerLeadServiceImpl#convertToCustomer 置 leadStatus=3） */
    private static final int LEAD_CONVERTED = 3;

    /**
     * 已转化的线索不允许再改/删。
     *
     * <p>⚠️ 审计 11 模块 P1：转化动作会把线索变成客户（{@code leadStatus=3}「已转化」），
     * 原实现却仍可改、可删 —— 删掉之后就成了「客户还在，但它从哪条线索来的、谁转化的」
     * 全查不到（来源线索消失），归因链断裂。</p>
     */
    private CustomerLead requireUnconverted(Long id) {
        CustomerLead exist = customerLeadService.getById(id);
        if (exist == null) {
            throw BusinessException.notFound("线索不存在: " + id);
        }
        if (exist.getLeadStatus() != null && exist.getLeadStatus() == LEAD_CONVERTED) {
            throw BusinessException.badRequest("线索已转化为客户，不能再修改或删除");
        }
        return exist;
    }

    @Operation(summary = "分页查询线索列表")
    @SaCheckPermission("crm:lead:view")
    @GetMapping("/page")
    public Page<CustomerLead> pageList(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "线索状态") @RequestParam(required = false) Integer leadStatus,
            @Parameter(description = "线索等级") @RequestParam(required = false) Integer leadLevel,
            @Parameter(description = "销售人员ID") @RequestParam(required = false) Long salesPersonId,
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") int pageSize) {
        return customerLeadService.pageList(keyword, leadStatus, leadLevel, salesPersonId, pageNum, pageSize);
    }
    
    @Operation(summary = "获取线索详情")
    @SaCheckPermission("crm:lead:view")
    @GetMapping("/{id}")
    public CustomerLead getDetail(@PathVariable Long id) {
        // 空值语义与同模块其它控制器统一：不存在报 404，不再返回 200 + 空响应体
        CustomerLead lead = customerLeadService.getById(id);
        if (lead == null) {
            throw BusinessException.notFound("线索不存在");
        }
        return lead;
    }
    
    @Operation(summary = "根据编码查询线索")
    @SaCheckPermission("crm:lead:view")
    @GetMapping("/code/{leadCode}")
    public CustomerLead getByCode(@PathVariable String leadCode) {
        return customerLeadService.getByLeadCode(leadCode);
    }
    
    @Operation(summary = "创建线索")
    @SaCheckPermission("crm:lead:create")
    @PostMapping
    public CustomerLead create(@RequestBody CustomerLead lead) {
        lead.setLeadCode(customerLeadService.generateLeadCode());
        customerLeadService.save(lead);
        return lead;
    }
    
    @Operation(summary = "更新线索")
    @SaCheckPermission("crm:lead:edit")
    @PutMapping("/{id}")
    public CustomerLead update(@PathVariable Long id, @RequestBody CustomerLead lead) {
        requireUnconverted(id);
        lead.setId(id);
        customerLeadService.updateById(lead);
        return customerLeadService.getById(id);
    }

    /** 线索下还挂着商机时不得删除：商机是独立业务凭证，不能随线索一起消失 */
    private void assertNoOpportunity(Long leadId) {
        Long count = customerOpportunityMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.customer.entity.CustomerOpportunity>()
                        .eq(cn.aiedge.crm.customer.entity.CustomerOpportunity::getLeadId, leadId));
        if (count != null && count > 0) {
            throw BusinessException.badRequest("该线索下还有 " + count + " 条商机，不能删除");
        }
    }

    /** 级联软删线索下的跟进记录（与客户删除的 cascadeFollowUps 同口径） */
    private void cascadeFollowUps(List<Long> leadIds) {
        customerFollowUpService.remove(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.customer.entity.CustomerFollowUp>()
                        .in(cn.aiedge.crm.customer.entity.CustomerFollowUp::getLeadId, leadIds));
    }

    @Operation(summary = "删除线索")
    @SaCheckPermission("crm:lead:delete")
    @DeleteMapping("/{id}")
    public boolean delete(@PathVariable Long id) {
        requireUnconverted(id);
        assertNoOpportunity(id);
        cascadeFollowUps(List.of(id));
        return customerLeadService.removeById(id);
    }

    @Operation(summary = "批量删除线索")
    @SaCheckPermission("crm:lead:delete")
    @DeleteMapping("/batch")
    public boolean batchDelete(@RequestBody List<Long> ids) {
        if (ids != null) {
            // 批量入口不能比单条入口宽：混进一条已转化线索就整批拒绝
            ids.forEach(this::requireUnconverted);
            ids.forEach(this::assertNoOpportunity);
            cascadeFollowUps(ids);
        }
        return customerLeadService.removeBatchByIds(ids);
    }

    @Operation(summary = "导出线索列表")
    @SaCheckPermission("crm:lead:export")
    @GetMapping("/export")
    public List<CustomerLead> export(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "线索状态") @RequestParam(required = false) Integer leadStatus,
            @Parameter(description = "线索等级") @RequestParam(required = false) Integer leadLevel,
            @Parameter(description = "销售人员ID") @RequestParam(required = false) Long salesPersonId) {
        return customerLeadService.exportList(keyword, leadStatus, leadLevel, salesPersonId);
    }
    
    @Operation(summary = "转化线索为客户")
    @SaCheckPermission("crm:lead:convert")
    @PostMapping("/{id}/convert")
    public Customer convertToCustomer(@PathVariable Long id) {
        return customerLeadService.convertToCustomer(id);
    }

    @Operation(summary = "批量转化线索为客户（单条失败不中断整批）")
    @SaCheckPermission("crm:lead:batchconvert")
    @PostMapping("/batch-convert")
    public Map<String, Object> batchConvert(@RequestBody List<Long> ids) {
        return customerLeadService.batchConvertToCustomer(ids);
    }
    
    @Operation(summary = "查询销售人员的线索")
    @SaCheckPermission("crm:lead:view")
    @GetMapping("/salesPerson/{salesPersonId}")
    public List<CustomerLead> listBySalesPerson(@PathVariable Long salesPersonId) {
        return customerLeadService.listBySalesPersonId(salesPersonId);
    }
}