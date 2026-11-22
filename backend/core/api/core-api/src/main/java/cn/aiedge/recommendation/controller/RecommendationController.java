package cn.aiedge.recommendation.controller;

import cn.aiedge.base.utils.SecurityUtils;
import cn.aiedge.recommendation.entity.UserBehavior;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.aiedge.recommendation.model.RecommendationRequest;
import cn.aiedge.recommendation.model.RecommendationResponse;
import cn.aiedge.recommendation.service.RecommendationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import cn.dev33.satoken.annotation.SaCheckPermission;

/**
 * 智能推荐控制器
 * 提供智能推荐相关的 REST API 接口
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@RestController
@RequestMapping("/api/recommendation")
@SaCheckLogin
public class RecommendationController {

    @Autowired
    private RecommendationService recommendationService;

    /**
     * 获取智能推荐
     *
     * @param request 推荐请求
     * @return 推荐响应
     */
    @SaCheckPermission("system:recommendation:list")
    @PostMapping("/get")
    public RecommendationResponse getRecommendations(@RequestBody RecommendationRequest request) {
        // 用户/租户以登录会话为准，避免客户端传他人 ID 读取他人推荐上下文。
        request.setUserId(SecurityUtils.getCurrentUserId());
        request.setTenantId(SecurityUtils.getCurrentTenantId());
        return recommendationService.getRecommendations(request);
    }

    /**
     * 获取个性化推荐
     *
     * @param userId   用户 ID
     * @param limit    数量限制
     * @param tenantId 租户 ID
     * @return 推荐响应
     */
    @SaCheckPermission("system:recommendation:view")
    @GetMapping("/personalized")
    public RecommendationResponse getPersonalizedRecommendations(
            @RequestParam(defaultValue = "10") Integer limit) {
        return recommendationService.getPersonalizedRecommendations(
                SecurityUtils.getCurrentUserId(), limit, SecurityUtils.getCurrentTenantId());
    }

    /**
     * 获取相关推荐
     *
     * @param targetType 目标类型
     * @param targetId   目标 ID
     * @param limit      数量限制
     * @param tenantId   租户 ID
     * @return 推荐响应
     */
    @SaCheckPermission("system:recommendation:view")
    @GetMapping("/related")
    public RecommendationResponse getRelatedRecommendations(
            @RequestParam String targetType,
            @RequestParam Long targetId,
            @RequestParam(defaultValue = "10") Integer limit) {
        return recommendationService.getRelatedRecommendations(
                targetType, targetId, limit, SecurityUtils.getCurrentTenantId());
    }

    /**
     * 获取热门推荐
     *
     * @param targetType 目标类型
     * @param limit      数量限制
     * @param tenantId   租户 ID
     * @param timeRange  时间范围（小时）
     * @return 推荐响应
     */
    @SaCheckPermission("system:recommendation:view")
    @GetMapping("/hot")
    public RecommendationResponse getHotRecommendations(
            @RequestParam String targetType,
            @RequestParam(defaultValue = "10") Integer limit,
            @RequestParam(defaultValue = "24") Integer timeRange) {
        return recommendationService.getHotRecommendations(
                targetType, limit, SecurityUtils.getCurrentTenantId(), timeRange);
    }

    /**
     * 记录用户行为
     *
     * @param behavior 用户行为
     */
    @SaCheckPermission("system:recommendation:create")
    @PostMapping("/behavior")
    public void recordBehavior(@RequestBody UserBehavior behavior) {
        behavior.setUserId(SecurityUtils.getCurrentUserId());
        behavior.setTenantId(SecurityUtils.getCurrentTenantId());
        recommendationService.recordBehavior(behavior);
    }

    /**
     * 批量记录用户行为
     *
     * @param behaviors 用户行为列表
     */
    @SaCheckPermission("system:recommendation:create")
    @PostMapping("/behaviors")
    public void recordBehaviors(@RequestBody List<UserBehavior> behaviors) {
        Long userId = SecurityUtils.getCurrentUserId();
        Long tenantId = SecurityUtils.getCurrentTenantId();
        behaviors.forEach(b -> {
            b.setUserId(userId);
            b.setTenantId(tenantId);
        });
        recommendationService.recordBehaviors(behaviors);
    }

    /**
     * 获取用户行为历史
     *
     * @param userId   用户 ID
     * @param limit    数量限制
     * @param tenantId 租户 ID
     * @return 用户行为列表
     */
    @SaCheckPermission("system:recommendation:view")
    @GetMapping("/behavior/history")
    public List<UserBehavior> getUserBehaviorHistory(
            @RequestParam(defaultValue = "20") Integer limit) {
        return recommendationService.getUserBehaviorHistory(
                SecurityUtils.getCurrentUserId(), limit, SecurityUtils.getCurrentTenantId());
    }

    /**
     * 清除用户推荐缓存
     *
     * @param userId   用户 ID
     * @param tenantId 租户 ID
     * @return 是否成功
     */
    @SaCheckPermission("system:recommendation:delete")
    @DeleteMapping("/cache")
    public boolean clearUserCache() {
        recommendationService.clearUserCache(
                SecurityUtils.getCurrentUserId(), SecurityUtils.getCurrentTenantId());
        return true;
    }
}
