package cn.aiedge.crm.customer.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.crm.customer.entity.Customer;
import cn.aiedge.crm.customer.entity.CustomerFollowUp;
import cn.aiedge.crm.customer.service.CustomerFollowUpService;
import cn.aiedge.crm.customer.service.CustomerService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

@RestController
// 与同模块其余 9 个控制器一致（都在 /api/crm/* 下）。此前是 CRM 里唯一不守约定的前缀，
// 会误导「URL 前缀 → 模块」类工具推出 customer:* 而非 crm:customer:*
@RequestMapping("/api/crm/customer")
@Tag(name = "CRM客户管理", description = "客户信息管理、查询、维护")
@RequiredArgsConstructor
public class CustomerController {

    private final CustomerService customerService;
    private final CustomerFollowUpService customerFollowUpService;
    /** 删客户前查引用（商机 / 报价单 / 合同都挂在客户上） */
    private final cn.aiedge.crm.customer.mapper.CustomerOpportunityMapper customerOpportunityMapper;
    private final cn.aiedge.crm.quotation.mapper.QuotationMapper quotationMapper;
    private final cn.aiedge.crm.contract.mapper.ContractMapper contractMapper;
    /** 删客户前查引用：客户还在公海池中时不得删（池行会变成指向不存在客户的孤儿） */
    private final cn.aiedge.crm.customer.mapper.CustomerPoolMapper customerPoolMapper;

