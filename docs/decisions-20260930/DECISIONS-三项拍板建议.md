# 三项待拍板事项 · 调查与建议

- **日期**：2026-09-30
- **来源**：`CLEANUP_RECHECK_20260930.md` §9 第 1 批被逐张否掉时暴露出的三个真问题（各写入 `orphan-tables-audit-20260928.md` 的口径坑）
- **性质**：决策建议书（未改任何代码）
- **业界依据**：原计划见同目录 `BENCHMARK-三项议题业界调研.md` —— **该文件不存在**（2026-10-01 核实，全仓无此文件，本交付只做了一半）。本文第 4 节的引用一并删除。

---

## ⚠️ 2026-10-01 状态更新（读正文前先看这段）

本文的「现状」章节**写于 2026-09-30**。此后三项议题的现状大多已变化：
**议题 2、3 已按本文建议的根因动手处理，议题 1 的对象已被整块删除。**
下表是**当前状态**；正文各节的「现状」表只作**撰写时点**的记录，不要当成今天的事实。

| 议题 | 2026-10-01 的实际状态 | 与本文的差异 |
|---|---|---|
| **1. Feature Flag** | `utils/featureFlags.ts`、`composables/useFeatureFlag.ts` **两个文件已删除**，`main.ts` 里的 `initFeatureFlags` import 与调用也一并移除 —— 即本文"方案 A 第 2 步（删两文件）"**已执行** | §1.1 记的"`main.ts:9` 初始化 ✅ 已接线"已不成立（那是撰写时点）。另：本文说 `NEW_DASHBOARD`/`KANBAN_VIEW`/`CALENDAR_VIEW` "没有对应的第二套实现"**表述不准** —— **看板类页面是存在的**（`crm/opportunity/index.vue`、`dms/dashboard/index.vue` 等），准确说法是"**没有被 flag 门控的第二套实现/路由**" |
| **2. 往来单位删除语义** | 三条入口**已全部收敛到 `PartyService.removeParty(id, role)`**：`PartyController:149`（role=null）、`MdCustomerController:462,783`（CUSTOMER）、`SupplierServiceImpl:430`（SUPPLIER）；`removeParty` 实现"有引用即拒绝 + 多身份只摘身份 + 级联按归属" | §2.1 的"三条入口、其中两条裸删"**已过时**。另：§2.1 说"供应商路径软删扩展行"**不严谨** —— `SupplierExtEntity` 在撰写时点**未映射 `deleted`**，实为物理删除；现已补 `@TableLogic`（与表上的 `deleted` 列、部分唯一索引 `uk_bpse_party … WHERE deleted = 0` 一致） |
| **3. 打印 v1 退役** | v1 的 Controller / 实体 / Mapper / Service 与 2 张 0 行表已删；`SetPrintConfig` 按本文 §3.2 的反例**保留** | §0 摘要写"5 Controller + 6 实体 + 6 Mapper"与 §3.2 的"4 / 5 / 5"**自相矛盾** —— §3.2 是对的，摘要已订正。另：本文把 `SetPrintConfig` 列进 §3.1 的"v1 实体"清单**是错的**，它只被 v2 侧使用，已从该清单移出 |

---

## 0. 摘要（先看这个）

| 议题 | 推荐 | 一句话理由 |
|---|---|---|
| **1. Feature Flag 接线与否** | **不接线；走"冻结 → 删除"**（若近期确有灰度需求，则只接 1 个真实用例并补后端强制） | 它的语义与系统**已有的模块授权/权限体系重叠**，且纯前端 flag 是"假开关"；6 个预置 flag 对应的功能**大多不存在**（新版仪表盘/看板/日历视图） |
| **2. 往来单位删除语义** | **统一到三条原则**：①有引用则拒绝 ②多角色只摘角色、单角色才软删 ③级联只发生在"整体软删"时 —— 以 `/api/supplier` 的现成实现为模板 | 三条入口里**已经有一条写对了**（供应商路径带角色对称处理 + 级联扩展行），另两条是裸删；**不需要发明，只需要收敛** |
| **3. 打印 v1 是否整链退役** | **退役，但分两步**：先打 `@Deprecated` + 日志观察一个发布周期，再整链删（4 Controller + 5 实体 + 5 Mapper + v1 Service + 5 张 0 行表；此前记为 5/6/6 与 2 张表，与 §3.2 不符，已按 §3.2 订正） | v1 与 v2 **完全隔离**（无实体/MQ/调度器/外部调用交叉）、**表 0 行**、**无任何调用方** —— 退役边界清晰、无数据风险 |

