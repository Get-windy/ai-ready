package cn.aiedge.erp.printing.service;

import cn.aiedge.erp.printing.dto.v2.PrinterGroupRequest;
import cn.aiedge.erp.printing.dto.v2.PrinterGroupVO;
import cn.aiedge.erp.printing.entity.v2.SysPrintPrinterGroupItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.util.List;

public interface PrintPrinterGroupService {

    Page<PrinterGroupVO> page(Long tenantId, int pageNum, int pageSize, String keyword);

    PrinterGroupVO detail(Long groupId, Long tenantId);

    PrinterGroupVO create(PrinterGroupRequest request, Long tenantId, Long userId);

    PrinterGroupVO update(Long groupId, PrinterGroupRequest request, Long tenantId, Long userId);

    void delete(Long groupId, Long tenantId);

    /**
     * 取分组内的打印目标。分组不存在/不属于当前租户/已停用时返回空列表，
     * 调用方（链路执行器）据此回退到步骤自身的 clientId。
     */
    List<SysPrintPrinterGroupItem> resolveItems(Long groupId, Long tenantId);
}
