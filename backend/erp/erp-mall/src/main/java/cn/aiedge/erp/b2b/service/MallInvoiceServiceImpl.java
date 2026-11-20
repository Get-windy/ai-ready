package cn.aiedge.erp.b2b.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.b2b.dao.ErpSaleOrderMall;
import cn.aiedge.erp.b2b.dto.InvoiceCreateRequest;
import cn.aiedge.erp.b2b.dto.InvoiceDTO;
import cn.aiedge.erp.b2b.dto.PageResult;
import cn.aiedge.erp.b2b.mapper.MallInvoiceRequestMapper;
import cn.aiedge.erp.b2b.model.MallInvoiceRequest;
import cn.aiedge.erp.b2b.support.MallBuyerOrderGuard;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 商城发票申请实现（最小闭环）。
 *
 * <p>只登记开票要素：不调用税控系统、不生成发票文件、不改变订单状态。
 * 开票金额由服务端按订单总额写入（{@code erp_sale_order.total_amount}），
 * 请求体中的任何金额字段都不会被采信。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MallInvoiceServiceImpl implements MallInvoiceService {

    private static final String STATUS_PENDING = "PENDING";
    private static final String TYPE_NORMAL = "NORMAL";
    private static final String TYPE_SPECIAL = "SPECIAL";
    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_TAX_NO_LENGTH = 50;
    private static final int MAX_BANK_ACCOUNT_LENGTH = 100;
    private static final int MAX_ADDRESS_PHONE_LENGTH = 200;
    private static final int MAX_EMAIL_LENGTH = 100;

    /** 宽松的邮箱格式校验：只要求「本地部分@域名.后缀」，不做 RFC 全量校验。 */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final MallInvoiceRequestMapper invoiceMapper;
    private final MallBuyerOrderGuard orderGuard;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InvoiceDTO create(InvoiceCreateRequest request) {
        if (request == null) {
            throw BusinessException.badRequest("请求参数不能为空");
        }

        String invoiceType = trim(request.getInvoiceType()).toUpperCase(Locale.ROOT);
        if (!TYPE_NORMAL.equals(invoiceType) && !TYPE_SPECIAL.equals(invoiceType)) {
            throw BusinessException.badRequest("请选择发票类型（普通发票或专用发票）");
        }

        String title = trim(request.getTitle());
        if (title.isEmpty()) {
            throw BusinessException.badRequest("请填写发票抬头");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw BusinessException.badRequest("发票抬头不能超过 " + MAX_TITLE_LENGTH + " 字");
        }

        String taxNo = trim(request.getTaxNo());
        if (TYPE_SPECIAL.equals(invoiceType) && taxNo.isEmpty()) {
            throw BusinessException.badRequest("专用发票需要填写纳税人识别号");
        }
        if (taxNo.length() > MAX_TAX_NO_LENGTH) {
            throw BusinessException.badRequest("纳税人识别号不能超过 " + MAX_TAX_NO_LENGTH + " 字");
        }

        String bankAccount = trim(request.getBankAccount());
        if (bankAccount.length() > MAX_BANK_ACCOUNT_LENGTH) {
            throw BusinessException.badRequest("开户行及账号不能超过 " + MAX_BANK_ACCOUNT_LENGTH + " 字");
        }

        String addressPhone = trim(request.getAddressPhone());
        if (addressPhone.length() > MAX_ADDRESS_PHONE_LENGTH) {
            throw BusinessException.badRequest("地址电话不能超过 " + MAX_ADDRESS_PHONE_LENGTH + " 字");
        }

        String email = trim(request.getEmail());
        if (email.isEmpty()) {
            throw BusinessException.badRequest("请填写接收发票的邮箱");
        }
        if (email.length() > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(email).matches()) {
            throw BusinessException.badRequest("邮箱格式不正确");
        }

        ErpSaleOrderMall order = orderGuard.requireMyOrder(request.getOrderId());
        if (!orderGuard.isApplicableStatus(order.getStatus())) {
            throw BusinessException.badRequest("该订单当前状态不支持申请开票");
        }

        MallInvoiceRequest entity = new MallInvoiceRequest();
        entity.setTenantId(orderGuard.currentTenantId());
        entity.setOrderId(order.getId());
        entity.setOrderNo(order.getOrderNo());
        entity.setBuyerId(orderGuard.currentBuyerId());
        entity.setInvoiceType(invoiceType);
        entity.setTitle(title);
        entity.setTaxNo(taxNo.isEmpty() ? null : taxNo);
        entity.setBankAccount(bankAccount.isEmpty() ? null : bankAccount);
        entity.setAddressPhone(addressPhone.isEmpty() ? null : addressPhone);
        entity.setEmail(email);
        // 金额只取订单真实值，忽略任何前端传值
        entity.setAmount(order.getTotalAmount() == null ? BigDecimal.ZERO : order.getTotalAmount());
        // 不伪造后续状态：提交即 PENDING，由后台开票流程推进
        entity.setStatus(STATUS_PENDING);

        invoiceMapper.insert(entity);
        log.info("商城发票申请已提交: id={}, orderNo={}, type={}, amount={}",
                entity.getId(), entity.getOrderNo(), invoiceType, entity.getAmount());
        return toDTO(entity);
    }

    @Override
    public PageResult<InvoiceDTO> list(int page, int size, String status) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);

        LambdaQueryWrapper<MallInvoiceRequest> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(MallInvoiceRequest::getTenantId, orderGuard.currentTenantId())
                .eq(MallInvoiceRequest::getBuyerId, orderGuard.currentBuyerId())
                .eq(MallInvoiceRequest::getDeleted, 0);
        String normalizedStatus = trim(status).toUpperCase(Locale.ROOT);
        if (!normalizedStatus.isEmpty()) {
            wrapper.eq(MallInvoiceRequest::getStatus, normalizedStatus);
        }
        wrapper.orderByDesc(MallInvoiceRequest::getCreatedAt).orderByDesc(MallInvoiceRequest::getId);

        IPage<MallInvoiceRequest> result = invoiceMapper.selectPage(new Page<>(safePage, safeSize), wrapper);

        PageResult<InvoiceDTO> pageResult = new PageResult<>();
        pageResult.setRecords(result.getRecords().stream().map(this::toDTO).toList());
        pageResult.setTotal(result.getTotal());
        pageResult.setPage((int) result.getCurrent());
        pageResult.setSize((int) result.getSize());
        return pageResult;
    }

    @Override
    public InvoiceDTO getDetail(Long id) {
        if (id == null) {
            throw BusinessException.badRequest("发票申请ID不能为空");
        }
        MallInvoiceRequest entity = invoiceMapper.selectById(id);
        if (entity == null) {
            throw BusinessException.notFound("发票申请不存在: " + id);
        }
        if (!Objects.equals(entity.getBuyerId(), orderGuard.currentBuyerId())
                || !Objects.equals(entity.getTenantId(), orderGuard.currentTenantId())) {
            throw BusinessException.forbidden("无权查看该发票申请");
        }
        return toDTO(entity);
    }

    private InvoiceDTO toDTO(MallInvoiceRequest entity) {
        InvoiceDTO dto = new InvoiceDTO();
        dto.setId(entity.getId());
        dto.setOrderId(entity.getOrderId());
        dto.setOrderNo(entity.getOrderNo());
        dto.setInvoiceType(entity.getInvoiceType());
        dto.setTitle(entity.getTitle());
        dto.setTaxNo(entity.getTaxNo());
        dto.setBankAccount(entity.getBankAccount());
        dto.setAddressPhone(entity.getAddressPhone());
        dto.setEmail(entity.getEmail());
        dto.setAmount(entity.getAmount());
        dto.setStatus(entity.getStatus());
        dto.setCreatedAt(entity.getCreatedAt());
        return dto;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
