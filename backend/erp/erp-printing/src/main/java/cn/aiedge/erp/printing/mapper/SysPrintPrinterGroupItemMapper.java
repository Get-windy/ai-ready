package cn.aiedge.erp.printing.mapper;

import cn.aiedge.erp.printing.entity.v2.SysPrintPrinterGroupItem;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SysPrintPrinterGroupItemMapper extends BaseMapper<SysPrintPrinterGroupItem> {

    @Select("SELECT * FROM sys_print_printer_group_item "
            + "WHERE group_id = #{groupId} AND deleted = 0 ORDER BY sort_order ASC, item_id ASC")
    List<SysPrintPrinterGroupItem> selectByGroupId(@Param("groupId") Long groupId);
}
