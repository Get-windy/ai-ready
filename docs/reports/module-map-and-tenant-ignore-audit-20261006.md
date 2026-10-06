# 模块映射 & 租户忽略清单 复核（2026-10-06）

> 承接「`verify-module-mapping.cjs` 7 项红」与「忽略清单里 10 张表有 tenant_id>0 数据却不过滤」两条待办。
> 全部结论都跑在**当前库/当前树**上，并区分「断言过期」与「真缺口」——没有为了让脚本变绿去放宽断言。

## 一、`verify-module-mapping.cjs` 7 项失败的定性

| 项 | 原判 | 实测 | 定性 / 处置 |
|---|---|---|---|
| ① 模块目录 | 期望 14 | 实际 **16** | **断言过期**：V11.600.0 拆出 `wms`（仓储作业）、V11.606.0 拆出 `sync`（外链同步）→ 已补进 `EXPECTED_MODULES` |
| ⑤ `analytics` 码数 | 必须是 0（已知缺口） | 列里 **2** 条 | **断言过期**：其注释本就写明"补码族后本行会红，届时更新脚本" → 已改为**写死这 2 条码**（`metrics:metric:list/view`），不放宽成 ≥1 |
| ⑥⑦ 租户模块数 | 租户(1)=14、租户(2)=13 | 租户 1 = **15**、业务租户 = **15** | **双重过期**：库里根本没有 `tenant_id=2`（业务租户是雪花 id `2104228493089542145`），原断言恒取 0 条 → 已改用真实租户 id |
| ③ 2 条未归属 | 可能真缺口 | 两码 `module_code` **有值**：`erp:partner:toggle-status→master-data`、`order:center:batchexport→sale` | **无害**：运行时 `ModuleEntitlementResolver` 是「列优先、前缀兜底」，脚本只查前缀表才判红 → 断言已改为「列 OR 前缀」 |
| ④ 6 条歧义 | 可能真缺口 | `sys_module_permission` 里 `system:dataimport:` **有两条**：`settings`(tenant_id=0, sort=900) 与 `sync`(tenant_id=1, sort=40) | **前缀表脏数据**（V11.606.0 拆模块残留）。运行时列优先不受影响 → 脚本改为只对"要靠前缀兜底"的码断言，并把整体 6 条以 ℹ️ 报出 |

**修脚本后**：`PASS=49 FAIL=0`。

**修数（已执行，2026-10-06）**：走正式迁移 `V11.612.0__Cleanup_Stale_Sync_Prefix_Row.sql`（幂等），
并对当前 devdb 执行了同一条语句（updated 1 行）：

```sql
UPDATE sys_module_permission SET deleted = 1, update_time = NOW()
 WHERE module_code = 'settings' AND permission_prefix = 'system:dataimport:' AND tenant_id = 0 AND deleted = 0;
```

> 执行后 `system:dataimport:` 只剩 `sync` 一条（deleted=0），前缀表恢复自洽；
> `verify-module-mapping.cjs` 的 ℹ️ 歧义提示随之消失。

## 二、忽略清单里被点名的 10 张表：机械三分类

⚠️ 先纠正一处：这 10 张表**全部都有 `tenant_id` 列**。"无 tenant_id 列"的是忽略清单里的**另外**那些条目
（`sys_system_log`/`gateway_log`/`sys_region`/`sys_print_chain_item`/`sys_user_social_binding`/`sys_screenshot_task`/`dms_event_outbox` 等），
不在这次审计点名的范围里。所以"这些表根本没有那一列"的说法**不适用于**这 10 张。

`information_schema` + 行数实测（2026-10-06）：

| 表 | 总行 | tenant_id=0 | tenant_id>0 | 分类 |
|---|---:|---:|---:|---|
| `sync_field_mapping` | 1502 | 1497 | 5 | 有列 + 有 0 行（共享哨兵为主） |
| `sys_login_log` | 7693 | 91 | 7602 | 有列 + 有 0 行 |
| `sys_menu` | 425 | 424 | 1 | 有列 + 有 0 行 |
| `sys_module_permission` | 57 | 56 | 1 | 有列 + 有 0 行 |
| `sys_permission` | 1948 | 1530 | 418 | 有列 + 有 0 行 |
| `sys_role_permission` | 11258 | 700 | 10558 | 有列 + 有 0 行 |
| `sys_permission_template` | 2 | **0** | 2 | 有列 + **无 0 行** |
| `sys_project_config` | 24 | **0** | 24 | 有列 + **无 0 行** |
| `sys_role_menu` | 3 | **0** | 3 | 有列 + **无 0 行** |
| `sys_user_tenant` | 45 | **0** | 45 | 有列 + **无 0 行** |

