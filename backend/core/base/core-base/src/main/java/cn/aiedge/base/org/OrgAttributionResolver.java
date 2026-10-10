package cn.aiedge.base.org;

import cn.aiedge.base.org.mapper.UserDefaultOrgMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 单据组织归属解析（B7-2）—— **写路径**取 {@code org_id} 的唯一入口。
 *
 * <p><b>取值口径（红线，照抄设计书 §10.5 第 1、4 点）</b>：</p>
 * <ol>
 *   <li><b>单据头显式指定的组织优先</b>：用户在单据上选了谁，就记在谁头上 —— 立即返回，
 *       不查默认值、更不看上下文；</li>
 *   <li>单据头没选 ⇒ 取该用户在 {@code sys_user_org} 里的**默认组织**（is_default=1）；</li>
 *   <li>都没有 ⇒ 返回 null（留空，不瞎造组织）。</li>
 * </ol>
 *
 * <p><b>为什么单独抽出来</b>：这是「写路径的 org_id 取自单据头，而非组织上下文」这条红线的落点。
 * {@link OrgContextHolder} 只服务读 / 筛选，**本类绝不读它**；两者职责不交叉，测试才能把红线钉死
 * （见 {@code OrgAttributionResolverTest}）。</p>
 *
 * @author AI-Ready Team
 */
@Component
@RequiredArgsConstructor
public class OrgAttributionResolver {

    private final UserDefaultOrgMapper userDefaultOrgMapper;

    /**
     * 解析一张单据应落库的组织。
     *
     * @param headOrgId 单据头字段里的组织 id（前端在单据上选；可为 null 表示未选）
     * @param userId    当前用户 id（用于取默认组织；为 null 时不做默认回退）
     * @return 落库用的组织 id；无法确定时为 null
     */
    public Long resolveBillOrg(Long headOrgId, Long userId) {
        // ① 单据头显式指定：原样采用，绝不被任何「当前上下文」覆盖。
        if (headOrgId != null) {
            return headOrgId;
        }
        // ② 未指定：回退到用户默认组织。
        if (userId == null) {
            return null;
        }
        // ③ 查询失败（如无 Sa-Token 会话、mapper 未就绪）不阻断单据创建，按「未选」处理。
        try {
            return userDefaultOrgMapper.selectDefaultOrgId(userId);
        } catch (Exception ignored) {
            return null;
        }
    }
}
