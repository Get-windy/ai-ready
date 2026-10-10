package cn.aiedge.erp.basedata.controller;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.basedata.entity.BasCostCenter;
import cn.aiedge.erp.basedata.service.BasCostCenterService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 成本中心档案（{@code bas_cost_center}）。
 *
 * <p>树形结构；有子节点时拒绝删除。权限码族 {@code md:cost-center:*}，归属模块 {@code master-data}。
 */
@Tag(name = "基础档案-成本中心", description = "成本中心档案 CRUD 与树形列表（bas_cost_center）")
@RestController
@RequestMapping("/api/erp/basedata/cost-centers")
@RequiredArgsConstructor
public class CostCenterController {

    private final BasCostCenterService basCostCenterService;

    @Operation(summary = "成本中心树形列表")
    @SaCheckPermission("md:cost-center:list")
    @GetMapping("/tree")
    public ResponseEntity<ApiResponse<List<BasCostCenter>>> tree(
            @RequestParam(required = false) Integer status) {
        return ResponseEntity.ok(ApiResponse.ok(basCostCenterService.listTree(status)));
    }

    @Operation(summary = "成本中心分页")
    @SaCheckPermission("md:cost-center:list")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<IPage<BasCostCenter>>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        LambdaQueryWrapper<BasCostCenter> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(BasCostCenter::getCode, kw)
                              .or().like(BasCostCenter::getName, kw));
        }
        if (status != null) {
            wrapper.eq(BasCostCenter::getStatus, status);
        }
        wrapper.orderByAsc(BasCostCenter::getSortOrder).orderByAsc(BasCostCenter::getId);
        return ResponseEntity.ok(ApiResponse.ok(basCostCenterService.page(new Page<>(pageNum, pageSize), wrapper)));
    }

    @Operation(summary = "根据ID获取成本中心")
    @SaCheckPermission("md:cost-center:list")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<BasCostCenter>> getById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.ok(basCostCenterService.getById(id)));
    }

    @Operation(summary = "创建成本中心")
    @SaCheckPermission("md:cost-center:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody BasCostCenter entity) {
        if (entity.getCode() != null && !entity.getCode().isBlank()
                && basCostCenterService.checkCodeExists(entity.getCode())) {
            throw BusinessException.badRequest("成本中心编码已存在：" + entity.getCode());
        }
        if (entity.getParentId() == null) {
            entity.setParentId(0L);
        }
        if (entity.getStatus() == null) {
            entity.setStatus(1);
        }
        return ResponseEntity.ok(ApiResponse.ok(basCostCenterService.save(entity)));
    }

    @Operation(summary = "更新成本中心")
    @SaCheckPermission("md:cost-center:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody BasCostCenter entity) {
        if (entity.getCode() != null && !entity.getCode().isBlank()
                && basCostCenterService.checkCodeExists(entity.getCode(), id)) {
            throw BusinessException.badRequest("成本中心编码已存在：" + entity.getCode());
        }
        if (id.equals(entity.getParentId())) {
            throw BusinessException.badRequest("父节点不能是自己");
        }
        entity.setId(id);
        return ResponseEntity.ok(ApiResponse.ok(basCostCenterService.updateById(entity)));
    }

    @Operation(summary = "删除成本中心（有子节点时拒绝）")
    @SaCheckPermission("md:cost-center:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        if (basCostCenterService.getById(id) == null) {
            throw BusinessException.notFound("成本中心不存在");
        }
        long children = basCostCenterService.countChildren(id);
        if (children > 0) {
            throw BusinessException.badRequest("该成本中心下还有 " + children + " 个子节点，请先处理子节点");
        }
        return ResponseEntity.ok(ApiResponse.ok(basCostCenterService.removeById(id)));
    }
}