---

## 1. 议题 1：Feature Flag 接线与否

### 1.1 现状（代码证据）——**撰写时点（2026-09-30）**，两文件此后已删除

| 项 | 事实 |
|---|---|
| 前端实现 | `utils/featureFlags.ts`（服务层：单例 + 判定算法 + 灰度）+ `composables/useFeatureFlag.ts`（响应式封装，注释自述"本仓的唯一入口"） |
| 能力 | 按 `enabled` / `rolloutPercentage`（用户 ID hash 取模）/ `allowedUsers` / `allowedRoles` / `allowedTenants` 判定；支持 `?ff_KEY=true` URL 覆盖与 `localStorage['ff_overrides']` |
| 初始化 | `main.ts:9` 调 `initFeatureFlags(...)` ✅ 已接线 |
| **业务消费方** | **零**。全仓 grep 只有 `composables/index.ts`（再导出）与 `main.ts`（初始化），**没有任何页面/组件用 flag 控制功能** |
| 后端 | **完全没有** feature flag 概念（`grep FeatureFlag/feature_flag/featureToggle` 在 `backend/` 零命中） |
| 预置的 6 个 flag | `NEW_DASHBOARD`(false)、`ADVANCED_SEARCH`(true)、`BATCH_OPERATIONS`(true)、`EXPORT_FEATURE`(true)、`KANBAN_VIEW`(false)、`CALENDAR_VIEW`(false) |

### 1.2 问题定性：这不是"待接线的能力"，而是**脚手架残留**

三条证据：

1. **flag 指向的功能大多不存在**：`NEW_DASHBOARD`（新版仪表盘）、`KANBAN_VIEW`（看板视图）、`CALENDAR_VIEW`（日历视图）在本仓**没有对应的第二套实现**；`ADVANCED_SEARCH`/`BATCH_OPERATIONS`/`EXPORT_FEATURE` 是**所有页面都已经在用的常规能力**（用 flag 关掉它们没有任何业务意义）。⇒ 这批 flag 是**模板/脚手架代码**，不是从真实需求长出来的。
2. **纯前端 flag 是"假开关"**：后端没有对应概念，`ff_EXPORT_FEATURE=false` 只是不渲染按钮，**接口照样能调** —— 与"权限/模块门"不同，它**不构成任何安全或授权边界**（这与本项目已有的 `ModuleEntitlementResolver` 体系在职责上重叠但更弱）。
3. **本系统已有两套更正确的机制**：
   - **模块授权**：`sys_tenant_module` + `ModuleEntitlementResolver`（"系统给租户授予模块使用权"）
   - **权限码**：`sys_permission`（454 条）+ `@SaCheckPermission` + 前端 `v-permission`
   ⇒ "某租户/某角色能不能用某功能"这件事，**本系统已经有答案**，再叠一层前端 flag 只会产生**两套开关打架**。

### 1.3 推荐方案

**方案 A（推荐）：不接线，走"冻结 → 删除"**
1. 先把 `main.ts` 的 `initFeatureFlags(...)` 调用保留（它自己不产生行为），但在两个文件顶部加注释：**"本机制当前零消费方，新增功能请用模块授权/权限码；若需灰度发布请走 `sys_config`"**；
2. 在下一轮清理（或本批）删除 `utils/featureFlags.ts` + `composables/useFeatureFlag.ts` 及 `composables/index.ts` 的再导出，共约 2 个文件；
3. 若团队仍想保留"紧急关停某功能"的能力，**改为一条 `sys_config` 配置项**（后端可读、可强制），而不是维护一整套前端 flag 框架。

