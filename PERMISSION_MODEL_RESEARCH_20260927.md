# 多租户权限模型 · 业界对照与项目现状（2026-09-27）

> **说明**：WebSearch 工具被拒绝，本文的「业界部分」基于**自有领域知识**（知识截止 2025-05），
> **非最新联网资料**。若需核对某个厂商的当前版本实现，请允许我联网再查。
> 「项目现状」部分**全部为本次数据库实测**（附行数与 SQL 结论），可复现。

---

## 一、你描述的模型，对应业界的三层结构

你说的四条需求，恰好对应成熟系统里**三个独立层次**——它们**必须分开**，混在一起是新手最常犯的错：

| 层次 | 回答的问题 | 你的表述 | 存储位置 |
|---|---|---|---|
| **① 权益层 Entitlement** | 这个**租户**能用哪些模块 | "系统给租户授予模块使用权" | 平台侧（租户维度的表） |
| **② 角色层 RBAC** | 这个**用户**能做什么 | "租户超管给自己员工/角色分配" | 租户内（用户-角色-权限） |
| **③ 数据层 Data Scope** | 这个用户能看**哪些数据** | （你未提及，但企业级必备） | 角色/用户维度的行级过滤 |

**业界代表**：

- **Salesforce**：Edition（版本）→ Feature License → **Profile（1 个，岗位基准）+ Permission Set（N 个，附加）**
- **SAP**：Business Function（权益）+ **Single Role / Composite Role（复合角色）** + 权限对象里的「组织级别」（数据权限）
- **Oracle Fusion**：Offerings/Functional Areas（权益）+ **Job Role → Duty Role → Privilege** 三层 + Data Security Policy
- **Keycloak / Entra ID**：Realm/Client 授权 + 用户挂多个 Role / App Role（支持 Composite Role 角色包含角色）

---

## 二、「一个岗位可以有多个角色」——两种流派，本质相同

这是你的核心问题。业界有两种实现路径：

### 流派 A：不引入「岗位」，**用户直接挂多个角色**（权限取并集）
- **Salesforce**：1 个 Profile + N 个 Permission Set
- **Keycloak**：User ↔ Role 多对多 + Composite Role
- **优点**：模型简单、授权直观
- **缺点**：用户多时难以批量管理

### 流派 B：引入「岗位/职位」，**岗位绑定角色，用户挂岗位**
- **Oracle Fusion**：Job（岗位）→ 绑定 Job Role → 用户分配 Job
- **SAP HCM 集成**：Position → 职位 → 角色
- **优点**：贴合组织架构；岗位变动时批量调整
- **缺点**：多一层间接

**两派的共识（关键）**：
> **岗位是「角色的模板/集合」**，用户通过岗位获得一组角色；
> **同时允许用户直接追加额外角色**（超出岗位范围的临时授权）。
> **绝不为每种角色组合新建一个角色**——那是「角色爆炸」，是反模式。

**你的例子「副总 = 业务经理 + 财务经理」在三种模型下**：
- Salesforce → 1 Profile + 2 PermissionSet
- SAP → 1 个 Composite Role 含 2 个 Single Role
- Oracle → 1 个 Job 绑定 2 个 Job Role

**三种都正确**，本质都是**多角色叠加、权限取并集**。

---

## 三、四条工程铁律（业界踩过的坑）

### 1. 权益层必须**先于**角色层校验
```
登录 → 租户有效性 → ①该租户是否被授予此模块 → ②用户角色是否有此权限
```
若租户没买「财务模块」，则**租户内任何人都不能**持有财务权限——**即使角色被配了**。
缺了这条，会出现"客户能用到没买的功能"。

### 2. 平台员工 ≠ 租户员工，**两套 RBAC 不混用**
- 平台管理员**不应**因为"是平台员工"就自动拥有**租户业务数据**权限
- 平台操作租户数据应走**显式的「代管/切换租户」**机制，并**留审计痕迹**
- 这正是你说的"系统平台也有自己的员工和角色"——它属于**另一条独立授权链**

### 3. 职责分离（SoD）不能只靠"不给权限"，要有**互斥检测**
成熟系统在**分配角色时**就检测：此人是否已持有互斥角色（如"制单"与"审批"）。
仅有"配权限时的自觉"是不够的。

### 4. 数据权限独立于功能权限
"能进这个页面" ≠ "能看全部数据"。部门隔离、区域隔离、客户归属隔离都属这一层。

---

## 四、项目现状（本次实测）

### ✅ 已经具备且已接线的

| 层次 | 表 | 实测行数 | 结论 |
|---|---|---|---|
| **① 权益层** | `sys_module` | **14** | 模块定义齐全（sale/purchase/warehouse/**finance**/crm/marketing/master-data/trade/dms/hr/analytics/settings/**system**/agreement） |
| | `sys_tenant_module` | **28** | **已接线**（租户 1 被授全部模块，含 finance） |
| | `sys_module_permission` | 47 | 模块↔权限关联 |
| **② 角色层** | `sys_role` | 5 | |
| | `sys_role_permission` | **2981** | 角色-权限 |
| | `sys_user_role` | 46 | 用户-角色 |
| **平台/租户区分** | `sys_user.tenant_id` / `user_type` / `is_super_admin` / `is_tenant_admin` | `tenant_id=0` 3 人 / `=1` 71 人 / `=2` 1 人 | 字段具备 |

> **结论**：你描述的「模块级权益 + 租户内 RBAC + 平台/租户员工区分」**三层骨架都在，且模块权益已接线**。
> 这比多数自研系统做得好。

### ⚠️ 表在、但**空置未启用**

| 能力 | 表 | 行数 | 说明 |
|---|---|---|---|
| **岗位** | `sys_position` / `sys_position_category` / `sys_user_position` | **0 / 0 / 0** | 表建好了，**从未使用** |
| **角色继承（复合角色）** | `sys_role_inheritance` | **0** | 同上 |
| 数据权限 | `sys_data_scope` | **0** | 未启用 |
| 职责分离 | `sys_sod_rule` | **0** | 未落地 |

### ❌ 发现的两个真实缺陷

1. **`sys_user_role` 缺唯一约束** —— 实测约束只有 `PRIMARY KEY (id)`，
   **没有 `UNIQUE(user_id, role_id)`** ⇒ 同一用户可被**重复授予同一角色**。
   库中已有脏数据：用户 `e2e_route_doc` 挂了 **2 条 SUPER_ADMIN**。
   （虽然权限取并集不会因此放大权限，但会污染"角色数"统计与审计口径。）

2. **多角色能力从未被使用** —— 除上述脏数据外，**没有任何用户挂多个角色**。
   即「副总 = 业务经理 + 财务经理」这类场景，**当前模型支持、但从未走通**。

---

## 五、针对你的场景，我的建议

**先说结论：不需要改模型，需要「启用」+「补两处」**。

| 优先级 | 事项 | 做法 |
|---|---|---|
| **P0** | 给 `sys_user_role` 补唯一约束并清脏数据 | `UNIQUE(user_id, role_id)` + 删除重复行 |
| **P0** | 确认权益→角色的校验顺序 | 代码层确认「租户未授模块 ⇒ 该模块所有权限一律拒」 |
| **P1** | **多角色**直接用起来 | 「副总」= 用户挂 2 个角色（`sys_user_role` 已支持），**不必**为此建复合角色 |
| **P1** | 数据权限启用 | `sys_role.data_scope` 全为 0（仅 DEPT_ADMIN=2）⇒ 部门隔离目前不生效 |
| **P2** | SoD 落地 | `sys_sod_rule` 0 行 ⇒ 无互斥角色检测 |
| **P2** | 岗位 / 角色继承 | **建议先不启用**——若无"按岗位批量管理"的实际诉求，它只是多一层间接（Salesforce 也不用"岗位"概念） |

**关于「副总」这个例子的具体建议**：
> 用**多角色**表达（挂「业务经理」+「财务经理」两个角色），**不要**建一个叫"副总"的角色去合并二者。
> 理由：一旦为角色组合新建角色，组合数会指数增长（副总、常务副总、分管副总…），这正是业界反复警告的**角色爆炸**。
> **只有当「副总」本身是组织架构里的正式岗位、且岗位变动时需要批量调整权限时**，才值得启用 `sys_position`。

---

## 六、与你现有财务权限方案的关系

`FINANCE_PERMISSION_PLAN_20260927.md`（财务码 156/208 仅超管）是**本文第二层（角色层）内的一个具体缺口**，
不涉及模型变更。两份文档可以并行推进：
- 本文：**模型层面的「启用与补缺」**（唯一约束、数据权限、SoD）
- 财务方案：**具体把哪些码授给哪些角色**（方案 A 最小 / 方案 B 按岗责）

若你先定「是否引入岗位体系」，财务权限方案里的「方案 B（按岗责分权）」才能落到实处——
否则建议先走**方案 A**（只读类授权），不引入新角色。

---

## 七、执行记录（2026-09-27 晚 · 「两套角色服务收敛 + 租户开通即初始化预置角色 + 收回租户的系统模块」）

### 7.1 两套角色服务收敛为一套 —— 保留 `SysRoleService`

**事实**（`grep` 全仓调用方，2026-09-27）：

| 服务 | 调用方 |
|---|---|
| `SysRoleService` / `SysRoleServiceImpl` | **4 个**：`SysRoleController`（`/api/role/**`，前端唯一在用的入口）、`RbacService`、`PermissionTemplateServiceImpl`、`PermissionInitializationConfig` |
| `RoleService` / `RoleServiceImpl` | **0 个**（前端也不调它独有的 `role/batch`、`role/code/`、`role/user/`） |

**结论**：保留 `SysRoleService`，删除 `RoleService` + `RoleServiceImpl`（净 -2 类）。
判据是「谁真的在用」——这也是业界收敛重复实现的通行做法：**先看调用面，再看设计意图**；
两个都无人用才谈"哪个设计更先进"。

> 顺带修掉的坑：`RoleServiceImpl` 上曾加过「预置角色保护」，但控制器注入的是 `SysRoleService`
> ⇒ 那段保护**从未生效**。收敛为一套后，保护落在真正被调用的实现里。

### 7.2 「系统」模块不再属于租户可选范围

**三层同时收紧**（此前只有服务层拦）：

| 层 | 位置 | 行为 |
|---|---|---|
| 服务层（原有） | `TenantModuleService#assignModule` | 非系统租户要开通 `system` → 400 |
| 后端清单（本次） | `SetAppCenterController#modules` / `#overview` | 非系统租户的模块清单/已安装数**不含** `system` |
| 前端（本次） | `admin/tenant/module-auth/index.vue` | 模块网格不再出现 `system`（否则是个点了就报错的按钮） |

判定口径收在 `cn.aiedge.module.model.PlatformModules` 一处（`PLATFORM_ONLY_CODES` = `{system}`），
前后端同口径；数据侧已由 `V11.455.0` 回收（`sys_tenant_module` 里 `system` 的有效开通租户只剩 1）。

**与「租户管理员能不能管本租户员工/角色」无关**：那条路走的是 `tenant-admin:*` 权限族，
映射在 **settings** 模块（`sys_module_permission` 的 `settings|tenant-admin:` 行），
不在被收回的 `system` 模块里。~~V11.455.0 登记的遗留问题（「租户将再也没有任何码可以管理自己的用户与角色」）由此闭环。~~

### 7.3 租户开通时自动初始化一整套租户级预置角色

**问题**：预置角色此前**只建在系统租户（tenant_id = 1）**，且只由两份手工脚本建立、
**从未作为迁移落库** ⇒ 换库即消失；新注册的租户里一个角色都没有，
`approve()` 只建一个 `TENANT_ADMIN`（且是自定义角色、无预置保护）。

**做法**（对标金蝶「系统角色」、用友 T+ 预置角色、SAP `SAP_BR_*` 标准业务角色）：

| 环节 | 落点 |
|---|---|
| 模板真源 | 系统租户里 `scope='TENANT' AND is_system=1` 的角色（迁移 `V11.528.0__Seed_Preset_Roles.sql` 固化） |
| 复制器 | `TenantRoleInitializer#initializePresetRoles`（角色定义 + 权限授予一并复制，幂等） |
| 触发点 | `TenantRegistrationService#approve`（审批通过 = 租户初始化的唯一入口） |
| 跨租户读 | `SysRoleMapper#selectByTenantIdIgnoreTenant`（`@InterceptorIgnore`）—— 不忽略会被租户拦截器收敛到会话租户，模板一行都读不到 |

**只复制 `scope='TENANT'`**：平台级角色（`PLATFORM_OPS` / `PLATFORM_SUPPORT` / `TENANT_MANAGER` /
`SUPER_ADMIN`）是平台自己员工用的，不该出现在客户租户的角色列表里。
复制出来的角色**同样是预置角色**（`is_system=1`）⇒ 租户管理员可以在其之上新建角色，
但不能把模板改坏（对比：同一角色名在不同租户权限不一致、事后无法判断是配置失误还是刻意改动）。

**顺手修掉的两条硬规则**（都已写进迁移的自检断言）：

1. **租户级预置角色不得持有「平台专属模块」的权限码。**
   旧脚本按「除 `system:%` 外的全部权限」授权，但 `sys_module_permission` 里
   `platform:` / `tenant:` / `log:` / `datasource:` / `monitor:` / `metrics:` **也映射到 system 模块**
   ⇒ 实测 `TENANT_ADMIN` 持有 66 条这种码（对租户恒为 403，纯噪音；
   一旦哪天误把 system 开给某租户，它们立刻变成**真实越权面**——例如 `DATA_VIEWER`
   原本持有 `system:tenant:view` = 可看全部租户）。
   判据改为**查映射表**（`module_code='system'` 的任一前缀命中即排除），不写死前缀列表。

