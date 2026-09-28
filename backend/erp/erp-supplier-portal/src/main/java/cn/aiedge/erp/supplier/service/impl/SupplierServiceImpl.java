package cn.aiedge.erp.supplier.service.impl;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.common.core.domain.PageResult;
import cn.aiedge.common.core.domain.R;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.aiedge.erp.supplier.dto.SupplierDTO;
import cn.aiedge.erp.supplier.dto.SupplierPerformanceDTO;
import cn.aiedge.erp.supplier.dto.SupplierQueryDTO;
import cn.aiedge.erp.supplier.entity.Supplier;
import cn.aiedge.erp.supplier.mapper.SupplierExtMapper;
import cn.aiedge.erp.supplier.model.entity.SupplierExtEntity;
import cn.aiedge.erp.supplier.model.entity.SupplierPerformanceEntity;
import cn.aiedge.erp.supplier.repository.SupplierPerformanceRepository;
import cn.aiedge.erp.supplier.service.SupplierService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 供应商服务实现 —— **供应商只是往来单位的一个类型**。
 *
 * <h2>2026-09-28 收口（方案 §3）</h2>
 * 原先供应商主数据在 `erp_supplier`（与 `biz_party` 两套并存）。现在统一到 `biz_party`：
 * <ul>
 *   <li>主数据 → `biz_party`（`party_type=2` 或 `roles` 含 `SUPPLIER`，口径与
 *       {@code PartyMapper.xml} 一致）；</li>
 *   <li>供应商专有字段 → `biz_party_supplier_ext`（1:1），因为主表已 77 列、
 *       远超仓库「≤25 列 / 禁止上帝表」规范，不能再堆；</li>
 *   <li>等级 → `biz_supplier_grade` / `biz_party_supplier_grade`（V11.542.0）；</li>
 *   <li>绩效 → `biz_party_performance`；积分 → `biz_party_points_record`（V11.543.0）。</li>
 * </ul>
 *
 * <p><b>断链红线（方案 §3.3 第 3 项）</b>：对外的 `SupplierDTO` 字段名**一个都没改** ——
 * 它同时是采购合同 / 发票表单 / 对账管理三个在用页面的下拉数据源契约。
 *
 * <p><b>客商合并</b>：新增时若 `party_code` 已存在（哪怕当前是客户），**不新建第二条**，
 * 而是把 `SUPPLIER` 并入其 `roles` —— 与「统一到 biz_party 的同一个主体」一致。
 * 删除时反向对称：只有单角色才软删主体，多角色只摘掉 `SUPPLIER`。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SupplierServiceImpl implements SupplierService {

    private static final int PARTY_TYPE_SUPPLIER = 2;
    private static final String ROLE_SUPPLIER = "SUPPLIER";
    private static final String TABLE_EXT = "biz_party_supplier_ext";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final PartyMapper partyMapper;
    private final SupplierExtMapper supplierExtMapper;
    private final SupplierPerformanceRepository supplierPerformanceRepository;

    // ══════════════════════════════════════════════════════════════
    // 基础：作用域 + 映射
    // ══════════════════════════════════════════════════════════════

    /** 供应商作用域：party_type=2 或 roles 含 SUPPLIER（与 PartyMapper.xml 同口径） */
    private void scopeSupplier(LambdaQueryWrapper<Party> w) {
        w.and(x -> x.eq(Party::getPartyType, PARTY_TYPE_SUPPLIER)
                    .or().like(Party::getRoles, ROLE_SUPPLIER));
    }

    private boolean isSupplier(Party p) {
        if (p == null) {
            return false;
        }
        if (p.getPartyType() != null && p.getPartyType() == PARTY_TYPE_SUPPLIER) {
            return true;
        }
        return p.getRoles() != null && p.getRoles().contains(ROLE_SUPPLIER);
    }

    private Long currentTenantId() {
        return SecurityUtils.getCurrentTenantId();
    }

    /** 把 DTO 的往来单位本体字段写入 Party（不含供应商专有字段） */
    private void applyParty(SupplierDTO d, Party p) {
        p.setPartyCode(d.getSupplierCode());
        p.setPartyName(d.getSupplierName());
        p.setShortName(d.getShortName());
        p.setCategoryId(d.getCategoryId());
        p.setLegalPerson(d.getLegalPerson());
        p.setUnifiedCode(d.getCreditCode());
        p.setBusinessLicense(d.getBusinessLicense());
        p.setTaxNumber(d.getTaxNumber());
        p.setBankName(d.getBankName());
        p.setBankAccount(d.getBankAccount());
        p.setPhone(d.getContactPhone());
        p.setEmail(d.getContactEmail());
        p.setWebsite(d.getWebsite());
        // 地址：DTO 同时有 address / companyAddress（历史双名），任一有值即用
        p.setAddress(StringUtils.hasText(d.getAddress()) ? d.getAddress() : d.getCompanyAddress());
        p.setRemark(StringUtils.hasText(d.getRemark()) ? d.getRemark() : d.getRemarks());
        p.setPartyLevel(d.getSupplierLevel());
        p.setSettlementType(d.getPaymentMethod());
        p.setPaymentDays(d.getPaymentPeriod());
        if (d.getStatus() != null) {
            p.setStatus(d.getStatus());
        }
    }

    /** 把 DTO 的供应商专有字段写入扩展行 */
    private void applyExt(SupplierDTO d, SupplierExtEntity e) {
        e.setSupplierType(d.getSupplierType());
        e.setEnterpriseNature(d.getEnterpriseNature());
        e.setRegisteredCapital(d.getRegisteredCapital() == null
                ? null : BigDecimal.valueOf(d.getRegisteredCapital()));
        e.setEstablishmentDate(d.getEstablishmentDate() != null ? d.getEstablishmentDate() : d.getRegistrationDate());
        e.setBusinessScope(d.getBusinessScope());
        e.setContactPerson(d.getContactPerson());
        e.setPostalCode(d.getPostalCode());
        e.setInvoiceType(d.getInvoiceType());
        e.setPaymentMethod(d.getPaymentMethod());
        e.setPaymentPeriod(d.getPaymentPeriod());
        e.setTransportMethod(d.getTransportMethod());
        e.setCooperationStatus(d.getCooperationStatus());
        e.setCertificationStatus(d.getCertificationStatus());
        e.setPortalStatus(d.getPortalStatus());
        e.setPortalAccountId(d.getPortalAccountId());
        e.setCategoryTags(toJson(d.getCategoryTags()));
        e.setLocationInfo(toJson(d.getLocationInfo()));
        e.setAttachmentInfo(toJson(d.getAttachmentInfo()));
        e.setExtInfo(toJson(d.getExtendInfo()));
    }

    /** Party + 扩展行 → DTO（字段名与旧契约完全一致） */
    private SupplierDTO toDto(Party p, SupplierExtEntity e) {
        SupplierDTO d = new SupplierDTO();
        d.setId(p.getId());
        d.setSupplierCode(p.getPartyCode());
        d.setSupplierName(p.getPartyName());
        d.setShortName(p.getShortName());
        d.setCategoryId(p.getCategoryId());
        d.setLegalPerson(p.getLegalPerson());
        d.setCreditCode(p.getUnifiedCode());
        d.setBusinessLicense(p.getBusinessLicense());
        d.setTaxNumber(p.getTaxNumber());
        d.setBankName(p.getBankName());
        d.setBankAccount(p.getBankAccount());
        d.setContactPhone(p.getPhone());
        d.setContactEmail(p.getEmail());
        d.setWebsite(p.getWebsite());
        d.setAddress(p.getAddress());
        d.setCompanyAddress(p.getAddress());
        d.setRemark(p.getRemark());
        d.setRemarks(p.getRemark());
        d.setSupplierLevel(p.getPartyLevel());
        d.setPaymentMethod(p.getSettlementType());
        d.setPaymentPeriod(p.getPaymentDays());
        d.setStatus(p.getStatus());
        d.setCreateTime(p.getCreateTime());
        d.setUpdateTime(p.getUpdateTime());
        d.setCreateBy(p.getCreateBy() == null ? null : String.valueOf(p.getCreateBy()));
        d.setUpdateBy(p.getUpdateBy() == null ? null : String.valueOf(p.getUpdateBy()));

        if (e != null) {
            d.setSupplierType(e.getSupplierType());
            d.setEnterpriseNature(e.getEnterpriseNature());
            d.setRegisteredCapital(e.getRegisteredCapital() == null ? null : e.getRegisteredCapital().doubleValue());
            d.setEstablishmentDate(e.getEstablishmentDate());
            d.setRegistrationDate(e.getEstablishmentDate());
            d.setBusinessScope(e.getBusinessScope());
            d.setContactPerson(e.getContactPerson());
            d.setPostalCode(e.getPostalCode());
            d.setInvoiceType(e.getInvoiceType());
            d.setTransportMethod(e.getTransportMethod());
            d.setCooperationStatus(e.getCooperationStatus());
            d.setCertificationStatus(e.getCertificationStatus());
            d.setPortalStatus(e.getPortalStatus());
            d.setPortalAccountId(e.getPortalAccountId());
            d.setCategoryTags(fromJson(e.getCategoryTags(), new TypeReference<List<String>>() {}));
            d.setLocationInfo(fromJson(e.getLocationInfo(), new TypeReference<Map<String, Object>>() {}));
            d.setAttachmentInfo(fromJson(e.getAttachmentInfo(), new TypeReference<List<Map<String, Object>>>() {}));
            d.setExtendInfo(fromJson(e.getExtInfo(), new TypeReference<Map<String, Object>>() {}));
        }
        // 综合评分不在主表也不在扩展表 —— 权威落点是 biz_party_performance（取最近一次）
        SupplierPerformanceEntity latest =
                supplierPerformanceRepository.selectLatestBySupplierId(p.getId(), p.getTenantId());
        if (latest != null) {
            d.setComprehensiveScore(latest.getComprehensiveScore());
            d.setPerformanceScore(latest.getComprehensiveScore());
        }
        return d;
    }

    private static String toJson(Object o) {
        if (o == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(o);
        } catch (Exception ex) {
            log.warn("供应商扩展字段序列化失败，按 null 存：{}", ex.getMessage());
            return null;
        }
    }

    private static <T> T fromJson(String s, TypeReference<T> type) {
        if (!StringUtils.hasText(s)) {
            return null;
        }
        try {
            return JSON.readValue(s, type);
        } catch (Exception ex) {
            log.warn("供应商扩展字段反序列化失败，按 null 返回：{}", ex.getMessage());
            return null;
        }
    }

    /** 批量取扩展行（按 party_id） */
    private Map<Long, SupplierExtEntity> extMap(Collection<Long> partyIds) {
        if (partyIds == null || partyIds.isEmpty()) {
            return Map.of();
        }
        List<SupplierExtEntity> rows = supplierExtMapper.selectList(
                new LambdaQueryWrapper<SupplierExtEntity>().in(SupplierExtEntity::getPartyId, partyIds));
        Map<Long, SupplierExtEntity> m = new HashMap<>();
        for (SupplierExtEntity r : rows) {
            m.put(r.getPartyId(), r);
        }
        return m;
    }

    private SupplierExtEntity extOf(Long partyId) {
        if (partyId == null) {
            return null;
        }
        return supplierExtMapper.selectOne(
                new LambdaQueryWrapper<SupplierExtEntity>()
                        .eq(SupplierExtEntity::getPartyId, partyId).last("LIMIT 1"));
    }

    /** 扩展行的 upsert（1:1） */
    private void saveExt(Long partyId, SupplierDTO d) {
        SupplierExtEntity e = extOf(partyId);
        if (e == null) {
            e = new SupplierExtEntity();
            e.setPartyId(partyId);
            e.setCooperationStatus(1);
            e.setCertificationStatus(0);
            e.setPortalStatus(0);
            applyExt(d, e);
            supplierExtMapper.insert(e);
        } else {
            applyExt(d, e);
            supplierExtMapper.updateById(e);
        }
    }

    /** 泛型失败返回：由调用点的返回类型推断 T（写死 R&lt;SupplierDTO&gt; 会让所有非 DTO 的方法编译不过） */
    private <T> R<T> fail(String msg) {
        return R.fail(msg);
    }

    // ══════════════════════════════════════════════════════════════
    // CRUD
    // ══════════════════════════════════════════════════════════════

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<SupplierDTO> createSupplier(SupplierDTO dto) {
        try {
            if (!StringUtils.hasText(dto.getSupplierCode())) {
                return fail("供应商编码不能为空");
            }
            // 客商合并：同编码的往来单位已存在（可能是客户）时不新建第二条，只并入 SUPPLIER 角色
            Party exist = partyMapper.selectOne(
                    new LambdaQueryWrapper<Party>().eq(Party::getPartyCode, dto.getSupplierCode()).last("LIMIT 1"));
            if (exist != null && isSupplier(exist)) {
                return fail("供应商编码已存在：" + dto.getSupplierCode());
            }

            Party party = exist != null ? exist : new Party();
            applyParty(dto, party);
            party.setRoles(mergeRole(party.getRoles(), ROLE_SUPPLIER));
            if (party.getPartyType() == null) {
                party.setPartyType(PARTY_TYPE_SUPPLIER);
            }
            if (party.getStatus() == null) {
                party.setStatus(1);
            }

            if (exist == null) {
                partyMapper.insert(party);
            } else {
                partyMapper.updateById(party);
                log.info("供应商新增命中已有往来单位 {}（原 roles={}），已并入 SUPPLIER 角色",
                        party.getPartyCode(), exist.getRoles());
            }
            saveExt(party.getId(), dto);
            return R.ok(toDto(partyMapper.selectById(party.getId()), extOf(party.getId())));
        } catch (Exception e) {
            log.error("创建供应商失败：", e);
            return fail("创建供应商失败：" + e.getMessage());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<SupplierDTO> updateSupplier(SupplierDTO dto) {
        try {
            if (dto.getId() == null) {
                return fail("供应商ID不能为空");
            }
            Party party = partyMapper.selectById(dto.getId());
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            if (StringUtils.hasText(dto.getSupplierCode())
                    && !dto.getSupplierCode().equals(party.getPartyCode())) {
                Long dup = partyMapper.selectCount(new LambdaQueryWrapper<Party>()
                        .eq(Party::getPartyCode, dto.getSupplierCode())
                        .ne(Party::getId, dto.getId()));
                if (dup != null && dup > 0) {
                    return fail("供应商编码已存在：" + dto.getSupplierCode());
                }
            }
            applyParty(dto, party);
            partyMapper.updateById(party);
            saveExt(party.getId(), dto);
            return R.ok(toDto(partyMapper.selectById(party.getId()), extOf(party.getId())));
        } catch (Exception e) {
            log.error("更新供应商失败：", e);
            return fail("更新供应商失败：" + e.getMessage());
        }
    }

    @Override
    public R<SupplierDTO> getSupplierById(Long id) {
        try {
            Party party = partyMapper.selectById(id);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            return R.ok(toDto(party, extOf(party.getId())));
        } catch (Exception e) {
            log.error("获取供应商详情失败：", e);
            return fail("获取供应商详情失败：" + e.getMessage());
        }
    }

    @Override
    public R<SupplierDTO> getSupplierByCode(String supplierCode) {
        try {
            Party party = partyMapper.selectOne(new LambdaQueryWrapper<Party>()
                    .eq(Party::getPartyCode, supplierCode).last("LIMIT 1"));
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            return R.ok(toDto(party, extOf(party.getId())));
        } catch (Exception e) {
            log.error("获取供应商详情失败：", e);
            return fail("获取供应商详情失败：" + e.getMessage());
        }
    }

    @Override
    public R<PageResult<SupplierDTO>> querySupplierPage(SupplierQueryDTO q) {
        try {
            LambdaQueryWrapper<Party> w = buildWrapper(q);
            IPage<Party> page = partyMapper.selectPage(
                    new Page<>(q.getPageNum() == null ? 1 : q.getPageNum(),
                               q.getPageSize() == null ? 20 : q.getPageSize()), w);
            Map<Long, SupplierExtEntity> exts = extMap(
                    page.getRecords().stream().map(Party::getId).collect(Collectors.toList()));

            PageResult<SupplierDTO> pr = new PageResult<>();
            pr.setList(page.getRecords().stream()
                    .map(p -> toDto(p, exts.get(p.getId()))).collect(Collectors.toList()));
            pr.setTotal(page.getTotal());
            pr.setPageNum(q.getPageNum() == null ? 1 : q.getPageNum());
            pr.setPageSize(q.getPageSize() == null ? 20 : q.getPageSize());
            pr.setTotalPages((int) Math.ceil((double) page.getTotal()
                    / (q.getPageSize() == null ? 20 : q.getPageSize())));
            return R.ok(pr);
        } catch (Exception e) {
            log.error("分页查询供应商失败：", e);
            return fail("分页查询供应商失败：" + e.getMessage());
        }
    }

    /** 语义别名：与 {@link #querySupplierPage} 同一份实现（接口里两个方法都在） */
    @Override
    public R<PageResult<SupplierDTO>> getSupplierList(SupplierQueryDTO q) {
        return querySupplierPage(q);
    }

    @Override
    public R<List<SupplierDTO>> querySupplierList(SupplierQueryDTO q) {
        try {
            List<Party> list = partyMapper.selectList(buildWrapper(q));
            Map<Long, SupplierExtEntity> exts = extMap(
                    list.stream().map(Party::getId).collect(Collectors.toList()));
            return R.ok(list.stream().map(p -> toDto(p, exts.get(p.getId()))).collect(Collectors.toList()));
        } catch (Exception e) {
            log.error("查询供应商列表失败：", e);
            return fail("查询供应商列表失败：" + e.getMessage());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> deleteSupplier(Long id) {
        try {
            Party party = partyMapper.selectById(id);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            detachSupplierRole(party);
            // 扩展行是「供应商身份」的附属，身份摘掉就一并软删（只做写不做删会让属性残留）
            SupplierExtEntity e = extOf(id);
            if (e != null) {
                supplierExtMapper.deleteById(e.getId());
            }
            return R.ok(true);
        } catch (Exception e) {
            log.error("删除供应商失败：", e);
            return fail("删除供应商失败：" + e.getMessage());
        }
    }

    /**
     * 摘掉 SUPPLIER 身份：
     * 多角色主体只从 roles 里去掉 SUPPLIER（不软删，否则客户/物流身份跟着消失）；
     * 只有供应商单一身份时才软删主体。
     */
    private void detachSupplierRole(Party party) {
        String roles = party.getRoles();
        List<String> kept = new ArrayList<>();
        if (StringUtils.hasText(roles)) {
            for (String r : roles.split(",")) {
                String t = r.trim();
                if (StringUtils.hasText(t) && !ROLE_SUPPLIER.equals(t)) {
                    kept.add(t);
                }
            }
        }
        if (kept.isEmpty()) {
            partyMapper.deleteById(party.getId());
        } else {
            party.setRoles(String.join(",", kept));
            partyMapper.updateById(party);
        }
    }

    private static String mergeRole(String roles, String role) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (StringUtils.hasText(roles)) {
            for (String r : roles.split(",")) {
                String t = r.trim();
                if (StringUtils.hasText(t)) {
                    set.add(t);
                }
            }
        }
        set.add(role);
        return String.join(",", set);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> batchDeleteSupplier(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return fail("供应商ID列表不能为空");
        }
        int ok = 0;
        for (Long id : ids) {
            R<Boolean> r = deleteSupplier(id);
            if (r.isSuccess() && Boolean.TRUE.equals(r.getData())) {
                ok++;
            }
        }
        if (ok == ids.size()) {
            return R.ok(true);
        }
        return fail("批量删除供应商部分成功：成功" + ok + "条，失败" + (ids.size() - ok) + "条");
    }

    // ══════════════════════════════════════════════════════════════
    // 门户 / 等级 / 合作状态（都落在扩展行上）
    // ══════════════════════════════════════════════════════════════

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> activateSupplierPortal(Long id, String portalAccountId) {
        return updateExt(id, e -> {
            e.setPortalStatus(1);
            e.setPortalAccountId(portalAccountId);
        }, "激活供应商门户");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> disableSupplierPortal(Long id, String reason) {
        return updateExt(id, e -> {
            e.setPortalStatus(2);
            e.setExtInfo(appendExtNote(e.getExtInfo(), "disableReason", reason));
        }, "禁用供应商门户");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> updateSupplierLevel(Long id, String supplierLevel, String reason) {
        try {
            Party party = partyMapper.selectById(id);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            party.setPartyLevel(supplierLevel);
            partyMapper.updateById(party);
            SupplierExtEntity e = extOf(id);
            if (e != null) {
                e.setExtInfo(appendExtNote(e.getExtInfo(), "levelChangeReason", reason));
                supplierExtMapper.updateById(e);
            }
            return R.ok(true);
        } catch (Exception e) {
            log.error("更新供应商等级失败：", e);
            return fail("更新供应商等级失败：" + e.getMessage());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> updateCooperationStatus(Long id, Integer cooperationStatus, String reason) {
        return updateExt(id, e -> {
            e.setCooperationStatus(cooperationStatus);
            e.setExtInfo(appendExtNote(e.getExtInfo(), "statusChangeReason", reason));
        }, "更新供应商合作状态");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> syncSupplierPortalAccount(Long id) {
        try {
            Party party = partyMapper.selectById(id);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            String accountId = "SUP_" + party.getPartyCode();
            return updateExt(id, e -> e.setPortalAccountId(accountId), "同步供应商门户账户");
        } catch (Exception e) {
            log.error("同步供应商门户账户失败：", e);
            return fail("同步供应商门户账户失败：" + e.getMessage());
        }
    }

    /** 统一「校验存在 → 改扩展行」的入口，避免每个动作各写一遍存在性检查 */
    private R<Boolean> updateExt(Long partyId, java.util.function.Consumer<SupplierExtEntity> mutator, String action) {
        try {
            Party party = partyMapper.selectById(partyId);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            SupplierExtEntity e = extOf(partyId);
            if (e == null) {
                e = new SupplierExtEntity();
                e.setPartyId(partyId);
                e.setCooperationStatus(1);
                e.setCertificationStatus(0);
                e.setPortalStatus(0);
                mutator.accept(e);
                supplierExtMapper.insert(e);
            } else {
                mutator.accept(e);
                supplierExtMapper.updateById(e);
            }
            return R.ok(true);
        } catch (Exception ex) {
            log.error("{}失败：", action, ex);
            return fail(action + "失败：" + ex.getMessage());
        }
    }

    private String appendExtNote(String extInfo, String key, String value) {
        if (!StringUtils.hasText(value)) {
            return extInfo;
        }
        Map<String, Object> m = fromJson(extInfo, new TypeReference<Map<String, Object>>() {});
        if (m == null) {
            m = new HashMap<>();
        }
        m.put(key, value);
        m.put("changedAt", LocalDateTime.now().toString());
        return toJson(m);
    }

    // ══════════════════════════════════════════════════════════════
    // 绩效
    // ══════════════════════════════════════════════════════════════

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> evaluateSupplierPerformance(SupplierPerformanceDTO dto) {
        try {
            Party party = partyMapper.selectById(dto.getSupplierId());
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            SupplierPerformanceEntity pe = new SupplierPerformanceEntity();
            copyPerformance(dto, pe);
            pe.setSupplierId(party.getId());
            pe.setSupplierCode(party.getPartyCode());
            pe.setTenantId(party.getTenantId());
            pe.setStatus(0);
            pe.setDeleted(0);
            pe.setCreateBy(SecurityUtils.getCurrentUsername());
            pe.setUpdateBy(SecurityUtils.getCurrentUsername());
            pe.setEvaluationDate(pe.getEvaluationDate() == null ? LocalDateTime.now() : pe.getEvaluationDate());
            double score = calculateComprehensiveScore(dto);
            pe.setComprehensiveScore(score);
            pe.setPerformanceLevel(determinePerformanceLevel(score));
            supplierPerformanceRepository.insert(pe);
            return R.ok(true);
        } catch (Exception e) {
            log.error("供应商绩效评估失败：", e);
            return fail("供应商绩效评估失败：" + e.getMessage());
        }
    }

    private void copyPerformance(SupplierPerformanceDTO s, SupplierPerformanceEntity t) {
        t.setId(s.getId());
        t.setEvaluationPeriod(s.getEvaluationPeriod());
        t.setEvaluationType(s.getEvaluationType());
        t.setEvaluationDate(s.getEvaluationDate());
        t.setEvaluatorId(s.getEvaluatorId());
        t.setEvaluatorName(s.getEvaluatorName());
        t.setQualityScore(s.getQualityScore());
        t.setDeliveryScore(s.getDeliveryScore());
        t.setPriceScore(s.getPriceScore());
        t.setServiceScore(s.getServiceScore());
        t.setTechnologyScore(s.getTechnologyScore());
        t.setResponseScore(s.getResponseScore());
        t.setComplianceScore(s.getComplianceScore());
        t.setComprehensiveScore(s.getComprehensiveScore());
        t.setPerformanceLevel(s.getPerformanceLevel());
        t.setLevelChange(s.getLevelChange());
        t.setQualityDeductions(s.getQualityDeductions());
        t.setDeliveryDeductions(s.getDeliveryDeductions());
        t.setServiceDeductions(s.getServiceDeductions());
        t.setStrengths(s.getStrengths());
        t.setImprovementSuggestions(s.getImprovementSuggestions());
        t.setEvaluationConclusion(s.getEvaluationConclusion());
        t.setAttachmentInfo(s.getAttachmentInfo());
    }

    private SupplierPerformanceDTO toPerformanceDto(SupplierPerformanceEntity e) {
        SupplierPerformanceDTO d = new SupplierPerformanceDTO();
        d.setId(e.getId());
        d.setSupplierId(e.getSupplierId());
        d.setSupplierCode(e.getSupplierCode());
        d.setEvaluationPeriod(e.getEvaluationPeriod());
        d.setEvaluationType(e.getEvaluationType());
        d.setEvaluationDate(e.getEvaluationDate());
        d.setEvaluatorId(e.getEvaluatorId());
        d.setEvaluatorName(e.getEvaluatorName());
        d.setQualityScore(e.getQualityScore());
        d.setDeliveryScore(e.getDeliveryScore());
        d.setPriceScore(e.getPriceScore());
        d.setServiceScore(e.getServiceScore());
        d.setTechnologyScore(e.getTechnologyScore());
        d.setResponseScore(e.getResponseScore());
        d.setComplianceScore(e.getComplianceScore());
        d.setComprehensiveScore(e.getComprehensiveScore());
        d.setPerformanceLevel(e.getPerformanceLevel());
        d.setLevelChange(e.getLevelChange());
        d.setQualityDeductions(e.getQualityDeductions());
        d.setDeliveryDeductions(e.getDeliveryDeductions());
        d.setServiceDeductions(e.getServiceDeductions());
        d.setStrengths(e.getStrengths());
        d.setImprovementSuggestions(e.getImprovementSuggestions());
        d.setEvaluationConclusion(e.getEvaluationConclusion());
        d.setAttachmentInfo(e.getAttachmentInfo());
        d.setCreateBy(e.getCreateBy());
        d.setCreateTime(e.getCreateTime());
        d.setUpdateBy(e.getUpdateBy());
        d.setUpdateTime(e.getUpdateTime());
        return d;
    }

    @Override
    public R<List<SupplierPerformanceDTO>> getSupplierPerformanceHistory(Long supplierId, Integer periodType, Integer limit) {
        try {
            Party party = partyMapper.selectById(supplierId);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            LambdaQueryWrapper<SupplierPerformanceEntity> w = new LambdaQueryWrapper<>();
            w.eq(SupplierPerformanceEntity::getSupplierId, supplierId)
             .eq(SupplierPerformanceEntity::getDeleted, 0)
             .orderByDesc(SupplierPerformanceEntity::getEvaluationDate);
            if (periodType != null) {
                w.eq(SupplierPerformanceEntity::getEvaluationType, periodType);
            }
            List<SupplierPerformanceEntity> rows;
            if (limit != null && limit > 0) {
                Page<SupplierPerformanceEntity> page = new Page<>(1, limit);
                rows = supplierPerformanceRepository.selectPage(page, w).getRecords();
            } else {
                rows = supplierPerformanceRepository.selectList(w);
            }
            return R.ok(rows.stream().map(this::toPerformanceDto).collect(Collectors.toList()));
        } catch (Exception e) {
            log.error("获取供应商绩效历史失败：", e);
            return fail("获取供应商绩效历史失败：" + e.getMessage());
        }
    }

    @Override
    public R<Double> getSupplierComprehensiveScore(Long supplierId) {
        try {
            Party party = partyMapper.selectById(supplierId);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            SupplierPerformanceEntity latest =
                    supplierPerformanceRepository.selectLatestBySupplierId(supplierId, party.getTenantId());
            return R.ok(latest == null ? null : latest.getComprehensiveScore());
        } catch (Exception e) {
            log.error("获取供应商综合评分失败：", e);
            return fail("获取供应商综合评分失败：" + e.getMessage());
        }
    }

    @Override
    public R<SupplierPerformanceDTO> evaluatePerformance(Long id) {
        try {
            Party party = partyMapper.selectById(id);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            SupplierPerformanceEntity latest =
                    supplierPerformanceRepository.selectLatestBySupplierId(id, party.getTenantId());
            SupplierPerformanceDTO d = latest != null ? toPerformanceDto(latest) : new SupplierPerformanceDTO();
            d.setSupplierId(id);
            d.setSupplierCode(party.getPartyCode());
            d.setSupplierName(party.getPartyName());
            return R.ok("绩效评估完成", d);
        } catch (Exception e) {
            log.error("评估供应商绩效失败：", e);
            return fail("评估供应商绩效失败：" + e.getMessage());
        }
    }

    @Override
    public Supplier getById(Long id) {
        Party p = partyMapper.selectById(id);
        if (p == null) {
            return null;
        }
        SupplierExtEntity e = extOf(id);
        return Supplier.builder()
                .id(p.getId())
                .code(p.getPartyCode())
                .name(p.getPartyName())
                .contactPerson(e == null ? null : e.getContactPerson())
                .contactPersonId(null)
                .email(p.getEmail())
                .phone(p.getPhone())
                .emergencyPhone(null)
                .address(p.getAddress())
                .category(p.getPartyType() == null ? null : p.getPartyType().toString())
                .status(p.getStatus())
                .createdAt(p.getCreateTime())
                .updatedAt(p.getUpdateTime())
                .build();
    }

    // ══════════════════════════════════════════════════════════════
    // 审批 / 资质 / 黑名单
    // ══════════════════════════════════════════════════════════════

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<SupplierDTO> approveSupplier(Long id, String comment) {
        R<Boolean> r = updateCooperationStatus(id, 2, comment);
        if (!r.isSuccess()) {
            return fail(r.getMsg());
        }
        return getSupplierById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> verifyQualification(Long id) {
        return updateExt(id, e -> e.setCertificationStatus(2), "验证供应商资质");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> addToBlacklist(Long id, String reason) {
        return updateCooperationStatus(id, 5, reason);
    }

    // ══════════════════════════════════════════════════════════════
    // 导入 / 导出 / 校验 / 统计
    // ══════════════════════════════════════════════════════════════

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R<Boolean> importSuppliers(List<SupplierDTO> supplierList) {
        if (supplierList == null || supplierList.isEmpty()) {
            return fail("供应商数据列表不能为空");
        }
        int ok = 0;
        int failCount = 0;
        StringBuilder err = new StringBuilder();
        for (int i = 0; i < supplierList.size(); i++) {
            try {
                R<SupplierDTO> r = createSupplier(supplierList.get(i));
                if (r.isSuccess()) {
                    ok++;
                } else {
                    failCount++;
                    err.append("第").append(i + 1).append("行：").append(r.getMsg()).append("；");
                }
            } catch (Exception e) {
                failCount++;
                err.append("第").append(i + 1).append("行：").append(e.getMessage()).append("；");
            }
        }
        if (ok == supplierList.size()) {
            return R.ok(true);
        }
        return fail("导入部分成功：成功" + ok + "条，失败" + failCount + "条。" + err);
    }

    @Override
    public R<List<SupplierDTO>> exportSuppliers(SupplierQueryDTO queryDTO) {
        R<List<SupplierDTO>> r = querySupplierList(queryDTO);
        if (r.isSuccess()) {
            log.info("供应商导出成功：{}条", r.getData().size());
        }
        return r;
    }

    @Override
    public R<Boolean> validateSupplier(SupplierDTO d) {
        try {
            if (d == null) {
                return fail("供应商信息不能为空");
            }
            if (!StringUtils.hasText(d.getSupplierCode())) {
                return fail("供应商编码不能为空");
            }
            if (!StringUtils.hasText(d.getSupplierName())) {
                return fail("供应商名称不能为空");
            }
            if (d.getSupplierType() == null) {
                return fail("供应商类型不能为空");
            }
            if (!d.getSupplierCode().matches("^[A-Za-z0-9-_]+$")) {
                return fail("供应商编码只能包含字母、数字、下划线和横线");
            }
            if (d.getSupplierCode().length() > 50) {
                return fail("供应商编码长度不能超过50个字符");
            }
            if (d.getSupplierName().length() > 200) {
                return fail("供应商名称长度不能超过200个字符");
            }
            if (StringUtils.hasText(d.getContactPhone()) && !d.getContactPhone().matches("^1[3-9]\\d{9}$")) {
                return fail("联系人电话格式不正确");
            }
            if (StringUtils.hasText(d.getContactEmail()) && !d.getContactEmail().matches("^[A-Za-z0-9+_.-]+@(.+)$")) {
                return fail("联系人邮箱格式不正确");
            }
            if (d.getId() == null) {
                Long dup = partyMapper.selectCount(
                        new LambdaQueryWrapper<Party>().eq(Party::getPartyCode, d.getSupplierCode()));
                if (dup != null && dup > 0) {
                    return fail("供应商编码已存在：" + d.getSupplierCode());
                }
            }
            return R.ok(true);
        } catch (Exception e) {
            log.error("验证供应商信息失败：", e);
            return fail("验证供应商信息失败：" + e.getMessage());
        }
    }

    @Override
    public R<Map<String, Object>> getSupplierStatistics(String tenantId) {
        try {
            // 口径必须与列表页一致：默认**不加显式 tenant_id**，交给租户拦截器按会话过滤
            //（超管会话豁免后即为全局视野）。原先统计里写死 tenant_id，导致
            //「列表 213 条 / 统计 2 条」这种自相矛盾（2026-09-28 实测）。
            Long explicitTid = parseTenantId(tenantId);

            Map<String, Object> stat = new HashMap<>();
            LambdaQueryWrapper<Party> base = new LambdaQueryWrapper<>();
            if (explicitTid != null) {
                base.eq(Party::getTenantId, explicitTid);
            }
            scopeSupplier(base);
            Long total = partyMapper.selectCount(base);
            stat.put("totalCount", total);
            stat.put("totalSuppliers", total);

            Map<String, Long> coop = new HashMap<>();
            coop.put("potential", countByExt("cooperation_status", 1));
            coop.put("qualified", countByExt("cooperation_status", 2));
            coop.put("strategic", countByExt("cooperation_status", 3));
            coop.put("suspended", countByExt("cooperation_status", 4));
            coop.put("terminated", countByExt("cooperation_status", 5));
            stat.put("cooperationStatusStats", coop);
            stat.put("activeCooperationCount", coop.get("qualified") + coop.get("strategic"));

            // 等级统计：权威落点已从 erp_supplier.supplier_level 收到 biz_party.party_level
            Map<String, Long> levels = new HashMap<>();
            for (String lv : List.of("A", "B", "C", "D")) {
                levels.put(lv.toLowerCase(), countByLevel(explicitTid, lv));
            }
            levels.put("unrated", countUnrated(explicitTid));
            stat.put("levelStats", levels);
            stat.put("levelACount", levels.get("a"));

            Map<String, Long> portal = new HashMap<>();
            portal.put("inactive", countByExt("portal_status", 0));
            portal.put("active", countByExt("portal_status", 1));
            portal.put("disabled", countByExt("portal_status", 2));
            portal.put("locked", countByExt("portal_status", 3));
            stat.put("portalStatusStats", portal);
            stat.put("portalActivatedCount", portal.get("active"));

            LocalDateTime now = LocalDateTime.now();
            stat.put("monthNewCount", countCreatedAfter(explicitTid, now.withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0)));
            stat.put("weekNewCount", countCreatedAfter(explicitTid,
                    now.minusDays(now.getDayOfWeek().getValue() - 1L).withHour(0).withMinute(0).withSecond(0)));
            return R.ok(stat);
        } catch (Exception e) {
            log.error("获取供应商统计信息失败：", e);
            return fail("获取供应商统计信息失败：" + e.getMessage());
        }
    }

    private Long countCreatedAfter(Long explicitTid, LocalDateTime from) {
        LambdaQueryWrapper<Party> w = new LambdaQueryWrapper<>();
        if (explicitTid != null) {
            w.eq(Party::getTenantId, explicitTid);
        }
        w.ge(Party::getCreateTime, from);
        scopeSupplier(w);
        return partyMapper.selectCount(w);
    }

    private Long countByLevel(Long explicitTid, String level) {
        LambdaQueryWrapper<Party> w = new LambdaQueryWrapper<>();
        if (explicitTid != null) {
            w.eq(Party::getTenantId, explicitTid);
        }
        w.eq(Party::getPartyLevel, level);
        scopeSupplier(w);
        return partyMapper.selectCount(w);
    }

    private Long countUnrated(Long explicitTid) {
        LambdaQueryWrapper<Party> w = new LambdaQueryWrapper<>();
        if (explicitTid != null) {
            w.eq(Party::getTenantId, explicitTid);
        }
        w.and(x -> x.isNull(Party::getPartyLevel).or().eq(Party::getPartyLevel, ""));
        scopeSupplier(w);
        return partyMapper.selectCount(w);
    }

    /** 按扩展列计数（供应商专有属性都在扩展表）；租户过滤由拦截器负责，口径与列表一致 */
    private Long countByExt(String column, int value) {
        return supplierExtMapper.selectCount(new LambdaQueryWrapper<SupplierExtEntity>()
                .apply(column + " = {0}", value));
    }

    @Override
    public R<Map<String, Object>> getStatistics() {
        return getSupplierStatistics(null);
    }

    @Override
    public R<String> uploadQualificationFile(Long id, String fileType, String fileContent) {
        try {
            Party party = partyMapper.selectById(id);
            if (party == null || !isSupplier(party)) {
                return fail("供应商不存在或已被删除");
            }
            // 文件本身的存储走通用上传链路；这里只回文件名（与既有行为一致，未接存储时不伪造 URL）
            String fileName = fileType + "_"
                    + LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".pdf";
            return R.ok("文件上传成功", fileName);
        } catch (Exception e) {
            log.error("上传供应商资质文件失败：", e);
            return fail("上传供应商资质文件失败：" + e.getMessage());
        }
    }

    // ══════════════════════════════════════════════════════════════
    // 查询条件
    // ══════════════════════════════════════════════════════════════

    private Long parseTenantId(String tenantId) {
        if (tenantId == null || tenantId.isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(tenantId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private LambdaQueryWrapper<Party> buildWrapper(SupplierQueryDTO q) {
        LambdaQueryWrapper<Party> w = new LambdaQueryWrapper<>();
        scopeSupplier(w);

        if (q.getIds() != null && !q.getIds().isEmpty()) {
            w.in(Party::getId, q.getIds());
        }
        if (StringUtils.hasText(q.getSupplierCode())) {
            w.eq(Party::getPartyCode, q.getSupplierCode());
        }
        if (StringUtils.hasText(q.getSupplierName())) {
            w.like(Party::getPartyName, q.getSupplierName());
        }
        if (StringUtils.hasText(q.getShortName())) {
            w.like(Party::getShortName, q.getShortName());
        }
        if (StringUtils.hasText(q.getCreditCode())) {
            w.eq(Party::getUnifiedCode, q.getCreditCode());
        }
        if (StringUtils.hasText(q.getCompanyAddress())) {
            w.like(Party::getAddress, q.getCompanyAddress());
        }
        // 联系人电话/邮箱落在主表 phone/email（联系人姓名的权威落点是 biz_party_contact，
        // 档案上的主联系快照在扩展表的 contact_person）
        if (StringUtils.hasText(q.getContactPhone())) {
            w.like(Party::getPhone, q.getContactPhone());
        }
        if (StringUtils.hasText(q.getContactEmail())) {
            w.like(Party::getEmail, q.getContactEmail());
        }
        if (q.getSupplierLevels() != null && !q.getSupplierLevels().isEmpty()) {
            w.in(Party::getPartyLevel, q.getSupplierLevels());
        }
        if (q.getCreateTimeStart() != null) {
            w.ge(Party::getCreateTime, q.getCreateTimeStart());
        }
        if (q.getCreateTimeEnd() != null) {
            w.le(Party::getCreateTime, q.getCreateTimeEnd());
        }
        if (q.getUpdateTimeStart() != null) {
            w.ge(Party::getUpdateTime, q.getUpdateTimeStart());
        }
        if (q.getUpdateTimeEnd() != null) {
            w.le(Party::getUpdateTime, q.getUpdateTimeEnd());
        }
        if (StringUtils.hasText(q.getCreateBy())) {
            w.eq(Party::getCreateBy, parseTenantId(q.getCreateBy()));
        }
        if (!Boolean.TRUE.equals(q.getIncludeDisabled()) && q.getPortalStatuses() == null) {
            // 历史行为：不勾「显示停用」时排除门户已禁用(2)的供应商
            w.notExists(extExistsSql("e.portal_status = 2"));
        }
        if (StringUtils.hasText(q.getKeyword())) {
            String kw = q.getKeyword();
            w.and(x -> x.like(Party::getPartyCode, kw)
                        .or().like(Party::getPartyName, kw)
                        .or().like(Party::getShortName, kw)
                        .or().like(Party::getPhone, kw)
                        .or().like(Party::getEmail, kw)
                        .or().like(Party::getAddress, kw));
        }

        // ── 以下条件全部落在扩展表 ⇒ 用 EXISTS 反查（noinSql/手写 SQL 不带租户条件，
        //    故这里显式拼 tenant_id，见记忆 insql-no-tenant-injection）──
        List<String> conds = new ArrayList<>();
        appendIn(conds, "e.supplier_type", q.getSupplierTypes());
        appendIn(conds, "e.enterprise_nature", q.getEnterpriseNatures());
        appendIn(conds, "e.cooperation_status", q.getCooperationStatuses());
        appendIn(conds, "e.certification_status", q.getCertificationStatuses());
        appendIn(conds, "e.portal_status", q.getPortalStatuses());
        appendIn(conds, "e.payment_method", q.getPaymentMethods());
        appendIn(conds, "e.transport_method", q.getTransportMethods());
        appendIn(conds, "e.invoice_type", q.getInvoiceTypes());
        if (StringUtils.hasText(q.getContactPerson())) {
            conds.add("e.contact_person LIKE '%" + q.getContactPerson().replace("'", "''") + "%'");
        }
        if (q.getMinComprehensiveScore() != null || q.getMaxComprehensiveScore() != null) {
            // 同上：按 party_id 与外层逐行关联，租户天然一致，不写死会话租户
            StringBuilder c = new StringBuilder("EXISTS (SELECT 1 FROM biz_party_performance pf "
                    + "WHERE pf.party_id = biz_party.id AND pf.deleted = 0");
            if (q.getMinComprehensiveScore() != null) {
                c.append(" AND pf.comprehensive_score >= ").append(q.getMinComprehensiveScore());
            }
            if (q.getMaxComprehensiveScore() != null) {
                c.append(" AND pf.comprehensive_score <= ").append(q.getMaxComprehensiveScore());
            }
            c.append(")");
            w.exists(c.toString());
        }
        if (!conds.isEmpty()) {
            w.exists(extExistsSql(String.join(" AND ", conds)));
        }

        if (StringUtils.hasText(q.getOrderBy())) {
            String field = camelToUnderline(q.getOrderBy());
            Set<String> allowed = Set.of("id", "party_code", "party_name", "short_name", "party_level",
                    "status", "create_time", "update_time", "credit_limit");
            if (!allowed.contains(field)) {
                log.warn("不支持的供应商排序字段: {}", field);
                field = "create_time";
            }
            w.last("ORDER BY " + field + ("asc".equalsIgnoreCase(q.getOrderDirection()) ? " ASC" : " DESC"));
        } else {
            w.orderByDesc(Party::getCreateTime);
        }
        return w;
    }

    /**
     * 扩展表 EXISTS 片段。
     *
     * <p>⚠️ 这里**故意不写 `e.tenant_id = 会话租户`**。内嵌 SQL 确实不会被子查询注入租户条件
     * （见记忆 insql-no-tenant-injection），但本 EXISTS **按 `e.party_id = biz_party.id` 与外层
     * 逐行关联** —— 扩展表 1:1 于主表，命中的那条必然是外层这一行自己的扩展行，
     * 租户天然相同；外层查询已被拦截器按会话租户过滤（超管豁免即为全局视野）。
     * 反过来写死会话租户会引入新错：超管会话租户是 1，而业务档案在别的租户，
     * 这些按属性过滤的条件会对超管**静默失效**（统计口径那种「列表 213 / 统计 2」的自相矛盾）。
     */
    private String extExistsSql(String condition) {
        return "SELECT 1 FROM " + TABLE_EXT + " e WHERE e.party_id = biz_party.id"
                + " AND e.deleted = 0"
                + (StringUtils.hasText(condition) ? " AND " + condition : "");
    }

    private void appendIn(List<String> conds, String column, List<Integer> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        conds.add(column + " IN (" + values.stream().map(String::valueOf).collect(Collectors.joining(",")) + ")");
    }

    private static String camelToUnderline(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (Character.isUpperCase(c)) {
                sb.append('_').append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ══════════════════════════════════════════════════════════════
    // 评分
    // ══════════════════════════════════════════════════════════════

    private double calculateComprehensiveScore(SupplierPerformanceDTO p) {
        double total = 0;
        double weight = 0;
        double[][] pairs = {
                {p.getQualityScore() == null ? -1 : p.getQualityScore(), 0.30},
                {p.getDeliveryScore() == null ? -1 : p.getDeliveryScore(), 0.20},
                {p.getPriceScore() == null ? -1 : p.getPriceScore(), 0.15},
                {p.getServiceScore() == null ? -1 : p.getServiceScore(), 0.15},
                {p.getTechnologyScore() == null ? -1 : p.getTechnologyScore(), 0.10},
                {p.getResponseScore() == null ? -1 : p.getResponseScore(), 0.05},
                {p.getComplianceScore() == null ? -1 : p.getComplianceScore(), 0.05},
        };
        for (double[] pr : pairs) {
            if (pr[0] >= 0) {
                total += pr[0] * pr[1];
                weight += pr[1];
            }
        }
        return weight > 0 ? total / weight : 0;
    }

    private String determinePerformanceLevel(double score) {
        if (score >= 90) {
            return "A";
        } else if (score >= 80) {
            return "B";
        } else if (score >= 70) {
            return "C";
        }
        return "D";
    }
}
