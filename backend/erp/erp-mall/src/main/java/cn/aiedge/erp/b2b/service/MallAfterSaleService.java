package cn.aiedge.erp.b2b.service;

import cn.aiedge.erp.b2b.dto.AfterSaleCreateRequest;
import cn.aiedge.erp.b2b.dto.AfterSaleDTO;
import cn.aiedge.erp.b2b.dto.PageResult;

/**
 * 商城买家售后申请。
 */
public interface MallAfterSaleService {

    /** 提交售后申请；状态由服务端写为 PENDING 并原样返回。 */
    AfterSaleDTO create(AfterSaleCreateRequest request);

    /** 当前买家的售后申请分页列表。 */
    PageResult<AfterSaleDTO> list(int page, int size, String status);

    /** 当前买家的售后申请详情。 */
    AfterSaleDTO getDetail(Long id);
}
