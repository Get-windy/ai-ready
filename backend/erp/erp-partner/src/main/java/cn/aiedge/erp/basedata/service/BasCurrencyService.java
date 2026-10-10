package cn.aiedge.erp.basedata.service;

import cn.aiedge.erp.basedata.entity.BasCurrency;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 币种档案服务（{@code bas_currency}）。
 */
public interface BasCurrencyService extends IService<BasCurrency> {

    /** 启用中的币种（按排序号升序） */
    List<BasCurrency> listActive();

    /** 编码是否已存在（新增校验） */
    boolean checkCodeExists(String code);

    /** 编码是否已存在（更新校验，排除自身） */
    boolean checkCodeExists(String code, Long excludeId);

    /** 被汇率档案引用的行数（删除前的引用保护） */
    long countUsedByCode(String code);
}
