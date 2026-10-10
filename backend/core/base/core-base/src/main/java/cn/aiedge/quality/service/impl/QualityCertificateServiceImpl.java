package cn.aiedge.quality.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.PageResult;
import cn.aiedge.quality.entity.QualityCertificate;
import cn.aiedge.quality.mapper.QualityCertificateMapper;
import cn.aiedge.quality.service.QualityCertificateService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

@Service
@RequiredArgsConstructor
public class QualityCertificateServiceImpl implements QualityCertificateService {

    private final QualityCertificateMapper mapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public QualityCertificate create(QualityCertificate certificate) {
        if (!StringUtils.hasText(certificate.getCertificateNo())) {
            certificate.setCertificateNo(generateCertificateNo());
        }
        mapper.insert(certificate);
        return certificate;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public QualityCertificate update(Long id, QualityCertificate certificate) {
        QualityCertificate existing = mapper.selectById(id);
        if (existing == null) {
            throw BusinessException.notFound("质量证书不存在");
        }
        // 只有草稿可改：已生效的证书是对客出证依据，已撤销的是终态
        requireDraft(existing, "修改");
        certificate.setId(id);
        mapper.updateById(certificate);
        return certificate;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        QualityCertificate existing = mapper.selectById(id);
        if (existing == null) {
            throw BusinessException.notFound("质量证书不存在");
        }
        // 只有草稿可删（原先直删：已生效/已撤销的证书也删得掉）
        requireDraft(existing, "删除");
        mapper.deleteById(id);
    }

    /** 证书状态：0-草稿 1-已生效 2-已过期 3-已撤销 */
    private void requireDraft(QualityCertificate certificate, String action) {
        Integer status = certificate.getStatus();
        if (status != null && status != 0) {
            throw BusinessException.badRequest("只有草稿状态的质量证书可以" + action
                    + "，当前状态: " + certificateStatusText(status));
        }
    }

    private String certificateStatusText(Integer status) {
        return switch (status) {
            case 0 -> "草稿";
            case 1 -> "已生效";
            case 2 -> "已过期";
            case 3 -> "已撤销";
            default -> "未知(" + status + ")";
        };
    }

    @Override
    public PageResult<QualityCertificate> page(Integer pageNum, Integer pageSize,
                                                String productName, String batchNo,
                                                String result, String startDate, String endDate) {
        LambdaQueryWrapper<QualityCertificate> wrapper = new LambdaQueryWrapper<>();
        wrapper.like(StringUtils.hasText(productName), QualityCertificate::getProductName, productName);
        wrapper.like(StringUtils.hasText(batchNo), QualityCertificate::getBatchNo, batchNo);
        wrapper.eq(StringUtils.hasText(result), QualityCertificate::getResult, result);

        if (StringUtils.hasText(startDate)) {
            wrapper.ge(QualityCertificate::getInspectionDate, LocalDate.parse(startDate));
        }
        if (StringUtils.hasText(endDate)) {
            wrapper.le(QualityCertificate::getInspectionDate, LocalDate.parse(endDate));
        }

        wrapper.orderByDesc(QualityCertificate::getCreateTime).orderByDesc(QualityCertificate::getId);

        Page<QualityCertificate> page = mapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), pageNum, pageSize);
    }

    @Override
    public QualityCertificate get(Long id) {
        return mapper.selectById(id);
    }

    /**
     * 生成证书编号: COA-yyyyMMdd-xxxx
     */
    private String generateCertificateNo() {
        String datePart = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        int randomPart = ThreadLocalRandom.current().nextInt(1000, 9999);
        return "COA-" + datePart + "-" + randomPart;
    }
}
