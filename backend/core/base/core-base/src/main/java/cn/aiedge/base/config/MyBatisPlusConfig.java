package cn.aiedge.base.config;

import cn.aiedge.base.org.OrgContextHolder;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * MyBatis-Plus 配置类
 * 包含全局租户隔离拦截器、数据权限拦截器和分页插件
 */
@Configuration
public class MyBatisPlusConfig {

    /** 不需要租户隔离的表名（系统级表） */
    private static final Set<String> IGNORE_TENANT_TABLES = new HashSet<>(Arrays.asList(
        "sys_tenant",             // 租户表本身
        // ── 推广伙伴域（V11.750.0）：平台级资产，归属维度是 partner_id，不是会话租户 ──
        // 除 partner_tenant_binding 外均无 tenant_id 列；不忽略时 SELECT 会被注入
        // `tenant_id = <会话租户>`（字段不存在 ⇒ SQL 报错），INSERT 会被自动补列后整事务回滚。
        // ⚠️ partner_tenant_binding **有** tenant_id，但它是「这条归属属于哪个客户」的数据列，
        //    不是「按会话租户过滤」的隔离列 —— 平台侧必须跨租户读写。
        //    可见性由 Service 显式按 partner_id 过滤（PartnerPortalService），不得省略。
        "partner",
        "partner_user",
        "partner_rule",
        "partner_tenant_binding",
        "partner_commission",
        "partner_settlement",
        "partner_assessment",
        "partner_referral_code",
        "sys_platform_setting",   // 平台级键值配置（无 tenant_id）
        "sys_professional_service", // 专业服务目录（平台资产，tenant_id=0）
        // 套餐目录是平台资产（tenant_id=0），平台后台增删改查必须跨租户。
        // 不忽略时平台会话（tenant_id=1）会把这条平台目录过滤掉，套餐管理页读空/改 0 行。
        "sys_tenant_package",
        // 租户↔菜单授权表（系统 → 租户管理 → 模块授权，菜单 62004）：
        // ⚠️ 这张表的 `tenant_id` 是**数据归属**（「给哪个租户授了什么菜单」），不是「会话租户过滤条件」——
        // 平台侧必须跨租户读写它。不忽略时 `deleteByTenantId(2)` 会被注入 `AND tenant_id = 1`（会话租户）
        // → 删除 0 行、旧授权残留 → 再插入撞 `uk_tenant_menu(tenant_id, menu_id)` 唯一索引
        // （该索引**不含 deleted**，软删行仍占键值）→ 重复保存报 400
        //「请求数据不完整或存在冲突」（2026-09-18 实踩）。
        "sys_tenant_menu",
        // 项目配置：表里有 tenant_id（真库 25 行分属 2 个租户），**保留忽略**的原因是
        // 「平台默认行 tenant_id=0」与「租户管理页按目标租户读写」都必须在会话租户之外操作：
        //   · SysConfigServiceImpl#getValue 本租户没配过时会回落 tenant_id=0 的平台默认行；
        //   · TenantController 的平台运营要按任意目标租户读写配置。
        // 因此隔离不能交给插件，必须由 Mapper/Service 显式写租户谓词。已核全部读路径：
        // SysProjectConfigMapper 四个查询（getConfigValue/selectRowByTenant/selectByGroup/
        // selectAllConfigs）都**强制要求**调用方传入 tenantId；SysConfigServiceImpl、
        // UserPageConfigController、SetMenuConfigController 统一走 scopedTenantId()
        // （会话租户，取不到用平台 0），TenantController 走显式目标租户。
        // ⚠️ 新增任何对本表的查询，必须继续显式带 tenant_id —— 这张表不会替你兜底。
        // 2026-11-15 再审计（7652/1639 行跨租户问题一并核对）：仍**保留忽略**，理由不变；
        // 已逐条复核 5 个调用方（UserPageConfigController / MenuVisibilityServiceImpl /
        // SysConfigServiceImpl / TenantController / PaymentConfigServiceImpl）均显式带租户谓词。
        "sys_project_config",
        "sys_menu",               // 菜单定义系统级共享
        // 自然人锚点（docs/reports/身份与主体模型设计-20261121.md）：
        // 一个人可以同时是 A 租户的员工、B 租户的买家、C 租户往来单位的联系人，
        // 因此这张表**没有 tenant_id**，必须跨租户读写；查询不能假设有租户条件。
        "iam_person",
        // 跨租户共享协议：按 low/high 两个租户存，没有 tenant_id 列；
        // 由 TenantLinkService 显式按「本租户 = low 或 high」过滤。
        "tenant_link",
        "tenant_link_product",
        // 上下游协同：参与方是多个租户，没有单一 tenant_id；
        // 由 ServiceCaseService / CrossTenantService 显式按参与方过滤。
        "tenant_channel",
        "tenant_channel_message",
        "service_case",
        "service_case_participant",
        "service_case_message",
        // 下行业务：订单路由与串货告警跨两个租户，没有单一 tenant_id
        "order_route",
        "diversion_alert",
        // ⚠️ `sys_role_menu` **已于 2026-10-06 从本清单移出**（原注释：「角色菜单分配系统级」）。
        //    依据：该表**有** tenant_id 列，且全库 3 行的 tenant_id 全为 1、只属超管 role_id=1
        //    ⇒ 它是**租户内**的「角色-菜单」边，不是平台级参考数据（与 sys_menu / sys_permission 不同，
        //       那两张靠 tenant_id=0 的行承载"系统级定义"，本表**没有** 0 行）。
        //    移出后：本租户会话按自己的 role 读得到、其它租户会话读不到（隔离更强）；超管经
        //    `isTenantScopeExempt()` 仍全局可视。已核读路径：
        //      · `SysMenuMapper.selectMenuIdsByRoleIds` / `selectMenusByIds` 本就有 @InterceptorIgnore（不受影响）；
        //      · `selectMenusByUserId`、两处 `selectMenuIdsByRoleId`（SysMenuMapper/SysRoleMapper）无注解，
        //        但它们都按"会话租户自己的 role/user"读，加上 tenant 条件正是期望行为；
        //      · `PermissionAuditAspect` / `DatabaseInitializer` 走原生 JDBC，不经拦截器。
        "sys_permission",         // 权限定义系统级
        "sys_role_permission",    // 角色权限分配系统级
        "sys_permission_template", // 权限模板系统级
        // 「模块 → 权限码前缀」映射（V11.454.0）：**平台级参考数据**，行上 tenant_id 恒为 0。
        // 不忽略时：模块 entitlement 门是在**租户会话**里读它的，会被注入
        // `AND tenant_id = <会话租户>` → 一行都读不到 → 前缀解析全空 →
        // 「模块未开通」拦不住任何人，即这道门**静默失效（fail-open）**。
        // 与 sys_menu / sys_permission / sys_role_permission 同性质、同处置。
        "sys_module_permission",
        "sys_user_tenant",        // 用户租户关联表（登录时按用户名跨租户找账号，需要无过滤）
        // 租户硬删除任务表（V11.733.0）：**无 tenant_id 列**，按 tenant_id 显式读写。
        // 不忽略时：SELECT/INSERT 都会被注入不存在的 tenant_id 列 ⇒ SQL 报错，
        // 且异常发生在事务里会让整个「提交删除任务」回滚（2026-12-04 新表，建表即登记）。
        "sys_tenant_deletion_job",
        // 外链同步的**字段映射规则**（2026-09-29）：它是**同步平台级、全租户通用**的，
        // 通用记录行上 tenant_id 恒为 0（表里 `source_config_id = 0` 表示"该平台通用"）。
        // 不忽略时：页面按 (configId, billType) 查会被注入 `AND tenant_id = <会话租户>`
        // → 通用那份一行都读不到 → 「字段映射」页永远空白，用户还以为"本来就没配置"。
        // 与 sys_module_permission 同性质（平台级参考数据）、同处置。
        // ⚠️ 同步过来的**业务数据**不在此列 —— 那些照常按租户隔离。
        // 2026-11-15 再审计：本表 1639 行 tenant_id=0（平台通用）+ 5 行租户自有，
        // 拦截器的 `tenant_id = ?` 无法表达 OR，故**保留忽略**；SynchFieldMappingMapper
        // 已全部改为显式谓词：读 `(tenant_id = #{tenantId} OR tenant_id = 0)`，
        // 写/删 `tenant_id = #{tenantId}`（平台行对租户只读）。
        "sync_field_mapping",
        // ── 外链同步映射 v2（V11.753.0）：四张新表（2026-12-05）─────────────────────────
        // ⚠️ 这四张表的 `tenant_id` 是**数据归属列**（0 = 平台通用方案/字典/目录），
        //    不是「按会话租户过滤」的隔离列 —— 与 `sys_tenant_menu`、`agreement_template` 同性质。
        //    所以**登记忽略**，可见性由服务层按 `profile_id` / `tenant_id` 显式过滤：
        //      · 读：`tenant_id = 本租户 OR (tenant_id = 0 AND profile_code = 'default')`；
        //      · 写：只允许本租户自有行；平台通用方案只有平台超管（按**角色**判，不按权限码）可改，
        //        否则 403 并提示「复制为新方案」——一个租户改坏通用映射会让所有租户的导入一起出错。
        //    不登记忽略的后果：插件给 SELECT 注入 `tenant_id = <会话租户>`
        //    ⇒ 平台默认方案（tenant_id=0）对任何租户会话都读不到
        //    ⇒ 「字段映射」页只剩租户自有方案、平台通用那套凭空消失（`shop_user`/`party` 2026-09-22 实踩同款）。
        //    实现见 cn.aiedge.integration.mapping.service.impl.SyncMappingV2ServiceImpl
        //    （可见性谓词收敛在 visibleProfileFilter / visibleValueMapFilter 两处）。
        "sync_mapping_profile",      // 映射方案（tenant_id=0 且 profile_code=default ⇒ 平台通用、只读）
        "sync_mapping_revision",     // 发布快照（无 tenant_id，归属由 profile_id 表达）
        "sync_value_mapping",        // 值字典（tenant_id=0 的行 = 平台通用字典，对租户只读）
        "sync_source_schema_field",  // 源字段目录（tenant_id=0 的行 = 平台目录）
        // 连接器目录（V11.754.0）：平台资产，无 tenant_id 列；不忽略会被注入
        // `tenant_id = <会话租户>`（字段不存在 ⇒ SQL 报错），连接器列表整页 500。
        "sync_connector",
        // ⚠️ `sys_user` **已于 2026-09-18 从本清单移出**（原注释：「用户表（登录时需要无租户过滤查询）」）。
        //    历史问题：整表不隔离 → 除登录之外的**所有** sys_user 查询都没有租户条件，
        //    于是 `selectUserPage` 的租户条件只能靠 HTTP 查询参数传入（不传＝全库可见），
        //    `getById/updateById` 等按 id 的操作也无归属校验 → 任意租户管理员可读/改/删其它租户账号。
        //    现在改为「**登录链路局部放开**」：登录发生在认证之前（无 Sa-Token 会话），
        //    而 `AiReadyTenantLineInnerInterceptor.shouldSkip()` 在「租户不可解析」时会整体跳过注入，
        //    因此登录用的 `selectByUsername` / `selectByPhone` / `selectByEmail` 与
        //    `TenantRegistrationService`（注册）照常跨租户可查；认证之后的常规查询则自动带上 tenant_id。
        //    **另**：平台超管（SUPER_ADMIN）经 `isTenantScopeExempt()` 整体豁免，保持全局视野（见该方法注释）。
        // ⚠️ `sys_login_log` **已于 2026-11-15 从本清单移出**：表里有 tenant_id（真库 7652 行、
        //    3 个租户值），登录日志是**租户内**数据，不是平台共享数据。
        //    此前忽略导致 `getById(id)`、按条件清理等路径都不带租户条件 ⇒ 任意租户管理员
        //    可按 id 读/清别的租户的登录日志。移出后由本插件自动注入；登录写入发生在认证前
        //    （无 Sa-Token 会话）时 shouldSkip 会整体跳过，调用方显式 setTenantId 照常生效。
        //    `SysLogStubController#buildLoginWrapper` 仍保留显式租户条件（与自动注入同值，幂等）。
        // 系统操作日志（系统 → 日志管理 → 操作日志）与网关访问日志（网关 → 日志 → 访问日志）：
        // ⚠️ 两张表**均无 tenant_id 列**（真库 information_schema 已核，2026-09-27），
        // 它们是**纯技术日志**（一次接口调用 / 一次网关转发），行的归属是「操作者 / 请求」而非「租户」，
        // 本就不该按租户切分 ⇒ 不是"漏加列"。（与 `sys_login_log` 不同：后者**有** tenant_id，
        // 已于 2026-11-15 移出本清单并纳入自动隔离；这两张是表结构上就没有这一列。）
        // 不忽略时：拦截器给 SELECT 注入 `AND tenant_id = <会话租户>`（字段不存在 ⇒ SQL 报错），
        // 给 INSERT **自动补一列** tenant_id（同样字段不存在，报错后**整个事务静默回滚**）——
        // 后果不只是"日志写不进去"，还会连累同事务里的业务写入。
        "sys_system_log",
        "gateway_log",
        "sys_region",             // 行政区划（省/市/区县，全系统公共数据，无tenant_id列）
        "flyway_schema_history",  // Flyway迁移历史表
        "sys_print_chain_item",   // 打印链路项（无tenant_id列）
        // 用户三方账号绑定（钉钉/企业微信/飞书）：**无 tenant_id 列**。
        // 归属是「用户」而非「租户」—— 一个用户可能属于多个企业，绑定关系跟着人走；
        // 且三方登录发生在认证之前（尚未确定企业），本就必须跨租户查。
        // 不忽略时：INSERT 会被自动补一列不存在的 tenant_id，报错后整个事务静默回滚。
        "sys_user_social_binding",
        "sys_screenshot_task",    // 截图任务（无tenant_id列）
        "dms_event_outbox",       // DMS事件发件箱（无tenant_id列）
        // 定时任务（开发工具 → 定时任务）：平台级调度配置，与租户无关。
        // 不忽略时：迁移/种子写入的行（tenant_id=0）在租户会话下读不到，表现为「页面空白、
        // 触发执行报参数非法」（2026-09-14 实踩）
        "scheduled_task",
        "scheduled_task_log",
        // 模块注册表与版本记录（系统 → 模块管理）：**平台资产**，实测所有行 tenant_id=0。
        // 不忽略时：超管/租户会话访问 /api/module/list 会被注入 `tenant_id = <会话租户>`
        // → 列表恒空（表现为"模块名称一列都没有"），按 id 编辑/停用同样查不到行。
        // 与 sys_module_permission 同性质、同处置；租户是否开通某模块仍由 sys_tenant_module 单独判定。
        "sys_module",
        "sys_module_version",
        // ================== 工作流四表「按表分治」（审计 B1 / 决策 D-2，2026-10-02） ==================
        // 这四张表**不是一类**，此前整批登记在本清单里（一律靠 Service 手写条件）是错的口径。
        //
        // ① `workflow_definition` / `workflow_node` —— **共享定义 + 租户覆盖**，保留显式过滤，**继续忽略**：
        //    系统级内置流程（WorkflowSeedRunner 与迁移种子）落在 `tenant_id = 0`，
        //    租户自建流程落本租户 ⇒ 读口径必须是 `tenant_id IN (:当前租户, 0)`，
        //    写口径必须落当前租户（见 WorkflowServiceImpl#getWorkflowDefinition 系列）。
        //    若让插件自动注入 `tenant_id = <会话租户>`，内置流程（全 0）对任何租户会话都读不到，
        //    「按编码发起流程 / 查看内置流程设计」会整体失效 —— 这是"表建了却读不出来"的经典形态。
        //    ⚠️ 另一后果：启动种子判重（`process_code` 查重）与空租户会话下的可见性同样会失效。
        //    ⇒ **不给这两张表加自动注入**（D-2 拍板）。
        //
        // ② `workflow_instance` / `workflow_task` —— **在途实例与待办，没有"共享"语义**，已移出本清单：
        //    一条审批实例只可能属于某一个租户，不存在"全局默认实例"。挂着 `tenant_id = 0`
        //    只是历史脏值（V11.589.0 已把两表的 0 行回填为 1，并把列默认值收口到 1）。
        //    ⇒ 纳入**强制租户隔离**：读/改由本插件按会话租户自动注入
        //      （SELECT / UPDATE / DELETE），INSERT 由 processInsert 兜底盖章；
        //      `selectById / updateById / selectPage / selectCount / selectMaps` 这些
        //      "按 id 直取"的路径终于也有了归属校验（此前它们不带任何租户条件 = 任意租户可按 id 读改）。
        //
        //    ⚠️ 超管语义**保留**：AiReadyTenantLineInnerInterceptor#shouldSkip 第①支
        //       （isTenantScopeExempt）让平台超管整体豁免 ⇒ 超管仍可跨租户巡检/切换租户，
        //       这是有意的能力，不是漏洞。普通租户会话则由 `TenantHeaderInterceptor` 保证
        //       `X-Tenant-Id == 会话租户`，故"头驱动"的显式条件与自动注入值一致，不会互相打架。
        //
        //    ⚠️ 已知陷阱（改造时按此处理）：本插件对手写 SQL / CTE **不生效或注入出错列**、
        //       对 `inSql / apply` 内嵌 SQL 也不生效。因此这两张表的 4 条手写统计 SQL
        //       （WorkflowInstanceMapper#selectOverallStats / #selectProcessDurations、
        //        WorkflowTaskMapper#selectNodeDurations / #selectDailyTaskStats）
        //        **逐条**加了 `@InterceptorIgnore(tenantLine = "true")` 并自行显式写 `tenant_id` 条件，
        //       避开 JSqlParser 解析 `FILTER (WHERE ...)` / `INTERVAL` / 多表 JOIN 的风险。
        "workflow_definition",
        "workflow_node",
        // 商城装修模板（商城 → 商城设置 → 商城装修）：
        // ⚠️ `shop_template` **无 tenant_id 列**（真库 information_schema 已核；V6.4.0 建表即无）。
        // 该表按设计是**平台共享**（「模板库」14 个行业模板为全租户共用，见 V11.366.0 注释），
        // 不忽略时拦截器会注入 `AND tenant_id = 1` → SQL 直接报「字段 tenant_id 不存在」，
        // 表现为 /template/list 与 /template/library 双双 500（2026-09-14 实踩）。
        "shop_template",
        // 拼团参与记录（营销 → 商城营销 → 商城拼团 →「拼团订单」Tab）：
        // ⚠️ `erp_group_buy_participant` **无 tenant_id 列**（真库 information_schema 已核），
        // 且主表 `erp_group_buy_activity` 才是租户归属方。不忽略时拦截器会注入 `p.tenant_id = 1`
        // → SQL 报「字段 p.tenant_id 不存在」，表现为 /group-buy/order/page 整页 500（2026-09-18 实踩）。
        "erp_group_buy_participant",
        // ⚠️ `biz_party_grade_relation` **已于 2026-09-28 从本清单移出**（V11.542.0 等级体系重构）。
        //    它原先无 tenant_id 列，租户归属靠 party_id 推导——历史上不忽略会让
        //    `SaleOrderServiceImpl.getCustomerGradeCode` 的查询报「字段 tenant_id 不存在」，
        //    又因异常被 catch 吞掉而 **PostgreSQL 已把整个事务标记为 aborted**，最终表现为
        //    **销售订单创建整体 500**（2026-09-18 实踩）。
        //    现在：客户等级关系已迁到 `biz_party_customer_grade`（有 tenant_id）；
        //    本表补上了 tenant_id 列（从 biz_party.tenant_id 回填），只服务「其他」类型，
        //    与其他三张关系表同口径**按会话租户自动过滤** ⇒ 必须移出，否则会变成跨租户可见。
        // 同属资料域「往来单位子表」且**无 tenant_id 列**的其余 3 张表（真库已核，一次性收口同一类问题）：
        // 租户归属均由 party_id 指向的 biz_party 决定，故不注入租户条件；不登记则任一查询都会整事务中止。
        // ⚠️ `biz_party_address` 已于 2026-09-29 从本清单**移除并 DROP**（V11.548.0）——
        //    它无实体、无写入、无读取（「往来单位多地址」从未实现），留着只是指向空表的死条目。
        //    见 docs/遗留孤儿表清理方案-20260929.md §2.3。
        // ⚠️ `biz_party_transaction` 已于 2026-10-01 从本清单**移除并 DROP**（V11.580.0）——
        //    它 0 行、无实体、无写入；此前唯一引用 `PartyMapper.hasTransactions` 是个恒 false
        //    的死检查（查的表没人写），已改为查真实业务单据表 ⇒ 它成为真孤儿。
        "biz_party_role",
        "biz_customer_grade_price",
        "biz_migration_log",
        // 通知记录（通知服务）：⚠️ **无 tenant_id 列**（真库 information_schema 已核，2026-09-22）。
        // 不忽略时拦截器注入 `AND tenant_id = <会话租户>` → SQL 直接报「字段 tenant_id 不存在」
        // ⇒ `/api/core/notification/**` 对**任何租户会话**整块 500（超管因豁免而不报，故长期未暴露；
        // 实测日志 `logs/backend-20260922-020602.log` 的 BadSqlGrammarException）。
        // 归属由 receiver_id（用户）决定，不按租户行过滤，与上面那批「无 tenant_id 列」的表同处置。
        "sys_notification_record",
        // 商城顾客（买家）身份表：**已按 2026-09-22 用户裁定改为「系统级身份」** ——
        // 它就是商城侧的 `sys_user`，`tenant_id` 恒为 0（全局容器）。
        // "这个顾客属于哪个租户"改由 `shop_user_tenant`（顾客 × 租户关联 + 审核状态）表达，
        // 而那张表**不忽略**、由本拦截器按会话租户过滤。
        // ⚠️ 不忽略本表会让**所有租户会话读不到任何商城顾客**（注入 `AND tenant_id = <会话租户>`，
        // 而表里只有 0）—— 商城登录会变成"查无此人"。
        "shop_user",
        // ⚠️ 自然人 × 往来单位（R1）关联表：**无 tenant_id 列**（真库 information_schema 已核，2026-09-22）。
        // 按 DOMAIN-MODEL §3.2 的四条边，R1 的两端都是**系统级主体**（自然人 × 往来单位），
        // 关系本身不归租户 ⇒ 这张表**本就不该有 tenant_id**，不是"漏加列"。
        // 不忽略时拦截器注入 `AND tenant_id = <会话租户>` ⇒ SQL 报「字段 tenant_id 不存在」⇒
        // **商城登录整条链路 500**（`MallAuthServiceImpl#buildIdentities` 要读它；
        // 2026-09-22 由 `tools/verify-mall-shop-entry.cjs` 在真机上首次暴露 —— 此前
        // 因为库里没有任何商城顾客，这条路从未被走通过）。
        // 取数按 `shop_user_id`（本人）为轴，不按租户行过滤，与上面那批同处置。
        "shop_user_party_link",
        // ⚠️⚠️ 阶段 3 的 `party`（往来单位**主档**，V11.497.0 新建）：**共享层表** ——
        // `tenant_id` 恒 **0**（§6.5：0 = 默认共享租户）。它是"单位是谁"，不属于任何一家店。
        // ⚠️ 不登记本清单的后果与 `shop_user` **一模一样**：租户会话查询会被注入
        // `AND tenant_id = <会话租户>`（如 1），而表里全是 0 ⇒ **一行都查不出来** ——
        // 这是"表建了、也回填了，却什么都读不到"的经典形态（`shop_user` 2026-09-22 实踩）。
        //
        // 与它配对的 `party_tenant`（R2 贸易档案）**刻意不忽略**：那张表的 tenant_id 是
        // "档案所属租户"，由租户拦截器按会话租户过滤**正是我们要的**（⑲ 有向边）。
        // ⇒ 两张表一个进一个不进，不是笔误，是层级不同。
        "party",
        // ⚠️ 与 `party` 配套的**三张子表**（`V11.506.0` 建）：`party_cert` / `party_bank` / `party_address`
        // —— 它们记"某个主体的证件/银行/地址"，而主体是**共享层**的 ⇒ 这三张表**本就不该有
        // `tenant_id` 列**（建表时就没有，真库已核），不是"漏加列"。
        // ⚠️ 不登记本清单的后果（2026-09-27 双写实测第一例）：拦截器会给 INSERT **自动补一列**
        // `tenant_id` ⇒ `INSERT INTO party_cert (..., tenant_id) VALUES (..., 1)` ⇒
        // SQL 报「关系 "party_cert" 的 "tenant_id" 字段不存在」⇒ **整条双写被回滚**。
        // （有意思的是这次是"写入"先炸，而 `shop_user`/`party` 那两次是"读不出来"——
        //   同一个根因：表没有租户维度，就不该让拦截器碰它。）
        "party_cert",
        "party_bank",
        "party_address",
        // 开发模板表（系统 → 开发工具 → 模板管理，菜单 62402）：⚠️ **无 tenant_id 列**（真库已核；V6.17.0 建表即无），
        // 平台级共享数据（模板定义不按租户归属 + 代码生成遗留种子同表）。不忽略时拦截器注入 `AND tenant_id = 1`
        // → SQL 报「字段 tenant_id 不存在」→ /api/import-templates 13 个端点全 500（2026-09-19 落库改造引入该表读写）。
        "dev_template",
        // ⚠️⚠️ 协议模块四张表（2026-09-22 裁定⑥，DOMAIN-MODEL §12.1）：**主档是系统级**，
        //   `agreement.tenant_id` 恒为 0，其余三张表同属该协议（版本/条款/平台字典）。
        //
        //   为什么**必须**忽略：协议天然跨租户（平台↔租户、租户↔租户）。若按会话租户自动过滤：
        //   给某份协议存了"创建方租户"，则**乙方一行也查不到** —— 一份只有一方看得见的协议
        //   既无法双签、也无法共同执行，整个模块就白做了。
        //
        //   ⚠️ 代价与防线（这条最容易做错）：自动租户隔离在这四张表上**不生效**，
        //   "看不到别人的协议"完全靠代码里**显式写对的可见性条件**：
        //   `party_a_tenant_id = 会话租户 OR party_b_tenant_id = 会话租户`。
        //   该条件**收敛到唯一一处**（`cn.aiedge.agreement.domain.AgreementVisibility`），
        //   不许在任何 Service 方法里各写一遍；否则迟早漏一处 = 跨租户数据泄露。
        //   真机防线由 `tools/verify-agreement.cjs` 的「第三方会话看不到别人的协议」钉死。
        "agreement",
        "agreement_version",
        "agreement_term",
        "agreement_term_option",
        // ⚠️ 协议**内容层** 8 张表（2026-09-22，DOMAIN-MODEL §13.11）同属系统级，理由同上。
        //   这里统一登记而不是只靠各 Mapper 上的 `@InterceptorIgnore`：两套口径并存时，
        //   漏给某个新 Mapper 加注解就会静默串租户（本模块内容层原先 12 个 Mapper 里只有 9 个加了注解）。
        //   全局清单是**能被一眼看全**的那一处；Mapper 上的注解保留为冗余防线。
        //   ⚠️ 尤其注意 `agreement_template*`：它**带 tenant_id**（平台级填 0、租户级填本租户），
        //   若不忽略，平台级模板(tenant_id=0)对任何租户会话都读不到；忽略后由
        //   `cn.aiedge.agreement.domain.AgreementTemplateVisibility` 显式判定可见性
        //   （平台侧还额外有**合规抽查读权限**，见 §13.9）。
        "agreement_setting",
        "agreement_setting_def",
        "agreement_narrative",
        "agreement_fulfillment_mode",
        "agreement_template",
        "agreement_template_term",
        "agreement_template_setting",
        "agreement_template_narrative",
        // ⚠️ 协议**成立过程与终止** 3 张表（2026-09-22，DOMAIN-MODEL §13.4~§13.7）同属系统级，理由同上：
        //   `agreement_invite`（唯一送达）/ `agreement_signature`（签署留痕）/ `agreement_termination`（终止留痕）。
        //
        //   为什么**必须**忽略：这三张表都是"跨租户契约的过程件"，与父协议同生共死 ——
        //     ① 邀请要发给**另一端**：按会话租户过滤会让收件方一行也读不到，邀请永远打不开；
        //     ② 签署记录要双方都看得到（否则双签无从核对，"我到底签没签"说不清）；
        //     ③ 终止记录要双方都看得到（否则"对方什么时候终止的"只能靠猜）。
        //
        //   ⚠️ 代价与防线：自动租户隔离在这三张表上**不生效**，它们都靠父协议的两端判定。
        //   本模块的纪律是：**先取父协议、过 `AgreementVisibility.assertVisible`，再读这三张表**
        //   （见 `AgreementLifecycleServiceImpl#requireVisibleAgreement`）；邀请另有一层
        //   五绑定判定（`AgreementInviteGuard`：目标主体 + 目标租户 + 目标版本 + 时效 + 一次性），
        //   身份不匹配一律回「这份契约不是发给你的」。
        //   ⇒ 新增任何读这三张表的方法，都必须先过父协议可见性，不许直接按 id 取。
        "agreement_invite",
        "agreement_signature",
        "agreement_termination",

        // ── 历史遗留的「无下划线表名」──
        // 这些表在建表时就没有 tenant_id（或属于早期系统表），必须继续跳过注入，
        // 否则拦截器会补一个不存在的列导致 SQL 报错。
        // ⚠️ 不要再用「表名不含下划线」当通配判据：agreement / invoice / party
        //    等新表同样不含下划线，却**有** tenant_id，通配会让它们静默脱离租户隔离。
        "supplier",
        "users",
        "roles",
        "permissions"
    ));