2. **`TENANT_ADMIN` 必须持有全部 `tenant-admin:*` 权限族。**
   旧脚本把 `tenant-admin:%` 一并排除了 ⇒ **实测持有 0 条 / 全库 72 条**，
   即租户管理员**连本租户的角色都建不了**，与「租户管理员拥有租户内最高权限」直接冲突。

### 7.4 顺带修掉的两个**阻塞**缺陷（不修则 7.3 根本走不到）

两个都是"看起来在、实际不通"的类型，都是本批端到端验证时**实测**撞出来的，不是读码猜的：

**① 租户自助注册恒 401 —— 白名单里的路径写错了**

- `SaTokenConfig` 的两个 `excludePathPatterns` 里写的是 `/api/tenant/register`，
  **该端点不存在**（`TenantController` 前缀虽是 `/api/tenant`，但没有 `/register` 映射）；
  真实注册入口是 `TenantRegistrationController#register`，前缀 `/api/tenant-registration`。
- 后果：注册页提交 → `401 请先登录`（实测），**自助注册这条链路从未能走通**，
  审批通过后的租户初始化自然也无从发生。
- 修：白名单条目改为 `/api/tenant-registration/register`（与控制器、前端 `api/tenant.ts` 同口径）。

**② 模块开通会静默写到"另一个租户"上 —— 雪花 ID 被 `Number()` 截断**

- 前端 `api/tenantModule.ts` 的注释写着「本接口要求数字；本页租户 ID 是 1 / 2 这类小整数」——
  该前提**已经失效**：走自助注册开通的租户拿到的是**雪花 ID**
  （实测新租户 `2104174925502435330`），JS 的 `Number` 只有 53 位精度，
  截断成 `2104174925502435300`。
- 后果不是报错而是**静默错写**：`sys_tenant_module` 多出一行 `tenant_id = 2104174925502435300`
  （实测确实留下过这一行），接口仍返回「模块开通成功」，而真正的租户什么也没拿到。
  平台侧模块授权页对**所有新注册租户**都会这样。
- 修（两层）：
  - 前端 `assignModule` / `removeModule` / `getList` 的 `tenantId` 全部改为**字符串**传递
    （后端 Jackson 照样反序列化成 `Long`）；
  - 后端 `TenantModuleService#requireExistingTenant` 兜底：目标租户不存在直接 404
    （`sys_tenant_module` 既没有外键也没有 `(tenant_id, module_code)` 唯一约束，
    不校验就只会静默留下悬空行）。**错就是错，不要静默成功。**

### 7.5 新租户默认开通的模块（用户口径 2026-09-27）

用户口径原话：

> **「新租户开通以后拥有除了配送和 CRM 以外的其他基础模块！当然以后新开发的模块也不拥有」**

落法是**显式白名单** `TenantModuleService.DEFAULT_TENANT_MODULE_CODES`（10 个）：

| 默认开通 | 默认不开通 |
|---|---|
| `agreement` 协议、`analytics` 分析、`finance` 财务、`hr` 人力资源、`master-data` 资料、`purchase` 采购、`sale` 销售、`settings` 设置、`trade` 交易、`warehouse` 仓储 | `dms` 配送、`crm` 客户服务（用户明确排除）<br>`system` 系统（平台专属，见 §7.2）<br>`marketing` 营销 —— 注册表里 **status = 0（已下线）**，故不计入；**要给就把它加进白名单**，同时把注册表状态改回 1 |

**为什么必须是白名单**：用户同一句话的后半段「以后新开发的模块也不拥有」——
按"减去黑名单"实现的话，平台每上一个新模块，所有新租户都会**自动获得**，
等于默认全量授权。**新增模块若希望新租户默认拥有，必须显式加进清单；不加就是默认不拥有。**

触发点同样是 `TenantRegistrationService#approve`（紧跟在预置角色之后），
并立即 `ModuleEntitlementService#evictTenant` 失效缓存 ——
否则"刚开通的模块要等 30 秒才生效"，而租户管理员正好会在这 30 秒内登录，
表现成「明明开通了却报模块未开通」。**这一步不能少**：entitlement 门对未开通是 fail-closed，
没有模块的租户除了登录什么都做不了（连本租户的员工/角色都管不了）。

### 7.6 尚未处理（登记，未擅自决定）

- 存量租户（dev 里只有 `E2E_T2` 等测试租户）**不会**被自动补建角色/补开默认模块 ——
  自动初始化挂在「审批通过」这个事件上，不是"启动时全库补齐"。
  若要补，建议走一次性的运维脚本而不是启动时写库。
- `stores/user.ts` 的 `tenantId: number`（`Number(localStorage.getItem('tenantId')) || 1`）
  仍会把雪花 ID 截断。对**普通账号**目前无实害（`/tenant-module/valid-codes` 一律用会话租户覆盖传入值），
  但「多企业选择」(`/auth/select-tenant`) 传的是这个 number ⇒ **账号属于多个企业、且其中一个企业是
  自助注册开通的（雪花 ID）时，选企业会 403「无权登录所选企业」**。整改面较广
  （store 类型 + selectTenant + 路由 + 布局都要跟着改），故本批只做了最小处理并登记。
- `tools/verify-module-authz.cjs dms` 有 1 条 FAIL（`GET /dms/vehicle/page` 对它的"非超管"账号返回 200）——
  原因是那个账号 `E2E_T2_ADMIN` 本身就持有 `dms:vehicle:list`（实测其授权列表里有该码），
  属**测试夹具**问题，不是权限注解缺失。本批未动。

### 7.7 已核查、**不构成问题**的一项（避免后来者重复排查）

`sys_menu` 里 `id=6130701 菜单管理`（`menu_code = system:menu`）的 `client_type` 是 **`tenant-admin`**，
看着像是「平台菜单泄漏进租户控制台」。**实测不成立**：租户端菜单走
`SysMenuServiceImpl#getUserMegaMenus`，可见性由**权限码派生**
（`menuPermissionDeriver.coveredMenuCodePrefixes`）——`system:menu` 是个"已知菜单码"
（存在 `system:menu:*` 权限），而租户角色按硬规则①**不持有任何 `system:` 码** ⇒ 该菜单对租户被过滤掉。
本批因此**没有**改任何 `sys_menu` 数据。

---

## 八、执行记录（2026-09-27 · 按 Odoo 六层模型彻底改造）

> 只记「改了什么、为什么、怎么验证的」。六层对照表见 §1–§3。

### 8.1 行级记录规则：组合语义抄反了（静默越权）

**缺陷**：`RecordRuleServiceImpl#buildDomainFilter` 把 `global` 规则与组/用户规则混在同一个列表里做**全 OR**。
Odoo 的 `ir.rule._compute_domain` 是：全局规则取 **AND（交集，永远收窄）**、组/用户规则取 **OR（并集）**，
两者再取 AND。全 OR 的后果是**一条限制性全局规则只会放宽访问** —— 用户命中的任何一条更宽的组规则都会让限制失效。
症状是「配了限制反而更多人能看」，静默、极难排查。当前 `sys_record_rule` 0 行 ⇒ 不发作，但一旦配第一条就踩。

**改法**：
- `buildDomainFilter` 改为 `AND(全部全局规则的 AND, 全部组/用户规则的 OR)`，输出仍是合法 Odoo domain；
- `checkRecordAccess`（逐记录评估）同口径：全局规则必须全部满足，组规则任一满足；
- 取数改为一次 `selectByModelAndGroups`（`#{}` + foreach），顺手修掉 `selectByGroups` 的 `${}` 拼接注入面；
- `hasPermission` 对 `null` 操作按 `read` 处理（此前会 NPE）。

### 8.2 记录规则：写路径也受约束（对齐 ir.rule 的 write/unlink）

**缺陷**：拦截器只在 `beforeQuery` 注入 ⇒ 用户**看不到**某条记录，却仍能用它的 id 直接改/删。

**改法**：`RecordRuleInterceptor` 增加 `beforePrepare` + `processUpdate`/`processDelete`，
把同一个 domain AND 进 UPDATE/DELETE 的 WHERE。多表 DML 一律放弃（裸列名歧义）；
注意 `UPDATE ... FROM`（PostgreSQL）落在 `Update#getFromItem` 而不是 joins，需单独判。

**验证**：`RecordRuleSqlRewriteTest` 20 项全绿（含新增 6 项：UPDATE/DELETE 注入、主表解析、多表放弃、INSERT/元数据表不处理）。

### 8.3 字段级权限：只拦读不拦写

**缺陷**：`FieldPermissionCache.findForCurrentUser` 的调用方只有两个 Jackson **序列化器**（输出路径）。
被隐藏的字段，客户端仍可提交并正常落库 —— 「能让别人看不见，挡不住别人写」。

**改法**（对标 Odoo 字段 `groups` 的读写双向）：
- 新增 `DataMaskDeserializer` / `NumberDataMaskDeserializer`，与既有序列化器对称；
- `@DataMask` / `@DataMaskNumber` 加 `@JsonDeserialize`；
- 判定收在 `FieldPermissionCache#assertWritable`：只拦「隐藏 + 提交了非空值」——
  空值等同「本次不改这个字段」，放行；否则前端表单里的 `null` 占位会把整张表单打成不可保存；
- 拒绝时抛 `JsonMappingException`（消息带 `表.字段`）→ Spring 转 400。**不静默丢弃**：
  静默丢弃会让「提交被拒」表现成「保存成功但值没变」。

### 8.4 数据权限层（sys_data_scope）：整条链从未通电

**缺陷**（比预想更深）：`getCurrentUserDataScope()` 读 Session 的 `dataScope`，而**全仓无写入点**
⇒ 恒返回 0（= 全部数据）；`deptId` / `deptAndChildIds` 同样。`@DataPermission(AUTO)` 与 `checkDataPermission` 都读它。

**改法**：登录收口 `SysUserServiceImpl#completeLogin` 写入三个键（`applyDataScopeContext`）；
切换企业 `AuthController#switchTenant` 调 `refreshDataScopeContext` 重算。
- 多角色取**最宽**（`min`，数值越小范围越大）—— 与「功能权限取并集」同取向；
- 写上下文失败**降级为「仅本人」**而不是「全部」（一次 DB 抖动不该变成全量可见）；
- `dept_id` 用 `@InterceptorIgnore` 读（切换企业时会话租户已变，普通查询会被收敛掉、返回 null）。

### 8.5 模块归属：从「猜」变成数据自带的列

**缺陷**：`sys_permission` / `sys_menu` 没有 `module_code`，归属靠 `sys_module_permission` 前缀表
最长匹配现猜 —— 实测权限码 6 条、菜单码 203 条（49.2%）推不出。

**改法**（对标 Odoo `ir_model_data.module`）：
- 迁移 `V11.529.0__Backfill_Module_Ownership.sql`：加列 + 回填（权限按 `permission_code`、
  菜单按 `id` —— 前者部分 id 来自自增插入不稳、后者 `menu_code` 有 NULL）+ 索引 + `DO $$` 自检；
- 生成器 `tools/gen-module-ownership-migration.py`（口径复用 `derive-module-ownership.py`，
  9 条推不出的走 `MANUAL_PERMISSION_OVERRIDES` 显式判定，每条写明依据）；
- `ModuleEntitlementResolver#resolveModule` 改为**列优先、前缀表兜底**；
- `base`（平台通用）在 `isEntitled` / `firstBlockedModule` 显式放行；
- 门禁 `tools/audit-module-ownership.py --check`（归属完整性 + 不得指向未注册模块）。

**验证**：迁移事务试跑 → 落库；`module_code` 为 NULL 的行 = 0；门禁通过。

### 8.6 权限点：注解是唯一真源，缺口已清零（本批最重要的发现）

**缺陷**：`tools/audit-permission-codes.py` 只扫 `@SaCheckPermission` ⇒ 报「missing=0」，
**漏掉了 `@RequirePermission` / `@RequiresPermission`**（HR 与固定资产在用）。补上扫描面后：

> **固定资产整个模块的 36 个接口对非超管一律 403** —— 注解引用 `erp:fixed-asset:*`，
> 而库里是 `fixed-asset:*`；按钮照常显示，全程不报错，属静默失效。

**改法**：
- `audit-permission-codes.py` 扩到三个注解 + 加 `--check`（门禁，有缺口则非 0 退出）；
- `erp-fixed-asset` 模块 36 处注解统一到 `fixed-asset:*`（`query` → `detail` / `view`）；
- 迁移 `V11.530.0__Unify_FixedAsset_Permission_Namespace.sql`：库里 4 个 `erp:fixed-asset:*` 改名为 `fixed-asset:*`。

**验证**：`--check` 通过 —— 1763 个注解引用的码**全部存在于库中**（改造前该数字是 1712，且不含自定义注解）。

### 8.7 组结构：角色继承无环检测（会爆栈）

**缺陷**：`RoleInheritanceServiceImpl#setRoleInheritance` 只拦「继承自身」，
A→B 再加 B→A 即成环，而 `getAllRolePermissionsWithInheritance` 是**无防护递归** ⇒ `StackOverflowError`。

**改法**：
- 写入侧加 `wouldCreateCycle`（从父角色沿继承方向走，能走到子角色即成环），抛错带角色名；
- 读取侧加 `visited` + 深度上限双重防护（环检测是后加的，历史数据可能已有环）；
- 前端补**「继承角色」Tab** —— 后端接口与权限码 `tenant-admin:role-inheritance:manage` 早已存在但**零入口**
  ⇒ `sys_role_inheritance` 长期 0 行。差异提交（新增走 set、移除走 remove），回显失败禁止保存。

