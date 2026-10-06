package cn.aiedge.erp.party.controller;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.common.result.PageResult;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.service.PartyService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

@Tag(name = "往来单位管理", description = "往来单位CRUD接口")
@RestController
@RequestMapping("/api/erp/party")
@RequiredArgsConstructor
public class PartyController {

    private final PartyService partyService;

    @Operation(summary = "搜索往来单位（按名称/手机/卡号模糊匹配）")
    @SaCheckPermission("party:view")
    @GetMapping("/search")
    public ResponseEntity<ApiResponse<List<Party>>> search(
            @RequestParam String keyword,
            @RequestParam(required = false) Integer partyType) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getDeleted, 0);
        if (partyType != null) {
            wrapper.eq(Party::getPartyType, partyType);
        }
        wrapper.and(w -> w
                .like(Party::getPartyName, keyword)
                .or().like(Party::getPhone, keyword)
                .or().like(Party::getMemberCardNo, keyword)
        );
        wrapper.last("LIMIT 20");
        List<Party> list = partyService.list(wrapper);
        return ResponseEntity.ok(ApiResponse.ok(list));
    }

    @Operation(summary = "获取往来单位详情")
    @SaCheckPermission("party:detail")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<Party>> getById(@PathVariable Long id) {
        Party party = partyService.getById(id);
        return ResponseEntity.ok(ApiResponse.ok(party));
    }

    @Operation(summary = "根据单位编码查询")
    @SaCheckPermission("party:detail")
    @GetMapping("/by-code/{partyCode}")
    public ResponseEntity<ApiResponse<Party>> getByPartyCode(@PathVariable String partyCode) {
        Party party = partyService.getByPartyCode(partyCode);
        return ResponseEntity.ok(ApiResponse.ok(party));
    }

    @Operation(summary = "根据单位类型查询列表")
    @SaCheckPermission("party:detail")
    @GetMapping("/by-type/{partyType}")
    public ResponseEntity<ApiResponse<List<Party>>> listByPartyType(@PathVariable Integer partyType) {
        List<Party> parties = partyService.listByPartyType(partyType);
        return ResponseEntity.ok(ApiResponse.ok(parties));
    }

    @Operation(summary = "根据分类ID查询列表")
    @SaCheckPermission("party:detail")
    @GetMapping("/by-category/{categoryId}")
    public ResponseEntity<ApiResponse<List<Party>>> listByCategoryId(@PathVariable Long categoryId) {
        List<Party> parties = partyService.listByCategoryId(categoryId);
        return ResponseEntity.ok(ApiResponse.ok(parties));
    }

    @Operation(summary = "根据状态查询列表")
    @SaCheckPermission("party:detail")
    @GetMapping("/by-status/{status}")
    public ResponseEntity<ApiResponse<List<Party>>> listByStatus(@PathVariable Integer status) {
        List<Party> parties = partyService.listByStatus(status);
        return ResponseEntity.ok(ApiResponse.ok(parties));
    }

    @Operation(summary = "分页查询往来单位")
    @SaCheckPermission("party:list")
    @GetMapping("/page")
    public ResponseEntity<ApiResponse<PageResult<Party>>> page(
            @RequestParam(defaultValue = "1") Long pageNum,
            @RequestParam(defaultValue = "10") Long pageSize,
            @RequestParam(required = false) Integer partyType,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String keyword) {
        Page<Party> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        if (partyType != null) {
            wrapper.eq(Party::getPartyType, partyType);
        }
        if (status != null) {
            wrapper.eq(Party::getStatus, status);
        }
        // 关键字模糊匹配，口径与 /search 保持一致（名称/手机/会员卡号）
        if (keyword != null && !keyword.isBlank()) {
            wrapper.and(w -> w
                    .like(Party::getPartyName, keyword)
                    .or().like(Party::getPhone, keyword)
                    .or().like(Party::getMemberCardNo, keyword)
            );
        }
        wrapper.eq(Party::getDeleted, 0);
        // 排序按「真实建档日期」而非 create_time：
        //   · create_time 是**入库时刻**——外链同步批量导入时同一批挤在同一个时间戳上
        //     （该租户实测 5146 行只落在 941 个时间戳上、单值最多 2223 行），按它排既是"按导入批次"、
        //     又因大量并列而**不稳定**（翻页会重复/漏行）；
        //   · establish_time 是源系统真实建档日期（未同步到该列的行回落 create_time）；
        //   · 末尾再挂 id 做确定性次级键，保证同值行也有稳定次序。
        wrapper.last("ORDER BY COALESCE(establish_time, create_time) DESC, id DESC");
        
        Page<Party> result = partyService.page(page, wrapper);
        PageResult<Party> pageResult = new PageResult<>();
        pageResult.setRecords(result.getRecords());
        pageResult.setTotal(result.getTotal());
        pageResult.setPageNum(result.getCurrent());
        pageResult.setPageSize(result.getSize());
        
        return ResponseEntity.ok(ApiResponse.ok(pageResult));
    }

    @Operation(summary = "创建往来单位")
    @SaCheckPermission("party:create")
    @PostMapping
    public ResponseEntity<ApiResponse<Boolean>> create(@RequestBody Party party) {
        boolean success = partyService.save(party);
        return ResponseEntity.ok(ApiResponse.ok(success));
    }

    @Operation(summary = "更新往来单位")
    @SaCheckPermission("party:update")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@PathVariable Long id, @RequestBody Party party) {
        party.setId(id);
        boolean success = partyService.updateById(party);
        return ResponseEntity.ok(ApiResponse.ok(success));
    }

    @Operation(summary = "更新往来单位状态")
    @SaCheckPermission("party:update")
    @PutMapping("/{id}/status")
    public ResponseEntity<ApiResponse<Boolean>> updateStatus(
            @PathVariable Long id,
            @RequestParam Integer status) {
        boolean success = partyService.updatePartyStatus(id, status);
        return ResponseEntity.ok(ApiResponse.ok(success));
    }

    @Operation(summary = "删除往来单位",
            description = "统一走 PartyService.removeParty(role=null)：有单据引用则拒绝、多身份只摘身份、级联按归属")
    @SaCheckPermission("party:delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Boolean>> delete(@PathVariable Long id) {
        // role=null：通用往来单位页不区分身份
        partyService.removeParty(id, null);
        return ResponseEntity.ok(ApiResponse.ok(true));
    }

    @Operation(summary = "检查往来单位是否有交易记录")
    @SaCheckPermission("party:view")
    @GetMapping("/{id}/has-transactions")
    public ResponseEntity<ApiResponse<Boolean>> hasTransactions(@PathVariable Long id) {
        boolean hasTransactions = partyService.hasTransactions(id);
        return ResponseEntity.ok(ApiResponse.ok(hasTransactions));
    }
}