    /**
     * 该表是否**不参与**租户隔离自动注入（跳过租户插件）。
     *
     * <p>单独抽成 static 而不是内联在 {@code ignoreTable} 里：这是"哪张表被自动隔离"的**唯一判据**，
     * 生产拦截器与单测必须查同一份清单 —— 否则单测构造一份自己的清单，改错清单时测试照样绿
     * （等于没测）。{@code workflow_instance} / {@code workflow_task} 的"已移出清单"正是靠这条被断言。</p>
     *
     * @param tableName SQL 中的表名（大小写与写入的一致）
     * @return true = 跳过注入（系统级/无租户维度的表）
     */
    public static boolean isTenantIgnoredTable(String tableName) {
        if (tableName == null) {
            return true;
        }
        // 只按显式清单豁免。历史上"表名不含下划线就跳过"的通配判断会让
        // agreement/invoice/party 这类有 tenant_id 的表静默失去隔离，已收敛为白名单。
        return IGNORE_TENANT_TABLES.contains(tableName);
    }

    /**
     * 「需要组织维度」的表（B7-2 批 1：销售 + 库存 + 零售三类**头表**）。
     *
     * <p>口径（设计书 §1.3 ②）：<b>只落业务单据头与库存余额，明细表不落</b>。清单外的表，
     * {@code OrgLineInnerInterceptor} 一概不注入 —— 与 {@link #isTenantIgnoredTable} 相反的极性：
     * 租户是「默认隔离、黑名单豁免」，组织是「默认不隔离、白名单启用」。</p>
     *
     * <p><b>为什么是白名单而不是黑名单</b>：组织维度只对少数单据头有意义；若反过来默认注入，
     * 一张没有 {@code org_id} 列的表会被注入不存在字段而整事务中止（这正是租户拦截器历史上踩过的坑）。
     * 白名单下「清单外的表不注入」是天然行为。</p>
     *
     * <p>⚠️ 与 {@link #isOrgDimensionTable(String)} 必须保持**同一份判据**：生产拦截器与单测
     * 都查它，改清单只需改这一处，不会出现「改了清单忘改判据」的双份维护。</p>
     */
    private static final Set<String> ORG_DIMENSION_TABLES = new HashSet<>(Arrays.asList(
        // ── 销售类头表 ──
        "erp_sale_order",          // 销售订单
        "erp_sale_outbound",       // 销售出库单
        "erp_sale_return",         // 销售退货申请单
        "erp_sale_return_doc",     // 销售退货单
        // ── 库存类头表（含库存余额） ──
        "erp_stock",               // 库存余额（非单据，但按组织归属）
        "erp_stock_in",            // 入库单
        "erp_stock_out",           // 出库单
        "erp_stock_transfer",      // 调拨单
        "erp_stock_take",          // 盘点单
        "erp_stock_adjustment",    // 库存调整单
        "erp_stock_assemble",      // 组装单
        "erp_stock_split",         // 拆分单
        "erp_stock_damage",        // 报损单
        "erp_stock_overflow",      // 报溢单
        "erp_stock_cost_adjust",   // 成本调整单
        "erp_stock_replenishment", // 补货单
        // ── 零售类头表 ──
        "erp_retail_order"         // 零售单
    ));