**方案 B（仅在满足条件时）：接 1 个真实用例**
只有当**近期确有"同一功能对部分租户灰度上线"的真实需求**时才采用，并且必须同时满足三条：
- 只接**一个**（例如 `NEW_DASHBOARD` 真做出来时），**不要为了"用起来"而给已有功能套 flag**；
- **同时在服务端加同源判定**（否则是假开关）；
- 给 flag 定**退役期限**（功能全量后 1 个迭代内删除 flag 代码）。

> **不推荐**：把 `ADVANCED_SEARCH`/`BATCH_OPERATIONS`/`EXPORT_FEATURE` 这类"全站既有能力"接上 flag —— 这会让"关掉导出"变成一个可被误配的状态，收益为零、风险为正。

---

## 2. 议题 2：往来单位（客户/供应商/物流）删除语义

### 2.1 现状：**同一张 `biz_party`，三条删除入口，语义不一致** ——**撰写时点（2026-09-30）**，此后已全部收敛到 `removeParty`

| # | 入口 | 实现 | 引用保护 | 角色语义 | 级联 |
|---|---|---|---|---|---|
| 1 | `DELETE /api/erp/party/{id}` | `partyService.removeById(id)`（`PartyController.java:145-149`） | ❌ 无 | ❌ 无（整行软删） | ❌ 无 |
| 2 | `DELETE /api/erp/md/customer/{id}`、`/batch` | `partyService.removeById(s)(ids)`（`MdCustomerController.java:459-463`、`:771-778`） | ❌ 无 | ❌ 无 | ❌ 无 |
| 3 | `DELETE /api/supplier/{id}`、`/batch` | `SupplierServiceImpl.deleteSupplier:419-436` | ⚠ 有"是不是供应商"校验，无交易校验 | ✅ **`detachSupplierRole`**：多角色只从 `roles` 摘掉 `SUPPLIER`，**只有单角色时才软删主体**（`:438-450`） | ✅ 扩展行 `supplierExt` 随身份摘除一并软删 |

**另外两个事实**：
- 系统里**已有**"检查往来单位是否有交易记录"的能力：`GET /api/erp/party/{id}/has-transactions`（`PartyController.java:151-157`）、`PartyMapper.hasTransactions`、`PartyServiceImpl` —— **三层俱全，但删除路径一次都没调用它**（典型的"保护未接线"）。
- 前端 `md/customer`、`md/partner`、`md/supplier` 三个页面都调同一套 `partnerApi`（见 `07-资料模块.md`），**用户根本分不清自己点的是哪条后端路径**。

### 2.2 推荐方案：**收敛为一条语义 + 三条原则**

**语义定义（写进一个方法）**：
```
removeParty(id, role, operator):
  1. 校验引用：有未结单据/交易记录 → 拒绝（复用 hasTransactions，返回可读文案）
  2. 看 roles：
     - 多角色 → 只从 roles 摘掉 role（不软删主体），级联只针对"该角色的附属数据"
     - 单角色 → 软删主体，并级联软删单位级附属（联系人 / 附件 / 地址 / 银行账户）
  3. 留痕：记录"摘角色 / 软删"与操作人
```

**三条原则**：
1. **有引用则拒绝，而不是级联删**（主数据被单据引用时，删除是错的；应引导用户"停用"）；
2. **多角色只摘角色，单角色才软删**（已有正确实现，照抄 `/api/supplier`）；
3. **级联的边界是"归属"**：`biz_party_contact` / 附件 / 地址 / 银行账户挂在**单位主体**上 ⇒ 只有**整体软删**时才级联；只摘某个角色时**不动**它们。

