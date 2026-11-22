package cn.aiedge.wms.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.wms.entity.WmsLocation;
import cn.aiedge.wms.warehouse.dto.LocationQuery;
import cn.aiedge.wms.warehouse.service.WarehouseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * PDA 库位查询。
 *
 * <p>原有的货位接口都在后台管理路径（{@code /api/wms/location/page}）且需要分页对象，
 * PDA 的移库/上架只需要「某个仓库下可用的货位编码列表」。这里给一个只读的轻量入口，
 * 权限复用后台的 {@code wms:location:list}（仓管员角色已包含全部 wms:% 权限）。</p>
 */
@Slf4j
@Validated
@RestController
@RequestMapping("/api/v1/warehouse/location")
@Tag(name = "PDA-库位")
@RequiredArgsConstructor
public class PdaLocationController {

    private final WarehouseService warehouseService;

    @Operation(summary = "库位列表（按仓库/关键字）")
    @SaCheckPermission("wms:location:list")
    @GetMapping("/list")
    public Result<List<WmsLocation>> list(@RequestParam(required = false) Long warehouseId,
                                          @RequestParam(required = false) String keyword) {
        if (warehouseId != null) {
            List<WmsLocation> list = warehouseService.listByWarehouseId(warehouseId);
            if (StringUtils.hasText(keyword)) {
                String kw = keyword.trim();
                list = list.stream()
                        .filter(l -> (l.getLocationCode() != null && l.getLocationCode().contains(kw))
                                || (l.getLocationName() != null && l.getLocationName().contains(kw)))
                        .toList();
            }
            return Result.ok(list);
        }
        // 未指定仓库：给前 500 个可用货位，供 PDA 直接选择（仓库列在 warehouseName 里）
        LocationQuery query = new LocationQuery();
        if (StringUtils.hasText(keyword)) {
            query.setLocationCode(keyword.trim());
        }
        query.setPageSize(500);
        return Result.ok(warehouseService.pageLocationPlan(query).getRecords());
    }
}
