package cn.aiedge.erp.party.mapper;

import cn.aiedge.erp.party.entity.MemberLevel;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 会员级别 Mapper
 */
@Mapper
public interface MemberLevelMapper extends BaseMapper<MemberLevel> {

    /**
     * 统计正在使用该会员级别的往来单位数（引用保护用，E3）。
     * 会员卡按级别名称关联（{@code biz_party.member_level} 存的是名称，非 ID），故按名称统计。
     */
    @Select("SELECT COUNT(*) FROM biz_party WHERE member_level = #{levelName} AND deleted = 0")
    Long countUsedByLevelName(@Param("levelName") String levelName);
}
