package cn.aiedge.erp.b2b.service;

import cn.aiedge.erp.b2b.dto.InvoiceCreateRequest;
import cn.aiedge.erp.b2b.dto.InvoiceDTO;
import cn.aiedge.erp.b2b.dto.PageResult;

/**
 * 商城买家发票申请。
 */
public interface MallInvoiceService {

    /** 提交发票申请；金额取订单真实总额，状态由服务端写为 PENDING。 */
    InvoiceDTO create(InvoiceCreateRequest request);

    /** 当前买家的发票申请分页列表。 */
    PageResult<InvoiceDTO> list(int page, int size, String status);

    /** 当前买家的发票申请详情。 */
    InvoiceDTO getDetail(Long id);
}