### 8.8 前端权限配置页改造

| 位置 | 改动 |
|---|---|
| 角色授权弹窗 · 功能权限 | 一级分组从**硬编码 13 条正则**（`DOMAIN_RULES`）改为读后端回填的 `module_code`（`MODULE_CODE_LABELS`，键序即主导航序）；旧口径留作兜底 |
| 角色授权弹窗 · 精细数据规则 | 顶部那条「记录规则**尚未接入业务查询**」的警告**已过时**（拦截器早已接线，8.1/8.2 又补了写路径）⇒ 改为描述真实语义 |
| 角色授权弹窗 · 继承角色 | 新增（见 8.7） |
| 记录规则页表单 | 「强制规则 / 本岗位规则」的说明精确到 **全部满足 / 任一满足** |
| 敏感信息保护页 | 说明「关掉『能看到吗』= 既看不到、也提交不上去」，与 8.3 对齐 |

**验证**：`eslint` 0 errors（仅存量 warning）。

### 8.9 尚未处理（登记，未擅自决定）

- `sys_role.data_scope` 实测**全为 0**（仅 `DEPT_ADMIN` = 2）⇒ 8.4 接通后，除该角色外仍判为「全部数据」。
  这是**配置**问题不是代码问题：各角色要不要设部门隔离，属业务决策。
- `@DataMask` 只打在 `Party` / `HrEmployee` 两个实体上（13 个字段）—— 想管控更多字段需在实体上接入。
- `RoleInheritance.inheritanceType`（1 = 完全继承）在权限展开时**未被使用**，无论取何值都完全继承；
  若要有「部分继承」语义需另行定义。
- `checkDataPermission` 与 `@DataPermission` 注解路径仍**无业务使用**（表级模式才是活路径）。
- 迁移 `V11.529.0` 的归属是**快照**：今后新增的码/菜单不会自动有归属 ——
  这是 `tools/audit-module-ownership.py --check` 存在的理由（它拦漂移，不是回填）。
- **`V11.529.0` / `V11.530.0` 已在本地 devdb 手工执行过，但未写 `flyway_schema_history`**
  （手工执行时只跑 SQL）。两个迁移都是幂等的，故应用下次启动时 Flyway 会再执行一遍、结果不变；
  若要让历史表对齐，可在库里补登记，或直接放任（无副作用）。
- 菜单管理页（`views/system/menu/index.vue`）的表单**尚未展示 `module_code`**：
  后端菜单过滤已按列走（`ModuleEntitlementResolver`），但管理员在界面上看不到某菜单归哪个模块，
  排查"这个菜单为什么对某租户不出现"时要回库查。

---

## 九、部门隔离与组织架构预置（2026-09-27 晚）

### 9.1 这条链此前是断的（比 §8.4 更深一层）

§8.4 补上了「登录时把 `data_scope` / `deptId` / `deptAndChildIds` 写进 Session」，
但那只解决了一半：`DataPermissionInterceptor` 的**表级模式固定走 CUSTOM**，
语义是「必须为每个角色 × 每张启用表都配一行 `sys_data_scope`」—— 漏配即注入恒假条件，
该用户在这张表**什么都看不到且没有提示**。加上 `sys_data_scope` 0 行，
「给角色设部门范围」根本不生效。

**改法**（`DataPermissionInterceptor`）：
- 表级模式的范围改从 **`sys_role.data_scope`** 派生（0 全部 / 1 本部门 / 2 本部门及以下 /
  3 仅本人 / 4 自定义）⇒ 角色级一处设置即生效；只有 4 才回落到逐表配的 `sys_data_scope`；
- **「仅本人」固定比对 `create_by`** —— 原先用传入的 `field`（表级模式默认 `dept_id`）去比 `userId`，
  生成 `dept_id = <userId>`，**恒不成立**（既有缺陷，等于该用户一条数据都看不到）；
- DEPT / DEPT_AND_CHILD 改回用传入 `field`，使 `@DataPermission(field = "...")` 真正生效。

### 9.2 预置组织架构（两棵树）

**依据（联网调研）**：
- **Odoo**：装完 HR 模块自带一组默认部门，顶层固定是 *Executive Management*，用 Parent Department 表达层级；
- **用友 U8 / 金蝶 K3**：**不预置固定部门**，但实施惯例是一级用分级数字编码（`10 财务部` / `20 销售部`），
  二级接两位（`1001 会计组`）；
- **SaaS 平台方**：Stripe 的团队划分（销售 / 客户成功 / 产品与工程 + RevOps）、
  Optima 的分阶段关键岗（首个平台工程师 → SRE → QA → 数据）、Kofax 的运维与安全合规**职责分离**。

**落地**（迁移 `V11.531.0__Seed_Organizations.sql`；两棵树都在**系统租户**，靠 `is_template` 区分）：

| 树 | tenant_id | is_template | 内容 |
|---|---|---|---|
| 平台方组织架构 | `1`（系统租户） | `0` | 平台运营中心 → 技术研发部 / 平台运维部(SRE) / 产品设计部 / 客户成功部 / 安全合规部 / 平台运营部 |
| 租户默认模板 | `1`（系统租户） | `1` | 总经理办公室(`01`) → 财务部(`10`，含会计组 `1001` / 出纳组 `1002`) / 销售部(`20`，含销售一组 `2001` / 客户服务组 `2002`) / 采购部(`30`) / 仓储部(`40`) / 人力资源部(`50`) / 行政部(`60`) / 信息技术部(`70`) |

> ⚠️ 本迁移的**初版把平台方组织架构放进了 `tenant_id = 0`，那是错的**（`0` 是「系统级定义」的位置，
> 不是平台自己的组织）。理由、业界依据与最终口径见 **§10**。

**为什么客户租户看不到这两棵树**：`sys_department` **不在**租户忽略清单里 ⇒
客户租户的会话被租户拦截器收敛到自己的 tenant_id，读不到 `tenant_id = 1` 的行。
`is_template` 只用于区分系统租户**内部**的「平台自用」与「租户默认模板」（部门表没有 `scope`，角色表有）。

**开通时复制**：`TenantDeptInitializer`（对标 `TenantRoleInitializer`）。
部门是**树**，复制时必须重建父子关系 —— 新行 id 由雪花重新生成，
`parent_id` 与 `ancestors` 都要按「模板 id → 新 id」映射重写，所以**自顶向下**逐层生成。
`ancestors` 写错不报错、只会静默算错部门范围，故父节点缺失时**直接抛错**
（宁可开通失败，也不要一棵算错范围的树）。顺带修掉：`erp_purchase_exchange` 没有 `create_by` 列（已补）。

### 9.3 登记参与部门隔离的表

必须有一份「哪些表参与隔离」的清单 —— 不能对所有表注入 `dept_id`
（全仓只有 28 张表有该列，注入到没有的表会让查询直接 500）。
沿用既有机制：`sys_data_scope` 里 `status=1` 的 `target_table` 集合；
本批用 **`role_id = -1`**（真实角色 id 恒为正）作为「**平台级表登记**」的约定值，
它不会被 `getUserCustomDataScopes`（按当前用户的角色 id 查）匹配到。

登记 **25 张**：销售 5 / 采购 2 / 仓储 9 / 财务 5 / 人事与组织 4。
**有意排除** `shop_user`（商城 C 端用户）与 `dms_rider`（骑手）——
它们不属于内部部门体系，按部门隔离会误伤（骑手由配送主管按网点管辖，与部门树不同构）。

### 9.4 各角色的数据范围

| 范围 | 角色 |
|---|---|
| `0` 全部 | SUPER_ADMIN、PLATFORM_OPS、PLATFORM_SUPPORT、TENANT_MANAGER、TENANT_ADMIN、SYSTEM_ADMIN、DATA_VIEWER |
| `2` 本部门及以下 | DEPT_ADMIN、BUDGET_ADMIN、FINANCE_MANAGER、SALES_MANAGER、PURCHASE_MANAGER、HR_MANAGER |
| `1` 本部门 | FINANCE_ACCOUNTANT、FINANCE_CASHIER |
| `3` 仅本人 | SALES_REP、PURCHASE_BUYER、WAREHOUSE_KEEPER、CRM_AGENT |

**风险实测为零**：现有 73 个用户**全部没有** `dept_id`，但 `DEPT_ADMIN` 与所有业务预置角色
当前 **0 用户**（只有 `SUPER_ADMIN` 42 人、`SYSTEM_ADMIN` 2 人，两者都是「全部」），
所以本批**不改变任何现有账号**的可视范围。

> ⚠️ 非「全部」的角色，其成员**必须有 `sys_user.dept_id`**，否则「本部门」类范围算不出部门集合，
> 拦截器按 fail-closed 注入恒假条件（刻意设计：宁可少数据，不可多数据）。
> 新租户开通后，需管理员在「设置 → 系统配置 → 组织架构」里把人挂到部门上。

### 9.5 补上组织架构管理页

部门的后端接口（`/api/department/**`）与权限码（`tenant-admin:department:*`）**早就存在**，
但**前端一直没有页面、也没有入口菜单** —— 组织架构只能靠改库维护，预置完就冻住了。
本批补 `views/system/department/index.vue`（部门树表格 + 增删改 + 启停 + 上级调整），
菜单挂在「设置 → 系统配置 → 组织架构」（菜单码 `tenant-admin:department`，与权限码同属 settings 模块）。

### 9.6 验证

- 部门范围计算与 `SysUserServiceImpl#loadDeptAndChildIds` 同口径：
  总经办 → **12** 个部门、财务部 → **3** 个（财务部 + 会计组 + 出纳组）、销售部 → **3** 个；
- 25 张登记表的 `dept_id` / `create_by` 列齐备（字段缺失的登记行 = **0**）；
- 迁移 `V11.531.0` / `V11.532.0` / `V11.533.0` 均**事务试跑 → 落库**，自检全过；
- 后端 `core-base` + `core-api` 编译通过；前端 `eslint` 0 error。

**与 §8.9 同一条注意事项**：`V11.531.0` / `V11.532.0` / `V11.533.0` 也是**手工执行**的，
未写 `flyway_schema_history`；三者都幂等，应用下次启动时 Flyway 重跑结果不变。

---

## 十、租户编号约定：0 / 1 / ≥2 各是什么（2026-09-27 晚，联网调研后定口径）

### 10.1 先纠正一个事实

`sys_tenant` 实测：

| id | tenant_code | 名称 | deleted |
|---|---|---|---|
| **0** | `tenant_mqd4cr9h` | `tenant_mqd4cr9h租户` | **1（已软删）** |
| **1** | `SYSTEM` | 系统租户 | 0 |
| 2 | `E2E_T2` | E2E验收租户2 | 0 |

⇒ **`tenant_id = 0` 不是「设计上的模板租户」**，它是一条**随机命名、已软删的普通租户**，
只是 id 恰好是 0。本仓拿它当「**系统级定义**」的容器（`sys_permission` 1494 条 / `sys_module` 14 /
`sys_module_permission` 47 都在 0），这是**既成惯例**；

而**平台自己的运行时痕迹全部在 1**：`admin` 账号、4 个 PLATFORM 角色、
13 个 `is_system = 1` 的租户级角色模板、`sys_permission_template`。

**所以本批初版把「平台方组织架构」放进 `tenant_id = 0` 是错的** ——
平台的组织属于**平台自己那个租户**，不属于「系统级定义」那一类。已修正到 `tenant_id = 1`。

### 10.2 业界怎么做（联网调研）

| 系统 | 保留 id 约定 |
|---|---|
| **NodeDB** | `0 = system`、`1 = bootstrap` 为**保留槽位**；租户 id **从 2 开始**分配；用持久化高水位（HWM），**删除的 id 永不复用**（防新租户继承被删租户的残留权限/配额） |
| **ASP.NET Zero** | 框架用 **NULL 表示 Host（平台）**；而 `TenantId = 0` 的通行语义是「**对所有租户和 Host 都可见的共享/系统数据**」，`NULL` 则是「仅 Host 可见」。Host 侧维护 master/template data 再复制给各租户 |
| **FWD / 4GL** | `0 = default tenant`、正数 = 普通租户、**负数 = 超级租户** |
| **Keycloak** | `master` realm 是特殊内置域，**只用于平台管理**（管其他 realm + 服务器级设置）；官方明确警告**不要**用它承载应用用户或客户端 —— 每个租户一个独立 realm |

**三家共识**（措辞不同、结构一致）：

1. **保留 `0` 表达「平台级 / 全局共享」**，且它**不是一个真实租户**；
2. **平台自身的运行时容器是另一个保留位**（NodeDB 的 `1 = bootstrap`、Keycloak 的 master realm），
   与「共享定义」**分开**，不混用；
3. **真实客户租户从 2 起分配，且 id 不复用**，避免新租户继承被删租户的残留。

### 10.3 本仓的口径（与业界一致，只是措辞要对齐）

| tenant_id | 本仓语义 | 放什么 | 不放什么 |
|---|---|---|---|
| **0** | **系统级「定义」**（≈ ASP.NET Zero 的 `TenantId=0` 共享数据、NodeDB 的 `system`） | `sys_permission`(1494) / `sys_module`(14) / `sys_module_permission`(47) | 平台的人员、角色、部门等**运行时**数据 |
| **1** | **系统租户 = 平台自己的租户**（≈ NodeDB 的 `bootstrap`、Keycloak 的 master realm） | `admin`、4 个 PLATFORM 角色、13 个租户级角色模板、`sys_permission_template`、**平台组织架构（`is_template=0`）**、**租户默认模板（`is_template=1`）** | 客户业务数据 |
| **≥2** | **客户租户** | 该租户的全部业务数据 | — |