**落地**：
- 三个入口的 Controller 全部改为调用同一个 `PartyService.removeParty(id, role)`（`role` 取 `CUSTOMER`/`SUPPLIER`/`LOGISTICS`/`null`）；
- 前端**按角色分流**：客户页调 `/erp/md/customer`、供应商页调 `/api/supplier`，`/erp/party/{id}` 保留给"通用往来单位"页；
- 删除按钮的文案按角色变化（"删除客户"/"移除供应商身份"），并**在有引用时禁用并给 tooltip**（对齐上一轮报告 §7.3 的原则）。

### 2.3 需要业务先拍板的一点
`biz_party` 当前 3862 行、其中**有单据引用的占比未知**。若"有引用就拒绝"会导致大量客户**无法删除**，需要产品确认：
- **首选**：这就是期望行为（主数据只停用不删除）；
- 备选：允许"软删但保留引用快照"（成本更高，且与现有单据外键设计冲突）。

---

## 3. 议题 3：打印 v1 是否整链退役

### 3.1 关键证据：**v1 与 v2 完全隔离**

我逐项验证了"退役 v1 会不会伤到 v2"：

| 检查项 | 结论 | 证据 |
|---|---|---|
| 实体是否交叉 | ❌ 不交叉 | v1 实体 `PrintTemplate/PrintTask/PrintLog/Printer/PrinterGroup`（**不含 `SetPrintConfig`** —— 它只被 v2 侧使用，见 §3.2 反例）；v2 实体 `SysPrintTemplate/SysPrintTask/SysPrintChain/SysPrintChainItem/SysPrintClient/SysScreenshotTask` |
| v2 是否引用 v1 模板 | ❌ 不引用 | `PrintChainServiceImpl:24,97,230` 用 `SysPrintTemplateMapper` |
| MQ 归属 | **属 v2** | `PrintTaskConsumer` 用 `entity.v2.SysPrintTask` + `SysPrintTaskMapper`；`PrintTaskProducer` 同 |
| 调度器归属 | **属 v2** | `ScreenshotAutoConfirmScheduler` 用 `entity.v2.SysScreenshotTask` |
| 外部模块调用 | ❌ 无 | 全仓 grep `erp.printing.service.*` / `PrintTemplateService` / `PrintTaskService` 在 `erp-printing` 之外**零命中** |
| 前端调用 | ❌ 无 | 前端打印 API 常量 `PREFIX = '/v2/print'`；全仓 `<api>/v1/print` 无调用点 |
| 表内数据 | **0 行** | `erp_print_template`、`erp_print_task` 均为 0 行（`audit-duplicate-tables.py` 实测） |

⇒ **v1 是一块自包含、零数据、零调用方的孤岛**，退役不会牵连 v2。

### 3.2 退役边界（要动的东西 / 与**不能动**的东西）

**✅ 可退役（全部 0 行、无调用方）**

| 类别 | 清单 | 数量 |
|---|---|---|
| Controller | `PrintTemplateController`、`PrintTaskController`、`PrintLogController`、`PrinterController`（均在 `/api/v1/print/*`） | 4 |
| 实体 | `PrintTemplate`、`PrintTask`、`PrintLog`、`Printer`、`PrinterGroup` | 5 |
| Mapper | `PrintTemplateMapper`、`PrintTaskMapper`、`PrintLogMapper`、`PrinterMapper`、`PrinterGroupMapper` | 5 |
| Service/Impl | `PrintTemplateService(Impl)`、`PrintTaskService(Impl)`、`PrintLogService(Impl)`、`PrinterService(Impl)` | 8 |
| 表（**逐张实测 0 行**） | `erp_print_template`(0)、`erp_print_task`(0)、`erp_print_log`(0)、`erp_printer`(0)、`erp_printer_group`(0) | 5 |
| 其它 | 相关单测 / `seed-templates.ts` 的 v1 残留 / 文档 | 待查 |

