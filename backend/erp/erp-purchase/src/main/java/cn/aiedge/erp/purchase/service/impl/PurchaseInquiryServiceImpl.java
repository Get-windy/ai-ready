package cn.aiedge.erp.purchase.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.purchase.entity.PurchaseInquiry;
import cn.aiedge.erp.purchase.enums.InquiryStatus;
import cn.aiedge.erp.purchase.mapper.PurchaseInquiryMapper;
import cn.aiedge.erp.purchase.service.PurchaseInquiryService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 询价单Service实现
 */
@Service
@RequiredArgsConstructor
public class PurchaseInquiryServiceImpl implements PurchaseInquiryService {

    private final PurchaseInquiryMapper inquiryMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInquiry createInquiry(PurchaseInquiry inquiry) {
        inquiry.setInquiryNo(generateInquiryNo());
        inquiry.setStatus(InquiryStatus.DRAFT);
        inquiryMapper.insert(inquiry);
        return inquiry;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInquiry updateInquiry(Long id, PurchaseInquiry inquiry) {
        PurchaseInquiry existing = inquiryMapper.findById(id);
        if (existing == null) {
            throw BusinessException.notFound("询价单不存在");
        }
        // 只有草稿可改：已发布的询价单已经对供应商生效，改内容等于对客改口径
        requireStatus(existing, "修改", InquiryStatus.DRAFT);
        inquiry.setId(id);
        inquiryMapper.update(inquiry);
        return inquiryMapper.findById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInquiry publishInquiry(Long id) {
        PurchaseInquiry inquiry = inquiryMapper.findById(id);
        if (inquiry == null) {
            throw BusinessException.notFound("询价单不存在");
        }
        // 只有草稿可发布（原先任意状态都能置成已发布：已关闭/已取消的也能"复活"）
        requireStatus(inquiry, "发布", InquiryStatus.DRAFT);
        inquiry.setStatus(InquiryStatus.PUBLISHED);
        inquiry.setPublishDate(LocalDateTime.now());
        inquiryMapper.updateStatus(id, InquiryStatus.PUBLISHED.name(), inquiry.getPublishDate().toString());
        return inquiry;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInquiry closeInquiry(Long id) {
        return closeInquiry(id, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInquiry closeInquiry(Long id, String reason) {
        PurchaseInquiry inquiry = inquiryMapper.findById(id);
        if (inquiry == null) {
            throw BusinessException.notFound("询价单不存在");
        }
        // 已关闭/已取消/已完成不能再关闭（原先无前置校验，可反复关闭并覆盖关闭时间）
        if (InquiryStatus.CLOSED.equals(inquiry.getStatus())
                || InquiryStatus.CANCELLED.equals(inquiry.getStatus())
                || InquiryStatus.COMPLETED.equals(inquiry.getStatus())) {
            throw BusinessException.badRequest("询价单当前状态不可关闭: "
                    + inquiry.getStatus().getDescription());
        }
        inquiry.setStatus(InquiryStatus.CLOSED);
        inquiry.setCloseDate(LocalDateTime.now());
        inquiryMapper.updateStatus(id, InquiryStatus.CLOSED.name(), inquiry.getCloseDate().toString());
        return inquiry;
    }

    @Override
    public boolean canAcceptQuote(Long id) {
        PurchaseInquiry inquiry = inquiryMapper.findById(id);
        if (inquiry == null) {
            throw new IllegalArgumentException("询价单不存在");
        }
        if (!InquiryStatus.PUBLISHED.equals(inquiry.getStatus())) {
            return false;
        }
        return inquiry.getDeadlineDate() == null || inquiry.getDeadlineDate().isAfter(LocalDateTime.now());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PurchaseInquiry cancelInquiry(Long id) {
        PurchaseInquiry inquiry = inquiryMapper.findById(id);
        if (inquiry == null) {
            throw BusinessException.notFound("询价单不存在");
        }
        // 已关闭/已取消/已完成不能再取消（原先任意状态都能置成已取消）
        if (InquiryStatus.CLOSED.equals(inquiry.getStatus())
                || InquiryStatus.CANCELLED.equals(inquiry.getStatus())
                || InquiryStatus.COMPLETED.equals(inquiry.getStatus())) {
            throw BusinessException.badRequest("询价单当前状态不可取消: "
                    + inquiry.getStatus().getDescription());
        }
        inquiry.setStatus(InquiryStatus.CANCELLED);
        inquiryMapper.updateStatus(id, InquiryStatus.CANCELLED.name(), null);
        return inquiry;
    }

    @Override
    public PurchaseInquiry getInquiryById(Long id) {
        return inquiryMapper.findById(id);
    }

    @Override
    public PurchaseInquiry getInquiryByNo(String inquiryNo) {
        return inquiryMapper.findByInquiryNo(inquiryNo);
    }

    @Override
    public List<PurchaseInquiry> getAllInquiries() {
        return inquiryMapper.findAll();
    }

    @Override
    public Page<PurchaseInquiry> pageInquiries(int pageNum, int pageSize, String keyword, String status) {
        Page<PurchaseInquiry> page = new Page<>(pageNum, pageSize);
        int offset = (pageNum - 1) * pageSize;
        List<PurchaseInquiry> records = inquiryMapper.findPage(offset, pageSize, keyword, status);
        long total = inquiryMapper.countByConditions(keyword, status);
        page.setRecords(records);
        page.setTotal(total);
        return page;
    }

    @Override
    public List<PurchaseInquiry> getInquiriesByStatus(String status) {
        return inquiryMapper.findByStatus(status);
    }

    @Override
    public List<PurchaseInquiry> getInquiriesByPurchaser(Long purchaserId) {
        return inquiryMapper.findByPurchaserId(purchaserId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteInquiry(Long id) {
        PurchaseInquiry inquiry = inquiryMapper.findById(id);
        if (inquiry == null) {
            throw BusinessException.notFound("询价单不存在");
        }
        // 只有草稿可删：已发布/已决策/已生成合同的询价单是对外承诺与下游单据的依据
        requireStatus(inquiry, "删除", InquiryStatus.DRAFT);
        inquiryMapper.deleteById(id);
    }

    /** 状态前置校验：不满足就抛可读的业务异常（400），并说明当前状态 */
    private void requireStatus(PurchaseInquiry inquiry, String action, InquiryStatus expected) {
        if (!expected.equals(inquiry.getStatus())) {
            throw BusinessException.badRequest("只有" + expected.getDescription() + "状态的询价单可以" + action
                    + "，当前状态: " + (inquiry.getStatus() == null ? "未知" : inquiry.getStatus().getDescription()));
        }
    }

    @Override
    public String generateInquiryNo() {
        String prefix = "INQ";
        String datePart = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String randomPart = String.format("%04d", (int)(Math.random() * 10000));
        return prefix + datePart + randomPart;
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateQuoteCount(Long inquiryId) {
        PurchaseInquiry inquiry = inquiryMapper.findById(inquiryId);
        if (inquiry == null) {
            throw new IllegalArgumentException("询价单不存在");
        }
    }
}