- 新租户 id 由 **`IdType.ASSIGN_ID`（雪花）** 生成 ⇒ 恒为 19 位，**不可能撞 0/1/2**，
  同时天然满足业界「id 不复用、不可枚举」的要求（无需自建 HWM 分配器）。
- `sys_tenant` 里 **id = 0 那行是历史垃圾**（已软删的随机租户），不对应任何真实租户；
  `tenant_id = 0` 的那些「定义」行**不依赖它的存在**（无外键）。**保留不动**（留审计痕迹），
  但排查时不要把它当成「模板租户」。

### 10.4 由此确定的一条判据（写给后来者）

> **看到 `tenant_id = 0`，默认理解是「系统级定义、不属任何租户」；
> 看到 `tenant_id = 1`，默认理解是「平台自己（系统租户）」。
> 两者都**不是**客户租户 —— 客户租户是 ≥2 的雪花 id。**

`is_template` 只用于区分系统租户**内部**的「平台自用组织」与「租户默认模板」
（部门表没有 `scope` 字段，角色表有 `scope` 可区分 PLATFORM / TENANT）。

---

## 十一、角色权限页 期一~期三（2026-09-28）

「角色权限」从 6 Tab 大弹窗改成独立页后的分期推进。**主入口仍在角色管理列表**
（`views/system/role/index.vue`），三处入口各归其位：设置权限 = 怎么配 / 有效权限 = 配完生效什么 / 复制权限 = 省手工。

### 11.1 期一：独立页 + 概要（已完成）

`views/system/role/permission.vue`（左导航复用 `SettingsLayout`）按关注点归并为
**概要 / 能做什么 / 能看哪些数据 / 高级** 四组；列表页删掉 6 Tab 大弹窗（−1537/+37）。
走**隐藏路由**（`getRequiredRoutes`）不挂菜单：该页必须带 `:roleId`，挂成菜单项点进去没有主体可配。

### 11.2 期二：有效权限总览（已完成）

新增 `GET /api/role/{id}/effective-permission`（`RoleEffectivePermissionService`）
+ 隐藏路由页 `views/system/role/effective.vue`（左侧「按角色 / 按用户」两视图）。

聚合口径**与运行时严格对齐**（对照 `SysUserMapper.selectPermissionCodesByUserId` 的递归 CTE）：

- 祖先角色必须 `deleted = 0 且 status = 0` —— 停用/已删除的祖先**整支不参与**继承展开；
- 本角色停用 ⇒ `effective = false` 且五维全空（CTE 里连 depth=0 都不成立）；
- 同一条权限被多处授予时只保留**最近的一处来源**（本角色优先，其次深度小的祖先）；
- 注意各处「停用」取值不统一：`sys_role` / `sys_permission` 的 **0 = 启用**，`sys_menu` 的 **1 = 启用**。

**关键结论：五个维度里只有「功能权限」与「菜单」在运行时真正展开继承**，
单据类型（`RoleBillTypeService#getUserMaxPermissionLevel`）、
数据范围（`PermissionServiceImpl#getUserCustomDataScopes`）、
字段级权限（`FieldPermissionCache#load`）在运行时都只按**用户直接角色**取。
故后三个维度里来自继承的条目带 `inheritedIneffective = true`，界面标「运行时未生效」——
**不把配置当成效果**。这既是本页最实用的一栏，也是一条待办（要不要让这三个维度也展开继承）。

用户级视图：逐个角色复用同一个角色级接口再取并集（因此每条都能追到「哪个角色给的」），
权限码总数另取服务端权威口径（`/user-permission/user/{id}/permissions`，含超管/租户超管短路），
两者不一致时**明确提示差异**而不是假装一致。

**验收**：`tools/verify-effective-permission.py` 真机 37/37（真实角色五维计数与库逐项相等、
权限 id 集合完全相等、继承展开与来源归属、停用祖先/停用本角色、用户级 == 角色级）；
`tools/e2e-effective-permission.cjs` UI 32/32（入口链路、按角色视图、按用户视图、降级、复制弹窗、菜单挂载）。

**菜单挂载**（用户拍板后落地，迁移 `V11.539.0`）：挂在 **设置 → 系统设置**（61201），
**不能**挂「系统」一级（60013）—— 后者整棵子树 `client_type = system-admin`，是平台控制台，
租户客户端根本拿不到。新菜单 80628 的字段照抄同级兄弟：`menu_level = 0`（**普通租户只下发
menu_level = 0 的菜单**，错填会让整块导航对租户消失）、`module_code = settings`、`client_type = tenant-admin`。

两处配套（都是踩出来的）：

1. **菜单驱动的页面必须在 `dynamicRoutes.ts` 的 `componentMap` 里登记**，否则路由能匹配、
   组件解析不到，页面渲染成「页面组件未找到: system/role/effective」（同一个坑的既有案例见
   该文件 392 行采购询价）。本次顺带补上 `system/department/index` —— 菜单 80627「组织架构」
   此前漏登记，持有 `tenant-admin:department:*` 的角色点开恒报组件未找到。
2. 入口按钮的权限码用 **`tenant-admin:role:detail`**（页面自身三个接口要的码），
   不用 `permission:assign` —— 避免「导航里看得见、点进去全是 403」。

**菜单可见性的一个后果**（已实测记录）：过滤①「权限码派生可见性」是**半开**的 ——
菜单码撞上某个权限码前缀、且该用户不持有该码时才隐藏；菜单码不撞任何权限码则 fail-open 恒可见。
本页的 `set:role-effective` 不撞任何码 ⇒ 对**所有**租户用户可见，而页面接口要 `role:detail`。
若要收紧，把菜单码改成 `tenant-admin:role:detail` 即可（两者都映射到 settings 模块，
过滤④行为不变）—— 本次未改，留作可选项。

### 11.3 期三：复制权限（已完成；「权限套餐」暂缓，见 11.5）

后端 `POST /api/role/{id}/copy-from/{sourceRoleId}` 早已存在、前端零入口。
补 `RoleCopyPermissionModal`（列表行操作「复制权限」），并把三件容易踩坑的事写在弹窗里：
① **全量覆盖**（不是合并）；② 只复制源角色**自身勾选**的权限（继承来的不复制，后端取的是直接授权）；
③ 单据类型 / 数据范围 / 字段级权限 / 继承关系**不在复制范围**。
选中源角色后给出量化预览（「本次实际复制 N 项 + 菜单 M 个」）。
**验收**：`tools/verify-role-copy.py` 11/11（含覆盖语义、可重复执行、范围边界、失败路径）。

### 11.4 顺带修掉的三处（都与本期强相关）

| 位置 | 问题 | 修法 |
|---|---|---|
| `SysUserMapper.selectPermissionCodesByUserId` / `selectMenuIdsByUserId` | 今天的递归 CTE 改造后，**租户拦截器不认 CTE**，往 JOIN 里注入 `t.tenant_id`（t 是 CTE 别名）⇒ `字段 t.tenant_id 不存在` ⇒ 500。而这条查询在「解析当前用户权限码」主链上 ⇒ **任何非超管用户访问任何接口都 500**（超管走 `["*"]` 短路，故只在非超管身上暴露） | 两个方法加 `@InterceptorIgnore(tenantLine = "true")`；租户边界由 SQL 内既有的 `r.tenant_id = u.tenant_id` 承担 |
| `api/permission.ts#getUserRoleIds` | 路径写成 `/permission/user/{id}/role-ids`，后端只有 `/api/user-permission/...` ⇒ **恒 404**（分配角色弹窗回显静默为空） | 改对路径（已验证旧路径确为 404） |
| `dynamicRoutes.ts:987` | `no-extra-semi`（该行是 else 块首句，前导分号纯属多余；上一分支那条才是 ASI 保命的分号） | 去掉前导分号 |

### 11.5 尚未处理（登记，未擅自决定）

- **「权限套餐」不可用，故未接入口**：`sys_permission_template` 只有 2 条**占位数据**
  （`permission_config` = `[1,2,3...]`，而 `sys_permission` 的 id 从 90001 起，1~15 一条都不存在）；
  `applyTemplateToUser` 是空实现（只打日志）；`applyTemplateToRole` 依赖
  `permissionConfig instanceof List`（`Object` + `JacksonTypeHandler` + `text` 列 ⇒ 反序列化成
  `ArrayList<Integer>`，元素喂给 `List<Long>` 是隐患）。**要接入口必须先修数据与实现**。
- **`tenant-admin:role:view` 只授给 SUPER_ADMIN / TENANT_ADMIN / TENANT_MANAGER / DATA_VIEWER /
  PLATFORM_SUPPORT**，`SYSTEM_ADMIN` **没有** ⇒ 用该码的
  `/user-permission/user/{id}/role-ids` 对 SYSTEM_ADMIN 是 403。
  「有效权限总览」的按用户视图因此在缺码时降级（已提示，不白屏）；若要让它对更多角色可用，
  属**授权策略**决策（给码 or 换码）。
- **期四「字段级权限改为从字段看授权」**：字段元数据在
  `frontend/apps/pc-admin/src/utils/businessObjects.ts`（业务对象 → 字段业务名，
  与后端 `@DataMask` 字段一一对应，共 13 个）。建议做法：
  后端补 `GET /api/field-permission/by-table?table=X`（返回该表**全部角色**的规则），
  前端新开页「字段可见性」= 选业务对象 → 矩阵（行 = 字段，列 = 角色，
  单元格 = 隐藏 / 打码 / 未配置），未配置即默认不脱敏；点击单元格跳到该角色的权限页。
  两个待拍板点：**矩阵是否可在页内直接改**（直接改 = 跨角色批量写，风险高，建议先只读）；
  **没被打 `@DataMask` 的字段要不要也列出来**（列出来会让人误以为配了就生效）。
- **`@DataMask` 现场**：`sys_field_permission` 实测 0 行 ⇒ 字段级权限目前**没有任何生效配置**，
  页面上看到的都是「能配但没配」。
- **`sys_role_menu` 实测只有 3 行**（全库）⇒ 菜单授权维度整体是空的，
  「可见菜单 0 个」不是 bug 而是实况；菜单授权要不要随角色预置一并铺开，属产品决策。

---

## 十二、业界对照：平台/租户边界、租户超管、复合角色（2026-09-28）

用户复述的模型：**除「系统」模块外都是租户级；平台给租户授予模块使用权；租户超管管自己员工与角色；
一个岗位可有多个角色（副总 = 业务经理 + 财务经理）；平台自己也有员工和角色；租户超管在租户内是最高权限。**
下面是与生产级系统的逐条对照，以及我们代码现状的差距。

### 12.1 逐条对照（业界术语 → 我们的对应物）

| 维度 | 业界做法（术语） | 我们的对应物 | 判定 |
|---|---|---|---|
| 平台/厂端 与 租户 的隔离 | Keycloak：**master realm** vs 普通 realm；ServiceNow：**instance owner** vs 域；SAP：Client/Mandant；微软：**租户级管理员** vs **环境级**角色 | `tenant_id=1` 系统租户 + `scope=PLATFORM` 角色；`≥2` 客户租户 | ✅ 同构 |
| 平台给租户「开模块」 | Salesforce **Permission Set License**；D365 **按用户的应用许可**；Odoo 应用安装；NetSuite 订阅模块 | `sys_tenant_module` + `sys_module_permission` + `ModuleEntitlementResolver`；`system` 模块**只开给系统租户**（`PlatformModules`） | ✅ 有，但见 12.4-① |
| 租户超管 = 租户内最高权限 | Salesforce **System Administrator / Modify All Data**（org 内无上限，上限只受"平台已发布 + 组织已获许可"约束）；Keycloak **realm-admin**；用友 **账套主管**（所辖账套全部权限） | `is_tenant_admin=true` → `resolveTenantAdminPermissions` = base + 已开通模块的全部权限码 | ⚠️ 方向对，口径有缺口（12.4-③） |
| 一人多角色 | 用友 U8：**一个用户可属于多个角色**，权限取并集；Odoo / Salesforce 同理 | `sys_user_role`（一人多角色，并集） | ✅ 已有 |
| 复合角色（岗位=角色包） | Odoo `res.groups.implied_ids`（伪继承）；Keycloak **composite roles**（递归）；SAP **复合角色**（只是单角色的容器，自身不含授权） | `sys_role_inheritance` + 递归 CTE（深度 32、环检测） | ✅ 已有，但只展开两个维度（12.4-⑤） |
| 岗位是独立实体吗 | SAP / 用友：**岗位（职位）** 是 HR 实体，权限通过"岗位 → 角色"间接表达 | `sys_position` / `hr_position` 都**空置**，且**没有岗位↔角色关联表** | ❌ 未落地（12.4-②） |
| 权限分层 | 用友 U8 三级：**功能级 / 数据级（字段级 + 记录级）/ 金额级** | 功能权限码 / 菜单 / 单据类型 / 数据范围 / 字段级权限 | ✅ 粒度更细 |
| 平台自身员工与角色 | 同上是"另一个 realm/域/环境"，不混在租户里 | 系统租户 `tenant_id=1` 下的 PLATFORM 角色 | ✅ 同构 |

### 12.2 业界的三条硬约束（最值得抄的不是术语，是边界）

1. **许可证/模块是硬门，赋了权限但没许可 = 不生效。**
   Salesforce 明确：没有对应 **Permission Set License** 时，授予该权限**不产生任何效果**。
   ⇒ 这就是用户说的"平台给租户授予模块使用权"该有的强度。**我们目前是 fail-open**（见 12.4-①）。
