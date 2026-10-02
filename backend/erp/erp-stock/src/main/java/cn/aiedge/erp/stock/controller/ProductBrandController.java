package cn.aiedge.erp.stock.controller;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.stock.entity.ProductBrand;
import cn.aiedge.erp.stock.service.ProductBrandService;
import com.baomidou.mybatisplus.core.metadata.IPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 商品品牌Controller
 *
 * <p>对标 ql361「商品辅助资料 → 商品品牌」。
 */
@Slf4j
@Tag(name = "商品品牌管理")
@RestController
@RequestMapping("/api/erp/product-brand")
@RequiredArgsConstructor
public class ProductBrandController {

    private static final int EXPORT_MAX_ROWS = 20000;

    private static final String[][] EXPORT_COLUMNS = {
            {"brandName", "品牌名称"},
            {"mnemonicCode", "助记码"},
            {"remark", "备注"},
    };

    private final ProductBrandService productBrandService;
    /** 删品牌前查商品引用（erp_product.brand 存的是**品牌名**，不是外键） */
    private final cn.aiedge.erp.stock.mapper.ProductMapper productMapper;

    private Long currentTenantId() {
        // 原为 tenantId == null ? 1L : tenantId（猜租户），2026-10-02 按 T2.3 改为 fail-fast
        Long tenantId = SecurityUtils.getCurrentTenantId();
        if (tenantId == null) {
            throw new cn.aiedge.common.exception.BusinessException(401, "无法确定当前租户，请重新登录");
        }
        return tenantId;
    }

    @Operation(summary = "分页查询品牌列表")
    @SaCheckPermission("product:brand:list")
    @GetMapping("/page")
    public Result<IPage<ProductBrand>> page(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "20") Integer pageSize) {
        return Result.ok(productBrandService.getPage(currentTenantId(), keyword, pageNum, pageSize));
    }

    @Operation(summary = "获取所有品牌（当前租户）")
    @SaCheckPermission("product:brand:list")
    @GetMapping("/list")
    public Result<List<ProductBrand>> list() {
        return Result.ok(productBrandService.getByTenantId(currentTenantId()));
    }

    @Operation(summary = "创建品牌")
    @SaCheckPermission("product:brand:create")
    @PostMapping
    public Result<Boolean> create(@RequestBody ProductBrand brand) {
        brand.setTenantId(currentTenantId());
        brand.setId(null);
        if (brand.getStatus() == null) brand.setStatus(1);
        if (brand.getSortOrder() == null) brand.setSortOrder(0);
        return Result.ok(productBrandService.save(brand));
    }

    @Operation(summary = "更新品牌")
    @SaCheckPermission("product:brand:update")
    @PutMapping("/{id}")
    public Result<Boolean> update(@PathVariable Long id, @RequestBody ProductBrand brand) {
        brand.setId(id);
        return Result.ok(productBrandService.updateById(brand));
    }

    @Operation(summary = "删除品牌")
    @SaCheckPermission("product:brand:delete")
    @DeleteMapping("/{id}")
    public Result<Boolean> delete(@PathVariable Long id) {
        // ⚠️ 审计 07 模块 P1：原实现直接 removeById，**没有任何引用保护** ——
        //    商品上 `erp_product.brand` 存的是品牌名快照，删掉字典后商品仍显示品牌名，
        //    但品牌下拉里再也选不到它，无法按品牌筛选/统计（数据"看着还在、其实已脱链"）。
        //    口径与同族主数据一致：有商品在用就拒绝，提示改用停用。
        ProductBrand brand = productBrandService.getById(id);
        if (brand == null) {
            throw cn.aiedge.common.exception.BusinessException.notFound("品牌不存在: " + id);
        }
        // deleted 由 @TableLogic 自动追加，不必手写
        Long used = productMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.aiedge.erp.stock.entity.Product>()
                        .eq(cn.aiedge.erp.stock.entity.Product::getBrand, brand.getBrandName()));
        if (used != null && used > 0) {
            throw cn.aiedge.common.exception.BusinessException.badRequest(
                    "该品牌下还有 " + used + " 个商品，不能删除；请改用「停用」");
        }
        return Result.ok(productBrandService.removeById(id));
    }

    @Operation(summary = "导出品牌（真实 Excel 流，与分页查询同一过滤口径）")
    @SaCheckPermission("product:brand:export")
    @GetMapping("/export")
    public void export(@RequestParam(required = false) String keyword,
                       HttpServletResponse response) throws IOException {
        IPage<ProductBrand> page = productBrandService.getPage(currentTenantId(), keyword, 1, EXPORT_MAX_ROWS);
        List<ProductBrand> rows = page.getRecords();
        if (rows.size() > EXPORT_MAX_ROWS) {
            rows = rows.subList(0, EXPORT_MAX_ROWS);
        }

        String fileName = "商品品牌_" + LocalDate.now() + ".xlsx";
        writeWorkbook(response, fileName, "商品品牌", rows);
    }

    /** 品牌导出列固定为 品牌名称/助记码/备注（对标数据表列） */
    private void writeWorkbook(HttpServletResponse response, String fileName, String sheetName,
                               List<ProductBrand> rows) throws IOException {
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Disposition",
                "attachment; filename*=UTF-8''" + URLEncoder.encode(fileName, StandardCharsets.UTF_8));

        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet(sheetName);
            CellStyle headStyle = workbook.createCellStyle();
            Font headFont = workbook.createFont();
            headFont.setBold(true);
            headStyle.setFont(headFont);

            Row head = sheet.createRow(0);
            for (int i = 0; i < EXPORT_COLUMNS.length; i++) {
                Cell cell = head.createCell(i);
                cell.setCellValue(EXPORT_COLUMNS[i][1]);
                cell.setCellStyle(headStyle);
            }
            int rowIdx = 1;
            for (ProductBrand row : rows) {
                Row excelRow = sheet.createRow(rowIdx++);
                excelRow.createCell(0).setCellValue(row.getBrandName() == null ? "" : row.getBrandName());
                excelRow.createCell(1).setCellValue(row.getMnemonicCode() == null ? "" : row.getMnemonicCode());
                excelRow.createCell(2).setCellValue(row.getRemark() == null ? "" : row.getRemark());
            }
            for (int i = 0; i < EXPORT_COLUMNS.length; i++) {
                sheet.setColumnWidth(i, 20 * 256);
            }
            workbook.write(response.getOutputStream());
            response.getOutputStream().flush();
        }
    }
}
