package cn.aiedge.erp.finance.service.impl;

import cn.aiedge.erp.finance.mapper.FinanceReportMapper;
import cn.aiedge.erp.finance.model.entity.FinanceReport;
import cn.aiedge.erp.finance.service.FinanceReportService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 财务报表Service实现类
 */
@Service
public class FinanceReportServiceImpl implements FinanceReportService {

    @Autowired
    private FinanceReportMapper financeReportMapper;

    @Override
    public boolean generateReport(Integer reportType, String reportPeriod) {
        FinanceReport report = new FinanceReport();
        report.setReportNo("REPORT_" + LocalDateTime.now().toEpochSecond(ZoneOffset.UTC));
        report.setReportType(reportType);
        report.setReportPeriod(reportPeriod);
        report.setStatus(1);
        report.setGeneratedBy("system");
        report.setGeneratedAt(LocalDateTime.now());

        financeReportMapper.insert(report);
        return true;
    }

    @Override
    public List<FinanceReport> listReports(Integer reportType, String reportPeriod, Integer status) {
        // 三个筛选条件应同时生效。原先是 else-if 链：同时传 reportType+status 时
        // status 被静默忽略，前端会以为筛选生效了。
        return financeReportMapper.selectList(new LambdaQueryWrapper<FinanceReport>()
                .eq(reportType != null, FinanceReport::getReportType, reportType)
                .eq(reportPeriod != null && !reportPeriod.isBlank(),
                        FinanceReport::getReportPeriod, reportPeriod)
                .eq(status != null, FinanceReport::getStatus, status)
                .orderByDesc(FinanceReport::getGeneratedAt));
    }

    @Override
    public FinanceReport getReportDetail(String reportNo) {
        return financeReportMapper.findByReportNo(reportNo);
    }

    @Override
    public boolean approveReport(String reportNo, String approvedBy) {
        FinanceReport report = financeReportMapper.findByReportNo(reportNo);
        if (report == null) {
            return false;
        }
        report.setStatus(2);
        report.setApprovedBy(approvedBy);
        report.setApprovedAt(LocalDateTime.now());
        financeReportMapper.updateById(report);
        return true;
    }

    @Override
    public boolean deleteDraftReport(String reportNo) {
        FinanceReport report = financeReportMapper.findByReportNo(reportNo);
        if (report == null || report.getStatus() != 0) {
            return false;
        }
        report.setDeletedFlag(1);
        financeReportMapper.updateById(report);
        return true;
    }
}
