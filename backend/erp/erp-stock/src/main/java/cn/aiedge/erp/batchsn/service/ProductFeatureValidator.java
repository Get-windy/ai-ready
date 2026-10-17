package cn.aiedge.erp.batchsn.service;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.batchsn.entity.BatchNumber;
import cn.aiedge.erp.batchsn.entity.SerialNumber;
import cn.aiedge.erp.batchsn.mapper.BatchNumberMapper;
import cn.aiedge.erp.batchsn.mapper.SerialNumberMapper;
import cn.aiedge.erp.stock.entity.Product;
import cn.aiedge.erp.stock.mapper.ProductMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 商品库存特性（批次 / 保质期 / 序列号）校验器。
 *
 * <p>这些开关此前只用于系统配置页统计，不参与任何业务校验。本类负责两件事：</p>
 *
 * <ol>
 *   <li><b>库存变动校验</b>：开启了批次特性的商品，单据明细必须带批次号；
 *       开启保质期特性时，生产日期与有效期至少填一个。校验只针对**正向业务动作**
 *       （入库、出库、调拨、退货、换货、领料等），取消/回冲路径不校验，
 *       否则历史单据会因为档案后改而取消失败。</li>
 *   <li><b>关闭特性守卫</b>：商品中途关闭批次/序列号管理前，确认没有仍可用的
 *       批次库存或序列号，避免出现"特性已关、库存还在批次账里"的孤儿数据。</li>
 * </ol>
 *
 * <p><b>序列号说明</b>：本校验器只负责批次/效期强校验。序列号开关为 1 时仅记 warning，
 * 不抛异常 —— {@code erp_*_item} 明细表没有 {@code serial_no} 列，在这里做全局强校验
 * 会把退货/调拨等尚未接入序列号采集的单据一起锁死。</p>
 *
 * <p>采购入库与销售出库已由 {@code SerialCaptureService} 在库存事件之后强制采集
 * （序列号商品未传序列号即抛业务异常）；其余库存变动路径仍保持 warning。</p>
 *
 * <p><b>N+1</b>：单据循环内先用 {@link #prefetch(Collection)} 按商品 ID 集合一次查回，
 * 再调用 {@link #validateStockMovement(Product, String, LocalDate, LocalDate, String)}
 * 重载；单条场景可直接用按 ID 查询的重载。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProductFeatureValidator {

    private final ProductMapper productMapper;
    private final BatchNumberMapper batchNumberMapper;
    private final SerialNumberMapper serialNumberMapper;

    /**
     * 批量预取商品档案（单据明细循环前调用一次，避免逐行 selectById）。
     *
     * @param productIds 商品 ID 集合，允许为空
     * @return productId → Product；商品不存在/已删除时不会出现在 Map 中
     */
    public Map<Long, Product> prefetch(Collection<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> ids = productIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Product> products = productMapper.selectByIds(ids);
        if (products == null || products.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, Product> byId = new LinkedHashMap<>(products.size());
        for (Product product : products) {
            if (product != null && product.getId() != null) {
                byId.put(product.getId(), product);
            }
        }
        return byId;
    }

    /**
     * 库存变动校验（按商品 ID 查询）。
     *
     * <p>只用于单条场景；循环内请优先使用 {@link #prefetch(Collection)} +
     * {@link #validateStockMovement(Product, String, LocalDate, LocalDate, String)}。</p>
     *
     * @param productId      商品 ID；为空放行
     * @param batchNo        批次号
     * @param productionDate 生产日期
     * @param validityDate   有效期
     * @param scene          业务场景（写进异常文案，便于定位是哪张单据）
     */
    public void validateStockMovement(Long productId, String batchNo, LocalDate productionDate,
                                      LocalDate validityDate, String scene) {
        // 商品 id 为空或档案缺失时不能阻断业务：档案问题应由商品模块自己暴露，
        // 库存单据不能因为查不到商品就整体失败。
        if (productId == null) {
            return;
        }
        validateStockMovement(productMapper.selectById(productId), batchNo, productionDate, validityDate, scene);
    }

    /**
     * 库存变动校验（调用方已持有商品对象）。
     *
     * @param product        商品档案；为空放行
     * @param batchNo        批次号
     * @param productionDate 生产日期
     * @param validityDate   有效期
     * @param scene          业务场景（写进异常文案，便于定位）
     */
    public void validateStockMovement(Product product, String batchNo, LocalDate productionDate,
                                      LocalDate validityDate, String scene) {
        if (product == null) {
            return;
        }
        validateBatchNoRequired(product, batchNo, scene);
        if (isOn(product.getIsBatchExpiryManaged())
                && productionDate == null && validityDate == null) {
            throw BusinessException.badRequest("商品「" + productName(product)
                    + "」启用了保质期管理，生产日期或有效期至少填一个（可按商品保质期天数推导）（"
                    + scene + "）");
        }
        warnSerialNotCollected(product, scene);
    }

    /**
     * 仅校验批次号必填（调拨调入侧等"批次号已确定、效期允许留空"的场景）。
     */
    public void validateBatchNoRequired(Product product, String batchNo, String scene) {
        if (product == null) {
            return;
        }
        if (isBatchManaged(product) && !StringUtils.hasText(batchNo)) {
            throw BusinessException.badRequest("商品「" + productName(product)
                    + "」启用了批次管理，批次号必填（" + scene + "）");
        }
    }

    /**
     * 关闭商品特性前的库存守卫。
     *
     * <p>规则：</p>
     * <ul>
     *   <li>旧 = 1 且新 = 0（关闭 {@code is_batch_expiry_managed} 或 {@code is_batch_managed}）：
     *       {@code batch_number} 中该商品仍有可用量时拒绝；</li>
     *   <li>旧 = 1 且新 = 0（关闭 {@code is_serial_managed}）：
     *       {@code serial_number} 中仍有 AVAILABLE / IN_USE 序列号时拒绝；</li>
     *   <li>旧 = 0 且新 = 1（开启）一律允许，不回溯、不阻断；</li>
     *   <li>新值未传（null）视为不变，不比较。</li>
     * </ul>
     *
     * @param before 数据库中的旧商品档案
     * @param after  本次提交的商品档案（只关心三个开关字段）
     */
    public void assertCanDisableFeatures(Product before, Product after) {
        if (before == null || before.getId() == null || after == null) {
            return;
        }

        boolean disableBatch = isTurningOff(before.getIsBatchExpiryManaged(), after.getIsBatchExpiryManaged())
                || isTurningOff(before.getIsBatchManaged(), after.getIsBatchManaged());
        if (disableBatch) {
            assertNoAvailableBatchStock(before.getId());
        }

        if (isTurningOff(before.getIsSerialManaged(), after.getIsSerialManaged())) {
            assertNoActiveSerialNumbers(before.getId());
        }
    }

    /** 关闭批次特性前：不能还有可用批次库存。 */
    private void assertNoAvailableBatchStock(Long productId) {
        LambdaQueryWrapper<BatchNumber> countWrapper = new LambdaQueryWrapper<>();
        countWrapper.eq(BatchNumber::getProductId, productId)
                .gt(BatchNumber::getAvailableQuantity, BigDecimal.ZERO);
        Long batchCount = batchNumberMapper.selectCount(countWrapper);
        if (batchCount == null || batchCount <= 0) {
            return;
        }

        // 报错文案需要"共 X 件"，这里按同一条件只取 available_quantity 在内存汇总；
        // 不使用自定义 SQL/DML。
        LambdaQueryWrapper<BatchNumber> sumWrapper = new LambdaQueryWrapper<>();
        sumWrapper.select(BatchNumber::getAvailableQuantity)
                .eq(BatchNumber::getProductId, productId)
                .gt(BatchNumber::getAvailableQuantity, BigDecimal.ZERO);
        List<BatchNumber> rows = batchNumberMapper.selectList(sumWrapper);
        BigDecimal total = BigDecimal.ZERO;
        if (rows != null) {
            for (BatchNumber row : rows) {
                if (row != null && row.getAvailableQuantity() != null) {
                    total = total.add(row.getAvailableQuantity());
                }
            }
        }
        throw BusinessException.badRequest(String.format(
                "该商品还有 %d 个批次共 %s 件可用库存，不能关闭批次管理；请先清理/调整批次库存",
                batchCount, total.stripTrailingZeros().toPlainString()));
    }

    /** 关闭序列号特性前：不能还有可用/使用中的序列号。 */
    private void assertNoActiveSerialNumbers(Long productId) {
        LambdaQueryWrapper<SerialNumber> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SerialNumber::getProductId, productId)
                .in(SerialNumber::getSnStatus, "AVAILABLE", "IN_USE");
        Long count = serialNumberMapper.selectCount(wrapper);
        if (count != null && count > 0) {
            throw BusinessException.badRequest(String.format(
                    "该商品还有 %d 个可用/使用中的序列号，不能关闭序列号管理；请先处理序列号",
                    count));
        }
    }

    /**
     * 序列号采集的兜底提示：开关为 1 时只记 warning，绝不阻断业务。
     *
     * <p>采购入库 / 销售出库已经由 {@code SerialCaptureService} 单独强制校验；
     * 其余未接入的库存变动路径（退货、换货、调拨、其他出入库、报损报溢等）保持
     * 「只提醒、不阻断」，避免把历史单据锁死。</p>
     */
    private void warnSerialNotCollected(Product product, String scene) {
        if (isOn(product.getIsSerialManaged())) {
            log.warn("商品「{}」启用了序列号管理；本路径暂未强制采集（采购入库/销售出库除外）（{}）",
                    productName(product), scene);
        }
    }

    /** 商品是否开启批次特性（批次管理或保质期管理任一为 1）。 */
    public static boolean isBatchManaged(Product product) {
        return product != null
                && (isOn(product.getIsBatchExpiryManaged()) || isOn(product.getIsBatchManaged()));
    }

    /** 旧值 = 1、新值明确传了 0。 */
    private static boolean isTurningOff(Integer oldValue, Integer newValue) {
        return newValue != null && isOn(oldValue) && !isOn(newValue);
    }

    /** 只有 1 视为开启；null / 0 / 其它值均按关闭处理（与历史数据口径一致）。 */
    private static boolean isOn(Integer value) {
        return Integer.valueOf(1).equals(value);
    }

    /** 商品名缺失时退回编码/ID，保证异常文案仍可定位。 */
    private static String productName(Product product) {
        if (StringUtils.hasText(product.getProductName())) {
            return product.getProductName();
        }
        if (StringUtils.hasText(product.getProductCode())) {
            return product.getProductCode();
        }
        return product.getId() == null ? "未知商品" : String.valueOf(product.getId());
    }
}
