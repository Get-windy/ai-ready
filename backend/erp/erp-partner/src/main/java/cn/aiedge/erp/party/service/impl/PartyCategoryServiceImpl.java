package cn.aiedge.erp.party.service.impl;

import cn.aiedge.erp.party.entity.PartyCategory;
import cn.aiedge.erp.party.mapper.PartyCategoryMapper;
import cn.aiedge.erp.party.service.IPartyCategoryService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class PartyCategoryServiceImpl extends ServiceImpl<PartyCategoryMapper, PartyCategory> implements IPartyCategoryService {

    @Override
    public List<PartyCategory> getCategoryTree(Integer categoryType) {
        LambdaQueryWrapper<PartyCategory> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PartyCategory::getPartyType, categoryType)
               .eq(PartyCategory::getDeleted, 0)
               .orderByAsc(PartyCategory::getSortOrder);

        List<PartyCategory> categories = list(wrapper);

        // 构建树形结构
        return buildTree(categories, 0L);
    }

    @Override
    public List<PartyCategory> getCategoryListByType(Integer categoryType) {
        LambdaQueryWrapper<PartyCategory> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PartyCategory::getPartyType, categoryType)
               .eq(PartyCategory::getDeleted, 0)
               .orderByAsc(PartyCategory::getSortOrder);

        return list(wrapper);
    }

    @Override
    public List<Long> listSelfAndDescendantIds(Long categoryId) {
        if (categoryId == null) {
            return Collections.emptyList();
        }
        // 一次取全（自动带租户 + 逻辑删除条件），按 parentId 建索引后在内存里深度遍历。
        // 不用递归 CTE：多租户拦截器对 CTE 会注入错误别名（记忆 user-permission-cte-tenant-interceptor-trap）。
        Map<Long, List<Long>> childrenOf = new HashMap<>();
        for (PartyCategory c : list()) {
            Long pid = c.getParentId() == null ? 0L : c.getParentId();
            childrenOf.computeIfAbsent(pid, k -> new ArrayList<>()).add(c.getId());
        }
        List<Long> ids = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        Deque<Long> stack = new ArrayDeque<>();
        stack.push(categoryId);
        while (!stack.isEmpty()) {
            Long cur = stack.pop();
            if (!seen.add(cur)) {
                continue;                       // 脏数据成环时防死循环
            }
            ids.add(cur);
            for (Long child : childrenOf.getOrDefault(cur, Collections.emptyList())) {
                stack.push(child);
            }
        }
        return ids;
    }

    private List<PartyCategory> buildTree(List<PartyCategory> allCategories, Long parentId) {
        return allCategories.stream()
                .filter(cat -> parentId.equals(cat.getParentId()))
                .sorted(Comparator.comparing(PartyCategory::getSortOrder))
                .peek(cat -> cat.setChildren(buildTree(allCategories, cat.getId())))
                .collect(Collectors.toList());
    }
}