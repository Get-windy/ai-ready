package cn.aiedge.erp.supplier.service.impl;

import cn.aiedge.erp.party.entity.SupplierGrade;
import cn.aiedge.erp.party.service.SupplierGradeService;
import cn.aiedge.erp.supplier.mapper.*;
import cn.aiedge.erp.supplier.model.entity.*;
import cn.aiedge.erp.supplier.service.SupplierPortalService;
import cn.aiedge.common.core.utils.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@RequiredArgsConstructor
public class SupplierPortalServiceImpl implements SupplierPortalService {

    // 供应商等级 2026-09-28 已迁到 biz_supplier_grade（erp-partner 管理）：
    // 本类不再持有 levelMapper，等级相关端点委托 cn.aiedge.erp.party.service.SupplierGradeService。
    private final SupplierGradeService supplierGradeService;
    private final SupplierPerformanceMapper performanceMapper;
    private final InquiryQuotationMapper inquiryQuotationMapper;
    private final SupplierPointsRecordMapper pointsRecordMapper;

    private String getCurrentTenantId() {
        return SecurityUtils.getTenantId();
    }

    /**
     * 绩效/积分两张表的 {@code tenant_id} 在 V11.543.0 已由 varchar 改为 BIGINT
     *（否则租户拦截器注入 Long 会撞「character varying = bigint」类型错误），
     * 故这两张表相关的查询/写入一律用 Long 形态的租户 id。
     */
    private Long getCurrentTenantIdLong() {
        try {
            return Long.valueOf(getCurrentTenantId());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String getCurrentUserId() {
        return SecurityUtils.getUserId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SupplierPerformanceEntity createPerformance(SupplierPerformanceEntity performance) {
        performance.setTenantId(getCurrentTenantIdLong());
        performance.setCreateTime(LocalDateTime.now());
        performance.setCreateBy(getCurrentUserId());
        performance.setEvaluationDate(LocalDateTime.now());
        performance.setDeleted(0);
        performance.setVersion(1);
        
        Double comprehensiveScore = calculateComprehensiveScore(performance);
        performance.setComprehensiveScore(comprehensiveScore);

        // 等级命中改为查 biz_supplier_grade（SupplierGrade.gradeName）
        SupplierGrade level = comprehensiveScore == null ? null
                : supplierGradeService.getGradeByScore(BigDecimal.valueOf(comprehensiveScore));
        if (level != null) {
            performance.setPerformanceLevel(level.getGradeName());
        }

        performanceMapper.insert(performance);
        return performance;
    }
    
    private Double calculateComprehensiveScore(SupplierPerformanceEntity performance) {
        double total = 0;
        int count = 0;
        
        if (performance.getQualityScore() != null) { total += performance.getQualityScore() * 0.3; count++; }
        if (performance.getDeliveryScore() != null) { total += performance.getDeliveryScore() * 0.2; count++; }
        if (performance.getPriceScore() != null) { total += performance.getPriceScore() * 0.15; count++; }
        if (performance.getServiceScore() != null) { total += performance.getServiceScore() * 0.15; count++; }
        if (performance.getTechnologyScore() != null) { total += performance.getTechnologyScore() * 0.1; count++; }
        if (performance.getResponseScore() != null) { total += performance.getResponseScore() * 0.05; count++; }
        if (performance.getComplianceScore() != null) { total += performance.getComplianceScore() * 0.05; count++; }
        
        return count > 0 ? total : 0;
    }
    
    @Override
    public SupplierPerformanceEntity getPerformance(Long id) {
        return performanceMapper.selectById(id);
    }
    
    @Override
    public List<SupplierPerformanceEntity> getSupplierPerformances(Long supplierId) {
        return performanceMapper.findBySupplierId(getCurrentTenantIdLong(), supplierId);
    }
    
    @Override
    public SupplierPerformanceEntity getLatestPerformance(Long supplierId, String period) {
        return performanceMapper.findLatestByPeriod(getCurrentTenantIdLong(), supplierId, period);
    }
    
    @Override
    public Double getAveragePerformanceScore(Long supplierId) {
        return performanceMapper.getAverageScore(getCurrentTenantIdLong(), supplierId);
    }
    
    @Override
    public Map<String, Object> calculatePerformanceSummary(Long supplierId) {
        Map<String, Object> summary = new HashMap<>();
        
        List<SupplierPerformanceEntity> performances = getSupplierPerformances(supplierId);
        
        if (performances.isEmpty()) {
            summary.put("totalEvaluations", 0);
            summary.put("averageScore", 0);
            return summary;
        }
        
        double avgQuality = performances.stream().filter(p -> p.getQualityScore() != null).mapToDouble(SupplierPerformanceEntity::getQualityScore).average().orElse(0);
        double avgDelivery = performances.stream().filter(p -> p.getDeliveryScore() != null).mapToDouble(SupplierPerformanceEntity::getDeliveryScore).average().orElse(0);
        double avgPrice = performances.stream().filter(p -> p.getPriceScore() != null).mapToDouble(SupplierPerformanceEntity::getPriceScore).average().orElse(0);
        double avgService = performances.stream().filter(p -> p.getServiceScore() != null).mapToDouble(SupplierPerformanceEntity::getServiceScore).average().orElse(0);
        double avgComprehensive = performances.stream().filter(p -> p.getComprehensiveScore() != null).mapToDouble(SupplierPerformanceEntity::getComprehensiveScore).average().orElse(0);
        
        summary.put("totalEvaluations", performances.size());
        summary.put("averageQualityScore", avgQuality);
        summary.put("averageDeliveryScore", avgDelivery);
        summary.put("averagePriceScore", avgPrice);
        summary.put("averageServiceScore", avgService);
        summary.put("averageComprehensiveScore", avgComprehensive);
        summary.put("currentLevel", performances.get(0).getPerformanceLevel());
        
        return summary;
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public InquiryQuotationEntity createInquiry(InquiryQuotationEntity inquiry) {
        inquiry.setTenantId(getCurrentTenantId());
        inquiry.setInquiryNo(generateInquiryNo());
        inquiry.setCreateTime(LocalDateTime.now());
        inquiry.setCreateBy(getCurrentUserId());
        inquiry.setInquirySentDate(LocalDateTime.now());
        inquiry.setInquiryStatus(1);
        inquiry.setQuotationStatus(0);
        inquiry.setStatus(1);
        inquiry.setDeleted(0);
        inquiry.setVersion(1);
        
        inquiryQuotationMapper.insert(inquiry);
        return inquiry;
    }
    
    private String generateInquiryNo() {
        return "INQ" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
    }
    
    private String generateQuotationNo() {
        return "QUO" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
    }
    
    @Override
    public InquiryQuotationEntity getInquiry(Long id) {
        return inquiryQuotationMapper.selectById(id);
    }
    
    @Override
    public List<InquiryQuotationEntity> getSupplierInquiries(Long supplierId) {
        return inquiryQuotationMapper.findBySupplierId(getCurrentTenantId(), supplierId);
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public InquiryQuotationEntity submitQuotation(Long inquiryId, InquiryQuotationEntity quotation) {
        InquiryQuotationEntity inquiry = inquiryQuotationMapper.selectById(inquiryId);
        if (inquiry == null) {
            throw new RuntimeException("询价单不存在");
        }
        
        inquiry.setQuotationNo(generateQuotationNo());
        inquiry.setQuotationPrice(quotation.getQuotationPrice());
        inquiry.setQuotationQuantity(quotation.getQuotationQuantity());
        inquiry.setQuotationTotalAmount(quotation.getQuotationPrice().multiply(quotation.getQuotationQuantity()));
        inquiry.setQuotationValidityPeriod(quotation.getQuotationValidityPeriod());
        inquiry.setQuotationRemark(quotation.getQuotationRemark());
        inquiry.setQuotationAttachments(quotation.getQuotationAttachments());
        inquiry.setQuotationDate(LocalDateTime.now());
        inquiry.setQuotationStatus(1);
        inquiry.setUpdateTime(LocalDateTime.now());
        inquiry.setUpdateBy(getCurrentUserId());
        
        inquiryQuotationMapper.updateById(inquiry);
        return inquiry;
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public InquiryQuotationEntity acceptQuotation(Long quotationId) {
        InquiryQuotationEntity quotation = inquiryQuotationMapper.selectById(quotationId);
        if (quotation == null) {
            throw new RuntimeException("报价单不存在");
        }
        
        quotation.setQuotationStatus(2);
        quotation.setInquiryStatus(3);
        quotation.setInquiryConfirmedDate(LocalDateTime.now());
        quotation.setUpdateTime(LocalDateTime.now());
        quotation.setUpdateBy(getCurrentUserId());
        
        inquiryQuotationMapper.updateById(quotation);
        return quotation;
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public InquiryQuotationEntity rejectQuotation(Long quotationId, String reason) {
        InquiryQuotationEntity quotation = inquiryQuotationMapper.selectById(quotationId);
        if (quotation == null) {
            throw new RuntimeException("报价单不存在");
        }
        
        quotation.setQuotationStatus(3);
        quotation.setQuotationRemark(reason);
        quotation.setUpdateTime(LocalDateTime.now());
        quotation.setUpdateBy(getCurrentUserId());
        
        inquiryQuotationMapper.updateById(quotation);
        return quotation;
    }
    
    @Override
    public List<InquiryQuotationEntity> getPendingInquiries() {
        return inquiryQuotationMapper.findByInquiryStatus(getCurrentTenantId(), 1);
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public SupplierPointsRecordEntity addPoints(Long supplierId, Integer points, String reason, String ruleId) {
        SupplierPointsRecordEntity record = new SupplierPointsRecordEntity();
        record.setTenantId(getCurrentTenantIdLong());
        record.setSupplierId(supplierId);
        record.setPointsAmount(new BigDecimal(points));
        record.setRecordType("EARN");
        record.setRecordDescription(reason);
        record.setRuleCode(ruleId);
        record.setRecordDate(LocalDateTime.now());
        record.setEffectiveTime(LocalDateTime.now());
        record.setCreatedTime(LocalDateTime.now());
        record.setCreatedBy(getCurrentUserId());
        record.setApprovalStatus("APPROVED");
        record.setDeleted(0);
        record.setVersion(1);
        
        pointsRecordMapper.insert(record);
        return record;
    }
    
    @Override
    @Transactional(rollbackFor = Exception.class)
    public SupplierPointsRecordEntity consumePoints(Long supplierId, Integer points, String reason) {
        BigDecimal totalPoints = getTotalPointsAsBigDecimal(supplierId);
        if (totalPoints.compareTo(new BigDecimal(points)) < 0) {
            throw new RuntimeException("积分不足");
        }
        
        SupplierPointsRecordEntity record = new SupplierPointsRecordEntity();
        record.setTenantId(getCurrentTenantIdLong());
        record.setSupplierId(supplierId);
        record.setPointsAmount(new BigDecimal(-points));
        record.setRecordType("CONSUME");
        record.setRecordDescription(reason);
        record.setRecordDate(LocalDateTime.now());
        record.setEffectiveTime(LocalDateTime.now());
        record.setCreatedTime(LocalDateTime.now());
        record.setCreatedBy(getCurrentUserId());
        record.setApprovalStatus("APPROVED");
        record.setDeleted(0);
        record.setVersion(1);
        
        pointsRecordMapper.insert(record);
        return record;
    }
    
    private BigDecimal getTotalPointsAsBigDecimal(Long supplierId) {
        return new BigDecimal(getTotalPoints(supplierId));
    }
    
    @Override
    public Integer getTotalPoints(Long supplierId) {
        List<SupplierPointsRecordEntity> records = pointsRecordMapper.findBySupplierId(getCurrentTenantIdLong(), supplierId);
        
        BigDecimal total = BigDecimal.ZERO;
        for (SupplierPointsRecordEntity record : records) {
            if (record.getPointsAmount() != null) {
                total = total.add(record.getPointsAmount());
            }
        }
        
        return total.intValue();
    }
    
    @Override
    public List<SupplierPointsRecordEntity> getPointsRecords(Long supplierId) {
        return pointsRecordMapper.findBySupplierId(getCurrentTenantIdLong(), supplierId);
    }
    
    @Override
    public Map<String, Object> getSupplierDashboard(Long supplierId) {
        Map<String, Object> dashboard = new HashMap<>();
        
        dashboard.put("performanceSummary", calculatePerformanceSummary(supplierId));
        dashboard.put("totalPoints", getTotalPoints(supplierId));
        
        List<InquiryQuotationEntity> inquiries = getSupplierInquiries(supplierId);
        dashboard.put("totalInquiries", inquiries.size());
        dashboard.put("pendingInquiries", inquiries.stream().filter(i -> i.getInquiryStatus() == 1).count());
        dashboard.put("acceptedQuotations", inquiries.stream().filter(i -> i.getQuotationStatus() == 2).count());
        
        return dashboard;
    }
}