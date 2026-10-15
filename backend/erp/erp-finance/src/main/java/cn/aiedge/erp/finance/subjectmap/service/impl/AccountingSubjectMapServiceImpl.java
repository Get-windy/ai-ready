package cn.aiedge.erp.finance.subjectmap.service.impl;

import cn.aiedge.base.config.MyBatisPlusConfig;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.finance.mapper.AccountSubjectMapper;
import cn.aiedge.erp.finance.model.entity.AccountSubject;
import cn.aiedge.erp.finance.subjectmap.AccountingSubjectRole;
import cn.aiedge.erp.finance.subjectmap.dto.AccountingSubjectMapVO;
import cn.aiedge.erp.finance.subjectmap.entity.AccountingSubjectMap;
import cn.aiedge.erp.finance.subjectmap.mapper.AccountingSubjectMapMapper;
import cn.aiedge.erp.finance.subjectmap.service.AccountingSubjectMapService;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 记账科目映射实现。
 *
 * <p>不带缓存：本表最多十几行、每张单据只解析两三次，加缓存的收益抵不上
 * 「保存后要记得失效」这类静默不一致的风险 —— 「页面保存即热生效」靠的就是不缓存。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountingSubjectMapServiceImpl implements AccountingSubjectMapService {

    /** 全局默认行的租户号（与 sys_config 同一口径：0 = 平台级定义，不属于任何租户） */
    private static final long GLOBAL_TENANT = 0L;

    private final AccountingSubjectMapMapper subjectMapMapper;
    private final AccountSubjectMapper accountSubjectMapper;

    @Override
    public String codeOf(AccountingSubjectRole role) {
        if (role == null) {
            return null;
        }
        Long tenantId = currentTenant();
        if (tenantId != null) {
            String code = effectiveCodes(tenantId).get(role.getKey());
            if (code != null) {
                return code;
            }
        }
        return role.getDefaultCode();
    }

    @Override
    public List<AccountingSubjectMapVO> list() {
        Long tenantId = currentTenant();
        Map<String, String> effective = effectiveCodes(tenantId);
        // 判「已被本租户覆盖」只能用本租户行 —— 混进全局行的话每个角色都会显示成「自定义」
        Map<String, AccountingSubjectMap> tenantRows = tenantRows(tenantId);

        List<AccountingSubjectMapVO> rows = new ArrayList<>();
        Map<String, String> nameCache = new HashMap<>();
        for (AccountingSubjectRole role : AccountingSubjectRole.values()) {
            AccountingSubjectMap own = tenantRows.get(role.getKey());
            boolean overridden = own != null;
            String shownCode = effective.getOrDefault(role.getKey(), role.getDefaultCode());
            rows.add(new AccountingSubjectMapVO()
                    .setRoleKey(role.getKey())
                    .setRoleLabel(role.getLabel())
                    .setRoleDesc(role.getDesc())
                    .setDefaultCode(role.getDefaultCode())
                    .setDefaultCodeName(subjectName(role.getDefaultCode(), nameCache))
                    .setEffectiveCode(shownCode)
                    .setEffectiveCodeName(subjectName(shownCode, nameCache))
                    .setOverridden(overridden)
                    .setRemark(overridden ? own.getRemark() : null));
        }
        return rows;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void save(List<AccountingSubjectMapVO> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        Long tenantId = writableTenant();
        for (AccountingSubjectMapVO item : items) {
            AccountingSubjectRole role = AccountingSubjectRole.ofKey(item.getRoleKey());
            if (role == null) {
                throw BusinessException.badRequest("未知的记账角色：" + item.getRoleKey());
            }
            String code = item.getEffectiveCode() != null ? item.getEffectiveCode().trim() : null;
            if (code == null || code.isEmpty()) {
                throw BusinessException.badRequest("「" + role.getLabel() + "」的科目不能为空");
            }
            // 必须能在本租户的会计科目档案里查到：配错码会让**后续每一张单据**在生成凭证时
            // 抛「科目编码不存在」，而记账那段代码的语义是「失败不阻断单据」⇒ 故障会以
            // 「单据一切正常、账上就是没有」这种最难查的形态出现。宁可保存时就拒。
            AccountSubject subject = accountSubjectMapper.findBySubjectCode(code)
                    .orElseThrow(() -> BusinessException.badRequest(
                            "科目编码不存在：" + code + "（" + role.getLabel() + "）"));

            AccountingSubjectMap exist = subjectMapMapper.findOne(tenantId, role.getKey());
            if (exist == null) {
                subjectMapMapper.insertRow(new AccountingSubjectMap()
                        .setId(IdWorker.getId())
                        .setTenantId(tenantId)
                        .setRoleKey(role.getKey())
                        // 落库存编码的规范形式（去空格、以档案里的写法为准）
                        .setSubjectCode(subject.getSubjectCode())
                        .setRemark(item.getRemark()));
            } else {
                subjectMapMapper.updateRow(new AccountingSubjectMap()
                        .setTenantId(tenantId)
                        .setRoleKey(role.getKey())
                        .setSubjectCode(subject.getSubjectCode())
                        .setRemark(item.getRemark()));
            }
        }
        log.info("记账科目映射已保存：tenantId={}, 行数={}", tenantId, items.size());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reset(String roleKey) {
        AccountingSubjectRole role = AccountingSubjectRole.ofKey(roleKey);
        if (role == null) {
            throw BusinessException.badRequest("未知的记账角色：" + roleKey);
        }
        Long tenantId = writableTenant();
        int n = subjectMapMapper.deleteByRole(tenantId, roleKey, null);
        log.info("记账科目映射恢复默认：tenantId={}, roleKey={}, 删除覆盖行={}", tenantId, roleKey, n);
    }

    // ──────────────────────────── 内部 ────────────────────────────

    /**
     * 当前生效值：{@code role_key → subject_code}。
     *
     * <p>{@code listEffective} 按 tenant_id 升序返回（全局行 0 在前、租户行在后），
     * 顺序折叠即「后者覆盖前者」，这里不用再判优先级。</p>
     */
    private Map<String, String> effectiveCodes(Long tenantId) {
        Map<String, String> map = new HashMap<>();
        if (tenantId == null) {
            return map;
        }
        for (AccountingSubjectMap row : subjectMapMapper.listEffective(tenantId)) {
            if (row.getRoleKey() != null && row.getSubjectCode() != null) {
                map.put(row.getRoleKey(), row.getSubjectCode());
            }
        }
        return map;
    }

    /**
     * 本租户自己配过的行：{@code role_key → 行}。
     *
     * <p>刻意单独查一次而不是复用 {@link #effectiveCodes}：那个方法混了全局行，
     * 用它判「已覆盖」会让每个租户的每个角色都显示成「自定义」。</p>
     */
    private Map<String, AccountingSubjectMap> tenantRows(Long tenantId) {
        Map<String, AccountingSubjectMap> map = new HashMap<>();
        if (tenantId == null) {
            return map;
        }
        for (AccountingSubjectMap row : subjectMapMapper.listByTenant(tenantId)) {
            map.put(row.getRoleKey(), row);
        }
        return map;
    }

    /** 科目码 → 科目名；查不到返回 null（界面上退化成只显示编码，不是错误） */
    private String subjectName(String code, Map<String, String> cache) {
        if (code == null || code.isEmpty()) {
            return null;
        }
        if (cache.containsKey(code)) {
            return cache.get(code);
        }
        String name = accountSubjectMapper.findBySubjectCode(code)
                .map(AccountSubject::getSubjectName)
                .orElse(null);
        cache.put(code, name);
        return name;
    }

    private Long currentTenant() {
        try {
            return MyBatisPlusConfig.getCurrentTenantIdValue();
        } catch (Exception e) {
            // 无会话上下文（调度线程/未登录）不是错误：按全局默认 + 代码默认解析
            log.debug("取当前租户失败，记账科目按全局默认解析: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 写入必须有确定的租户 —— **不许写全局行(0)**：那等于一个租户的改动影响所有租户，
     * 而页面上没有任何地方提示这一点。平台级默认由迁移播种，改它属另一件事。
     */
    private Long writableTenant() {
        Long tenantId = currentTenant();
        if (tenantId == null || tenantId == GLOBAL_TENANT) {
            throw BusinessException.badRequest("无法确定当前租户，不能保存记账科目映射");
        }
        return tenantId;
    }
}
