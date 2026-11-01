package cn.aiedge.erp.sale.print;

import cn.aiedge.erp.printing.spi.PrintDataProvider;
import cn.aiedge.erp.printing.support.PrintDocumentOwnership;
import cn.aiedge.erp.sale.outbound.entity.SaleOutbound;
import cn.aiedge.erp.sale.outbound.mapper.SaleOutboundMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 发货查询（dispatch → 发货查询）打印数据装配器（pageCode = ship-query）。
 *
 * <p><b>它打的就是销售出库单本身</b>：该页的行取自 {@code outboundApi}，
 * 打开打印时用的也是 `record.id`（出库单主键），所以这里**不重复实现装配逻辑**，
 * 直接委托 {@link SaleOutboundPrintDataProvider}。</p>
 *
 * <p>单独占一个 pageCode 的理由与采购收货一致：入口不同、模板要能各自演进
 * （发货查询联常想看物流与收货信息），而 pageCode 同时是模板与打印链的键。</p>
 */
@Component
@RequiredArgsConstructor
public class ShipQueryPrintDataProvider implements PrintDataProvider {

    /** 与前端 {@code <PrintDialog page-code="ship-query">} 一致 */
    public static final String PAGE_CODE = "ship-query";

    private final SaleOutboundPrintDataProvider saleOutboundProvider;
    private final SaleOutboundMapper outboundMapper;

    @Override
    public String pageCode() {
        return PAGE_CODE;
    }

    @Override
    public Map<String, Object> load(Long documentId) {
        // 本页打的是出库单：先按出库单头做归属 + 草稿校验（用本页 pageCode），再委托装配
        SaleOutbound doc = outboundMapper.selectById(documentId);
        if (doc == null) {
            return null;
        }
        PrintDocumentOwnership.assertCanPrint(PAGE_CODE, doc.getCreateBy(),
                PrintDocumentOwnership.isDraftStatus(doc.getStatus()));
        return saleOutboundProvider.load(documentId);
    }

    /**
     * 给模板设计器采样字段结构：本页打的就是销售出库单，{@link #load(Long)} 已委托给
     * {@link SaleOutboundPrintDataProvider}，采样同样委托，保证设计器字段与真实打印一致。
     *
     * <p>出库单表为空时上游返回 null，上层显示「暂无字段清单」，这属于正常分支。</p>
     */
    @Override
    public Map<String, Object> sample() {
        return saleOutboundProvider.sample();
    }

    @Override
    public String documentNo(Long documentId) {
        return saleOutboundProvider.documentNo(documentId);
    }

    /**
     * 链路打印（页面自带 dataJson、不经过 load）的归属查询。
     * 本页打的是出库单，直接按出库单头取 createBy；查不到返回 null（无归属放行）。
     */
    @Override
    public Long ownerId(Long documentId) {
        SaleOutbound doc = outboundMapper.selectById(documentId);
        return doc == null ? null : doc.getCreateBy();
    }
}
