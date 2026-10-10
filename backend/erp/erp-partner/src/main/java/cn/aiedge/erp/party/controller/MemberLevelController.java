package cn.aiedge.erp.party.controller;

import cn.aiedge.base.vo.Result;
import cn.aiedge.erp.party.entity.MemberLevel;
import cn.aiedge.erp.party.service.IMemberLevelService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 会员级别（营销权益等级）
 * <p>
 * 对标「会员卡」弹窗上的会员级别* 选择器与「会员管理 → 会员设置」入口。
 * 与「客户级别」（价格等级，见 {@code /erp/customer/level}）是两套独立体系。
 * </p>
 */
@Tag(name = "会员级别")
@RestController
@RequestMapping("/api/erp/member-level")
@RequiredArgsConstructor
public class MemberLevelController {

    private final IMemberLevelService memberLevelService;

    @Operation(summary = "会员级别列表（下拉/放大镜选择用）")
    @SaCheckPermission("party:member-level:list")
    @GetMapping("/list")
    public Result<List<MemberLevel>> list(@RequestParam(required = false) String keyword) {
        LambdaQueryWrapper<MemberLevel> w = new LambdaQueryWrapper<>();
        w.eq(MemberLevel::getDeleted, 0);
        if (StringUtils.hasText(keyword)) w.like(MemberLevel::getLevelName, keyword);
        w.orderByAsc(MemberLevel::getSortOrder).orderByAsc(MemberLevel::getId);
        return Result.ok(memberLevelService.list(w));
    }

    @Operation(summary = "新增会员级别")
    @SaCheckPermission("party:member-level:create")
    @PostMapping
    public Result<MemberLevel> create(@RequestBody MemberLevel body) {
        body.setId(null);
        if (!StringUtils.hasText(body.getLevelName())) return Result.fail("请输入会员级别名称");
        if (body.getStatus() == null) body.setStatus(1);
        memberLevelService.save(body);
        return Result.ok(body);
    }

    @Operation(summary = "更新会员级别")
    @SaCheckPermission("party:member-level:update")
    @PutMapping("/{id}")
    public Result<Boolean> update(@PathVariable Long id, @RequestBody MemberLevel body) {
        MemberLevel exist = memberLevelService.getById(id);
        if (exist == null) return Result.fail("会员级别不存在");
        body.setId(id);
        return Result.ok(memberLevelService.updateById(body));
    }

    @Operation(summary = "删除会员级别")
    @SaCheckPermission("party:member-level:delete")
    @DeleteMapping("/{id}")
    public Result<Boolean> delete(@PathVariable Long id) {
        MemberLevel exist = memberLevelService.getById(id);
        if (exist == null) {
            return Result.fail("会员级别不存在");
        }
        // 引用保护（E3）：会员卡按级别名称关联（biz_party.member_level），被使用中不允许删除，
        // 否则往来单位会指向一个已不存在的级别（悬空引用）。与客户等级删除同一范式。
        long used = memberLevelService.countUsedByLevelName(exist.getLevelName());
        if (used > 0) {
            return Result.fail("该级别已被 " + used + " 个会员使用，请改用「停用」");
        }
        return Result.ok(memberLevelService.removeById(id));
    }
}
