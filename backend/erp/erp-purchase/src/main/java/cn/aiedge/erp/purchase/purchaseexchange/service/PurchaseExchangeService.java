package cn.aiedge.erp.purchase.purchaseexchange.service;

import cn.aiedge.erp.purchase.purchaseexchange.entity.ExchangeApprovalRecord;
import cn.aiedge.erp.purchase.purchaseexchange.entity.PurchaseExchange;
import cn.aiedge.erp.purchase.purchaseexchange.entity.PurchaseExchangeItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;
import java.util.Map;

public interface PurchaseExchangeService extends IService<PurchaseExchange> {

    Page<PurchaseExchange> pageList(String keyword, Long supplierId, Integer status, Integer exchangeType,
                                    String startDate, String endDate, int pageNum, int pageSize);

    Page<PurchaseExchange> pageListExtended(Map<String, Object> params, int pageNum, int pageSize);

    List<PurchaseExchange> exportList(String keyword, Long supplierId, Integer status, Integer exchangeType,
                                      String startDate, String endDate);

    String generateExchangeNo();

    PurchaseExchange createExchange(PurchaseExchange exchange, List<PurchaseExchangeItem> items);

    PurchaseExchange updateExchange(Long id, PurchaseExchange exchange, List<PurchaseExchangeItem> items);

    PurchaseExchange submitForApproval(Long id);

    PurchaseExchange approve(Long id, Long approverId, String approvedByName, String remark);

    PurchaseExchange reject(Long id, String remark);

    PurchaseExchange cancel(Long id, String reason);

    PurchaseExchange complete(Long id);

    void print(Long id);

    void batchPrint(List<Long> ids);

    List<PurchaseExchangeItem> getItems(Long exchangeId);

    List<ExchangeApprovalRecord> getApprovalRecords(Long exchangeId);

    Map<String, Object> getTracking(Long exchangeId);

    /**
     * 删除换货单（仅草稿可删，级联软删明细）。
     * Controller 原先直接 removeById，非草稿单据也能被删。
     */
    void deleteExchange(Long id);

    /**
     * 批量删除换货单（逐个走 {@link #deleteExchange(Long)}，同一事务）
     *
     * @return 是否有单据被删除（空集合返回 false，与 MyBatis-Plus 原行为一致）
     */
    boolean deleteExchanges(java.util.List<Long> ids);
}