2. **只有"完整管理员"能造出"完整管理员"。**
   Salesforce 委派管理员**不能**分配带 Modify All Data 的简档/权限集、不能改权限集；
   Keycloak 委派 realm 管理员**不能**分配管理角色。⇒ 租户内应存在"能管人但不能造超管"的次级管理员档位。
   我们的 `is_system=1` 角色仅 `SUPER_ADMIN` 可改/删/停用，方向一致但**只有一档**。
3. **平台保留能力不可被租户超管绕过。**
   D365 的 Managed Environments 开关要求"租户级管理员"，**委派管理员/环境管理员碰不到**；
   ServiceNow 明确"域隔离**不是**为了让客户自己管理这些服务"；SAP 的 `SAP_ALL` 官方建议只留应急账号。
   ⇒ 我们对应的是：`system` 模块不开放给客户租户 + `system:*` 码族只在平台侧。✅ 已成立。

### 12.3 一个容易被忽略的点：超管能力与"逐条授权"的关系

Odoo 的 superuser（id=1）与 Salesforce 的 Modify All Data 都是**绕过**共享/记录规则的短路。
我们 `UnifiedPermissionCacheService` 对租户超管同样是短路（`resolveTenantAdminPermissions` 直接给全集）。
所以：**对租户超管本人，逐条角色授权没有意义**（它本来就全能）；
"配置租户内所有权限"说的是**给别人配**，不是给自己配 —— 这条要说给用户听，否则会误以为超管漏配了什么。

### 12.4 我们的现状与用户表述的差距（带证据）

| # | 差距 | 证据 |
|---|---|---|
| ① | **模块门是 fail-open**：码无归属 / 读库失败 / 映射表查不到 → **放行**。413 条菜单里 203 条派生不出模块 ⇒ 对业务租户，模块门目前近乎装饰 | `ModuleEntitlementResolver.isEntitled()` fail-open；`MASTER_TODO_20260920.md` 平台-MODULE-02 |
| ② | **岗位没有实体化**：`sys_position` / `hr_position` 空置，无岗位↔角色关联表；"副总"只能用"用户直接挂多角色"或"角色继承"表达 | `Position.java:15`；文档 §四 |
| ③ | **租户超管的"全部权限"是模块口径**：只取 `module_code='base'` + 已开通模块。
   已实测 `module_code IS NULL` 的码**当前为 0 条**（V11.529.0 已全量回填）⇒ **不是当下缺口**，
   而是"新增码必须带归属"的持续风险（`tools/audit-module-ownership.py --check` 正是拦这个的）。 | `SysPermissionMapper.selectCodesByTenantModules`（`:98-103`）；实测 NULL 归属码 = 0 |
| ④ | **`SYSTEM_ADMIN` / `DEPT_ADMIN` 不是"租户预置角色"**：两者 `scope='TENANT'`（对），但 **`is_system=0`**；
   `TenantRoleInitializer` 只复制 `is_system=1 AND scope='TENANT'` ⇒ **新租户拿不到这两个角色**，
   新租户的超管角色只有 `TENANT_ADMIN`（而这名字又容易和平台侧 `SYSTEM_ADMIN` 混淆） | 实测 DB：`DEPT_ADMIN/SYSTEM_ADMIN is_system=0`、`TENANT_ADMIN/SALES_MANAGER/FINANCE_MANAGER is_system=1`；`TenantRoleInitializer.java:74-116` |
| ⑤ | **继承只展开两个维度**：功能权限码 + 菜单；单据类型 / 数据范围 / 字段级权限仍只按**直接角色**取 ⇒ 「副总=业务经理+财务经理」时，副总能拿到两人的功能权限与菜单，但**拿不到两人的行级数据范围与字段脱敏** | 本次期二实测（§11.2） |
| ⑥ | 前端**无租户超管特判**；可配性由 `tenant-admin:*` 码族决定，`is_tenant_admin` 字段不参与前端判定 | `views/system/user/index.vue:610` 仅展示 |
| ⑦ | `SysRole.roleType`（0 系统角色/1 自定义角色）**无任何保护逻辑**，真正起保护作用的是 `isSystem` | `SysRoleServiceImpl.java:89-113` |

### 12.5 需要拍板（含我的建议）

1. **模块门改 fail-closed 吗？**（配套：把 203 条派生不出模块的菜单补上归属）
   建议：**改**，否则"平台给租户授予模块使用权"名不副实；但要分两步——先补归属，再切口径，
   否则一次性切会把导航砍掉一大块（记忆里 DMS 20 条 menu_level=3 就整块消失过一次）。
2. **岗位要不要实体化？** 建议：**不**新增"岗位"权限实体；保持"用户挂多角色 + 角色继承"，
   需要"岗位"语义时用**一个角色包**表达（Keycloak/Odoo 也是这么做的，SAP 的复合角色同样只是容器）。
   若 HR 侧确要"岗位 → 角色"，再单开 `hr_position_role` 映射，不改权限主链。
3. **继承要不要覆盖全部五个维度？** 建议：**要**，至少数据范围与字段级权限
   （否则副总看不到财务数据、也拿不到脱敏规则，与"监管财务经理"的业务语义矛盾）。
   单据类型可一并做（消费方只有一处 `getUserMaxPermissionLevel`）。
4. **租户超管口径补齐？** 建议：把 `module_code IS NULL` 的码按**显式白名单**并入或明确排除，
   并决定 `SYSTEM_ADMIN`/`DEPT_ADMIN` 是否纳入新租户的预置角色模板（当前只有 `TENANT_ADMIN`）。
5. **要不要引入第二档管理员**（能管人不能造超管，对标 Salesforce 委派管理员 / Keycloak 委派 realm 管理员）？
   建议：**暂不**，先把 1~4 做扎实；真要做时用"勾选式受限管理员"而不是再加一个角色码族。

### 12.6 权限码命名：业界用什么分隔（2026-09-28 联网核对）

| 体系 | 分隔符 | 规范形态 | 例子 |
|---|---|---|---|
| **AWS IAM** | **冒号** | `service:Action` | `s3:GetObject`、`ec2:StartInstances`；通配 `s3:*`、`iam:*AccessKey*` |
| GCP IAM | 点 | `service.resource.verb` | `compute.instances.create`、`storage.objects.get` |
| Azure RBAC | 斜杠 | `Provider/resource/action` | `Microsoft.Compute/virtualMachines/read` |
| Kubernetes RBAC | 无（三字段） | `apiGroups` + `resources` + `verbs` | `apps` / `deployments` / `get` |
| **若依系（RuoYi / RuoYi-Vue-Plus / ruoyi-vue-pro，国内主流）** | **冒号** | **`模块:功能:操作`** | `system:user:list`、`system:user:query`；超管 `*:*:*`；Sa-Token 版原生支持 `*` 通配 |

**结论**：是的，**冒号是主流**（AWS 与国内若依系都是），本仓的 `域:资源:动作`
（`crm:contract:approve`、`tenant-admin:role:detail`）属于同一族，且后端正是 **Sa-Token**
（与若依-Vue-Plus 同栈，`@SaCheckPermission` + 通配符匹配）—— 这个选择不用改。

业界另外两条共性：**动词放最后**（GCP/Azure/K8s 都是，AWS 是嵌在 PascalCase 操作名里），
以及**动词收敛成有限词表**（`get/list/watch/create/update/patch/delete` 那一档），
不允许同义词自由生长。

**本仓实测（1850 条，`deleted=0`）的三处偏离**：

1. **同义动词并存**：`:view` 205 条 vs `:detail` 176 条，其中 **108 个资源两个都有**（占 375 个资源的 29%）
   —— 同一个资源上"view 与 detail 各管什么"没有成文口径。
   （另外两对我原先猜的并不存在：`update/edit` 0 个、`create/add` 0 个，`list/query` 8 个。）
2. **段数不齐**：2 段 52 条（`crm:manage`、`doc:reverse`、`agreement:view`）、3 段 1765 条、4 段 33 条
   （`erp:expense:application:create`、`agreement:platform:template:read`）。
3. **第一段语义混杂**：既放业务域（`crm`/`finance`/`hr`），又放能力域/历史包
   （`tenant-admin`、`set`、`system`、`md`、`doc`、`erp`）⇒ 只能靠 `sys_module_permission`
   前缀表把第一段映射回模块，而这张表正是「菜单模块门 fail-open 49.2%」的来源之一。

**顺带一处不对称（潜在静默不一致）**：通配符**只有后端支持**——Sa-Token 匹配 `crm:*`，
而前端 `directives/permission.ts` 只做**全等匹配 + `'*'` 短路**（`userPermissions.includes('crm:contract:create')`）。
即：若哪天给角色配了 `crm:*`，后端会放行、前端按钮照样隐藏。
当前库里通配码 **0 条**，所以只是隐患，但规范里要写明「不要使用通配码，除非前端也支持」。

**建议的规范（只对新码强制，存量按需收敛）**：

1. 一律 `域:资源:动作` **三段**（2 段/4 段不再新增；4 段可写成 `erp:expense-application:create`）。
2. 动词用**固定词表**：`list`（列表）、`detail`（单条详情）、`create`、`update`、`delete`、
   `export`、`import`、`approve`、`submit`、`cancel`、`print`、`assign`、`execute`；
   `view` 保留语义 = "页面/数据可见性"，**不再新增与 detail 混用的组合**。
3. 第一段必须能对应到 `module_code`（或显式登记进 `sys_module_permission`）——
   这直接决定模块门能不能收紧（见 12.5-①）。
4. 全小写、`-` 用于多词（`payment-account`），不用下划线/驼峰。
5. **把规范做成门禁**：扩展 `tools/audit-permission-codes.py --check`（段数=3、动词在白名单、
   第一段可映射模块），否则规范只是一纸空文 —— 业界（GCP/Azure）也是靠固定 grammar + 校验工具。

### 12.7 落地：超管身份只认角色 + 唯一不可撤销（2026-09-28）

用户裁定原文：「不管是超管还是普通用户，不管是平台系统级的还是租户级的，**都应该是角色，不是标记**」；
「平台一个、每个租户一个，**只能有一个超管**，默认是预制的；其他人可以获取超管的**权限**，
但这些被配置的只是权限，**可以撤销修改**；**唯一不可撤销的是超管**」。

**① 身份判定改为按角色**（与平台侧同一模式）

| | 平台超管 | 租户超管 |
|---|---|---|
| 判据 | `SuperAdminConfig` 的角色码（默认 `SUPER_ADMIN`） | 新增 `TenantAdminConfig`（默认 `TENANT_ADMIN`） |
| 改造前 | 已是按角色 | 按 `sys_user.is_tenant_admin` **字段** |
| 影响面 | —— | `UnifiedPermissionCacheService#resolveTenantAdminPermissions`、`SysUserServiceImpl` 的 4 处守卫（不可删/不可停用/不可重置密码/改状态）、用户详情页展示 |

`sys_user.is_tenant_admin` / `is_super_admin` **保留但不再权威**（实体注释已写明）。
原先的毛病：全能从字段短路而来 ⇒ **在角色页摘掉 TENANT_ADMIN 并不降权**，管理员以为收权了。

**② 唯一持有 + 不可撤销**：新增 `AdminRoleGuard`，在**两条**改角色的写入路径上校验
（`SysUserServiceImpl#assignRoles`、`PermissionServiceImpl#assignUserRoles`）：

- *不可撤销*：持有预置管理员角色的用户，其角色集合不能少了它（⚠️ 校验点在「清空角色」早退分支**之前** ——
  否则"清空"就是一键摘超管）；
- *唯一持有*：该角色已有人持有时，不允许再授予第二个人。

**③ 其他人拿"超管权限"**：用户选定方案 (a) ⇒ 迁移 `V11.540.0` 落一个
**可撤销、可修改**的载体角色「租户管理（可撤）」（`TENANT_ADMIN_DELEGABLE`，`is_system = 0`，
含全部 `tenant-admin:*` 码，**不触发**全集短路 ⇒ 新增权限码不会自动进它）。
它随租户开通复制（`TenantRoleInitializer` 的 `PRESET_UNPROTECTED_CODES` 白名单：
**照常复制，但不给保护**）。

**④ 转让**：本期**不开发**，但保留扩展位 —— `AdminRoleGuard` 拆成
`assertNotRevoking()` 与 `assertSingleHolder()` 两个方法，未来的转让流程只需在
**同一事务内**先摘后授、跳过 `assertSingleHolder`；报错文案也已指向该能力。

**验收**：`tools/verify-tenant-admin-role.py` 真机 **23/23**（角色授予 ⇒ 全集 1850 条且与 SQL 逐条相等；
摘角色 ⇒ 立刻降权到 0；第二次授予被 400 拦；清空唯一持有者被 403 拦且权限未受影响；
可撤角色可授 72 条、可撤到 0；客户租户超管 = base + 已开通模块且不含 `module_code='system'` 的码）。

**本轮实测的两条新增事实**：

1. **前缀不能当层级/模块判据**：客户租户（E2E 验收租户2）的超管拿到 **13 条 `system:` 前缀**的码 ——
   它们的 `module_code` 其实是 `base`(6) / `settings`(7)。所以判"是不是平台专属"必须看
   `module_code`，不能看前缀；这与 §12.6 的规范建议（第一段须可映射模块）是同一件事的两面。
2. **`uk_tenant_admin` 唯一约束**：库上对 `(tenant_id, is_tenant_admin)` 有唯一约束
   ⇒ 每租户最多一个 `is_tenant_admin = true`。这条约束与"唯一超管"的诉求一致，
   但字段退役后它只是一条历史约束（新建第二个带该标记的用户会 SQL 报错）。

