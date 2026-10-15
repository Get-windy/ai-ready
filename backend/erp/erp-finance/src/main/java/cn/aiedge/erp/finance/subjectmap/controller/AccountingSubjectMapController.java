package cn.aiedge.erp.finance.subjectmap.controller;

import cn.aiedge.base.log.annotation.OperationLog;
import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.finance.subjectmap.dto.AccountingSubjectMapVO;
import cn.aiedge.erp.finance.subjectmap.service.AccountingSubjectMapService;
import cn.dev33.satoken.annotation.SaCheckPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 记账科目设置（业务角色 → 会计科目）Controller。
 *
 * <p>业财集成里每个记账位置原先都写死了科目码（{@code setSubjectCode("1122")}），
 * 换一套科目表就得改代码。本页把它们放出来按租户配置，见
 * {@link cn.aiedge.erp.finance.subjectmap.AccountingSubjectRole}。</p>
 *
 * <p>入口挂在前端「会计科目」页的工具栏按钮上（同一批权限语义：都要看得见科目档案），
 * 刻意**不新增菜单**。</p>
 */
@Tag(name = "记账科目设置", description = "业财集成的业务角色 → 会计科目映射")
@Slf4j
@RestController
@RequestMapping("/api/erp/finance/accounting-subject-map")
@RequiredArgsConstructor
public class AccountingSubjectMapController {

    private final AccountingSubjectMapService accountingSubjectMapService;

    @Operation(summary = "记账科目映射列表（全部角色 + 当前生效科目）")
    @SaCheckPermission("finance:subject-map:list")
    @GetMapping("/list")
    @OperationLog(module = "记账科目设置", type = "QUERY", desc = "查询记账科目映射")
    public Result<List<AccountingSubjectMapVO>> list() {
        return Result.success(accountingSubjectMapService.list());
    }

    @Operation(summary = "保存记账科目映射（只处理传上来的角色）")
    @SaCheckPermission("finance:subject-map:update")
    @PutMapping
    @OperationLog(module = "记账科目设置", type = "UPDATE", desc = "保存记账科目映射")
    public Result<Void> save(@RequestBody List<AccountingSubjectMapVO> items) {
        accountingSubjectMapService.save(items);
        return Result.success(null);
    }

    @Operation(summary = "恢复默认（删除本租户该角色的覆盖行）")
    @SaCheckPermission("finance:subject-map:update")
    @PutMapping("/{roleKey}/reset")
    @OperationLog(module = "记账科目设置", type = "UPDATE", desc = "恢复默认记账科目")
    public Result<Void> reset(@PathVariable String roleKey) {
        accountingSubjectMapService.reset(roleKey);
        return Result.success(null);
    }
}
