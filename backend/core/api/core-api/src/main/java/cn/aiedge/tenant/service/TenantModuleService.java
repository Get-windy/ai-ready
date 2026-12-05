package cn.aiedge.tenant.service;

import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.entity.SysTenantModule;
import cn.aiedge.base.mapper.SysTenantModuleMapper;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.module.mapper.SysModuleMapper;
import cn.aiedge.module.model.PlatformModules;
import cn.aiedge.module.model.SysModule;
import cn.aiedge.tenant.mapper.TenantModuleTombstoneMapper;
import cn.aiedge.wms.inventory.service.InventoryReconcileService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 租户模块调用权服务
 * 管理租户已购买模块的校验、查询等
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantModuleService {

    /** 「系统」模块：平台级，只属于系统租户（V11.455.0 裁定，见 {@link #assignModule}）。 */
    private static final String SYSTEM_MODULE_CODE = PlatformModules.SYSTEM_MODULE_CODE;
    /** 系统租户 id：本仓 `admin` 即该租户（`sys_role.SUPER_ADMIN.tenant_id = 1`）。 */
    private static final Long SYSTEM_TENANT_ID = PlatformModules.SYSTEM_TENANT_ID;
    /** purchase_type 缺省值（与 V11.454.0 回填口径一致：不加期限即永久）。 */
    private static final String DEFAULT_PURCHASE_TYPE = "permanent";

    /** 可选模块码：WMS 库内作业（V11.600.0 从 warehouse 拆出）。开通它要顺带校准库位账。 */
    private static final String WMS_MODULE_CODE = "wms";

    /**
     * **基础版**（{@code basic}）模块集：最基本的 ERP 能力。
     *
     * <p>2026-12-04 用户定稿：只保留核心 ERP ——
     * 销售（sale）、采购（purchase）、仓储（warehouse）、财务（finance）、
     * 资料（master-data）、设置（settings）。</p>
     *
     * <p>不含：配送（dms）、客户服务（crm）、WMS 库内库位（wms）、外链同步（sync）、
     * 营销（marketing）、人力资源（hr）、分析（analytics）、协议（agreement）、
     * 交易（trade）、AI（ai）。</p>
     */
    public static final Set<String> BASIC_TENANT_MODULE_CODES = Set.of(
            "sale",         // 销售管理
            "purchase",     // 采购管理
            "warehouse",    // 仓储管理
            "finance",      // 财务管理
            "master-data",  // 资料
            "settings"      // 设置（租户级管理设置）
    );

    /**
     * 历史默认集别名：等同基础版，保留给不关心档位的调用方（如 {@link #assignDefaultModules}）。
     */
    public static final Set<String> DEFAULT_TENANT_MODULE_CODES = BASIC_TENANT_MODULE_CODES;

    /**
     * **可单独购买的加装模块**：档位默认不发放，但已开通的**不在档位同步时回收**。
     *
     * <p>2026-12-05 用户口径：商城（{@code trade}）是企业版自带；
     * 基础版/专业版需要单独购买后才能使用。平台在「模块授权」里给租户开通后，
     * 后续改档位或重跑同步不能把它当“档位外多余模块”删掉。</p>
     *
     * <p>因此 {@link #assignModulesForLevel} 的「多退」环节会跳过本清单中的模块：
     * 有就保留，没有也不自动加。</p>
     */
    public static final Set<String> ADDON_TENANT_MODULE_CODES = Set.of("trade");

    private final SysTenantModuleMapper tenantModuleMapper;
    /** 「含墓碑行」读写：BaseMapper 受 @TableLogic 限制，看不见也改不到软删行，见该 Mapper 类注释。 */
    private final TenantModuleTombstoneMapper tombstoneMapper;
    /** 模块目录（`sys_module`）：开通前必须校验模块码真实存在，防往映射表里塞垃圾码。 */
    private final SysModuleMapper sysModuleMapper;
    /** 租户表（`sys_tenant`，在 IGNORE_TENANT_TABLES 里）：开通/停用前校验目标租户真实存在。 */
    private final TenantMapper tenantMapper;

    /**
     * wms 库位账校准（开通 {@code wms} 时调用）。
     *
     * <p>用 {@link ObjectProvider} 而不是直接注入：本类在 core-api，WMS 是可选模块，
     * 万一某个部署形态里没有 wms 模块，这里不该把整个租户模块服务拖成启动失败。
     * 同时这也避开了 {@code TenantModuleService → wms → erp-stock} 的构造期强依赖。</p>
     */
    private final ObjectProvider<InventoryReconcileService> wmsReconcileProvider;

    /**
     * 获取租户的有效模块编码集合
     * 过滤条件：未删除 + 状态正常 + 未过期
     *
     * <p>读失败时返回空集合（= "没开通"）。调用方若需要区分「真的没开通」与「读不出来」，
     * 用 {@link #getValidModuleCodesStrict(Long)}。</p>
     */
    public Set<String> getValidModuleCodes(Long tenantId) {
        try {
            return getValidModuleCodesStrict(tenantId);
        } catch (Exception e) {
            log.error("获取租户模块调用权失败: tenantId={}", tenantId, e);
            return Collections.emptySet();
        }
    }

    /**
     * 与 {@link #getValidModuleCodes(Long)} 同口径，但**不吞异常**。
     *
     * <p>给模块 entitlement 门用：那道门必须能区分
     * ①「这个租户确实没开通该模块」（→ 403，正常业务结果）与
     * ②「这次读库失败了」（→ 不能当成 ①，否则一次 DB 抖动会把整个租户打成 403）。
     * 原来只有一个吞异常的版本，两种情况在返回值上完全一样。</p>
     */
    public Set<String> getValidModuleCodesStrict(Long tenantId) {
        if (tenantId == null) {
            return Collections.emptySet();
        }

        // 走 mapper 里显式忽略租户拦截器的方法：本表的 tenant_id 是**数据归属**列（给谁开通了），
        // 不是"本次会话属于谁"；调用方传的 tenantId 就是判定的主体。若再叠一层会话租户注入，
        // 「判定租户 ≠ 会话租户」时会变成恒空 = 该租户什么都没开通 ⇒ 整个租户的菜单/接口被打死。
        List<SysTenantModule> modules = tenantModuleMapper.selectValidByTenantId(tenantId);

        LocalDateTime now = LocalDateTime.now();
        return modules.stream()
                .filter(m -> m.getExpireTime() == null || now.isBefore(m.getExpireTime()))
                .map(SysTenantModule::getModuleCode)
                .collect(Collectors.toSet());
    }

    /**
     * 检查租户是否拥有指定模块的有效调用权
     *
     * @param tenantId   租户ID
     * @param moduleCode 模块编码（支持前缀匹配，如 "sale:order" 匹配 "sale" 或 "sale:order"）
     * @return true=有权限
     */
    public boolean hasModuleAccess(Long tenantId, String moduleCode) {
        if (tenantId == null || moduleCode == null) {
            return false;
        }

        Set<String> validCodes = getValidModuleCodes(tenantId);
        if (validCodes.isEmpty()) {
            return false;
        }

        // 精确匹配
        if (validCodes.contains(moduleCode)) {
            return true;
        }

        // 前缀匹配（如 "sale:order:view" 匹配 "sale:order" 或 "sale"）
        String prefix = moduleCode;
        while (prefix.contains(":")) {
            prefix = prefix.substring(0, prefix.lastIndexOf(':'));
            if (validCodes.contains(prefix)) {
                return true;
            }
        }
        return validCodes.contains(prefix);
    }

    /**
     * 获取租户的所有模块记录（包含已过期）
     */
    public List<SysTenantModule> getTenantModules(Long tenantId) {
        if (tenantId == null) {
            return Collections.emptyList();
        }
        // 同上：显式忽略租户注入 + 显式条件（含已停用/已过期，仅按 deleted 过滤）
        return tenantModuleMapper.selectByTenantIdIgnoreTenant(tenantId);
    }

    /**
     * 为租户开通模块（平台侧，「只增不减」的幂等写入口）。
     *
     * <p><b>幂等 + 复活软删行（平台-MODULE-01 遗留① 的真实缺陷）</b>：
     * 本仓 {@code SysTenantModule.deleted} 带 {@code @TableLogic}，BaseMapper 的
     * {@code selectOne} / {@code updateById} 都看不见也改不到墓碑行（deleted = 1）。
     * 于是「停用后重新开通」在旧写法里会走 else 分支 INSERT 第二行。
     * <b>实测（2026-09-22，`pg_indexes`）</b>：
     * {@code SELECT indexname, indexdef FROM pg_indexes WHERE tablename='sys_tenant_module'}
     * 只返回 {@code sys_tenant_module_pkey}（唯一索引在 id 上），
     * <b>{@code sys_tenant_module} 上没有 (tenant_id, module_code) 唯一索引</b>
     * ⇒ 盲插不会撞键报错，而是**静默留下重复行**（比报错更难发现）。
     * 故这里按实测结论选择「先查含墓碑行的主记录，命中墓碑就复活它」，
     * 而不是「先查有效行、查不到就插」。</p>
     *
     * <p><b>校验（防止越权/脏数据）</b>：① 模块码必须存在于 {@code sys_module} 目录，
     * 否则拒绝（脏码会在 entitlement 前缀解析里变成永远拦不住的洞）；
     * ② {@code system} 是平台级模块，只允许开通给系统租户（tenant_id = 1），
     * 依据 V11.455.0 的裁定（该迁移自检「system 模块的开通租户必须恰好只有 1」）。
     * ③ 本方法**不负责**让 entitlement 门立即生效 —— 缓存失效由调用方
     * （{@code TenantModuleController}）在写成功后调
     * {@code ModuleEntitlementService#evictTenant} 完成：这里不能注入它，
     * 那会形成 {@code ModuleEntitlementService → TenantModuleService} 的循环依赖。</p>
     *
     * @return 落库后的开通记录（复用行或新建行）
     */
    public SysTenantModule assignModule(Long tenantId, String moduleCode,
                                        String purchaseType, LocalDateTime expireTime) {
        SysTenantModule granted = doAssignModule(tenantId, moduleCode, purchaseType, expireTime);
        // 开通 wms ⇒ 立刻按 erp_stock 给这家租户的库位账做一次幂等建档。
        // 为什么挂在这里：2026-10-02 实测过"给老租户补开 wms 但库位账是空的"这种状态，
        // 那时 WMS 内部作业（拣货/移库）会因为查不到库位行而失败。校准失败只记日志 ——
        // 自 L0 改造后，库位账空着也不影响 ERP 基础单据（见 InventoryChangeEventListener）。
        if (WMS_MODULE_CODE.equals(granted.getModuleCode())) {
            calibrateWmsLedger(tenantId);
        }
        return granted;
    }

    /**
     * 开通 wms 后给该租户幂等建档；失败只记日志，绝不让开通动作失败。
     */
    private void calibrateWmsLedger(Long tenantId) {
        InventoryReconcileService reconcile = wmsReconcileProvider.getIfAvailable();
        if (reconcile == null) {
            log.warn("开通 wms 后需要给租户[{}]的库位账建档，但本部署没有 InventoryReconcileService —— "
                    + "请用 `POST /api/wms/inventory/init-from-erp`（租户自己登录后调）补建档", tenantId);
            return;
        }
        try {
            Map<String, Object> r = reconcile.calibrateForTenant(tenantId);
            log.info("开通 wms 后已校准租户[{}]的库位账: created={}, skipped={}, error={}",
                    tenantId, r.get("created"), r.get("skipped"), r.get("error"));
        } catch (Exception e) {
            log.error("开通 wms 后校准租户[{}]库位账失败（不阻断开通）", tenantId, e);
        }
    }

    private SysTenantModule doAssignModule(Long tenantId, String moduleCode,
                                           String purchaseType, LocalDateTime expireTime) {
        if (tenantId == null) {
            throw BusinessException.badRequest("租户ID不能为空");
        }
        requireExistingTenant(tenantId);
        SysModule catalog = requireCatalogModule(moduleCode);
        String code = catalog.getModuleCode();

        if (SYSTEM_MODULE_CODE.equals(code) && !SYSTEM_TENANT_ID.equals(tenantId)) {
            throw BusinessException.badRequest(
                    "「系统」模块是平台级模块，只能开通给系统租户（tenant_id=1）；"
                            + "租户级的管理设置请开通「设置」（settings）模块");
        }

        String type = (purchaseType == null || purchaseType.isBlank())
                ? DEFAULT_PURCHASE_TYPE : purchaseType.trim();

        SysTenantModule existing = tombstoneMapper.selectAnyIncludingDeleted(tenantId, code);

        if (existing == null) {
            SysTenantModule module = new SysTenantModule();
            module.setTenantId(tenantId);
            module.setModuleCode(code);
            module.setModuleName(catalog.getModuleName());
            module.setPurchaseType(type);
            module.setExpireTime(expireTime);
            module.setStatus(0);
            module.setDeleted(0);
            tenantModuleMapper.insert(module);
            log.info("开通租户模块: tenantId={}, module={}, type={}", tenantId, code, type);
            return module;
        }

        if (existing.getDeleted() != null && existing.getDeleted() == 1) {
            // 复活墓碑行：显式 SQL（BaseMapper 的 update 会附带 where deleted = 0，改不动墓碑）
            int rows = tombstoneMapper.reviveById(existing.getId(), catalog.getModuleName(), type, expireTime);
            if (rows != 1) {
                throw BusinessException.internalError(
                        "重新开通模块失败：未能复活开通记录 id=" + existing.getId()
                                + "（tenantId=" + tenantId + ", module=" + code + "）");
            }
            log.info("重新开通（复活已停用记录）租户模块: tenantId={}, module={}, id={}, type={}",
                    tenantId, code, existing.getId(), type);
            existing.setDeleted(0);
            existing.setStatus(0);
            existing.setModuleName(catalog.getModuleName());
            existing.setPurchaseType(type);
            existing.setExpireTime(expireTime);
            return existing;
        }

        // 已有有效行 ⇒ 就地更新（幂等：重复开通不新增行、不改主键）
        existing.setModuleName(catalog.getModuleName());
        existing.setPurchaseType(type);
        existing.setExpireTime(expireTime);
        existing.setStatus(0);
        tenantModuleMapper.updateById(existing);
        log.info("更新租户模块调用权: tenantId={}, module={}, id={}, type={}",
                tenantId, code, existing.getId(), type);
        return existing;
    }

    /**
     * 为新租户开通默认模块（{@link #DEFAULT_TENANT_MODULE_CODES}）。
     *
     * <p>等价于 {@code assignModulesForLevel(tenantId, null)}，保留给不关心档位的调用方。</p>
     *
     * @return 成功开通的模块数（注册表里缺某个码时跳过并告警，不让租户开通整体失败）
     */
    public int assignDefaultModules(Long tenantId) {
        return assignModulesForLevel(tenantId, null);
    }

    /**
     * 按**租户档位**精确同步模块（多退少补，幂等）。
     *
     * <p>档位口径（{@code sys_tenant.level}，2026-12-04 用户定稿）：</p>
     * <ul>
     *   <li>{@code basic}（基础版，含空值）→ {@link #BASIC_TENANT_MODULE_CODES}：
     *       最基本的 ERP（销售/采购/仓储/财务/资料/设置）；</li>
     *   <li>{@code professional}（专业版）→ 模块目录里**除 {@code system}、{@code ai}、{@code trade} 外**
     *       的全部模块（动态取，不是硬编码快照）；{@code trade}（商城）需单独购买；</li>
     *   <li>{@code enterprise}（企业版）→ 模块目录里**除 {@code system} 外**的全部模块
     *       （含 {@code ai} 与 {@code trade}，「全部租户该有的都有」）。</li>
     * </ul>
     *
     * <p><b>加装模块</b>：{@link #ADDON_TENANT_MODULE_CODES}（当前是 {@code trade}）
     * 档位默认不发放；基础版/专业版若已开通则保留，不在「多退」里回收。</p>
     *
     * <p><b>调用点</b>：租户审批开通（{@code TenantRegistrationService#approve}）、
     * 平台修改租户等级（{@code TenantController#update}）。两处都必须调用，
     * 否则会出现「档位已是企业版、模块却还是基础版」的错位（2026-12-04 实踩）。</p>
     *
     * <p><b>多退少补</b>（开发阶段用户口径 2026-12-04「按最新口径收口」）：
     * 升级会补齐模块，降级会回收档位外的模块，使租户的有效模块集与档位**基本一致**。
     * 例外是 {@link #ADDON_TENANT_MODULE_CODES}（当前 {@code trade}）：已购买的开通则保留。
     * 回收是软删（`deleted=1`），记录仍在，后续升级可复活。</p>
     *
     * <p><b>缓存失效由调用方负责</b>：entitlement 的租户开通集合有 30 秒进程内缓存，
     * 而本类不能注入 {@code ModuleEntitlementService}（会形成循环依赖），
     * 故与 {@code TenantModuleController} 同口径，调用方写成功后自行
     * {@code ModuleEntitlementService#evictTenant}。</p>
     *
     * @return 成功开通的模块数（注册表里缺某个码时跳过并告警，不让租户开通整体失败）
     */
    public int assignModulesForLevel(Long tenantId, String level) {
        if (tenantId == null) {
            throw BusinessException.badRequest("租户ID不能为空");
        }
        requireExistingTenant(tenantId);
        // 系统租户（tenant_id = 1）本就持有平台侧全套权益，不套用"新租户默认集"
        if (PlatformModules.isSystemTenant(tenantId)) {
            return 0;
        }
        String normalized = level == null ? "" : level.trim();
        Set<String> codes;
        if ("enterprise".equalsIgnoreCase(normalized)) {
            codes = tenantModuleCatalogCodes(true, true);
        } else if ("professional".equalsIgnoreCase(normalized)) {
            codes = tenantModuleCatalogCodes(false, false);
        } else {
            codes = BASIC_TENANT_MODULE_CODES;
        }
        int assigned = 0;
        for (String code : codes) {
            try {
                assignModule(tenantId, code, null, null);
                assigned++;
            } catch (BusinessException e) {
                // 注册表里没有该码（模块被摘掉/改名）不该阻断租户开通 —— 记录并继续
                log.warn("租户模块开通跳过: tenantId={}, level={}, module={}, 原因={}",
                        tenantId, level, code, e.getMessage());
            }
        }

        // 多退：档位之外的模块软删，保证「档位 = 有效模块集」（加装模块除外）。
        int revoked = 0;
        for (SysTenantModule current : tenantModuleMapper.selectByTenantIdIgnoreTenant(tenantId)) {
            String code = current.getModuleCode();
            if (code == null || codes.contains(code)) {
                continue;
            }
            // 加装模块（商城 trade）由基础版/专业版单独购买：已开通即保留，不参与档位回收。
            if (ADDON_TENANT_MODULE_CODES.contains(code)) {
                continue;
            }
            try {
                removeModule(tenantId, code);
                revoked++;
            } catch (BusinessException e) {
                log.warn("租户模块回收跳过: tenantId={}, level={}, module={}, 原因={}",
                        tenantId, level, code, e.getMessage());
            }
        }

        log.info("租户模块同步完成: tenantId={}, level={}, 开通={}/{}, 回收={}",
                tenantId, level, assigned, codes.size(), revoked);
        return assigned;
    }

    /**
     * 模块目录里可供租户使用的模块集合（动态取，**不含平台级 system**）。
     *
     * <p>专业版 = 除 ai、trade 外全部；企业版 = 全部。以后新增的非 AI/非 trade 模块
     * 会自动进入专业版/企业版，不用再改代码里的白名单。</p>
     *
     * @param includeAi    企业版传 true；专业版传 false
     * @param includeTrade 企业版传 true；专业版传 false（商城需单独购买）
     */
    private Set<String> tenantModuleCatalogCodes(boolean includeAi, boolean includeTrade) {
        return sysModuleMapper.selectInstalledModules().stream()
                .filter(m -> m.getStatus() == null || m.getStatus() == 1)
                .map(SysModule::getModuleCode)
                .filter(code -> code != null && !code.isBlank())
                .filter(code -> !SYSTEM_MODULE_CODE.equals(code))
                .filter(code -> includeAi || !"ai".equals(code))
                .filter(code -> includeTrade || !"trade".equals(code))
                .collect(Collectors.toSet());
    }

    /**
     * 停用（软删）租户模块调用权 —— 与 {@link #assignModule} 成对。
     *
     * <p><b>业务约束</b>：{@code system} 是平台级模块，系统租户（tenant_id = 1）必须保留。
     * V11.455.0 的自检断言「system 模块的有效开通租户恰好只有 1」，
     * 故 {@code remove(1, "system")} 必须拒绝 —— 否则会把平台自己的权限底座关掉，
     * 且让那次迁移的不变式失效。</p>
     *
     * <p>未开通（无有效行）时抛 404 而不是静默成功：平台界面上「停用一个本来就没开的模块」
     * 大概率是操作错对象，明确报错比假装成功更容易定位。</p>
     */
    public void removeModule(Long tenantId, String moduleCode) {
        if (tenantId == null) {
            throw BusinessException.badRequest("租户ID不能为空");
        }
        requireExistingTenant(tenantId);
        SysModule catalog = requireCatalogModule(moduleCode);
        String code = catalog.getModuleCode();

        if (SYSTEM_MODULE_CODE.equals(code) && SYSTEM_TENANT_ID.equals(tenantId)) {
            throw BusinessException.badRequest(
                    "「系统」模块是平台级模块，系统租户（tenant_id=1）必须保留，不允许停用");
        }

        SysTenantModule existing = tombstoneMapper.selectAnyIncludingDeleted(tenantId, code);
        if (existing == null || (existing.getDeleted() != null && existing.getDeleted() == 1)) {
            throw BusinessException.notFound("该租户未开通模块：" + code + "（无需停用）");
        }

        tenantModuleMapper.delete(
                new LambdaQueryWrapper<SysTenantModule>()
                        .eq(SysTenantModule::getTenantId, tenantId)
                        .eq(SysTenantModule::getModuleCode, code)
        );
        log.info("停用租户模块调用权: tenantId={}, module={}", tenantId, code);
    }

    /**
     * 校验目标租户真实存在（未删除），不存在直接 404。
     *
     * <p><b>为什么必须查这一步（2026-09-27 实测缺陷）</b>：开通/停用都是「按前端传入的 tenantId 写一行」，
     * 而此前**没有任何一步校验这个租户存在** —— {@code sys_tenant_module} 上也没有
     * {@code (tenant_id, module_code)} 外键或唯一约束，于是「传错租户 id」不会报错、
     * 只会**静默写下一行指向不存在租户的记录**，接口还返回「模块开通成功」。</p>
     *
     * <p>实测触发路径很常见：租户走自助注册拿到的是**雪花 ID**（如
     * {@code 2104174925502435330}），前端若用 JS 的 {@code Number()} 传（只有 53 位精度）
     * 会被截断成 {@code 2104174925502435300}，于是本次开通就落到了一个不存在的租户上
     * （实测留下悬空行 {@code sys_tenant_module.tenant_id = 2104174925502435300}）。
     * 前端已改为按字符串传，这里再加一道服务端兜底：**错就是错，不要静默成功**。</p>
     */
    private void requireExistingTenant(Long tenantId) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || Integer.valueOf(1).equals(tenant.getDeleted())) {
            throw BusinessException.notFound(
                    "租户不存在：tenantId=" + tenantId + "（请确认传入的是完整租户 id；"
                            + "雪花 id 在前端必须按字符串传递，不能用 Number）");
        }
    }

    /**
     * 校验模块码存在于 {@code sys_module} 模块目录，并返回目录行。
     *
     * <p>复用 {@code SysModuleMapper#selectInstalledModules()}：它已
     * {@code @InterceptorIgnore(tenantLine)}，能在租户会话里读到平台注册表
     * （{@code sys_module.tenant_id} 恒为 0，不忽略则一行都读不出来）。</p>
     */
    private SysModule requireCatalogModule(String moduleCode) {
        if (moduleCode == null || moduleCode.isBlank()) {
            throw BusinessException.badRequest("模块编码不能为空");
        }
        String code = moduleCode.trim();
        return sysModuleMapper.selectInstalledModules().stream()
                .filter(m -> code.equals(m.getModuleCode()))
                .findFirst()
                .orElseThrow(() -> BusinessException.badRequest(
                        "模块编码不存在：" + code + "（未在 sys_module 模块目录中登记，禁止开通）"));
    }
}