**顺带发现（未修，需单独评估）**：改角色后权限**不是立即生效** ——
`PermissionServiceImpl` 自带 Redis 键 `permission:user:{id}`（`/cache/refresh` 只清它），
而 `UnifiedPermissionCacheService` 的 L1(Caffeine 30s) / L2(Redis 300s) 只有 `invalidate()` 会清，
且 `CACHE_CHANNEL` 广播**全仓没有订阅者**。本次验收脚本因此不得不自行清 Redis + 等 L1 过期。
⇒ 待办：在改角色的写入路径上显式调用 `permissionCacheService.invalidate(userId)`，
并确认 `PermissionChangeEvent` 是否真有人消费。

### 12.8 修：改角色后权限不即时生效（2026-09-28 当天补）

§12.7 记为"待办"的那条已修。**实际窗口比当时判断的更长**：同一个用户的权限码被缓存**两份**，
由两个类各自维护、各自一组键：

| 缓存 | 键 | TTL | 原先能否被清 |
|---|---|---|---|
| `UnifiedPermissionCacheService`（鉴权热路径） | `up:perms:` / `up:roles:` | L1 30s + L2 300s | 有 `invalidate()`，但**没人调** |
| `PermissionServiceImpl`（`/user-permission/*`、`getCurrentUserPermissions`） | `permission:user:` / `role:user:` | **2 小时** | 只有手动 `/cache/refresh` |

`PermissionChangeEvent` 一直是有人发的（角色/菜单/权限/用户角色增删改都发），
但**全仓没有监听者**；`CACHE_CHANNEL` 广播同样**没有订阅者**。
⇒ 撤销角色后，走第二份缓存的判定**最长 2 小时**仍认为对方有权限。

改法（两处新增，零破坏）：

1. `PermissionCacheEvictionListener`（core-base）：`@TransactionalEventListener(AFTER_COMMIT,
   fallbackExecution = true)` 消费 `PermissionChangeEvent` ——
   定向事件只清涉及的几个用户；广播事件清**整个租户** + 该租户的超管全集缓存
   （与 `RoleInheritanceServiceImpl#evictTenantUserPermissions` 同一取舍）。
   标 `AFTER_COMMIT` 是为了避免并发请求把提交前的旧值又塞回缓存；控制器里发布的事件没有事务上下文，
   故必须 `fallbackExecution = true`，否则那些事件根本不会投递。
2. `PermissionCacheKeys`（core-base）：两组键的字面量集中一处，两个服务与监听器共用
   —— 原先 core-api 的键是私有常量，core-base 想清它只能写魔法字符串。

验收：`tools/verify-tenant-admin-role.py` 27/27，其中两条改为**改完立刻读、不手工清任何缓存**：
「授予后立刻即为全集」「撤销后立刻权限清空」——修复前这两条必须自行清 Redis 并等 L1 过期才通过。

---

### 12.9 期四：字段级权限改为「从字段看授权」（2026-09-28）

原形态是「按角色 + 手填目标表/字段」的规则表（`RoleFieldPermissionTab`），回答不了
"**谁能看到哪些字段**"这个反向问题。改为**字段 × 角色矩阵**，两个口径按用户拍板定：

1. **矩阵只读**，不在页内直改。理由：`fieldPermissionApi.save` 是**全量覆盖**语义 ——
   在矩阵里改一格等于重写该角色的**全部**字段规则，手滑就静默删掉其它格；
   而矩阵是跨角色视图，写入必然跨多个角色。要改：点格子跳到该角色的权限页
   「高级 → 敏感信息保护」（`?section=advanced` 深链，见下）。
2. **只列打了 `@DataMask` 的字段**。脱敏的消费方是序列化注解：没打注解的字段配了也不生效，
   列出来就是"配了就行"的假象。清单仍以 `utils/businessObjects.ts` 为准（与注解一一对应）。

落地：

- 后端：`GET /api/field-permission/by-table?targetTable=X` → 该表**全部角色**的已配置规则
  （复用 `SysFieldPermissionService#getByRoleAndTable`，不新增 SQL；权限码沿用
  `tenant-admin:field-permission:list`）。**不复用 `/list`**：它在"只给 targetTable 不给 roleId"时
  会退化成返回全表。
- 前端：`views/system/role/effective.vue` 增加第三个视图「字段可见性」（`?view=field` 可深链）——
  行 = 字段（业务名 + 物理名）、列 = 角色，单元格 `未配置 / 可见 / 隐藏 / 打码类型`，
  顶部统计 `字段数 × 角色数 / 已配置 / 未配置`；另把"指向未登记字段的规则"单列提示，不静默吞掉。
- `permission.vue` 支持 `?section=overview|capability|data|advanced` 深链（非法值退回「概要」），
  否则矩阵点进来只能落在「概要」，用户还得自己找。

**待跑的真机验证**（写在脚本里，本轮回话时后端正被并行会话全量重建，未能执行）：

- `tools/verify-tenant-admin-role.py` 段⑧：夹具角色 + 两条规则（`erp_customer.phone` 打码、
  `email` 隐藏）→ 断言接口返回这两条且只返回该表的行；顺带给脚本加了 **401 自愈**
  （并行会话也用 admin 登录时 sa-token 会把 token 踢掉）。
- `tools/e2e-effective-permission.cjs` 段 G：矩阵渲染、未配置格子、点格子 → 落到权限页「高级」。
## 十三、岗位权限页内聚三区 + 「有效权限总览」菜单退役（2026-09-28 晚）

### 13.1 用户口径

> 「既然已经有 80531『岗位权限』菜单（component 指向 views/system/role/index.vue）就是角色列表的入口，
> 再加一个必然构成重复实现。那就改造岗位权限页面符合我们新的要求。」

即：**不新增菜单**，把「有效权限总览」（§11.2 挂在设置 → 系统设置的 80628）**收进岗位权限页**。
页面形态经用户拍板为「页内聚三区」。

### 13.2 改法：`views/system/role/index.vue` → 左列表 + 右三区

| 段 | 内容 | 数据来源 |
|---|---|---|
| ① 能做什么 | 功能权限 / 可见菜单 / 单据类型 三个计数 + 数据可见范围；「设置权限」跳期一独立页 | `GET /role/{id}/permissions`、`/menus`、`/role-bill-type/role/{id}` |
| ② 谁有这角色 | 成员小表（姓名/账号/部门/状态） | **新接口** `GET /api/role/{id}/users`（见 13.5） |
| ③ 有效权限 | 内嵌 `RoleEffectivePanel`（从 `effective.vue` 抽出的角色视图，含继承展开与逐条来源） | `GET /role/{id}/effective-permission` |

实现要点（都是踩出来的）：

1. **布局**：`.role-management` 由 `flex-column` 改 **grid**（第 1 行统计卡横跨两栏；
   左列 = 角色列表，右列 = 三区）。右列是 `auto` 列且 `aside` 带 `v-if="selectedRole"`
   ⇒ 未选中时列宽为 0，列表自动全宽；显式 `grid-row/column` 定位，DOM 顺序不影响渲染。
   注意 `.role-management` 的其它子节点是弹层（`FullScreenDetail` 是 `position: fixed`、
   `a-modal` 走 Teleport），都不参与网格排布。
2. **选中方式 = 单击行**：vxe/`BillDetailTable` 渲染的 `tr[data-row-key]` 反查（与页面既有的
   `useRowDblclick` 同一手法）。双击仍是「全屏只读详情」，两条路并存。
3. **行内删掉「有效权限」按钮**：右栏第③段已经是它，行内再放一个是重复入口。
   页头「有效权限总览」**保留** —— 那里是隐藏路由全页，「按用户看」是页内右栏覆盖不到的。
4. **右栏宽度自适应 + 窄屏降级**：`width: clamp(420px, 34vw, 560px)`；`≤1280px` 时右栏改为
   列表**下方通栏**。理由：实测 929px 视口下固定 520px 会把左侧列表压成 **221px**，表格没法看。
5. **行高亮**：vxe 渲染的 `tr` 拿不到本组件 scoped 属性 ⇒ 运行时手动打类 + `:deep()` 选择器；
   数据每次重载都换 DOM，故 `watch(tableData)` 后要重打一次。

### 13.3 顺带修掉一处**从未生效**的样式

`.role-management > .vxe-table-list-container { flex: 1 }` —— BillTableList 的根类名其实是
**`bill-table-list-container`**，这条选择器**从未命中过**，只是靠外层 `flex-column` 加组件自身高度
侥幸没露馅。改网格后必须写对，否则列表不会被拉到满高。

### 13.4 退役菜单 80628（迁移 `V11.545.0`）

- 走**软删**（`deleted = 1`，与 80533「权限配置」同口径）。**不用** `status = 0` 代替：
  菜单下发的硬过滤是 `deleted = 0`，`status` 只表达启用/停用。
- **页面保留**：隐藏路由 `system/role/effective`（`getRequiredRoutes`）+ 页头按钮进入；
  菜单生成的那条 `/set/role-effective` 随之失效（这正是「不再有第二个入口」）。
- 用 `tools/apply_sql_migration.py` 预应用（幂等），未写 `flyway_schema_history` ——
  与 `V11.529.0` / `V11.531.0` 同口径，应用下次启动时 Flyway 重跑结果不变。

### 13.5 角色成员接口 `GET /api/role/{id}/users`（新）

- 权限码**复用 `tenant-admin:role:detail`**（不新增码 ⇒ 不需要权限迁移）。
- 返回精简 VO `RoleUserVO`：`id / username / realName / nickname / phone / deptId / deptName /
  status / createTime`，**不含 password**（不用 `SysUser` 直接返回，避免带出内部字段）。
- **租户隔离（实测结论，与直觉不同）**：`sys_user_role` **有** `tenant_id` 列
  （`bigint NULL DEFAULT 0`，45 行里 44 行 = 租户 1），且 `sys_user_role` / `sys_user` /
  `sys_department` **都不在** `MyBatisPlusConfig.IGNORE_TENANT_TABLES` 忽略清单里
  ⇒ 租户拦截器给 JOIN 的两张表都注入会话租户条件。运行日志可见
  `... INNER JOIN sys_user_role ur ON r.id = ur.role_id AND r.tenant_id = 1 AND ur.tenant_id = 1`。
  真库核对：SYSTEM_ADMIN 查回 **2 人**、SUPER_ADMIN **42 人**、跨租户角色 **0 行**（无泄漏）。
- `deptName` 目前**恒 null**：`sys_user.dept_id` 74 行全 NULL（`sys_dept` 是空表，真正的部门树在
  `sys_department`）。JOIN 逻辑正确，等人挂到部门后自然有值。
- **真机已验证**（等并行会话把后端重建完、5655 重新起来之后实测）：
  - `GET /role/2065122951570362369/users` → **200**，2 行（`e2e_hr_ta` / `e2e_scheduler_plain`），与真库计数一致；
  - `GET /role/1/users` → 200（`admin` 起，42 人）；`GET /role/999999/users` → 200 `[]`（不存在的角色）；
  - 页内右栏实测：SYSTEM_ADMIN 显示「共 2 人」+ 姓名/账号/状态；DEPT_ADMIN 显示「共 0 人 / 还没有人挂这个角色」
    （真库 `sys_user_role` 该角色确为 0 行，不是加载失败）。
- ⚠️ **`sys_user.status` 语义与 `sys_role` 相反**（写成员表时踩到）：`sys_user` 是 **1 = 正常 / 0 = 停用**，
  依据是登录门 `SysUserServiceImpl#verifyCredentials` / `#findByPhoneForLogin` 都写
  `if (user.getStatus() != 1) throw 403 用户已禁用或锁定`，而用户名密码登录正是走 `verifyCredentials`
  （`AuthController:210`）；实测 `admin` 的 status = 1 且能登录。
  成员表按此显示「启用/停用」。
  > ⛔ **由此暴露一处既有缺陷（本次未修，属用户管理模块）**：`views/system/user/index.vue:184-185`
  > 把 `status === 0` 当「正常」显示 ⇒ **admin 与其余 44 个 status=1 的账号在「全部操作员」里被显示成「停用」**；
  > 同页 `:1172` 的启停开关也写 `record.status === 0 ? 1 : 0` ⇒ 点一下会把正常账号置 0（真正禁用）。
  > 建议单独立项（先确认是页面口径错还是历史数据被写反）。

---

### 13.6 验收

- **eslint 0 error**（改动文件：`role/index.vue`、`api/role.ts`、`router/dynamicRoutes.ts`、
  `views/system/role/effective.vue` 与三个新组件；warning 全是存量的 `no-explicit-any`）。
- **真机（vite 5656）**：单击行 → 右栏三段全部渲染且数字与库一致
  （DEPT_ADMIN：332 权限 / 0 菜单 / 5 单据类型 ↔ `sys_role_permission=332`、`sys_role_menu=0`、
  `sys_role_bill_type=5`）；行高亮生效；宽屏两栏、929px 窄屏右栏落到下方通栏；
  右栏「设置权限」→ `/system/role/permission/<id>?from=/md/staff-role`；「复制权限」弹窗可开可关；
  全程 **console 0 error**；验证过程**未写库**（复查三个计数不变）。
- `tools/e2e-effective-permission.cjs` 的 **A 段与 F 段已按新形态改写**：
  A 从「行内有『有效权限』按钮」改为「单击行右栏出现第③段 + 行内不再有同名按钮」；
  F 从「菜单存在」改为「**菜单已退役** + 隐藏路由仍可直达 + `/set/role-effective` 不再注册」。

### 13.7 尚未处理（登记）