**读法**：

- **有列 + 有 0 行（6 张）**：`tenant_id = 0` 是"系统级定义/共享层"哨兵（本仓约定：0=系统级定义、1=平台自己、≥2=客户租户）。
  登记忽略**合乎设计**。真正的风险面只在那部分 `tenant_id>0` 的行——要不要逐条看读路径，取决于该表的读是否走
  MyBatis 拦截器（若读路径本身就带显式租户条件，忽略清单不构成泄漏）。
- **有列 + 无 0 行（4 张）**：`sys_permission_template` / `sys_project_config` / `sys_role_menu` / `sys_user_tenant`
  是**纯租户数据**却登记了忽略 ⇒ 按既定判据属于**应移出忽略清单**、交由插件强制隔离的候选。
  ⚠️ **移出前必须核对读路径**：这几张表在平台侧（跨租户）有读取的，需显式 `@InterceptorIgnore` + 自己写租户条件，
  否则移出会直接打断平台控制台。这一步是"改隔离语义"，不属本轮可擅动范围。

> 结论：把 10 张一并称为"跨租户可见风险面"是**估算、不是证据**。准确说法是：
> 6 张属"共享层设计 + 个别租户行"（需按读路径判定），4 张属"纯租户数据却登记忽略"（候选移出，需先核读路径）。

### 2.1 4 张"无 0 行"表的读路径核查结果与处置（2026-10-06）

| 表 | 核查结论 | 处置 |
|---|---|---|
| `sys_role_menu` | 全库 3 行 `tenant_id` 全为 1、只属超管 `role_id=1` ⇒ 是**租户内**的「角色-菜单」边，不是平台级参考数据（本表**没有** 0 行） | ✅ **已移出**忽略清单 → 门禁风险面由 10 张降为 **9 张** |
| `sys_permission_template` | 平台侧按**显式传入的 tenantId** 查（`/page` 必填 tenantId）；`getSystemTemplates()` 不带租户条件读系统模板 | ❌ 保留（移出必坏） |
| `sys_project_config` | 存在对 `tenant_id=0`（平台默认行）的**回落读**，以及按任意 tenantId 的显式读 | ❌ 保留 |
| `sys_user_tenant` | 「用户↔企业」关系表，登录/切换租户要跨租户读（`selectTenantsByUserId`） | ❌ 保留（关系表本性跨租户） |

> 移出 `sys_role_menu` 前已逐条核对读路径：`SysMenuMapper.selectMenuIdsByRoleIds` / `selectMenusByIds` 本就有
> `@InterceptorIgnore`（不受影响）；`selectMenusByUserId`、两处 `selectMenuIdsByRoleId`（SysMenuMapper/SysRoleMapper）
> 无注解，但它们都按"会话租户自己的 role/user"读，加上 tenant 条件正是期望行为；
> `PermissionAuditAspect` / `DatabaseInitializer` 走原生 JDBC，不经拦截器。
> 影响面：本租户会话照常读到自己的边；其它租户会话读不到超管的 3 行（此前可读，属跨租户可见）；超管经
> `isTenantScopeExempt()` 仍全局可视。

## 三、状态按钮 4 页的处置（有文档依据，不再靠猜）

对标文档在 `docs/Yh-Spec/` 下（权威口径），逐页核对结果：

| 页面 | 文档口径 | 处置 |
|---|---|---|
| `dispatch/dispatch-order` 删除 | 《配送单开发文档》§5.2-7「**仅 0/1/7 可删**，已进入配送执行返回 400」 | ✅ **已修**：前端补 `v-if="[0,1,7].includes(status)"`；后端 `TaskService.delete` 本就有枚举硬校验 |
| `set/initial-finance` 编辑/删 | 《财务期初开发文档》「该年度存在任一开启期间即可编辑，全部关闭即禁止」；后端 `assertPeriodEditable` 对增/改/删硬校验 | ✅ **已修**：行级按钮改 `:disabled="!yearEditable"` + bottom tooltip 说明原因（不隐藏入口） |
| `md/product-price` 修改/删除 | 《商品价格管理开发文档》4 个子标签**全文无 status / 无审批/生效/锁定** | ➖ **无需改**：本页无状态机；"审批"是**另一页**（定价审批 `/erp/pricing/approval`，文档登记为缺失），与本页无关 |
| `workflow/designer` 删除 | 《流程设计开发文档》删除的权威守卫是「**有实例引用 → 400**」，**非**状态门控 | ➖ **无需改**：后端 `WorkflowController.java:168` 已实现该守卫；双入口（菜单 801 `/workflow/definition` 与 80610 `set/workflow-designer`）共用组件，差异在**视图与权限码集**，不是状态机 |
