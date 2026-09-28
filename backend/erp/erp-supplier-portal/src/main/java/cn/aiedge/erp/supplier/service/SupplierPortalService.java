package cn.aiedge.erp.supplier.service;

import cn.aiedge.erp.supplier.model.entity.SupplierPerformanceEntity;
import cn.aiedge.erp.supplier.model.entity.InquiryQuotationEntity;
import cn.aiedge.erp.supplier.model.entity.SupplierPointsRecordEntity;

import java.util.List;
import java.util.Map;

/**
 * 供应商门户服务。
 *
 * <p>⚠️ 2026-09-28 等级体系重构：原先本接口自带 5 个「供应商等级」方法（读写
 * {@code erp_supplier_level}，实体 SupplierLevelEntity）已整体移除 ——
 * 供应商等级表并入 {@code biz_supplier_grade}，归往来单位模块（erp-partner）管理，
 * 唯一入口是 {@code /api/erp/partner/supplier-grades} 与
 * {@code cn.aiedge.erp.party.service.SupplierGradeService}。
 * 同一张表不再保留第二套实体映射。
 */
public interface SupplierPortalService {

    SupplierPerformanceEntity createPerformance(SupplierPerformanceEntity performance);
    
    SupplierPerformanceEntity getPerformance(Long id);
    
    List<SupplierPerformanceEntity> getSupplierPerformances(Long supplierId);
    
    SupplierPerformanceEntity getLatestPerformance(Long supplierId, String period);
    
    Double getAveragePerformanceScore(Long supplierId);
    
    Map<String, Object> calculatePerformanceSummary(Long supplierId);
    
    InquiryQuotationEntity createInquiry(InquiryQuotationEntity inquiry);
    
    InquiryQuotationEntity getInquiry(Long id);
    
    List<InquiryQuotationEntity> getSupplierInquiries(Long supplierId);
    
    InquiryQuotationEntity submitQuotation(Long inquiryId, InquiryQuotationEntity quotation);
    
    InquiryQuotationEntity acceptQuotation(Long quotationId);
    
    InquiryQuotationEntity rejectQuotation(Long quotationId, String reason);
    
    List<InquiryQuotationEntity> getPendingInquiries();
    
    SupplierPointsRecordEntity addPoints(Long supplierId, Integer points, String reason, String ruleId);
    
    SupplierPointsRecordEntity consumePoints(Long supplierId, Integer points, String reason);
    
    Integer getTotalPoints(Long supplierId);
    
    List<SupplierPointsRecordEntity> getPointsRecords(Long supplierId);
    
    Map<String, Object> getSupplierDashboard(Long supplierId);
}