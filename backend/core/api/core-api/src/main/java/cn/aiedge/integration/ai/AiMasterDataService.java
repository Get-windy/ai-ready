package cn.aiedge.integration.ai;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.base.util.DataMaskSerializer;
import cn.aiedge.common.core.domain.PageResult;
import cn.aiedge.common.core.domain.R;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.service.PartyService;
import cn.aiedge.erp.supplier.dto.SupplierDTO;
import cn.aiedge.erp.supplier.dto.SupplierQueryDTO;
import cn.aiedge.erp.supplier.service.SupplierService;
import cn.aiedge.feedback.model.Feedback;
import cn.aiedge.feedback.service.FeedbackService;
import cn.aiedge.wms.entity.WmsWarehouse;
import cn.aiedge.wms.warehouse.service.WarehouseService;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 集成：客户建档、供应商/物流公司/仓库查询、人工接管（反馈工单）。
 *
 * <p>全部委托既有 Service；权限由 Controller 的 {@code @SaCheckPermission} 控制，
 * 租户由 Sa-Token 会话决定。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiMasterDataService {

    private final PartyService partyService;
    private final SupplierService supplierService;
    private final WarehouseService warehouseService;
    private final FeedbackService feedbackService;

    // ═══════════════════════════ 客户建档 ═══════════════════════════

    public Map<String, Object> createCustomer(AiDtos.CreateCustomerRequest request) {
        String code = requireText(request.partyCode(), "party_code");
        String name = requireText(request.partyName(), "party_name");

        Party existing = partyService.getOne(new LambdaQueryWrapper<Party>()
                .eq(Party::getPartyCode, code)
                .last("LIMIT 1"), false);
        if (existing != null) {
            Map<String, Object> out = mapCustomer(existing);
            out.put("idempotent", true);
            return out;
        }

        Party party = new Party();
        party.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());
        party.setPartyCode(code);
        party.setPartyName(name);
        party.setPartyType(1);
        party.setRoles("CUSTOMER");
        party.setPhone(request.phone());
        party.setAddress(request.address());
        party.setRemark(request.remark());
        party.setStatus(1);

        try {
            partyService.save(party);
        } catch (DuplicateKeyException e) {
            Party concurrent = partyService.getOne(new LambdaQueryWrapper<Party>()
                    .eq(Party::getPartyCode, code)
                    .last("LIMIT 1"), false);
            if (concurrent != null) {
                Map<String, Object> out = mapCustomer(concurrent);
                out.put("idempotent", true);
                return out;
            }
            throw new IntegrationApiException(IntegrationErrorCode.DUPLICATE_REQUEST,
                    "客户编码已存在，请按 party_code 回查");
        }

        Map<String, Object> out = mapCustomer(party);
        out.put("idempotent", false);
        return out;
    }

    // ═══════════════════════════ 供应商 ═══════════════════════════

    public Map<String, Object> querySuppliers(String keyword, String supplierCode,
                                              String supplierName, int page, int size) {
        SupplierQueryDTO query = new SupplierQueryDTO();
        query.setKeyword(keyword);
        query.setSupplierCode(supplierCode);
        query.setSupplierName(supplierName);
        query.setPageNum(Math.max(page, 1));
        query.setPageSize(Math.min(Math.max(size, 1), 200));

        R<PageResult<SupplierDTO>> result = supplierService.querySupplierPage(query);
        if (!Boolean.TRUE.equals(result.getSuccess())) {
            throw new IntegrationApiException(IntegrationErrorCode.SERVICE_UNAVAILABLE,
                    result.getMsg() == null ? "供应商查询失败" : result.getMsg());
        }
        PageResult<SupplierDTO> data = result.getData();
        List<SupplierDTO> list = data == null ? List.of()
                : (data.getList() != null ? data.getList() : data.getRecords());
        List<Map<String, Object>> items = list == null ? List.of()
                : list.stream().map(this::mapSupplier).toList();
        long total = data == null || data.getTotal() == null ? items.size() : data.getTotal();
        return page(items, query.getPageNum(), query.getPageSize(), total);
    }

    // ═══════════════════════════ 物流公司 / 仓库 ═══════════════════════════

    public Map<String, Object> queryLogistics(String keyword, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<Party>()
                .eq(Party::getPartyType, 3)
                .orderByDesc(Party::getId);
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(Party::getPartyName, kw).or().like(Party::getPartyCode, kw));
        }
        Page<Party> result = partyService.page(new Page<>(safePage, safeSize), wrapper);
        List<Map<String, Object>> items = result.getRecords().stream()
                .map(p -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("party_id", p.getId());
                    out.put("party_code", p.getPartyCode());
                    out.put("party_name", p.getPartyName());
                    out.put("phone", maskPhone(p.getPhone()));
                    out.put("address", p.getAddress());
                    out.put("status", p.getStatus());
                    return out;
                })
                .toList();
        return page(items, safePage, safeSize, result.getTotal());
    }

    public List<Map<String, Object>> listWarehouses() {
        Page<WmsWarehouse> result = warehouseService.pageWarehouse(new Page<>(1, 200), new WmsWarehouse());
        return result.getRecords().stream()
                .map(w -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("warehouse_id", w.getWarehouseId());
                    out.put("warehouse_code", w.getWarehouseCode());
                    out.put("warehouse_name", w.getWarehouseName());
                    out.put("warehouse_type", w.getWarehouseType());
                    out.put("wms_enabled", w.getIsWmsEnabled());
                    out.put("remark", w.getRemark());
                    return out;
                })
                .toList();
    }

    // ═══════════════════════════ 人工接管 / 投诉工单 ═══════════════════════════

    public Map<String, Object> createHandoff(AiDtos.CreateHandoffRequest request) {
        Feedback feedback = new Feedback();
        feedback.setTitle(requireText(request.title(), "title"));
        feedback.setContent(request.content());
        feedback.setType(StringUtils.hasText(request.type()) ? request.type().trim() : "complaint");
        feedback.setPriority(StringUtils.hasText(request.priority()) ? request.priority().trim() : "normal");
        feedback.setSource("AI");
        feedback.setContactInfo(request.contactInfo());
        feedback.setSubmitterId(StpUtil.getLoginIdAsLong());
        feedback.setTenantId(MyBatisPlusConfig.getCurrentTenantIdValue());

        Feedback saved = feedbackService.submitFeedback(feedback);
        return mapHandoff(saved);
    }

    public Map<String, Object> queryHandoffs(String status, String type, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        Map<String, Object> params = new LinkedHashMap<>();
        if (StringUtils.hasText(status)) {
            params.put("status", status.trim());
        }
        if (StringUtils.hasText(type)) {
            params.put("type", type.trim());
        }
        params.put("tenantId", MyBatisPlusConfig.getCurrentTenantIdValue());

        List<Feedback> list = feedbackService.listFeedbacks(params, safePage, safeSize);
        long total = feedbackService.countFeedbacks(params);
        return page(list.stream().map(this::mapHandoff).toList(), safePage, safeSize, total);
    }

    public Map<String, Object> getHandoff(String feedbackId) {
        Feedback feedback = feedbackService.getFeedback(requireText(feedbackId, "handoff_id"));
        if (feedback == null) {
            throw new IntegrationApiException(IntegrationErrorCode.NOT_FOUND, "工单不存在");
        }
        // 反馈详情按 id 从缓存取，服务层不带租户条件；这里补一道归属校验，避免跨租户读取
        Long tenantId = MyBatisPlusConfig.getCurrentTenantIdValue();
        if (tenantId == null || !tenantId.equals(feedback.getTenantId())) {
            throw new IntegrationApiException(IntegrationErrorCode.NOT_FOUND, "工单不存在");
        }
        return mapHandoff(feedback);
    }

    // ═══════════════════════════ 内部方法 ═══════════════════════════

    private Map<String, Object> mapCustomer(Party party) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("customer_id", party.getId());
        out.put("customer_code", party.getPartyCode());
        out.put("customer_name", party.getPartyName());
        out.put("phone", maskPhone(party.getPhone()));
        out.put("address", party.getAddress());
        out.put("status", party.getStatus());
        out.put("roles", party.getRoles());
        out.put("remark", party.getRemark());
        return out;
    }

    private Map<String, Object> mapSupplier(SupplierDTO supplier) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("supplier_id", supplier.getId());
        out.put("supplier_code", supplier.getSupplierCode());
        out.put("supplier_name", supplier.getSupplierName());
        out.put("short_name", supplier.getShortName());
        out.put("supplier_type", supplier.getSupplierType());
        out.put("contact_person", supplier.getContactPerson());
        out.put("contact_phone", maskPhone(supplier.getContactPhone()));
        out.put("address", supplier.getCompanyAddress() != null ? supplier.getCompanyAddress() : supplier.getAddress());
        out.put("status", supplier.getStatus());
        out.put("supplier_level", supplier.getSupplierLevel());
        out.put("cooperation_status", supplier.getCooperationStatus());
        return out;
    }

    private Map<String, Object> mapHandoff(Feedback feedback) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("handoff_id", feedback.getFeedbackId());
        out.put("title", feedback.getTitle());
        out.put("content", feedback.getContent());
        out.put("type", feedback.getType());
        out.put("category", feedback.getCategory());
        out.put("priority", feedback.getPriority());
        out.put("status", feedback.getStatus());
        out.put("source", feedback.getSource());
        out.put("submitter_name", feedback.getSubmitterName());
        out.put("handler_name", feedback.getHandlerName());
        out.put("solution", feedback.getSolution());
        out.put("create_time", feedback.getCreateTime() == null ? null : feedback.getCreateTime().toString());
        out.put("close_time", feedback.getCloseTime() == null ? null : feedback.getCloseTime().toString());
        return out;
    }

    private String maskPhone(String phone) {
        return DataMaskSerializer.maskForCurrentUser("biz_party", "phone", phone, "PHONE");
    }

    private Map<String, Object> page(List<Map<String, Object>> items, int page, int size, long total) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("page", page);
        out.put("size", size);
        out.put("total", total);
        return out;
    }

    private String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IntegrationApiException(IntegrationErrorCode.INVALID_REQUEST, field + " 不能为空");
        }
        return value.trim();
    }
}
