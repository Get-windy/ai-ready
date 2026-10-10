package cn.aiedge.erp.basedata.service;

import cn.aiedge.erp.basedata.entity.BasTaxCode;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * 税码档案服务（{@code bas_tax_code}）。
 */
public interface BasTaxCodeService extends IService<BasTaxCode> {

    /** 编码是否已存在（新增校验） */
    boolean checkCodeExists(String code);

    /** 编码是否已存在（更新校验，排除自身） */
    boolean checkCodeExists(String code, Long excludeId);
}
