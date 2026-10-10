package cn.aiedge.erp.basedata.service;

import cn.aiedge.erp.basedata.entity.BasReasonCode;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * 原因码档案服务（{@code bas_reason_code}）。
 */
public interface BasReasonCodeService extends IService<BasReasonCode> {

    /** 编码是否已存在（新增校验） */
    boolean checkCodeExists(String code);

    /** 编码是否已存在（更新校验，排除自身） */
    boolean checkCodeExists(String code, Long excludeId);
}
