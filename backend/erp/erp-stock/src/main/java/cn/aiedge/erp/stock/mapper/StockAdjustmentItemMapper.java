package cn.aiedge.erp.stock.mapper;

import cn.aiedge.erp.stock.entity.StockAdjustmentItem;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 库存调整单明细 Mapper（包位置要求见 {@link StockAdjustmentMapper}）。 */
@Mapper
public interface StockAdjustmentItemMapper extends BaseMapper<StockAdjustmentItem> {
}
