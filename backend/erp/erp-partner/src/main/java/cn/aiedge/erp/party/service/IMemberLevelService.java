package cn.aiedge.erp.party.service;

import cn.aiedge.erp.party.entity.MemberLevel;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * 会员级别服务
 */
public interface IMemberLevelService extends IService<MemberLevel> {

    /**
     * 统计正在使用该级别名称的往来单位数（引用保护用，E3）——删除前校验，被使用中应改用「停用」。
     */
    long countUsedByLevelName(String levelName);
}