**❌ 不能随 v1 一起删（本次核实出的一个反例）**

`PrintConfigController`（`/api/set/print-config`）+ 实体 `SetPrintConfig` + `SetPrintConfigMapper` + `PrintConfigService`：
- 表名是 `set_print_config`（**不在 `erp_print_*` 命名空间内，容易误伤**），**实测有 2 行**；
- 被 **v2 的 `DocumentPrintServiceImpl`** 与 `support/PrintBehaviorApplier` 直接使用；
- ⇒ 它服务的是"打印行为配置"，**v1/v2 共用**，必须保留。

> 教训：按 `/api/v1/print/*` 前缀圈定退役范围会**漏掉名字不像打印的共用件**（`set_print_config`），
> 也会**误圈**同模块的共用件。退役边界要按**引用面**圈，不能按包/前缀圈。

### 3.3 推荐方案：**两步退役（先标 deprecated，再整链删）**

**第 1 步（现在，低成本、可回退）**
- 4 个 v1 Controller 类加 `@Deprecated`（Java）+ `@Operation(deprecated = true)`（OpenAPI）；
- 在 v1 的每个入口打 `log.warn("[DEPRECATED] v1 打印端点被调用: {} — 请改用 /api/v2/print/*", uri)`；
- 在 `PrintConfigController` 的类注释（已提到两套端点并存）里补一句"**v1 计划退役，勿新增调用方**"。

**第 2 步（观察一个发布周期后，确认零调用）**
- 整链删除 §3.2 的文件与表（按"删表三条前置"逐张核：0 行 / 不在 `safeCreateTable` / 全仓零引用含 Python）；
- 同步清理前端 `api/printing` 里可能残留的 v1 常量、`seed-templates.ts` 的 v1 模板数据、文档。

**不建议**：直接删。虽然证据齐全，但"端点仍注册且可达"意味着可能有**外部集成方**（如客户自建的打印客户端）在用 v1 —— 打 deprecated + 观察期是零成本的保险。若确认无任何外部集成，可直接跳到第 2 步。

### 3.4 已核实的两个易错点（供执行者参考）
1. **`set_print_config` 不是 v1 的**：它被 v2 的 `DocumentPrintServiceImpl` 与 `PrintBehaviorApplier` 使用、表内有 2 行 ⇒ **保留**（详见 §3.2 的反例）。
2. **v1 的 5 张表全部 0 行**（逐张 `count(*)` 实测，不是 pg_stat 估算）：`erp_print_template`/`erp_print_task`/`erp_print_log`/`erp_printer`/`erp_printer_group` 均为 0 ⇒ 退役**无数据迁移成本**。

---

## 4. 业界参考（**未完成**）

> ❌ 原计划的同目录 `BENCHMARK-三项议题业界调研.md` **不存在**（2026-10-01 核实，全仓无此文件）——
> 本节承诺的"三个议题的行业依据（含来源链接）"从未产出。
> 本文其余结论**均来自本仓代码证据**，不依赖该调研，故不影响可执行性；
> 若确需业界依据，应另起一轮联网调研，不要在本文里继续标"进行中"。

---

## 5. 落地清单（按依赖排序）

| 序 | 事项 | 依赖 | 风险 |
|---|---|---|---|
| 1 | 打印 v1 打 `@Deprecated` + WARN 日志 | 无 | 极低（可回退） |
| 2 | 往来单位三条删除路径收敛到 `PartyService.removeParty` | 需业务确认"有引用即拒绝" | 中（影响删除可用性） |
| 3 | Feature Flag 加"勿新增消费方"注释 | 无 | 极低 |
| 4 | 观察一个发布周期后：打印 v1 整链删 + 表 DROP | 第 1 步无 WARN 命中 | 低（0 行表 + 零调用） |
| 5 | Feature Flag 两文件删除（或改 `sys_config` 一条） | 产品确认无灰度需求 | 低 |