- **成员接口的真机验证**：需重启 dev 后端（会打断并行会话，故未擅自做）。
- **子代理发现的既有隐患**（未修，超出本期范围）：`core-api` 的 `/api/v2/user/{id}/roles`
  走 `@Primary UserServiceOptimizedImpl#assignRoles` 与 `UserServiceImpl` 两处 `batchInsert`
  时**不设 `tenantId`**，而 `SysUserRoleMapper.batchInsert` 的 SQL 显式写了 `tenant_id` 列
  ⇒ 落库为 **NULL**（默认值 0 不生效）。后果不止「查不到」：权限解析链的递归 CTE 同样被注入
  `ur.tenant_id = 会话租户`，该角色等于**静默不生效**。当前前端「分配角色」走
  `/api/user/{id}/roles`（`SysUserServiceImpl#assignUserRoles`，正确设置了 tenantId），
  v2 那条只用于读详情，故库中暂无 NULL 行、隐患未被触发。
- **用户级「这人实际能做什么」的入口**：现在只在隐藏路由全页里（页头「有效权限总览」→ 切「按用户」）。
  若要在岗位权限页内也支持，需把 `UserEffectivePanel` 也嵌进右栏（并与 ② 的成员行联动：
  点某人 → 看其有效权限）。属产品取舍，未擅自加。

## 十四、`sys_user.status` 口径修正 + 表格自定义插槽哑火（2026-09-28 晚）

起因是核对 §13.6 成员表的状态列，结果查出**两个都影响面不小的既有缺陷**。

### 14.1 根因：两套相反约定并存

| 来源 | 它认为 |
|---|---|
| `AGENTS.md:164-172`「状态字段规范（遵循国内ERP惯例）」 | **status=1 = 启用/正常**，0 = 停用/禁用 ✅ **权威** |
| 登录门 `SysUserServiceImpl#verifyCredentials` / `#findByPhoneForLogin` | `status != 1` 一律 403「用户已禁用或锁定」 |
| 现库 `sys_user` | admin 与另外 44 个账号 = 1（确实能登录），28 个 = 0 |
| `SysUser.status` 字段注释 | `0-正常 1-禁用 2-锁定` ← **旧约定，错的**（前端就是照着它写错的，注释里还写着「见后端注释」） |
| `SysUserServiceImpl#createUser` | 无条件 `setStatus(0)` ← **旧约定** |
| `views/system/user/index.vue` | 8 处按 0=正常 判定 ← **旧约定** |

**判据**：登录门是本系统**实际执行**的规则，且与 `AGENTS.md`、与「admin 能登录」三者一致 ⇒ **1 = 启用** 是正确口径。

### 14.2 后端（已修，含真机 before/after）

| 位置 | 问题 | 修法 |
|---|---|---|
| `SysUser.java:104-123` | 字段注释写反，是错口径的源头 | 改为 1=启用/0=停用，写明依据，并**显式提醒与 `sys_role.status`（0=启用）相反、不许「统一」** |
| `SysUserServiceImpl#createUser` | 无条件 `setStatus(0)` ⇒ **新建用户登不上**（P0） | null → 1，显式传入则尊重 |
| 同上 | `tenantId` 为空时直接落库 ⇒ 权限 SQL `(u.tenant_id IS NULL OR r.tenant_id = u.tenant_id)` **fail-open，能看到所有租户的角色** | 为空时回退会话租户 |
| 同上 | 不写 `sys_user_tenant` 关联 ⇒ 登录分流只按该表解析「可访问企业」⇒ 账号**压根登不进去**（第二个拦路点） | `save` 后补建关联（与 `TenantRegistrationService` 同口径） |
| `UserCreateRequest` + `SysUserController:300` | DTO **根本没有 status 字段** ⇒ 表单的「状态」单选项在入口就被吞掉 | 补字段并透传 |
| `SysUserServiceImpl#updateUserStatus` | 守卫方向**装反**：`holdsSuperAdminRole && status != 0` ⇒ 传 0（=停用）反而放行 ⇒ **超级管理员能被真正禁用**；而「停用普通用户」被误拒 | `disabling = status != 1`；`status == null` 直接 400（原会静默 no-op 却回「成功」） |
| `UserServiceOptimizedImpl#assignRoles` / `UserServiceImpl`（两条 legacy 写入） | `batchInsert` 不设 `tenantId`，SQL 却显式写该列 ⇒ 落 **NULL**；权限解析链注入 `ur.tenant_id = 会话租户` ⇒ 角色**静默不生效** | 取**目标用户**的 tenantId 写入（不取会话租户，分配人可能来自平台侧）。`@Primary` 实测是 `UserServiceOptimizedImpl`，但两处都补 |
| `WorkflowServiceImpl:52/1624` | javadoc 写「sys_user.status=0 的正常成员」，与自己 `:1729` 的 `eq(getStatus,1)` 自相矛盾 | 改注释 |

**真机 before/after（未重启任何实例；after 用的新 jar 由并行会话构建，已 `javap` 确认含本次改动）**

```
[BEFORE] POST /api/user → 200，但 DB status=0、sys_user_tenant 无行
         该账号登录 → 401 用户已禁用或锁定            ← P0 复现
         （SQL 只把 status 改 1）→ 401 该账号未关联任何企业  ← 第二个拦路点
         （SQL 再补 sys_user_tenant）→ 200 登录成功
[AFTER]  不传 status → DB status=1 + sys_user_tenant 自动补建
         该账号登录 → 200 登录成功                    ← 核心证据
         显式传 status=0 → 落 0，登录 401             ← 显式停用语义正确
清理：3 个 e2e_status_fix_* 软删，sys_user 存活数 / sys_user_role / sys_user_tenant 均回到改动前水位
```
编译：`core/base/core-base` 与 `core/api/core-api` 双模块 BUILD SUCCESS；新增 3 个单测全绿
（该测试文件原有 7 个用例本来就是红的，本批未修、未新增红）。

**无受损数据**：28 个 status=0 全是 6 月的测试夹具（`test_*` / `debug_*` / `crud_e2e_*` / `apitest_*`），无真人账号。
这也解释了缺陷为何长期未被发现 —— **E2E 建完用户只做 CRUD，从不用它登录**。

### 14.3 前端 `views/system/user/index.vue`（已修）

10 处按旧口径的判定全部对调：列表状态标签、行内启停按钮文案、**新增/编辑表单的状态单选**（不改这里，编辑保存会把语义再翻一次）、详情标签、统计卡计数、筛选下拉 value、`formState` 新增默认值、`handleAdd` 重置值、`handleToggleStatus`、`getStatusName`。
注释统一改引 `AGENTS.md`「状态字段规范」并写明**与 `sys_role` 相反**。

### 14.4 顺带查出的系统性缺陷：表格自定义插槽**哑火**

核对状态列渲染时发现整页不对：用户类型是裸 `1`/`0`、7 个数据权限列全空、用户信息只剩裸账号。

- `BillDetailTable` 的单元格渲染只认 **`col.type === 'slot'`** 才用页面提供的命名插槽（`：226` 分支）
- `BillTableList.convertColumns` **只在列写了 vxe 风格 `slots: { default: 'x' }` 时才补 `type: 'slot'`**；写扁平 `slotName: 'xCell'` 的**不补**（约 `:258-278`）
- ⇒ 全站 **182 处扁平写法（48 个文件）** 的插槽全部落空，整列退化成默认文本渲染

两个组件文件在工作区**都是干净的**，该逻辑来自提交 `2c8a2362`（v0.3.4）⇒ **长期存在，不是新回归**。
量清的半径：`slotName` 共 2037 处，其中 `type:'slot'` 1565、`type:'action'` 289（不受影响）、**无 type 的 182**、其它 type 0；
182 处里 181 处静态可判定有同名插槽、1 处是动态名（用户页 `scope_${c.key}`，运行时覆盖 7 列），**0 处缺插槽**。

**修法**（组件级一次覆盖，符合本仓「不逐页打补丁」纪律）：在 `BillDetailTable` 新增
`resolveFlatSlotName(col)` 分支 —— 仅当 **`col.type` 为空 且 `col.slotName` 有值 且 `useSlots()` 里确实有这个插槽** 时才走插槽。
🔴 **必须判「插槽真的存在」**：只看 `slotName` 有值就渲染，遇到「写了 slotName 但没定义插槽」的列会从
「显示原始值」变成「**整列空白**」，比现状更难排查。另**刻意不做** `key + 'Cell'` 隐式回退 ——
`BillTableList` 会把整页插槽透传，隐式回退会让 A 表定义的 `#statusCell` 误命中 B 表没有插槽的 status 列。

**验证**：`/md/staff-all` 由「`.ant-tag` 0 个、状态列裸 `1`」变为「40 个标签、状态列 `<span class="ant-tag-success">正常</span>`、
`.user-nickname` 20 个、7 个权限列恢复可点链接」；回归抽查 `/md/bank-account`（本就写 `type:'slot'`）20 行、26 个标签、列值完整、console 0 error。

### 14.5 未处理（登记）

> 本节各条已在 **§15（2026-09-29）** 逐条处置。原文保留为登记时的存证。

- **`updateUserStatus` 的守卫修复未做真机验证**（只有单测）：要观察得把当前库中唯一的在册租户管理员
  （`<QL361_USER>`）真置 0，若判断有误就会把人停掉，故按「不做破坏性验证」处理。改动本身是机械的 `status != 0` → `status != 1`。
- **`/api/v2/user` 的 create 路径**（`UserServiceOptimizedImpl#create` / `UserServiceImpl#create`）同样**不建 `sys_user_tenant`** ⇒ 走它的新建账号也登不进去。前端不走这条路，本批未扩大改动面。
- **`SysUserController#updateStatus` 与 `createUser` 都没有 `assertSameTenant`** ⇒ 租户管理员可跨租户改状态 / 建号，属鉴权缺陷，与本批无关，建议单独立项。
- `verifyCredentials` / `findByPhoneForLogin` 的 `getStatus() != 1` 对 **NULL status 会 NPE**（DDL 允许 NULL；库内 0 行 NULL，且现在所有写入点都会写值）。
- **DDL `sys_user.status ... DEFAULT 0` 未改**：`V5.0.0` 是已应用的迁移，改它会动 Flyway checksum。修复后所有写入路径都显式写 status，该默认值不再参与决策，留作单独迁移。
- **`scripts/dev/backend/sql/execute_fix_user_role_status.py` 是个地雷（2026-09-28 已拆除）**：原内容 `UPDATE sys_user SET status=1 WHERE status=0`（把禁用/待审批用户全启用），同一文件里还**给 `sys_role` 置 1**（那会把所有角色**禁用**）。属 ad-hoc 开发脚本、不在任何运行路径上。现已改造为**只读诊断**（打印各表 status 分布 + 按各表口径标注；会话级 READ ONLY，无任何写操作、无 `--apply`），见该文件头注释。
- **`sys_dict_item` 曾全库 0 行、无 `USER_TYPE` 种子迁移（2026-09-28 已补）** ⇒ 此前「用户类型」列显示「未知」。已由 `V11.560.0__Seed_User_Type_Dict.sql` 补种 `USER_TYPE`（0 系统用户/1 企业用户/2 代理用户）与 `ROLE_TYPE`（0 系统角色/1 自定义角色）；`POSITION_LEVEL`、`BILL_TYPE` 因证据不足/无消费点未种（待业务确认）。
- 另有 **15+ 个遗留账号**（`crud_e2e_*` 等）缺 `sys_user_tenant` 关联，同样登不进去 —— 若要清理需先确认它们是纯夹具。

---

## 十五、§14.5 登记的逐条处置（2026-09-29）

### 15.1 后端四项 + 一项补漏

| # | 登记项 | 处置 |
|---|---|---|
| 1 | `updateUserStatus` 守卫只有单测 | **已补真机证据**（见下表），且用一次性账号，真人账号未触碰 |
| 2 | `/api/v2/user` create 不建关联 | `UserServiceOptimizedImpl#create`（`:241-305`）重写：补建 `sys_user_tenant`（`is_default`、`status=1`）+ tenantId 为空回退会话租户 + status 为空兜底 1。`UserServiceImpl#create` 经查**不可达**（`@Primary` 在 `UserServiceOptimizedImpl`，全仓无按名注入），只在 `:97-113` 加注释说明「为何不在死路径上抄第二份」 |
| 3 | `assertSameTenant` 漏 | 补 **3 处**：`createUser`（无 `{id}`，按其 tenantId 走新增的 `assertCanCreateInTenant`）、`updateStatus`、以及**原登记没点名的 `batchAssignRoles`**（缺守卫即「给别人租户的账号授权」的旁路，与 `batchDeleteUsers` 同形状）。其余端点逐个判定：`password/change` 有 `isSelf \|\| SUPER_ADMIN`、查询类由 `resolveScopedTenantId` 收敛 ⇒ 无需补 |
| 4 | NULL status NPE | `Objects.equals(user.getStatus(), 1)`，语义不变（null = 非启用 = 拒绝登录） |
| 5 | DDL 默认值 0 | 新迁移 **`V11.550.0`**：`ALTER TABLE sys_user ALTER COLUMN status SET DEFAULT 1` + 列注释（**不动已应用的 `V5.0.0`**，避免 checksum）。已预应用并在 `information_schema` 复核 |

真机证据（守卫，一次性账号）：
```
SUPER_ADMIN 目标置 0 → 400「超级管理员不可禁用」      库内仍为 1  ✅
TENANT_ADMIN 目标置 0 → 400「租户管理员不可禁用…」    库内仍为 1  ✅
普通账号 0 → 200 落 0；再 1 → 200 落 1（可逆）                    ✅
admin(id=1) status/deleted = (1, 0)  真人账号未被触碰            ✅
清理：撤销角色、删 sys_user_tenant、软删 3 个账号；在册用户 73 → 73
```

