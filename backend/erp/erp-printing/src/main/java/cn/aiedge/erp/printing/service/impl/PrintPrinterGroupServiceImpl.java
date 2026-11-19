package cn.aiedge.erp.printing.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.printing.dto.v2.PrinterGroupRequest;
import cn.aiedge.erp.printing.dto.v2.PrinterGroupVO;
import cn.aiedge.erp.printing.entity.v2.SysPrintClient;
import cn.aiedge.erp.printing.entity.v2.SysPrintPrinterGroup;
import cn.aiedge.erp.printing.entity.v2.SysPrintPrinterGroupItem;
import cn.aiedge.erp.printing.mapper.SysPrintClientMapper;
import cn.aiedge.erp.printing.mapper.SysPrintPrinterGroupItemMapper;
import cn.aiedge.erp.printing.mapper.SysPrintPrinterGroupMapper;
import cn.aiedge.erp.printing.service.PrintPrinterGroupService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PrintPrinterGroupServiceImpl implements PrintPrinterGroupService {

    private final SysPrintPrinterGroupMapper groupMapper;
    private final SysPrintPrinterGroupItemMapper itemMapper;
    private final SysPrintClientMapper clientMapper;

    @Override
    public Page<PrinterGroupVO> page(Long tenantId, int pageNum, int pageSize, String keyword) {
        LambdaQueryWrapper<SysPrintPrinterGroup> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintPrinterGroup::getTenantId, tenantId);
        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(SysPrintPrinterGroup::getGroupName, keyword.trim());
        }
        wrapper.orderByDesc(SysPrintPrinterGroup::getCreatedAt);

        Page<SysPrintPrinterGroup> page = groupMapper.selectPage(
                new Page<>(Math.max(1, pageNum), Math.max(1, Math.min(pageSize, 200))), wrapper);
        Page<PrinterGroupVO> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(this::toVO).collect(Collectors.toList()));
        return result;
    }

    @Override
    public PrinterGroupVO detail(Long groupId, Long tenantId) {
        return toVO(requireGroup(groupId, tenantId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PrinterGroupVO create(PrinterGroupRequest request, Long tenantId, Long userId) {
        SysPrintPrinterGroup group = new SysPrintPrinterGroup();
        group.setTenantId(tenantId);
        group.setGroupName(request.getGroupName().trim());
        group.setStoreId(request.getStoreId());
        group.setStoreName(request.getStoreName());
        group.setStatus(normalizeStatus(request.getStatus()));
        group.setRemark(request.getRemark());
        group.setCreatedBy(userId);
        groupMapper.insert(group);

        saveItems(group.getGroupId(), request.getItems(), tenantId);
        return toVO(group);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PrinterGroupVO update(Long groupId, PrinterGroupRequest request, Long tenantId, Long userId) {
        SysPrintPrinterGroup group = requireGroup(groupId, tenantId);
        group.setGroupName(request.getGroupName().trim());
        group.setStoreId(request.getStoreId());
        group.setStoreName(request.getStoreName());
        group.setStatus(normalizeStatus(request.getStatus()));
        group.setRemark(request.getRemark());
        group.setUpdatedBy(userId);
        groupMapper.updateById(group);

        itemMapper.delete(new LambdaQueryWrapper<SysPrintPrinterGroupItem>()
                .eq(SysPrintPrinterGroupItem::getGroupId, groupId));
        saveItems(groupId, request.getItems(), tenantId);
        return toVO(group);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long groupId, Long tenantId) {
        requireGroup(groupId, tenantId);
        groupMapper.deleteById(groupId);
        itemMapper.delete(new LambdaQueryWrapper<SysPrintPrinterGroupItem>()
                .eq(SysPrintPrinterGroupItem::getGroupId, groupId));
    }

    @Override
    public List<SysPrintPrinterGroupItem> resolveItems(Long groupId, Long tenantId) {
        if (groupId == null) {
            return Collections.emptyList();
        }
        SysPrintPrinterGroup group = groupMapper.selectById(groupId);
        if (group == null || !tenantId.equals(group.getTenantId())) {
            return Collections.emptyList();
        }
        if ("DISABLED".equalsIgnoreCase(group.getStatus())) {
            return Collections.emptyList();
        }
        return itemMapper.selectByGroupId(groupId);
    }

    private void saveItems(Long groupId, List<PrinterGroupRequest.Item> items, Long tenantId) {
        if (items == null || items.isEmpty()) {
            return;
        }
        int order = 0;
        for (PrinterGroupRequest.Item item : items) {
            SysPrintClient client = clientMapper.selectById(item.getClientId());
            if (client == null || !tenantId.equals(client.getTenantId())) {
                throw BusinessException.notFound("客户端不存在或不属于当前租户: " + item.getClientId());
            }
            SysPrintPrinterGroupItem entity = new SysPrintPrinterGroupItem();
            entity.setGroupId(groupId);
            entity.setClientId(item.getClientId());
            entity.setPrinterName(item.getPrinterName());
            entity.setSortOrder(item.getSortOrder() != null ? item.getSortOrder() : order++);
            itemMapper.insert(entity);
        }
    }

    private SysPrintPrinterGroup requireGroup(Long groupId, Long tenantId) {
        SysPrintPrinterGroup group = groupMapper.selectById(groupId);
        if (group == null || !tenantId.equals(group.getTenantId())) {
            throw BusinessException.notFound("打印机组不存在");
        }
        return group;
    }

    private String normalizeStatus(String status) {
        return "DISABLED".equalsIgnoreCase(status) ? "DISABLED" : "ACTIVE";
    }

    private PrinterGroupVO toVO(SysPrintPrinterGroup group) {
        PrinterGroupVO vo = new PrinterGroupVO();
        vo.setGroupId(group.getGroupId());
        vo.setTenantId(group.getTenantId());
        vo.setGroupName(group.getGroupName());
        vo.setStoreId(group.getStoreId());
        vo.setStoreName(group.getStoreName());
        vo.setStatus(group.getStatus());
        vo.setRemark(group.getRemark());
        vo.setCreatedAt(group.getCreatedAt());
        vo.setUpdatedAt(group.getUpdatedAt());

        List<PrinterGroupVO.Item> items = new ArrayList<>();
        for (SysPrintPrinterGroupItem entity : itemMapper.selectByGroupId(group.getGroupId())) {
            PrinterGroupVO.Item item = new PrinterGroupVO.Item();
            item.setItemId(entity.getItemId());
            item.setClientId(entity.getClientId());
            item.setPrinterName(entity.getPrinterName());
            item.setSortOrder(entity.getSortOrder());
            SysPrintClient client = clientMapper.selectById(entity.getClientId());
            if (client != null) {
                item.setClientName(client.getClientName());
            }
            items.add(item);
        }
        vo.setItems(items);
        return vo;
    }
}
