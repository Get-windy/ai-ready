package cn.aiedge.erp.purchase.spi;

import cn.aiedge.base.purchase.PurchaseOrderPriceProvider;
import cn.aiedge.erp.purchase.entity.PurchaseOrderItem;
import cn.aiedge.erp.purchase.mapper.PurchaseOrderItemMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@link PurchaseOrderPriceProvider} 在采购模块侧的唯一实现。
 *
 * <p>用途：WMS 收货确认时兜底解析采购订单行单价，作为收货明细未携带成本时的取值来源
 * （审计 A2 / D-5「采购成本进库存」的最后一段）。</p>
 *
 * <p>取价口径与 ERP 采购入库侧 {@code PurchaseInboundServiceImpl.resolveInboundCost} 对齐：
 * 只认「不含税单价」{@code unit_price}，且仅当为正数时有效；0 与 NULL 一律视为"无可靠成本"，
 * 返回 {@code null} 交给库存侧保持原单价 —— 绝不返回 0 参与移动加权。</p>
 *
 * <p>同一订单同一商品可能存在多行（历史数据允许重复商品行），按行号取第一条有正价的行。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseOrderPriceProviderImpl implements PurchaseOrderPriceProvider {

    private final PurchaseOrderItemMapper purchaseOrderItemMapper;

    @Override
    public BigDecimal resolveUnitPrice(Long purchaseOrderId, Long productId) {
        if (purchaseOrderId == null || productId == null) {
            return null;
        }
        try {
            LambdaQueryWrapper<PurchaseOrderItem> wrapper = new LambdaQueryWrapper<>();
            wrapper.eq(PurchaseOrderItem::getOrderId, purchaseOrderId)
                    .eq(PurchaseOrderItem::getProductId, productId)
                    .orderByAsc(PurchaseOrderItem::getLineNo);
            List<PurchaseOrderItem> items = purchaseOrderItemMapper.selectList(wrapper);
            for (PurchaseOrderItem item : items) {
                if (item.getUnitPrice() != null && item.getUnitPrice().compareTo(BigDecimal.ZERO) > 0) {
                    return item.getUnitPrice();
                }
            }
            return null;
        } catch (Exception e) {
            // 读价失败不阻断收货：降级为"无成本"，库存侧数量照增、单价保持不动
            log.warn("解析采购订单行单价失败(降级为无成本): orderId={}, productId={}", purchaseOrderId, productId, e);
            return null;
        }
    }
}
