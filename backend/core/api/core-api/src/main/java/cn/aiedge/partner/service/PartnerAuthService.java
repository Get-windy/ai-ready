package cn.aiedge.partner.service;

import cn.aiedge.base.security.PrincipalType;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.partner.entity.Partner;
import cn.aiedge.partner.entity.PartnerUser;
import cn.aiedge.partner.mapper.PartnerMapper;
import cn.aiedge.partner.mapper.PartnerUserMapper;
import cn.aiedge.partner.security.PartnerContext;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.crypto.digest.BCrypt;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 伙伴门户认证：登录、登出、当前账号信息。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PartnerAuthService {

    private final PartnerUserMapper partnerUserMapper;
    private final PartnerMapper partnerMapper;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw BusinessException.unauthorized("请输入账号和密码");
        }
        PartnerUser user = partnerUserMapper.selectByUsername(username.trim());
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            throw BusinessException.unauthorized("账号或密码错误");
        }
        if (!BCrypt.checkpw(password, user.getPassword())) {
            throw BusinessException.unauthorized("账号或密码错误");
        }
        Partner partner = partnerMapper.selectById(user.getPartnerId());
        if (partner == null || Integer.valueOf(1).equals(partner.getDeleted())) {
            throw BusinessException.forbidden("伙伴不存在，请联系平台");
        }
        if (!Integer.valueOf(Partner.STATUS_COOPERATING).equals(partner.getCooperationStatus())) {
            throw BusinessException.forbidden("合作已终止或暂停，账号不可登录");
        }

        StpUtil.login(PartnerContext.loginId(user.getId()));
        // 身份域标记必须写入：伙伴 token 只能访问 /api/partner/**
        PrincipalType.markPartner();
        SaSession session = StpUtil.getSession();
        session.set(PartnerContext.SESSION_PARTNER_ID, partner.getId());
        session.set(PartnerContext.SESSION_PARTNER_USER_ID, user.getId());
        session.set(PartnerContext.SESSION_PARTNER_ROLE, user.getRoleCode());
        session.set(PartnerContext.SESSION_PARTNER_NAME, partner.getPartnerName());
        session.set(PartnerContext.SESSION_DISPLAY_NAME,
                user.getDisplayName() == null ? user.getUsername() : user.getDisplayName());

        user.setLastLoginTime(LocalDateTime.now());
        partnerUserMapper.updateById(user);

        log.info("伙伴登录成功: partnerId={}, userId={}, username={}",
                partner.getId(), user.getId(), user.getUsername());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", StpUtil.getTokenValue());
        body.put("tokenName", "Authorization");
        body.put("expiresIn", StpUtil.getTokenTimeout());
        body.put("profile", buildProfile(user, partner));
        return body;
    }

    public void logout() {
        StpUtil.logout();
    }

    public Map<String, Object> profile() {
        Long userId = PartnerContext.requirePartnerUserId();
        PartnerUser user = partnerUserMapper.selectById(userId);
        if (user == null) {
            throw BusinessException.unauthorized("伙伴账号不存在，请重新登录");
        }
        Partner partner = partnerMapper.selectById(user.getPartnerId());
        if (partner == null) {
            throw BusinessException.unauthorized("伙伴不存在，请联系平台");
        }
        return buildProfile(user, partner);
    }

    private Map<String, Object> buildProfile(PartnerUser user, Partner partner) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("partnerId", partner.getId());
        p.put("partnerCode", partner.getPartnerCode());
        p.put("partnerName", partner.getPartnerName());
        p.put("partnerLevel", partner.getPartnerLevel());
        p.put("cooperationStatus", partner.getCooperationStatus());
        p.put("contractEnd", partner.getContractEnd());
        p.put("settlementCycle", partner.getSettlementCycle());
        p.put("userId", user.getId());
        p.put("username", user.getUsername());
        p.put("displayName", user.getDisplayName());
        p.put("roleCode", user.getRoleCode());
        p.put("phone", user.getPhone());
        p.put("email", user.getEmail());
        return p;
    }
}