    /**
     * 该表是否**需要**组织维度自动注入（{@code OrgLineInnerInterceptor} 的唯一判据）。
     *
     * <p>表名会先归一化（小写、去引号、去 schema 前缀），因为 JSqlParser 交来的表名可能是
     * {@code public.erp_sale_order} 或带引号形态。未登记的（含 null）一律返回 false ⇒ 不注入。</p>
     *
     * <p>抽成 public static 而不是内联在 Handler 里：这是「哪张表参与组织隔离」的唯一来源，
     * 生产拦截器与单测必须查同一份清单（与 {@link #isTenantIgnoredTable} 同一教训）。</p>
     *
     * @param tableName SQL 中的表名
     * @return true = 需要组织维度（上下文非空时注入 org_id）
     */
    public static boolean isOrgDimensionTable(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return false;
        }
        String normalized = tableName.replace("\"", "").trim().toLowerCase();
        int dot = normalized.lastIndexOf('.');
        if (dot >= 0) {
            normalized = normalized.substring(dot + 1);
        }
        return ORG_DIMENSION_TABLES.contains(normalized);
    }

    /** 临时租户ID（ThreadLocal）- 用于登录等未认证场景 */
    private static final ThreadLocal<Long> TEMP_TENANT_ID = new ThreadLocal<>();

    /**
     * 设置临时租户ID（用于登录流程等未认证场景）
     */
    public static void setTempTenantId(Long tenantId) {
        TEMP_TENANT_ID.set(tenantId);
    }

    /**
     * 清除临时租户ID
     */
    public static void clearTempTenantId() {
        TEMP_TENANT_ID.remove();
    }

    /** 会话里「当前活动租户」的键名：平台超管切换租户时写入，普通用户不使用。 */
    private static final String SESSION_ACTIVE_TENANT = "activeTenantId";

    /**
     * 获取当前租户ID
     *
     * <p><b>2026-10-02 起：平台超管不再「整体豁免」，而是「按活动租户注入」。</b>
     * 超管选定租户后（见 {@link #setActiveTenantId}），所有业务读写按该租户收敛；
     * 未选定时回退到它自己的会话租户。两种情况下**任何时刻都只有一个租户上下文**，
     * 不再有「不带 tenant_id、所有租户混排」的列表。</p>
     *
     * <p>为什么废掉旧的豁免口径：全局豁免下查询不带 tenant_id，读出来的列表**没有租户列可归因** ——
     * 既答不出「这条属于谁」，也分不清「两个租户各有一条」与「同一条被写了两遍」
     * （2026-10-02 实际影响：把 A 租户的单据重复误判成同步写错租户，排查绕了一大圈）。
     * 业界口径是控制平面（平台运营）与数据平面（租户业务）分离，前者用「Act-as 选定租户」，
     * 后者永远只有一个租户上下文。</p>
     */
    public static Long getCurrentTenantIdValue() {
        // 1. 优先使用临时租户ID（用于登录等未认证场景）
        Long tempTenantId = TEMP_TENANT_ID.get();
        if (tempTenantId != null) {
            return tempTenantId;
        }
        try {
            if (StpUtil.isLogin()) {
                // 2. 平台超管：优先「当前活动租户」（切换后业务读写按它收敛）；
                //    未选定时**回退到会话租户**，而不是返回 null —— 否则登录后连自己的
                //    用户信息都查不到（`sys_user` 已不从租户忽略表里放行），系统直接不可用。
                //    与旧口径的关键差别：**任何时刻都有且只有一个租户**，不再存在
                //    「不带 tenant_id 的跨租户混合视图」——那正是本次要消掉的东西。
                if (isTenantScopeExempt()) {
                    Long active = getActiveTenantId();
                    if (active != null) {
                        return active;
                    }
                }
                // 3. 普通用户：登录时写入的会话租户
                Object sessionTenantId = StpUtil.getSession().get("tenantId");
                if (sessionTenantId != null) {
                    return Long.parseLong(sessionTenantId.toString());
                }
            }
        } catch (Exception ignored) {
            // session 不可用时忽略
        }
        // 4. 未登录时返回 null（不注入租户条件）
        return null;
    }

    /**
     * 平台超管当前选定的「活动租户」；未选定或非登录态时为 null。
     *
     * <p>这是「以某租户身份查看」的唯一开关：它只影响超管，普通用户的租户永远来自会话租户。</p>
     */
    public static Long getActiveTenantId() {
        try {
            if (!StpUtil.isLogin()) {
                return null;
            }
            Object cached = StpUtil.getSession().get(SESSION_ACTIVE_TENANT);
            return cached == null ? null : Long.parseLong(cached.toString());
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 设定超管的当前活动租户。
     *
     * <p>调用方**必须**先校验调用者确为平台超管（复用 {@link #isTenantScopeExempt()} 或 HTTP 层的
     * {@code assertPlatformAdmin}），否则等于给任意登录用户开放跨租户视野。</p>
     */
    public static void setActiveTenantId(Long tenantId) {
        StpUtil.getSession().set(SESSION_ACTIVE_TENANT, tenantId);
    }

    /** 退出「以某租户身份查看」，回到未选定状态（此后业务查询按 fail-closed 返回空）。 */
    public static void clearActiveTenantId() {
        try {
            if (StpUtil.isLogin()) {
                StpUtil.getSession().delete(SESSION_ACTIVE_TENANT);
            }
        } catch (Exception ignored) {
            // session 不可用时忽略
        }
    }

    /**
     * 当前会话是否**整体豁免**租户隔离（平台超级管理员）。
     *
     * <p>为什么需要它：MyBatis-Plus 的租户拦截器是**无条件**的 —— 它不认识「超管」这个概念，
     * 一旦给某张表开了自动注入，超管也会被收敛到自己的会话租户。而本库
     * `admin` 是 `is_super_admin = true` + 角色 `SUPER_ADMIN`（`tenant_id = 1` = 系统租户 = 平台自身），
     * 其预期行为是**全局视野 / 可切换租户**（RuoYi 上游亦为「只有超管支持切换租户」）。
     * 若不加豁免，「用 admin 验证开发」会当场失效，且「数据凭空少了」极难被识别成权限问题。
     *
     * <p>⚠️ **这里只能「读缓存」，绝不能实时算角色**：`StpUtil.hasRole(...)` 会去查用户的角色，
     * 那条 SQL 又会经过本租户拦截器 → 再次调用本方法 → **无限递归**（实踩：登录直接
     * `java.lang.StackOverflowError`，表现为「系统异常」。原注释「将租户ID存入 Sa-Token Session，
     * 避免多租户拦截器递归查询」说的就是这件事）。
     * 因此豁免标记由**登录时**写入 Session（那时算角色是安全的），拦截器只做一次 Session 读取。
     *
     * <p>副作用（须知悉）：改动前**已签发**的旧 token 没有这个标记，会被当作「不豁免」而按会话租户收敛，
     * 需**重新登录一次**即可恢复全局视野。
     *
     * <p>与 `SysUserServiceImpl.resolveScopedTenantId` / `SysUserController.assertSameTenant`
     * 的「超管豁免」口径一致（那两处在 HTTP 层，可安全实时判定角色）。
     */
    public static boolean isTenantScopeExempt() {
        try {
            if (!StpUtil.isLogin()) {
                return false;
            }
            Object cached = StpUtil.getSession().get("tenantScopeExempt");
            return cached != null && Boolean.parseBoolean(cached.toString());
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * 是否处于「平台超管、且没有显式选定租户」的状态（2026-10-02 补）。
     *
     * <p><b>为什么要单独有这个方法</b>：超管未选定活动租户时，{@link #getCurrentTenantIdValue()}
     * 会**回退到它的会话租户**（admin 是 tenant 1）。此前没有这个判定，于是拦截器注释里写的
     * 「未选租户 ⇒ fail-closed 查不到 / 拒绝写入」**并不成立** —— 实际是**静默按租户 1 读写**，
     * 新建的业务数据会落进平台租户（比原来的 tenant_id=0 更难发现：它看起来是个合法租户）。
     * 写入守卫需要它来做表级判定，见 {@code AiReadyTenantLineInnerInterceptor#processInsert}。</p>
     *
     * <p>三个条件缺一不可：已登录 + 超管标记 + 既无活动租户又无临时租户（后者是租户开通、
     * 审批回调等流程为「以某租户身份跑一段代码」设置的，不能被误判成"没选租户"）。</p>
     */
    public static boolean isPlatformAdminWithoutSelectedTenant() {
        return isTenantScopeExempt() && getActiveTenantId() == null && TEMP_TENANT_ID.get() == null;
    }

    /**
     * 租户条件处理器（本库**唯一**的租户注入口径）。
     *
     * <p>抽成 static 工厂：{@link #mybatisPlusInterceptor()} 与单测都构造它，保证测的是生产那份判据，
     * 而不是测试里另写一套（后者在清单改错时照样绿 —— 等于没测）。</p>
     */
    static TenantLineHandler tenantLineHandler() {
        return new TenantLineHandler() {
            @Override
            public Expression getTenantId() {
                Long tenantId = getCurrentTenantIdValue();
                // 未登录或无法获取时不注入租户条件（返回null让MyBatis-Plus跳过）
                if (tenantId == null) {
                    return null;
                }
                return new LongValue(tenantId);
            }

            @Override
            public String getTenantIdColumn() {
                return "tenant_id";
            }

            @Override
            public boolean ignoreTable(String tableName) {
                // 跳过系统表和非多租户表（判据收敛到 isTenantIgnoredTable，供单测复用同一口径，
                // 避免"改清单忘了改判据"或两处口径漂移）
                return isTenantIgnoredTable(tableName);
            }

            @Override
            public boolean ignoreInsert(java.util.List<net.sf.jsqlparser.schema.Column> columns, String tenantIdColumn) {
                // INSERT 时如果已手动指定 tenant_id 则保留原值
                return columns != null && columns.stream()
                    .anyMatch(col -> tenantIdColumn.equalsIgnoreCase(col.getColumnName()));
            }
        };
    }

    /**
     * 组织维度条件处理器（B7-2）。
     *
     * <p>把「组织」当作第二维租户交给 {@link OrgLineInnerInterceptor}：列名 {@code org_id}，
     * 取值来自 {@link OrgContextHolder}（页内 / 请求级），表清单来自
     * {@link #isOrgDimensionTable(String)}（单一判据）。上下文为空时 getTenantId() 返回 null，
     * 叠加拦截器的 shouldSkip ⇒ 不注入任何条件。</p>
     *
     * <p>同样抽成 static 工厂，供单测复用生产判据（避免自证式测试）。</p>
     */
    static TenantLineHandler orgLineHandler() {
        return new TenantLineHandler() {
            @Override
            public Expression getTenantId() {
                Long orgId = OrgContextHolder.get();
                return orgId == null ? null : new LongValue(orgId);
            }

            @Override
            public String getTenantIdColumn() {
                return "org_id";
            }

            @Override
            public boolean ignoreTable(String tableName) {
                // 白名单外一律不注入：组织维度只对少数单据头有意义
                return !isOrgDimensionTable(tableName);
            }
        };
    }

    /**
     * 分页插件 + 租户隔离插件 + 组织维度插件 + 数据权限插件
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();

        // 全局租户隔离插件 — 自动为 SELECT/INSERT/UPDATE/DELETE 注入 tenant_id 过滤
        // 使用增强版：租户不可解析（无会话线程）时跳过处理，不再注入字面量 tenant_id=null
        // 注意：必须放在分页插件之前（MyBatis-Plus 官方要求的多插件顺序），
        //      否则分页 count 语句不会注入 tenant_id，出现「total 含其它租户、records 只有本租户」的口径不一致
        interceptor.addInnerInterceptor(new AiReadyTenantLineInnerInterceptor(tenantLineHandler()));

        // 组织维度隔离插件（B7-2）— **紧随租户插件之后**：先租户、后组织，
        // 组织条件只是在租户条件之上再收窄，绝不会放大可见范围。
        // ⚠️ 只对 ORG_DIMENSION_TABLES 白名单内的表生效；上下文为空时不注入（旧行为不变）。
        // 写路径（INSERT）刻意不注入，org_id 取自单据头 —— 见 OrgLineInnerInterceptor 类注释。
        interceptor.addInnerInterceptor(new OrgLineInnerInterceptor(orgLineHandler()));

        // 分页插件（放在租户/组织插件之后：count 语句同时带租户与组织条件，total 与 records 口径一致）
        //
        // maxLimit 是"单页兜底上限"：不设它时，前端传 size=999999 会被翻译成 LIMIT 999999、等同于放行全表。
        //
        // ⚠️ 取值收紧到 500 的前提（2026-10-06 已完成）：
        //   收紧前先扫过全站前端，把 65 处按 999/1000/2000/5000/9999/10000 调 page 接口的地方
        //   改成了「单页 ≤500 + 翻页循环」（参照 views/admin/data/sync/index.vue 的写法）
        //   或走专门的非分页导出接口 —— 否则 maxLimit 的**静默**裁剪会让这些页面悄悄丢数据。
        //   若将来新增页面需要一次取更多行，**用翻页循环**，不要指望在这里放宽上限。
        //
        // 注：本上限只作用于走分页插件的 selectPage；少数返回裸 List 的接口
        //   （如 StockTake /unchecked-products、account /subject/list）不受它约束，
        //   那些接口需要在各自实现里自行限流（已知待办）。
        PaginationInnerInterceptor paginationInterceptor = new PaginationInnerInterceptor(DbType.POSTGRE_SQL);
        paginationInterceptor.setMaxLimit(500L);
        interceptor.addInnerInterceptor(paginationInterceptor);

        // 乐观锁插件（支持 @Version 注解）
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());

        // 注：core-base 原有的「@DataScope 注解式数据权限」（DataScopeAspect + DataScopeContextHolder
        // + DataScopeInterceptor 三件套）已于 2026-09-20 删除 —— 该注解全仓零业务引用，即整条链
        // 从未生效过；而其能力已由 core-api 的 @DataPermission 注解 + 表级自动模式
        // （见 PermissionConfig 的 dataPermissionInterceptorRegistrar）覆盖，
        // 两套并存只会让后来者以为 @DataScope 还能用。

        return interceptor;
    }

    /**
     * 元数据填充处理器
     */
    @Bean
    public MetaObjectHandler metaObjectHandler() {
        return new MetaObjectHandler() {
            /** 当前登录用户；未登录/无会话返回 null（调度线程、种子数据等场景）。 */
            private Long currentUserIdOrNull() {
                try {
                    return StpUtil.isLogin() ? StpUtil.getLoginIdAsLong() : null;
                } catch (Exception ignored) {
                    return null;
                }
            }

            @Override
            public void insertFill(MetaObject metaObject) {
                this.strictInsertFill(metaObject, "createTime", LocalDateTime.class, LocalDateTime.now());
                this.strictInsertFill(metaObject, "updateTime", LocalDateTime.class, LocalDateTime.now());
                // 新版实体统一用 createdAt/updatedAt（sys_print_client / sys_print_task 等），
                // 此前只填了 createTime/updateTime，导致这些表 INSERT 时 created_at 为 NULL
                this.strictInsertFill(metaObject, "createdAt", LocalDateTime.class, LocalDateTime.now());
                this.strictInsertFill(metaObject, "updatedAt", LocalDateTime.class, LocalDateTime.now());
                // 归属人：BaseEntity / 单据实体的 createBy 都标了 fill=INSERT，但此前只填时间，
                // 于是所有单据 create_by 落 NULL —— 行级数据权限「仅本人」按 create_by=当前用户
                // 过滤时，用户连自己刚建的单都看不到（AI 集成下单回查失败即由此暴露）。
                // strictInsertFill 只在字段为 null 时填充，调用方显式指定的归属不会被覆盖。
                Long currentUserId = currentUserIdOrNull();
                if (currentUserId != null) {
                    this.strictInsertFill(metaObject, "createBy", Long.class, currentUserId);
                    this.strictInsertFill(metaObject, "updateBy", Long.class, currentUserId);
                }
                // 乐观锁版本号：BaseEntity 的 `version` 带 `@TableField(fill = FieldFill.INSERT)`，
                // 该注解会让 MyBatis-Plus **把 version 列写进 INSERT 语句**；而本处理器此前没有填充它
                // ⇒ 插入时显式为 NULL ⇒ 凡是「version NOT NULL」的表（如 set_print_config）一律
                // `null value in column "version" violates not-null constraint`（2026-09-18 实机踩到）。
                // 这里统一填 0（= 初始版本，与 @Version 语义一致；DB 默认值也是 0）。
                this.strictInsertFill(metaObject, "version", Integer.class, 0);
                // 自动填充 tenantId（从当前租户ID获取）。
                // 仅在实体**未显式指定**租户时填充：此前无条件 setValue 会覆盖调用方写入的 tenantId，
                // 造成「给租户 A 建数据却落到会话租户头上」这类跨租户写错位（2026-09-18 已在
                // SysTenantMenuMapper 实踩并绕过；sys_role_permission 亦有 16 行租户标记不一致的实证）。
                //
                // ⚠️ **作用范围仅限 tenantId 标了 `@TableField(fill = ...)` 的实体**
                // （全仓只有 `mall/b2b/model/BaseEntity` 与 `ApiAccessLog`）。
                // 原因：MyBatis 在 `BaseStatementHandler` 里先 `getBoundSql()` 定稿 SQL
                // （非 fill 字段被 MP 生成成 `<if test="et.tenantId != null">` 条件列），
                // 之后才创建 ParameterHandler 执行本填充 —— **对普通 tenantId 字段，这里 set 的值
                // 进不了 SQL**（2026-09-26 字节码级定位，详见 AiReadyTenantLineInnerInterceptor#processInsert）。
                // 普通实体的写入盖章由**租户拦截器的 processInsert** 负责，不要再依赖这里。
                if (metaObject.hasSetter("tenantId") && metaObject.hasGetter("tenantId")
                        && metaObject.getValue("tenantId") == null) {
                    Long tenantId = getCurrentTenantIdValue();
                    if (tenantId != null) {
                        // 兼容 String 类型 tenantId 的实体（如 erp-finance 域），按字段类型赋值避免类型不匹配
                        Class<?> tenantIdType = metaObject.getGetterType("tenantId");
                        if (String.class.isAssignableFrom(tenantIdType)) {
                            metaObject.setValue("tenantId", String.valueOf(tenantId));
                        } else {
                            metaObject.setValue("tenantId", tenantId);
                        }
                    }
                }
            }

            @Override
            public void updateFill(MetaObject metaObject) {
                this.strictUpdateFill(metaObject, "updateTime", LocalDateTime.class, LocalDateTime.now());
                this.strictUpdateFill(metaObject, "updatedAt", LocalDateTime.class, LocalDateTime.now());
                Long currentUserId = currentUserIdOrNull();
                if (currentUserId != null) {
                    this.strictUpdateFill(metaObject, "updateBy", Long.class, currentUserId);
                }
            }
        };
    }
}