⚠️ **运行实例是 2026-09-28 23:29 构建的旧字节码（未重启，避免打断并行会话）**：
`updateUserStatus` 的守卫方向已含在该 jar 内（`javap` 确认），故第 1 项真机证据有效；
**新增的 3 处 `assertSameTenant`、NULL 安全、v2 create 补关联在运行实例上未生效**，
其正确性由「编译通过 + 新增单测 `UserServiceOptimizedCreateTest` 3/3 + 代码审查」支撑；
旧实例上用探针**复现了** v2 的缺陷（建号后 `sys_user_tenant` 0 行）并已清理。

### 15.2 地雷脚本（一个登记 + 一个同族新发现）

- `scripts/dev/backend/sql/execute_fix_user_role_status.py`：
  - **取证**：`git log --follow` 显示它来自提交 `e567cec1`（2026-06-18，一次 **456 文件的大扫除**），
    无专属提交说明；全仓（含 `.github/`、`tools/`、`docs/`、`AGENTS.md`、`AI_DEVELOPER_RULES.md`）**零引用**；
    `scripts/` 下无 README ⇒ **无任何文档把它列为运维步骤**。
  - **危害实测**：`sys_role` 34 行全为 0（0=启用）⇒ 跑一次**全部角色禁用**；
    `sys_user` 的 28 行 0 里混有 `TenantRegistrationService:137/150` 写的「**待审批**」⇒ 等于**静默批量批准**；
    它还对本列是**字符串**的 `sys_dict_type/sys_dict_item` 写 `status = 1`（读取只认 `'ENABLED'`）
    ⇒ **字典彻底读不出来** —— 比登记时说的还多一层破坏。
  - **处置**：改为**只读诊断**（连接即 `conn.set_session(readonly=True)`，PostgreSQL 层面拒写；无 `--apply`）。
    跑前/跑后各表 `count(*)` 与 `sys_user/sys_role/sys_department/sys_menu` 的 `sum(status)` **逐项一致**。
- **同族第二个（原登记未发现）**：`scripts/dev/backend/sql/fix_role_status.py` 全文唯一动作是
  `UPDATE sys_role SET status = 1 WHERE deleted = 0`，注释却写着「更新所有角色的状态为1（启用）」
  —— 实际是**一次禁用全部 34 个角色**。已按同一形态改为只读诊断
  （实测：34 行全 0、0 个异常、退出码 0，跑完库内分布不变）。
- 同目录其余 `execute_*` 脚本已扫过：无同型**无条件** status 写入
  （`execute_update_status*.py` 依赖的 `backend/sql/update_all_tables_status.sql` 不存在 ⇒ 实际跑不起来）。

### 15.3 字典：种子 + 大小写口径

**种子**（`V11.560.0__Seed_User_Type_Dict.sql`，只种**已确证**的码，7 行）：
- `USER_TYPE` = 0 系统用户 / 1 企业用户 / 2 代理用户 —— 依据 `utils/statusConfig.ts:117` 的 `USER_TYPE_MAP`（逐字一致）
  + `TenantRegistrationService:149` 的 `.setUserType(1) // 企业用户` + 库内 `user_type` 分布恰为 {0,1,2}
- `ROLE_TYPE` = 0 系统角色 / 1 自定义角色 —— 依据 `role/index.vue:1050` 的 `ROLE_TYPE_LABELS`
  + `PermissionInitializationConfig` 的 `setRoleType(0) // 系统角色`
- **不种**：`POSITION_LEVEL`（三套值域互相冲突：HR 的 1–4 / `sys_position` 旧的 1–5 / 文档的 1–20，取不出唯一口径）、
  `BILL_TYPE`（有清单但当前前端无消费点）⇒ 转「待业务确认」，**不编造**
- 真机：`GET /api/dict/item/code/USER_TYPE` → 3 项；用户页「用户类型」列渲染为「企业用户 / 系统用户」标签，全文「未知」出现 **0** 次

**大小写口径**（本轮新查出的真缺陷，`V11.561.0__Normalize_Dict_Status_Case.sql`）：
写入侧 `Status.ENABLED.getCode()` 落**小写 `enabled`**，读取侧过滤**大写 `'ENABLED'`**
⇒ **字典管理页新增的字典项保存成功却立刻读不到**。真机复现：
```
POST /api/dict/item（不传 status） → 200 保存成功，DB 落 'enabled'
GET  /api/dict/item/type/{id}      → []        ← 缺陷坐实
对照：显式传 "ENABLED" → 同一接口立刻返回该行
```
修法：**写入统一大写（canonical，新增 `Status.normalize()`）+ 读取侧大小写不敏感（`UPPER(status)='ENABLED'`）**。
读取宽容的理由：写入必须唯一口径（前端 `record.status === 'ENABLED'` 是精确比较），而读取是用户可见的**静默失败面**，
且两张表除主键外无索引、`UPPER` 不丢索引，还能兜住外部 API 客户端与历史数据。
顺带修掉 `DictTypeServiceImpl` 内置字典更新时「未传 status 会把 status 覆盖成 NULL」。
验证：编译 BUILD SUCCESS；新增 7 个单测全绿；迁移幂等（重跑 rowcount 全 0）；
端到端——新建不传 status 的字典项 → 迁移纠正 → 真实接口返回该项且 `status="ENABLED"`；
清理后 `type_alive=3, item_alive=5, 小写行=0`。

### 15.4 仍未处理（本轮新登记）

- **运行实例仍是旧字节码**：本轮新增的跨租户守卫、NULL 安全、v2 create 补关联、字典写入大写
  **在运行实例上均未生效**（未重启）。替代证据见 15.1/15.3。
- `AuthController:388`（select-tenant 回调）有与 `verifyCredentials` **同型的 `getStatus() != 1` 拆箱 NPE**，本轮范围外。
- `schema.sql:26`（`local` profile 的建表脚本）`sys_user.status DEFAULT 0` 未改（本地 profile 不走 Flyway），
  未与 `V11.550.0` 对齐。
- **`sys_user_tenant` 在租户拦截器忽略清单内** ⇒ 关联行必须**显式写 `tenantId`**；
  探针实测 `sys_user` 的 INSERT 会被自动注入 `tenant_id`，两者行为不同，后来者注意。
- **29 个存活账号缺 `sys_user_tenant` 关联**（27 个 6 月夹具 + `sup_e2e` + `apitest_1781488026`），
  经逐行核对**全是测试夹具、无真人账号** ⇒ 故**不做盲目回填**（盲目补会在真实环境里把「本就没有关联」的账号
  硬接上某个租户，反而制造越权）。给运维的只读排查 SQL：
  ```sql
  SELECT u.id, u.username, u.tenant_id, u.status
  FROM sys_user u
  WHERE u.deleted = 0
    AND NOT EXISTS (SELECT 1 FROM sys_user_tenant t WHERE t.user_id = u.id);
  ```
- **跨租户拒绝未做真机验证**（需要第二个租户的租户管理员会话），仅单测 + 代码层面确认。
- 字典残留 1 行测试垃圾类型（`dict_mqd2xv8s`，id=0）未清理。
- 并行会话范围内、本批未处理：`AuthzAnnotationCoverageTest` 的基线清单残留已删除的 `ErpCallbackController`；
  `MallShopController` / `MallTagController` 无鉴权注解且不在基线（全量 `mvn test` 的 2 项既有失败）。
- **文档结构**：本文件长期被多个并行会话各自「追加到末尾」，节序一度错乱
  （§14 被插在 13.5 与 13.6 之间、12.9 落在文末）。2026-09-29 已按节号重排，
  后续追加请接在**文件末尾**并在标题里写清节号。

---

## 十六、§15.4 的逐条处置（2026-09-29 下午 · 后端已重新打包重启）

前置：用户于当日重新打包重启，运行实例为 **`0.3.32`（11:59 构建）**，含 §15 的改动 ⇒ 上一轮**遗留的真机验证得以补齐**。

### 16.1 补上的真机验证

| 项 | 结果 |
|---|---|
| 字典 canonical 写入 | **不传 status** 新建类型+字典项 → 立刻 `GET /dict/item/type/{id}` 返回该项，`status` 回显 **`"ENABLED"`**（修前这里返回 `[]`） |
| `/api/v2/user` create 补关联 | 建号 200，DB 出现 `sys_user_tenant(user_id, tenant_id=1, is_default=t, status=1)`（修前 0 行） |
| 跨租户**建号**（拒绝） | 一次性 **TENANT_ADMIN、非超管** 探针会话说：**403「无权在其它租户下创建账号」** ← 新增的 `assertCanCreateInTenant` 生效，文案是业务白话 |
| 跨租户**改状态**（拒绝） | **404「用户不存在」**，目标用户 `status/deleted` 前后一致（`(1,0)`）**未被改动** |
| 本租户建号（放行） | 200 创建成功 |
| 本租户改状态（放行） | `0` → 200 落 0；再 `1` → 200 落 1（可逆） |
| 清理 | 探针账号/建出的账号/角色关联/租户关联全部清掉；存活用户 **73 → 73**、`sys_user_tenant` **45 → 45** |

**顺带更正一处「说反了」的注释**（`SysUserController#assertSameTenant` 的 javadoc）：
原文称「`sys_user` 在多租户忽略表内（登录要跨租户按用户名查账号）」，**实测不成立** ——
`IGNORE_TENANT_TABLES` 里是 `sys_tenant` / `sys_user_tenant` / `sys_menu` 等，`sys_user` **不在**；
登录能跨租户查账号，靠的是 `SysUserMapper#selectByUsername` / `#selectListByPhoneForLogin`
**各自标了 `@InterceptorIgnore(tenantLine = "true")`**。这也解释了跨租户按 id 操作为何得到 404 而非 forbidden：
租户拦截器把条件加进了 `getById`。已把注释改准，并写明三点：① 404 的表现**更好**（不泄露"该 id 在别租户存在"）
故保留；② `forbidden("无权操作其它租户的账号")` 那一支属兜底、正常路径走不到；
③ 本方法的真正价值是对 `@InterceptorIgnore` mapper 方法与拦截器失效场景的**纵深防御**。

### 16.2 其余处置

- **拆箱 NPE 三处**（语义不变：NULL = 非启用 = 拒绝）：`AuthController:390`（选企业回调）、
  `SocialAuthController:205`（三方登录 exchange）、`AuthServiceImpl:78`。
  全仓 80+ 处 `getStatus() == 1 / != 1` 候选**逐个核对后排除**：多数 receiver 不是 `SysUser`
  （`shop_user` 的 ShopUser、`Agent`、`SysRole`/`SysMenu`、以及各业务单据实体），
  少数已是 null 安全或本就是写路径。
- **`schema.sql:30`（`local` profile，不走 Flyway）**：`sys_user.status` `DEFAULT 0` → **`DEFAULT 1`**，
  与 `V11.550.0` 对齐；已核对同表同列**无第二处**默认值（`ALTER TABLE` 段不含 status、种子 `INSERT` 显式写 1）。
  ⚠️ **该文件被仓库 `.gitignore` 的 `*.sql` 规则忽略**（`git check-ignore` 已确认）⇒ 改动**只在磁盘上，不会进版本库**。
- **字典垃圾行** `dict_mqd2xv8s`（id=0「测试字典」，2026-06 测试数据，其下 0 项）：软删
  （`selectTree` 等读路径过滤 `deleted = 0`，故读路径不再可见；保留行以便审计与回滚）。
- **【本节新查出并修】字典模块业务异常全被吞成 500**：
  `cn.aiedge.dict` 两个 Service 里 **17 处裸 `RuntimeException`**（编码重复 / 不存在 / 内置不可删 /
  有字典项不可删 / 状态为空…）落到全局异常处理的兜底分支 ⇒ 对用户一律表现为
  **500「系统异常，请稍后重试」**，真实原因完全丢失。实测：`DELETE /dict/type/{id}`
  对**带字典项**的类型返回 500（本意是「存在字典项，无法删除」），而对**空类型**返回 200 —— 缺陷只在错误路径。
  已全部改为 `BusinessException`（按语义选 `badRequest` / `notFound`，沿用 `GlobalExceptionHandler` 既有映射，
  不自造状态码）；`dict` 包 `RuntimeException` 已归零（grep 复核）；新增 11 个用例，
  含**直接调用生产 `GlobalExceptionHandler`** 断言 HTTP 状态与文案。

### 16.3 仍未处理（本轮后新登记）

- `POSITION_LEVEL` / `BILL_TYPE` 两个字典码仍待业务裁定（三套值域冲突 / 无消费点），不编造。
- **`schema.sql` 在 `.gitignore` 覆盖范围内** ⇒ 16.2 那处修复无法随版本库交付。
  要交付需改 `.gitignore`（放开该文件）或 `git add -f`，属仓库策略，未擅自改。
- **运行实例仍是改动前的字节码** ⇒ 16.2 的三处 NPE、`schema.sql`、字典异常映射
  **在运行实例上未生效**；16.1 能真机验证的只有「重启前那批」。字典异常映射的真机 after 需下次重启。
- `assertSameTenant` 的 `forbidden` 分支在正常路径下不可达（已注释说明，属兜底）。
- 跨租户**改状态**被拦在 404（租户拦截器）而非 403（`assertSameTenant`）⇒ 该守卫本身仍以「代码 + 单测」为证据。
- 并行会话范围内的 2 项既有测试失败（`AuthzAnnotationCoverageTest` 基线残留已删类、
  `MallShopController` / `MallTagController` 无鉴权注解且不在基线）未处理。

