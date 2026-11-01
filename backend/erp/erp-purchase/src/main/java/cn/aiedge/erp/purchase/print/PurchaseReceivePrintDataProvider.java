package cn.aiedge.erp.purchase.print;

import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import cn.aiedge.erp.purchase.entity.PurchaseOrder;
import cn.aiedge.erp.purchase.mapper.PurchaseOrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 采购收货（dispatch → 采购收货）打印数据装配器（pageCode = purchase-receive）。
 *
 * <p><b>它打的就是采购订单本身</b>，不是另建的一张收货单：该页的文案是「请先勾选要打印的采购订单」，
 * 打印成功后回写的也是采购订单的打印次数。所以这里**不重复实现装配逻辑**，
 * 直接委托 {@link PurchaseOrderPrintDataProvider}（《功能/模块不重复开发》）。</p>
 *
 * <p>之所以仍要单独一个 pageCode：入口不同、模板可以各自演进（收货联常常要突出"应收数量/已收数量"），
 * 而 pageCode 同时是模板与打印链的键，不能两个入口共用一个。</p>
 */
@Component
@RequiredArgsConstructor
public class PurchaseReceivePrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="purchase-receive">} 一致 */
    public static final String PAGE_CODE = "purchase-receive";

    private final PurchaseOrderPrintDataProvider purchaseOrderProvider;
    private final PurchaseOrderMapper orderMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        // 本页打的是采购订单：先按订单头做归属 + 草稿校验（用本页 pageCode），再委托装配
        PurchaseOrder order = orderMapper.selectById(documentId);
        if (order == null) {
            return null;
        }
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, order.getCreateBy(),
                PrintDocumentOwnership.isDraftStatus(order.getStatus()));
        return purchaseOrderProvider.load(documentId);
    }

    @Override
    public String documentNo(Long documentId) {
        return purchaseOrderProvider.documentNo(documentId);
    }

    /**
     * 采样一份打印数据，供模板设计器列出该页面可引用的字段名与类型。
     *
     * <p>本页打的就是采购订单（{@link #load(Long)} 也是委托给订单装配器的），
     * 所以采样同样委托，保证两个 pageCode 的字段清单完全一致。
     * 订单表为空或采样失败时返回 null（上层显示「暂无字段清单」），不抛异常。</p>
     */
    @Override
    public Map<String, Object> sample() {
        return purchaseOrderProvider.sample();
    }

    /**
     * 链路打印（页面自带 dataJson、不经过 load）的归属查询。
     * 本页打的是采购订单，直接按订单头取 createBy；查不到返回 null（无归属放行）。
     */
    @Override
    public Long ownerId(Long documentId) {
        PurchaseOrder order = orderMapper.selectById(documentId);
        return order == null ? null : order.getCreateBy();
    }
}
