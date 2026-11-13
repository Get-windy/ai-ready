package cn.aiedge.trade.entity;

import cn.aiedge.base.entity.BaseEntity;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 外部渠道商品/SKU 映射。
 *
 * <p>本地 {@code sku_code} 与平台商品 ID / SKU ID 的双向映射：外部订单入库时按平台 ID
 * 找本地商品；库存/价格/上下架推送时按本地 SKU 找平台 ID。没有它就只能拿「商家编码」
 * 猜商品，猜错会把库存推到别的商品上。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("external_sku_mapping")
public class ExternalSkuMapping extends BaseEntity {

    /** 渠道编码（TAOBAO / JD / PDD ...） */
    private String channelCode;

    /** 本地商品 SKU（erp_product.sku） */
    private String skuCode;

    /** 平台商品 ID（淘宝 num_iid） */
    private String externalProductId;

    /** 平台 SKU ID（淘宝 sku_id），单品可为空 */
    private String externalSkuId;
}
