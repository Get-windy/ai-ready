package cn.aiedge.erp.stock.mapper;

import cn.aiedge.erp.stock.entity.StockLog;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * ERP 库存变动流水 Mapper（表 {@code erp_stock_log}）。
 *
 * <p>只做追加与查询，不提供删除 —— 流水是事实记录，不该被改或删
 * （口径与「库存流水是账，不是可编辑数据」一致）。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.40
 */
@Mapper
public interface StockLogMapper extends BaseMapper<StockLog> {
}
