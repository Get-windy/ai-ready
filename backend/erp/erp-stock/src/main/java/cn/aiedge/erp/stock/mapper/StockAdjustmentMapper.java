package cn.aiedge.erp.stock.mapper;

import cn.aiedge.erp.stock.entity.StockAdjustment;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 库存调整单 Mapper。
 *
 * <p>⚠️ 必须放在 {@code cn.aiedge.**.mapper} 包下：本仓用的是**显式**
 * {@code @MapperScan("cn.aiedge.**.mapper")}（见 AiReadyApplication），放错包 = 整仓起不来。</p>
 */
@Mapper
public interface StockAdjustmentMapper extends BaseMapper<StockAdjustment> {
}