    @Operation(summary = "分页查询客户列表")
    @SaCheckPermission("crm:customer:list")
    @GetMapping("/page")
    public Page<Customer> pageList(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "客户类型") @RequestParam(required = false) Integer customerType,
            @Parameter(description = "客户等级") @RequestParam(required = false) Integer customerLevel,
            @Parameter(description = "状态") @RequestParam(required = false) Integer status,
            @Parameter(description = "销售人员ID") @RequestParam(required = false) Long salesPersonId,
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") int pageSize) {
        return customerService.pageList(keyword, customerType, customerLevel, status, salesPersonId, pageNum, pageSize);
    }

    /**
     * 公海客户分页：CRM 客户池里「未分配」的客户，所有销售/业务/客服可见。
     * 支持按区域（省/市/区）与客户来源（渠道）过滤；已分配客户不在公海。
     */
    @Operation(summary = "公海客户分页（未分配）")
    @SaCheckPermission("crm:customer:list")
    @GetMapping("/pool/page")
    public Page<Customer> poolPage(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "省") @RequestParam(required = false) String province,
            @Parameter(description = "市") @RequestParam(required = false) String city,
            @Parameter(description = "区县") @RequestParam(required = false) String district,
            @Parameter(description = "客户来源/渠道") @RequestParam(required = false) Integer channel,
            @Parameter(description = "页码") @RequestParam(defaultValue = "1") int pageNum,
            @Parameter(description = "每页数量") @RequestParam(defaultValue = "20") int pageSize) {
        var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Customer>()
                .eq(Customer::getDeleted, 0)
                .isNull(Customer::getSalesPersonId)
                .like(org.springframework.util.StringUtils.hasText(keyword), Customer::getCustomerName, keyword)
                .eq(org.springframework.util.StringUtils.hasText(province), Customer::getProvince, province)
                .eq(org.springframework.util.StringUtils.hasText(city), Customer::getCity, city)
                .eq(org.springframework.util.StringUtils.hasText(district), Customer::getDistrict, district)
                .eq(channel != null, Customer::getCustomerSource, channel)
                .orderByDesc(Customer::getCreatedAt);
        return customerService.page(new Page<>(pageNum, pageSize), wrapper);
    }

    /**
     * 领取公海客户：并发安全（只有当前仍未被领取时更新成功）。
     * 领取后客户从公海消失，进入「我的客户」。
     */
    @Operation(summary = "领取公海客户")
    @SaCheckPermission("crm:customer:update")
    @PostMapping("/{id}/claim")
    public Customer claimPoolCustomer(@PathVariable Long id) {
        Long me = cn.dev33.satoken.stp.StpUtil.getLoginIdAsLong();
        // 曾进过公海池 = 本次属于「公海回捞」，与直接新建的新客成交区分开，供考核复盘
        Long poolHistory = customerPoolMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.customer.entity.CustomerPool>()
                        .eq(cn.aiedge.crm.customer.entity.CustomerPool::getCustomerId, id)
                        .eq(cn.aiedge.crm.customer.entity.CustomerPool::getDeleted, 0));
        boolean reclaimed = poolHistory != null && poolHistory > 0;
        boolean updated = customerService.update(
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Customer>()
                        .eq(Customer::getId, id)
                        .eq(Customer::getDeleted, 0)
                        .isNull(Customer::getSalesPersonId)
                        .set(Customer::getSalesPersonId, me)
                        .set(Customer::getSalesPersonName, cn.aiedge.base.utils.SecurityUtils.getCurrentUsername())
                        .set(reclaimed, Customer::getAcquisitionType, 2)
                        .setSql(reclaimed, "reclaim_count = COALESCE(reclaim_count, 0) + 1")
                        .set(Customer::getUpdatedAt, java.time.LocalDateTime.now()));
        if (!updated) {
            throw BusinessException.badRequest("该客户已被领取或不存在");
        }
        return customerService.getById(id);
    }

    @Operation(summary = "获取客户详情")
    @SaCheckPermission("crm:customer:view")
    @GetMapping("/{id}")
    public Customer getDetail(@PathVariable Long id) {
        // 空值语义与同模块其它控制器（contract/quotation/marketing）统一：不存在报 404，
        // 不再返回 200 + 空响应体（前端须写两套判空，对外语义也不规范）
        Customer customer = customerService.getById(id);
        if (customer == null) {
            throw BusinessException.notFound("客户不存在");
        }
        return customer;
    }
    
    @Operation(summary = "根据编码查询客户")
    @SaCheckPermission("crm:customer:view")
    @GetMapping("/code/{customerCode}")
    public Customer getByCode(@PathVariable String customerCode) {
        return customerService.getByCustomerCode(customerCode);
    }
    
    @Operation(summary = "创建客户")
    @SaCheckPermission("crm:customer:create")
    @PostMapping
    public Customer create(@RequestBody Customer customer) {
        customer.setCustomerCode(customerService.generateCustomerCode());
        customerService.save(customer);
        return customer;
    }
    
    @Operation(summary = "更新客户")
    @SaCheckPermission("crm:customer:update")
    @PutMapping("/{id}")
    public Customer update(@PathVariable Long id, @RequestBody Customer customer) {
        customer.setId(id);
        customerService.updateById(customer);
        return customer;
    }
    
    /**
     * 删除客户前置：有商机/报价单/合同时拒绝；无引用则级联软删跟进记录。
     *
     * <p>⚠️ 审计 11 模块 P1「删除不级联在 CRM 全域成立」：原实现直接 `removeById`，
     * 删完之后 `customer_follow_up.customer_id` 留下指向不存在客户的孤儿跟进，
     * 而商机/报价/合同更严重 —— 它们会变成"客户为空"的业务凭证。</p>
     */
    private void assertDeletable(Long id) {
        Long opportunities = customerOpportunityMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.customer.entity.CustomerOpportunity>()
                        .eq(cn.aiedge.crm.customer.entity.CustomerOpportunity::getCustomerId, id));
        if (opportunities != null && opportunities > 0) {
            throw BusinessException.badRequest("该客户下还有 " + opportunities + " 条商机，不能删除");
        }
        Long quotations = quotationMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.quotation.entity.Quotation>()
                        .eq(cn.aiedge.crm.quotation.entity.Quotation::getCustomerId, id));
        if (quotations != null && quotations > 0) {
            throw BusinessException.badRequest("该客户下还有 " + quotations + " 张报价单，不能删除");
        }
        Long contracts = contractMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.contract.entity.Contract>()
                        .eq(cn.aiedge.crm.contract.entity.Contract::getCustomerId, id));
        if (contracts != null && contracts > 0) {
            throw BusinessException.badRequest("该客户下还有 " + contracts + " 份合同，不能删除");
        }
        // 公海池引用（此前遗漏）：客户还在 crm_customer_pool 里时删除，池行会变成孤儿。
        Long pools = customerPoolMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.customer.entity.CustomerPool>()
                        .eq(cn.aiedge.crm.customer.entity.CustomerPool::getCustomerId, id));
        if (pools != null && pools > 0) {
            throw BusinessException.badRequest("该客户还在客户公海中，请先从公海移出再删除");
        }
    }

    /** 级联软删该客户下的跟进记录（跟进是客户的附属记录，不是独立业务凭证） */
    private void cascadeFollowUps(List<Long> customerIds) {
        customerFollowUpService.remove(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.crm.customer.entity.CustomerFollowUp>()
                        .in(cn.aiedge.crm.customer.entity.CustomerFollowUp::getCustomerId, customerIds));
    }

    @Operation(summary = "删除客户")
    @SaCheckPermission("crm:customer:delete")
    @DeleteMapping("/{id}")
    public boolean delete(@PathVariable Long id) {
        assertDeletable(id);
        cascadeFollowUps(List.of(id));
        return customerService.removeById(id);
    }

    @Operation(summary = "批量删除客户")
    @SaCheckPermission("crm:customer:delete")
    @DeleteMapping("/batch")
    public boolean batchDelete(@RequestBody List<Long> ids) {
        if (ids != null && !ids.isEmpty()) {
            ids.forEach(this::assertDeletable);
            cascadeFollowUps(ids);
        }
        return customerService.removeBatchByIds(ids);
    }

    @Operation(summary = "导出客户列表")
    @SaCheckPermission("crm:customer:list")
    @GetMapping("/export")
    public List<Customer> export(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword,
            @Parameter(description = "客户类型") @RequestParam(required = false) Integer customerType,
            @Parameter(description = "客户等级") @RequestParam(required = false) Integer customerLevel,
            @Parameter(description = "状态") @RequestParam(required = false) Integer status,
            @Parameter(description = "销售人员ID") @RequestParam(required = false) Long salesPersonId) {
        return customerService.exportList(keyword, customerType, customerLevel, status, salesPersonId);
    }

    @Operation(summary = "查询销售人员的客户")
    @SaCheckPermission("crm:customer:view")
    @GetMapping("/salesPerson/{salesPersonId:\\d+}")
    public List<Customer> listBySalesPerson(@PathVariable Long salesPersonId) {
        return customerService.listBySalesPersonId(salesPersonId);
    }
    
    @Operation(summary = "按等级查询客户")
    @SaCheckPermission("crm:customer:view")
    @GetMapping("/level/{customerLevel:\\d+}")
    public List<Customer> listByLevel(@PathVariable Integer customerLevel) {
        return customerService.listByCustomerLevel(customerLevel);
    }

    @Operation(summary = "获取客户选项列表（下拉选择用）")
    @SaCheckPermission("crm:customer:view")
    @GetMapping("/dropdown")
    public List<java.util.Map<String, Object>> getOptions(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword) {
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Customer> wrapper =
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
        wrapper.select(Customer::getId, Customer::getCustomerName);
        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(Customer::getCustomerName, keyword);
        }
        wrapper.eq(Customer::getStatus, 1);
        wrapper.last("LIMIT 200");
        List<Customer> customers = customerService.list(wrapper);
        return customers.stream().map(c -> {
            java.util.Map<String, Object> map = new java.util.HashMap<>();
            map.put("id", c.getId());
            map.put("name", c.getCustomerName());
            return map;
        }).toList();
    }

    @Operation(summary = "获取客户列表（无分页，供下拉选择器使用）")
    @SaCheckPermission("crm:customer:list")
    @GetMapping("/list")
    public List<Customer> list(
            @Parameter(description = "关键词") @RequestParam(required = false) String keyword) {
        return customerService.list();
    }

    @Operation(summary = "更新客户状态")
    @SaCheckPermission("crm:customer:update")
    @PutMapping("/{id:\\d+}/status")
    public Customer updateStatus(
            @PathVariable Long id,
            @Parameter(description = "状态") @RequestParam Integer status) {
        Customer customer = customerService.getById(id);
        if (customer != null) {
            customer.setStatus(status);
            customerService.updateById(customer);
        }
        return customer;
    }

    @Operation(summary = "导入客户")
    @SaCheckPermission("crm:customer:import")
    @PostMapping("/import")
    public boolean importCustomers(@RequestBody List<Customer> customers) {
        for (Customer customer : customers) {
            customer.setCustomerCode(customerService.generateCustomerCode());
            customerService.save(customer);
        }
        return true;
    }

    @Operation(summary = "获取客户跟进记录")
    @SaCheckPermission("crm:customer:view")
    @GetMapping("/{customerId:\\d+}/follows")
    public List<CustomerFollowUp> getFollowRecords(@PathVariable Long customerId) {
        return customerFollowUpService.listByCustomerId(customerId);
    }

    @Operation(summary = "添加客户跟进记录")
    @SaCheckPermission("crm:customer:follow")
    @PostMapping("/{customerId:\\d+}/follow")
    public CustomerFollowUp addFollowRecord(
            @PathVariable Long customerId,
            @RequestBody CustomerFollowUp followUp) {
        followUp.setCustomerId(customerId);
        followUp.setFollowUpCode(customerFollowUpService.generateFollowUpCode());
        customerFollowUpService.save(followUp);
        return followUp;
    }

    @Operation(summary = "获取客户订单记录")
    @SaCheckPermission("crm:customer:view")
    @GetMapping("/{customerId:\\d+}/orders")
    public List<?> getOrderRecords(@PathVariable Long customerId) {
        // 订单记录由销售模块提供，此处返回空列表
        return List.of();
    }
}