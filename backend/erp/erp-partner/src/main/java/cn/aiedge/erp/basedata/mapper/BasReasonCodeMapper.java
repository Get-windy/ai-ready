package cn.aiedge.erp.basedata.mapper;

import cn.aiedge.erp.basedata.entity.BasReasonCode;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 原因码档案 Mapper（{@code bas_reason_code}）。
 *
 * <p>当前没有任何表引用原因码，故**不做**引用保护（恒为 0 的检查是死代码）。
 */
@Mapper
public interface BasReasonCodeMapper extends BaseMapper<BasReasonCode> {
}
