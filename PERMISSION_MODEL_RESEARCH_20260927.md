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
