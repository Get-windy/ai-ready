# 清理执行记录（承接 `CLEANUP_RECHECK_20260930.md`）

> 2026-09-30 · 本文件记录**按复扫报告执行**的每一批：做了什么、判定依据、纠正了报告里的哪些结论。
> 写入原则：只记"已核实的结论 + 可复现证据（`文件:行号` / SQL）"，不记推测。
>
> **批次总览**
>
> | 批 | 内容 | 结果 |
> |---|---|---|
> | 1 | 复核报告 §9 第 1 批的 0 行"同名重复表" | ✅ **9 张里 0 张可删**（纠正报告 9 处误判）+ 修 §8.1 脚本崩溃 + 补跑 §10 的数据级比对 |
> | 2 | 后端重复代码合并 | ✅ 5 组已合并（`getClientIp` 实为 **11 处**、`extractParameter` 4、`parse/parseTime` 3、`sortBy`+`toDecimal` 3+3、`BeanUtils` 整类删）；`batchPrint` 判定不合并 |
> | 3 | 前端 `useFeatureFlags` 两套实现 | ✅ 删除服务层的坏同名导出（快照 + 无响应式依赖）；顺带查出整套 Feature Flag 未接线 |
> | 4 | `biz_party` 三条删除路径 | ✅ 评估完成 + 收敛方案分两步；执行需裁决（见 §待裁决） |
> | 5 | 三项拍板事项的复核与落地（承接同事的决策建议书） | ✅ 订正决策书 3 处（含 `hasTransactions` 是死检查）；落地「打印 v1 打标记」与「Feature Flag 加注释」；把「有引用就拒绝会让多少主体删不掉」实测为 **68%**（见「批 5」） |
> | 6 | **按「根因处理」重做**（用户裁定：开发阶段不做权宜之计） | ✅ 见「批 6」：Feature Flag **整块删**、`hasTransactions` **修成真检查**、三条删除入口**收敛为一个方法**、打印 v1 **整链退役**（36 文件 + 迁移 `V11.580.0`） |
> | — | 验证 | ✅ 后端全量 `mvn compile` EXIT=0（两轮） |

---

## 批 1：复核报告 §9 第 1 批「0 行的同名重复表」——**结论：9 张里 0 张可删**

### 1.1 为什么先复核而不是直接删

报告 §9 第 1 批直接给出「低风险，可直接动手」名单（9 张 0 行表）。
但其 §4.3 自己写着一条相反的口径：

> **实体映射本身就是消费方证据。**

而这 9 张里**每一张都有 `@TableName` / `@Table`（JPA）实体映射**——
即报告 §4.1 的「0 行 ⇒ 删」与 §4.3 的「有实体即有用」互相矛盾。
故本批先逐张做**运行期消费方**核实，再决定删不删。

### 1.2 三条前置的逐张结果

前置 ①②③ 定义沿用 `V11.547.0__Drop_Orphan_Tables.sql` 头部：
① 行数实查 = 0；② 不在 `DatabaseInitializer.safeCreateTable`（及 `DataFixController` / `SystemRebuildService` 的 DDL 里）；
③ 全仓零引用（含 Java / mapper XML / 前端 `.ts|.vue` / sync-engine `.py`）。

| # | 表 | ① 行数 | ② DDL 重建点 | ③ 零引用 | 运行期消费方（证据） | 结论 |
|---|---|---|---|---|---|---|
| 1 | `biz_customer_grade_price` | 0 ✅ | 0 ✅ | ❌ | 实体/Mapper/Service 均在已装配包 `cn.aiedge.erp.party`；**唯一调用方 `PartyCapabilityProvider`（`:214,:233`）在 CR 未装配包 `cn.aiedge.agent`**（`AiReadyApplication.java` 的 `scanBasePackages` 无该包；基线 `known-unscanned-controller-packages.txt` 记为「AI 能力接口，保留接口不实现算法」） | ⛔ **不删**：它是**有意保留未接线的 AI 能力**的存储。删表会连带删掉实体/Mapper/Service，而这三个类被那个"保留的"Provider 编译期引用 |
| 2 | `expense_approval` | 0 ✅ | 0 ✅ | ❌ | 旧费用模块 `cn.aiedge.erp.expense` **整体仍装配**（`AiReadyApplication.java:87`）+ **41 个端点全部可达且带 `@SaCheckPermission`**；`ExpenseServiceImpl.java:202,235,305,344` 写本表；前端 `docTypes.ts:76` 把 EXPENSE 的 `base` 登记为 `/erp/expense/application`，`docActions.ts:31` 把审批动作**仍路由到旧端点**（`api/analytics.ts:189` → `POST /erp/expense/approval/process`） | ⛔ **不删**：活跃菜单 80401-80403（待审批/草稿/经营历程）的审批动作会打上来 |
| 3 | `expense_item` | 0 ✅ | 0 ✅ | ❌ | 同 2：`ExpenseServiceImpl.java:73,92,132,136` 写本表；同包的 `expense_application` 被 core-api 活跃服务 `docquery/service/DocQueryService.java:203-218` 直接读（`DocBranch("EXPENSE", … FROM expense_application)`） | ⛔ **不删**：同上 |
| 4 | `erp_print_template` | 0 ✅ | 0 ✅ | ❌ | v1 打印链整条**已装配**：实体 `printing/entity/PrintTemplate.java:11` + Mapper + Service + 控制器 `PrintTemplateController.java:20`（`/api/v1/print/templates`）。无前端调用方，但**端点是活的**（删表 ⇒ 直调该端点 500） | ⛔ **不删**（收益不足，风险非零）。要退役必须**连 v1 链一起退**，见 §1.3 |
| 5 | `erp_print_task` | 0 ✅ | 0 ✅ | ❌ | 同 4：`PrintTask.java:11` 映射本表；`PrintTaskMapper.java:14,17,20` 三条裸 SQL；`PrintTaskController`（`/api/v1/print/tasks`）已装配 | ⛔ **不删**：同上 |
| 6 | `sys_print_task` | 0 ✅ | 0 ✅ | ❌ | **v2 是活链路**：`PrintDialog` 打 `/v2/print/tasks/by-chain`（`PrintDialog/index.vue:465`）、MQ 消费者 `PrintTaskConsumer` 用 `SysPrintTaskMapper` | ⛔ **必须留**（报告说"二选一保留"——正确答案是**保留 sys_ 这条**） |
| 7 | `wms_event_outbox` | 0 ✅ | 0 ✅ | ❌ | 实体 `wms/entity/WmsEventOutbox.java:13` + `EventServiceImpl.java:23,27,44,49,61` + 控制器 `EventController.java:24,29,37`（`/api/wms/event/outbox/page|retry`）+ 前端事件页 `views/wms/event/index.vue:262,301,343` | ⛔ **不删**：删了 WMS 事件页与两个端点一起挂 |
| 8 | `biz_party_grade_relation` | 0 ✅ | 0 ✅ | ❌ | 实体 `party/entity/PartyGradeRelation.java:25` + 关系端点 `PartyGradeController.java:136-145` + 删除前引用保护 `PartyGradeMapper.java:13` + **Python 同步写入** `sync-engine/core/master_sync.py:935-986`。0 行是设计结果：客户关系已在 `V11.542.0:235-285` 迁出到 `biz_party_customer_grade`，本表**保留并重新定位**服务 `party_role=OTHER` | ⛔ **不删** |
| 9 | `biz_party_supplier_grade` | 0 ✅ | 0 ✅ | ❌ | **`V11.542.0:159-188` 本迁移才新建**，且已完整接线：实体+Mapper+Service+`SupplierGradeController.java:118-144` + `SupplierGradeMapper.java:13` 引用保护 | ⛔ **不删**：不是遗留，是"已接线暂无数据" |
| 10 | `biz_party_logistics_grade` | 0 ✅ | 0 ✅ | ❌ | 同 9（`V11.542.0:191-220` 新建 + `LogisticsGradeController.java:112-139`） | ⛔ **不删** |

> 净结果：**0 张可删。** 三条前置里 ③「全仓零引用」**9 张全部不过**。

### 1.3 报告 §9 第 1 批为什么错——两条口径教训

1. **「0 行」不等于「可删」，也不等于「重复」**。本批 9 张里，
   `biz_party_supplier_grade` / `biz_party_logistics_grade` 是**当天新迁移刚建、已完整接线的空表**；
   `biz_party_grade_relation` 是**迁移时特意保留并重新定位**的表。
   把"空"当"废"，和把"同名"当"重复"是同一类错误。
2. **报告 §4.3 自己写对了口径，§4.1/§9 却没用它**：判重复表时必须和判孤儿表一样，
   把 `@TableName`/`@Table` **实体映射**、**前端调用**、**Python 侧引用**、**控制器可达性**都算消费方。
   报告 §4.1 的判定只用了"行数 + 表名归一化"，所以 9 张里 9 张判错。

### 1.4 交叉验证（用一条独立的全仓 grep 复核过，避免只信一次搜索）

用另一条命令（`grep -w` 全仓扫 `*.java/*.xml/*.py/*.ts/*.vue/*.js/*.cjs/*.sql`）复核了 §1.2 的每一张表，
结论一致，并补出两条**比 §1.2 更硬**的证据：

- `sys_print_task` 除了 `PrintDialog` 与 MQ 消费者，还有 `SysScreenshotTaskMapper.java:22`
  的 `JOIN sys_print_task t ON ss.screenshot_id = t.screenshot_id` —— 是**被 SQL 直接 JOIN 的在用表**。
- `erp_print_task` 的 `PrintTaskMapper.java:14,17,20` 有 3 条 `@Select` 打它
  （报告 §4.2 的表格里这两张标的是"查询SQL 0/1"，单看那个数字会低估它的接线程度）。

同时暴露了**第 6 类误判：同名不同义**（按表名 grep 判"有没有消费方"时会算错）：

| 命中 | 实际是什么 |
|---|---|
| `WorkflowSeedRunner.java:158` `def.setCode("expense_approval")` | **工作流定义编码**，不是 `expense_approval` 表 |
| `frontend/.../printing/seed-templates.ts:1020` `businessType: 'expense_approval'` | **打印业务类型**字符串，同上 |
| `biz_party_supplier_grade` vs `biz_supplier_grade` | **两张不同的表**（前者=往来单位×供应商等级的关系表，后者=等级定义表），撞名不撞表 |
| `biz_party_logistics_grade` vs `biz_logistics_grade` | 同上 |

⇒ 判引用时**必须区分"表名"与"恰好同名的业务编码"**；反过来，`grep -w` 命中的东西也不能直接当消费方计。

---

### 1.5 唯一值得单独立项的真重复：打印 v1 vs v2（**不属本批**）

`erp_print_template` / `erp_print_task`（v1，0 行）vs `sys_print_template`(169) / `sys_print_task`(0，但 v2 链路在用)
**确实是同一能力的两次实现**。但退役 v1 不能只 DROP 表，需要连带的是一整条链：

| 要删的 | 位置 |
|---|---|
| 实体 | `printing/entity/PrintTemplate.java`、`PrintTask.java` |
| Mapper | `printing/mapper/PrintTemplateMapper.java`、`PrintTaskMapper.java` |
| Service | `printing/service/PrintTemplateService(.Impl)`、`PrintTaskService(.Impl)` |
| 控制器 | `PrintTemplateController.java`、`PrintTaskController.java`（约 10 个端点） |
| 孤儿组件 | `frontend/packages/components/src/business/print-button/PrintPreview.vue`（无任何 import） |
| 单元测试 | `printing/src/test/.../PrintTaskServiceImplTest.java` |

**风险**：会移除已装配控制器与端点，需同步更新 `tools/verify-module-authz.cjs:230-234` 里引用的 v1 路径，
并确认没有运维手册在直调 `/api/v1/print/*`。
⇒ **建议单独立项裁决**，不在本轮顺手做（改动面 10+ 文件，收益只是移除一条无调用的旧链）。

---

## 批 1 顺带修复（报告 §8.1 与 §10 提到的缺口）

| 缺口 | 处置 |
|---|---|
| §8.1：`tools/audit-md-deadcode.py` 在 `tool-results/md-audit/permission-audit.json` 缺失时**整个脚本崩溃** | ✅ 已修：新增 `load_json()`（`tools/audit-md-deadcode.py:47`），缺依赖时打印「[跳过] 缺少中间产物 X —— 请先运行 Y」并降级，B/C 两段可独立跳过。实测重跑：A 段正常出结果，B/C 段给出提示，不再崩 |
| §10：`tools/audit-duplicate-tables-diff.py`（结构差 + 主键交集）**本轮未运行** | ✅ 已跑（只读）：产物 `tools/audit-duplicate-tables-diff.md`（2026-09-30 22:19 重新生成），日志 `tools/out/recheck-tables-diff-20260930.log`。结论：批 1 的 9 组候选**全部"有一方为空 ⇒ 无法判定存同类数据"**，从数据侧再次否掉了"删空表"的依据 |

---

## 批 2：合并后端重复代码（报告 §9 第 3 批）

> 报告结论：**"清理只做了删无用、没做合并重复"**。本批处理 §5.1 的 6 组方法体完全重复。

| 组 | 处数 | 落点 | 状态 |
|---|---|---|---|
| `getClientIp` | **11**（报告只识别出 6） | 见 §2.1 | ✅ **已合并** |
| `extractParameter` | 4 | 见 §2.2 | ✅ **已合并** |
| `parse` / `parseTime` | 3 | 见 §2.3 | ✅ **已合并** |
| `sortBy` + `toDecimal` | 3 + 3 | 见 §2.4 | ✅ **已合并** |
| `getNullPropertyNames` | 2（占 2 个类） | 见 §2.5 | ✅ **整类删除** |
| `batchPrint` | 2 | 见 §2.6 | ⛔ **判定不合并**（理由见节） |

### 2.1 `getClientIp` —— 实际 11 处，不是 6 处

报告 §5.1 只列了 6 处（3 组），并在 §9 里说「抽到 `common/utils`，4 处引用」。
**复核发现另外 5 处**（同一段逻辑的第 4~6 种写法，报告的 ≥300 字符阈值 + 分组口径漏掉了）：

| 原本的位置（全部已改为调用 `ClientIpUtils`） | 原始头链 |
|---|---|
| `agent/controller/AgentInvokeController:193` | XFF → X-Real-IP → RemoteAddr |
| `common/log/RequestLoggingFilter:116` | 同上 |
| `common/ratelimit/RateLimitInterceptor:139` | 同上（**限流 key 用它**） |
| `erp-printing/controller/PrintTaskController:158` | 同上 |
| `base/controller/AuthController:599` | XFF → Proxy-Client-IP → WL-Proxy-Client-IP → X-Real-IP → RemoteAddr |
| `base/controller/SysUserController:321` | 同上（**登录 IP 入库**） |
| `gateway/filter/BlackWhiteListFilter:73` | WebFlux 版，只有 XFF / X-Real-IP，**无 null 保护** |
| `gateway/filter/GlobalLogFilter:78` | 同上（方法名还不同：`getRemoteAddress`） |
| `base/aspect/OperLogAspect:114` | XFF → X-Real-IP → RemoteAddr，**没有逗号切分** |
| `base/aspect/SecurityAspect:155` | XFF → Proxy-Client-IP → WL-Proxy-Client-IP → **HTTP_CLIENT_IP → HTTP_X_FORWARDED_FOR** → RemoteAddr（**唯独没有 X-Real-IP**） |
| `base/log/aspect/OperationLogAspect:130` | XFF → Proxy-Client-IP → WL-Proxy-Client-IP → RemoteAddr |
| `permission/aspect/PermissionAuditAspect:279` | `getClientIpFromContext()`，XFF → X-Real-IP → RemoteAddr |
| `common/ratelimit/GatewayRateLimitFilter:170` | WebFlux 版，带 `"unknown"` 兜底 |

处置：新增 `core-base/.../common/utils/ClientIpUtils.java`，提供
`getClientIp(HttpServletRequest)` 与 `getClientIp(ServerWebExchange)` 两个静态方法，
头链取**各份的并集**：`X-Forwarded-For → Proxy-Client-IP → WL-Proxy-Client-IP → X-Real-IP → HTTP_CLIENT_IP → HTTP_X_FORWARDED_FOR → RemoteAddr`，
每头按「非空且非 unknown」判定，多层代理取第一个。
13 个原实现全部删除，调用点改为 `ClientIpUtils.getClientIp(...)`。

> **口径说明（行为差异，均为"变好"方向，逐条可接受）**：
> ① `OperLogAspect` 原不做逗号切分 → 现在会把多跳 XFF 记成第一个 IP（与其余 12 处一致）；
> ② `SecurityAspect` 原不认 `X-Real-IP` → 现在认（与其余处一致）；
> ③ WebFlux 两处原本 `getRemoteAddress()` 直接解引用 → 现在有 null 保护（原写法在无远端地址时会 NPE）；
> ④ `GatewayRateLimitFilter` 的 `"unknown"` 兜底**保留在原地**（限流 key 不能为空串）。
>
> **已知遗留（非本轮引入）**：`X-Forwarded-For` 天然可被客户端伪造，除非前置反代覆写它。
> 这在本仓是全局既有前提（限流/审计都依赖它），不是本次合并产生的，故不在本轮改动。
> 若要收紧，应作为独立立项（反代配置 + 可信代理链校验）。

### 2.2 `extractParameter`（4 处）→ `PricingParameterUtils.extract`

`erp-pricing` 的 4 个 `PricingAlgorithm` 实现各自抄了一份完全相同的 `extractParameter`
（`CompetitivePricingStrategy` / `CostBasedPricingStrategy` / `MarketBasedPricingStrategy` / `ValueBasedPricingStrategy`）。
四者**只实现同一个接口、没有共同基类**，故按「同包工具类」而非「策略基类」落地
（报告建议的"提到策略基类"需要先造基类，改动面更大且引入继承关系）：
新增同包 `PricingParameterUtils.java`，4 个私有方法删除、8 个调用点改为 `PricingParameterUtils.extract(...)`。

### 2.3 `parseTime`（2 处）→ 复用 `TimeParsers`，并把它搬到中立包

`PaymentServiceImpl:306` 与 `RefundServiceImpl:193` 各有一份与 `cn.aiedge.trade.monitor.TimeParsers.parse`
逐行相同的 `parseTime`。它们在注释里写了理由：

> `// ── 查询参数宽松解析（与交易模块 TimeParsers 同口径；core-payment 不依赖 core-base 的 trade 包） ──`

**这句理由是错的**：`TimeParsers` 就在 core-base，`core-payment/pom.xml` 也依赖 core-base；
而且 `erp-mall/MallAdminServiceImpl:38` 早就在跨模块 import 它了。
真正的问题是它被放在 `cn.aiedge.trade.monitor`（API 监控页的包）里，看起来不像公共设施。

处置：
1. `TimeParsers` 从 `cn.aiedge.trade.monitor` **移到 `cn.aiedge.common.utils`**（与 ClientIpUtils 同处），
   4 个既有引用（`InventorySyncController` / `ApiMonitorController` / `ExternalOrderServiceImpl` / `MallAdminServiceImpl`）同步改 import；
2. 新增重载 `endOfRange(LocalDateTime)` —— 把 `PaymentServiceImpl`/`RefundServiceImpl` 中
   **另一份逐行相同的** `endOfRange(LocalDateTime)`（含"`to == null` 必须容忍"那条 2026-09-14 的 500 血泪注释）一并收进来；
3. 两个 Service 删除 `parseTime` / `endOfRange` / `SPACE` / `SPACE_MINUTE` 及相关 import，调用点改 `TimeParsers.parse` / `TimeParsers.endOfRange`。

> `endOfRange(String)` 与 `endOfRange(LocalDateTime)` 重载后 `endOfRange(null)` 字面量会编译不过——
> 这是**有意**的：调用方必须显式表达"是没传参还是已解析值"，两者的 null 语义本就不同
> （前者=用户没传→兜底今天，后者=不设上界→返回 null）。已写进该方法的 javadoc。

### 2.4 `sortBy`（3 处）+ `toDecimal`（3 处）→ `ReportRows.sortBy` / `NumberParsers.toDecimal`

`PreOrderAnalysisReportServiceImpl:346`、`SaleAnalysisReportServiceImpl:1391`、
`InventoryAnalysisReportServiceImpl:519` 三个报表服务的 `sortBy` 逐行相同（都依赖各自私有的 `toDecimal`）；
而三个 `toDecimal` 也逐行相同（**报告未识别这一组**，它低于 300 字符阈值）。

处置：新增 `common/utils/NumberParsers.toDecimal`（宽松转 BigDecimal，null/非数值→0）与
`common/utils/ReportRows.sortBy`（数值列按数值比、否则按字符串，null 排最后——原实现就是这口径）。
三个文件删除私有 `sortBy` + `toDecimal`（共 6 个方法、28 个调用点改引用）与随之失去用途的 `Comparator` import。

> **仍存 5 份 `toDecimal`**（`dms/RouteController:220`、`erp-finance/AnalyticsSupport:54`、
> `erp-purchase/PurchaseAnalysisReportServiceImpl:485`、`erp-sales/PromotionFunnelReportServiceImpl:144`、
> `erp-stock/ProductPriceServiceImpl:713`）——它们的签名/保留精度可能不同（需逐个核），本轮未动；
> 现在已有中立落点 `NumberParsers`，后续可逐个迁。（`AnalyticsSupport.toDecimal` 本身已是"一处被多类复用"的公共类，优先保留。）

### 2.5 `getNullPropertyNames`（2 处）→ **整类删除**

报告说"删后者，用前者"。复核发现后者 —— `erp-supplier-portal/.../common/core/utils/BeanUtils.java`
**整个类全仓零引用**（同包的 `SecurityUtils` 有用，故只删 `BeanUtils.java`）。
比"改成复用 BeanCopyUtils"更彻底：少一个同名工具类，也就少一处"以为它在用"的误导。

### 2.6 `batchPrint`（2 处）→ **判定不合并**

`PaymentController:285` 与 `ReceiptController:97` 的 `batchPrint` 逐行相同，但内容只是

```java
List<Long> ids = (List<Long>) body.getOrDefault("ids", new ArrayList<>());
String template = (String) body.getOrDefault("template", "default");
// 原样回执 success/count/template
```

即**两个端点都是桩**（`ReceiptController:86-93` 的注释自己写明：两侧都"只回执打印请求、不做模板渲染"，
真实打印需接 `components/PrintDialog`，属独立待办）。
把这段 5 行的回执抽成公共类只会多一层无含义的间接，**不解决任何问题**；
真正要做的是一次实现（接 `PrintDialog` + 复用 `sys_print_template`），届时应直接落在一个公共 Service 里。
⇒ 本轮**不动**，记录为待办（见 §4）。

---

## 批 3：前端 `useFeatureFlags` 两套实现（报告 §5.2）—— 已收口

复核结论与报告口径不同：**它们不是两份平行实现，而是一层包一层**
（`composables/useFeatureFlag.ts` 就是 import `utils/featureFlags.ts` 的 service 做的响应式封装）。
真正的重复只在"同名导出"上：

| 导出 | `utils/featureFlags.ts`（服务层） | `composables/useFeatureFlag.ts`（组件层） |
|---|---|---|
| `useFeatureFlag(key)` | `getContext()` 取**快照** + `computed(() => service.isEnabled(key, ctx))` —— computed 内**没有任何响应式依赖**，首次求值后**永不更新** | `ensureContext()` 用 `ref` + `watch(userStore)` 同步，**真响应式**；并叠加 URL 覆盖 |
| `useFeatureFlags()` | 同上，且用 `computed({get,set})` 造了个可写假象 | 同上，返回 `Record<string, ComputedRef<boolean>>` |
| `useFeatureFlagService` | `getFeatureFlagService` 的别名 | — |

处置：**删除服务层那 3 个同名导出**（它们全仓零消费方，且实现是坏的——快照 + 无响应式依赖），
`utils/featureFlags.ts` 退回纯服务层（不再 import `vue`），并在文件头写明"组件层唯一入口是 `@/composables/useFeatureFlag`"。
`composables/index.ts` 的导出与 `main.ts` 的 `initFeatureFlags/getFeatureFlagService` 均不受影响。

> **顺带发现（本批最重要的结论，报告未涵盖）**：`useFeatureFlag` 虽然挂在
> `composables/index.ts` 上导出，但**全站没有任何页面/组件调用**（`grep 'useFeatureFlag(' src` 只命中它自己的定义与文档示例），
> `FeatureFlagService` 的 `getContext/getAllFlags/overrides/getAllEnabled/updateFlags` 也都没有消费方。
> 即**整套 Feature Flag 能力属"已实现但未接线"**（6 个默认 flag 全是开关摆件）。
> 按本仓既定口径（「已实现但没接线」≠ 死代码，需一次裁决），本轮**不下线**，只记录为待裁决项（见 §4）。

---

## 批 4：`biz_party` 三条删除路径（报告 §6 表尾 / §8.4）—— 评估完成，收敛待裁决

核清后的实际状态（比报告的描述更具体）：

| 路径 | 端点 | 权限码 | 落到哪个 Service | 语义 | 前端消费方 |
|---|---|---|---|---|---|
| **A** | `DELETE /api/erp/party/{id}`（`PartyController:145`，类级前缀 `/api/erp/party`） | `party:delete` | `partyService.removeById(id)` | 直接软删**整个主体** | **无**（前端只用该前缀的 `search/page/{id}/post/put/adjust-points`，`/erp/party/${id}` 只有 GET/PUT） |
| **B** | `DELETE /api/erp/md/customer/{id}`（`MdCustomerController:459`） | `md:customer:delete` | `partyService.removeById(id)` —— **与 A 是同一行代码、同一个 Bean** | 同 A | 2 处：`api/erp/md-customer.ts:82`、`api/erp/partner.ts:428` |
| **C** | `DELETE /api/supplier/{id}`（`SupplierController:97`） | `supplier:delete` | `supplierService.deleteSupplier(id)` | **按身份摘除**：先校验是供应商；只从 `roles` 去掉 `SUPPLIER`，**单一身份才软删主体**；并连带软删 `biz_party_supplier_ext`；失败返回文案而非抛异常 | 1 处：`api/supplier.ts:81` |

**级联差异（这才是风险点）**：

- A/B 是"删主体"，**不摘身份、不清任何子表** ⇒ 客户/物流的扩展（`biz_party_supplier_ext`、
  等级关系、联系人、附件）会**悬空**；且对"一个主体多身份"的情况，
  从客户页删一次会把**同一主体的供应商/物流身份一起删掉**。
- C 是"摘身份"，语义安全，但只对 `SUPPLIER` 生效。

**收敛方案（两步，第 1 步与第 2 步风险不同）**：

1. **低风险：消除 A**。A 与 B 完全同义（同一 Service 同一方法），且 A **零前端消费方**。
   做法二选一：① 删掉 `PartyController.delete`；② 让 A 转发到 B 的 Service 方法。推荐 ①（少一个可被误用的入口）。
   ⚠️ **本轮未执行**，两个前置没做：① 需确认无**非前端**调用方（移动端/运维脚本/外部集成）——
   本仓未发现，但 C 侧 `supplier` 的删除就有外部集成可能，不能只查 pc-admin；
   ② 删端点会改动鉴权覆盖率棘轮门禁的计数基线（`authz-coverage-gate`），需同步跑门禁确认不误伤。
2. **需产品裁决：统一"按身份删"语义**。把 B 改为 `deletePartyWithRole(partyId, CUSTOMER)`、
   C 改为同族方法，副作用（摘身份 + 清该身份的扩展行）一致。
   这是**行为变更**（从"删主体"变成"摘身份"），会影响"客户页删客户后供应商页还看不看得见"这类业务预期 ⇒ 必须用户拍板后再动。

---

## 批 2~4 的验证

- 后端全量编译：`cd backend && mvn -B -q compile -DskipTests`
  - 第 1 轮（改动前半段）→ **EXIT=0**
  - 第 2 轮（覆盖全部改动）→ **EXIT=1，但 359 条错误全部落在 `erp-marketing` 一个模块**，
    且清一色是 `程序包 cn.aiedge.base.vo / cn.aiedge.base.config / cn.aiedge.common.lock 不存在`
    —— 这个模块**本轮一行未动**，报错的包在 `core-base/target/classes` 里也**确实存在**
    （已 `ls` 核实 `cn/aiedge/base/vo/Result.class` 在）；同目录还出现了别人刚打出的
    `core-base-0.3.39.jar`。⇒ 判定为**并行会话构建干扰**（本仓已知坑：并发 clean/package
    会产出"像真错的假编译失败"，判据是"错误集合每次都在变 + 存在并行构建"）。
  - 第 3 轮（复现验证，源码与第 2 轮完全相同、无任何改动）→ **EXIT=0** ✅
    ⇒ 确认第 2 轮是**并行构建造成的假失败**，与本次改动无关。
- 未跑单测：本仓既有单测集中在支付回调/验签、打印引擎、供应商门户，**没有**覆盖被改的
  查询参数解析与报表排序；跑它们对本轮改动没有判别力，故以"编译 + 逻辑逐行等价 + 审计复跑"为准。
  （被改的方法都是**逐行搬移**：`parseTime`/`endOfRange`/`sortBy`/`toDecimal`/`extractParameter`/
  `getClientIp` 与原实现逐字符相同，仅 `getClientIp` 的头链取并集，差异已在 §2.1 逐条列出。）
- 重复代码审计复跑（只读，`tools/out/recheck-dupcode-after-20260930.log`）：
  **java 重复组 19 → 12**（消掉 `getClientIp`×3 组、`extractParameter`、`parse`/`parseTime`、`sortBy`、
  `getNullPropertyNames`），**前端同名导出 2 组 → 0**；目标方法名已全部无残留。
- 前端：`vue-tsc` 在 pc-admin 上会 OOM（见记忆 `erp-vue-tsc-oom`），故未跑类型检查；本次只删导出、
  未改类型，被删的 3 个导出已确认零消费方（`grep` 全 `src` 范围）。

---

## 待裁决 / 待办（本轮明确**没做**的，别当成已做）

> **2026-10-01 更新**：第 1、2、3、4 项**均已按「根因处理」落地**（§批 6），下表保留原始登记以便追溯。
> 原表里"等产品确认 / 先观察一个发布周期"的处置已作废 —— 用户裁定开发阶段直接做根因修复。

| # | 事项 | 原始处置 | 最终处置 |
|---|---|---|---|
| 1 | Feature Flag 整套未接线 | 加注释待确认 | ✅ **整块删除**（两文件 + 再导出 + `main.ts` 初始化与全局注入），全仓零残留 |
| 2 | `biz_party` 三条删除路径 | 需产品拍板 | ✅ **收敛为 `PartyService.removeParty(id, role)`**（含批量路径）；三条语义：有引用则拒绝 / 多身份只摘身份 / 级联按归属 |
| 3 | 删掉 `DELETE /api/erp/party/{id}` | 下一批可做 | ✅ 不需要删入口了 —— 它已与客户/供应商入口**共用同一个实现**，"三份权威"的问题从根上消失 |
| 4 | 打印 v1 整链退役 | 分两步、先观察 | ✅ **直接整链退役**（36 文件 + 迁移 `V11.580.0` DROP 5 张表）；观察期不必要 |
| 5 | **`batchPrint` 两个桩端点真实化**（接 `PrintDialog` + `sys_print_template`） | 是功能实现，不是去重；应一次性落在一个公共 Service | 下一批 |
| 6 | **剩余 5 份 `toDecimal`** 收口到 `NumberParsers` | 各份签名/精度可能不同，需逐个核；`AnalyticsSupport.toDecimal` 已是复用点，优先保留 | 下一批可做 |
| 7 | **`X-Forwarded-For` 可伪造**（限流/审计都用它） | 全局既有前提，收紧需反代配置 + 可信代理链校验，独立立项 | 用户 |
| 8 | 报告 §8.2：其余模块的 deadcode 脚本未全跑（`audit-{dms,md,storage,trade}-deadcode.py`） | 只修了 §8.1 的崩溃；全跑属独立盘点 | 下一批可做 |

---

## 未动清单（本批复核后新增，勿再误判）

| 对象 | 原因 |
|---|---|
| `biz_customer_grade_price` | 是有意保留未接线的 AI 能力（`cn.aiedge.agent`）的存储，实体被编译期引用 |
| `expense_approval` / `expense_item` | 旧费用模块 41 端点仍可达，且活跃菜单 80401-80403 的审批动作仍走旧端点 |
| `erp_print_template` / `erp_print_task` | v1 打印链控制器已装配、端点可达；退役需整链处理，单独立项 |
| `sys_print_task` | v2 活链路（`PrintDialog` + MQ 消费者） |
| `wms_event_outbox` | WMS 事件页 + 2 个可达端点 |
| `biz_party_grade_relation` / `biz_party_supplier_grade` / `biz_party_logistics_grade` | 均已被控制器/SQL/Python 引用；后两张是 `V11.542.0` 新建的已接线表 |
| `PrintConfigController` / `SetPrintConfig`（表 `set_print_config`） | **不是 v1 的一部分**，虽然同在 `controller/` 下。表有 2 行数据，被 v2 的 `DocumentPrintServiceImpl` 与 `support/PrintBehaviorApplier` 使用 ⇒ 退役 v1 时**必须保留**（决策书 §3.2 的反例） |

---

# 批 5：三项拍板事项的复核与落地（2026-10-01）

承接同事的决策建议书 `docs/decisions-20260930/DECISIONS-三项拍板建议.md`（178 行）。
我对其中**要被执行的结论**逐条做了独立核实，先把三处订正记下来，再记已落地的两步。

## 5.1 对决策书的三处订正（都是实测硬事实）

### ① §0 与 §3.2 的清单数字自相矛盾 —— **§3.2 对，§0 错**

§0 摘要写「5 Controller + 6 实体 + 6 Mapper + v1 Service + **2 张** 0 行表」，
§3.2 写「4 Controller + 5 实体 + 5 Mapper + 8 Service/Impl + **5 张**表」。按目录逐项核（`erp-printing` 主源码）：

| 类别 | 实际 v1 清单 | 数量 |
|---|---|---|
| Controller | `PrintTemplateController` / `PrintTaskController` / `PrintLogController` / `PrinterController` | **4** |
| 实体 | `PrintTemplate` / `PrintTask` / `PrintLog` / `Printer` / `PrinterGroup` | **5** |
| Mapper | `PrintTemplateMapper` / `PrintTaskMapper` / `PrintLogMapper` / `PrinterMapper` / `PrinterGroupMapper` | **5** |
| Service/Impl | `PrintTemplateService(Impl)` / `PrintTaskService(Impl)` / `PrintLogService(Impl)` / `PrinterService(Impl)` | **8 文件** |
| 表（逐张 `count(*)` 实测） | `erp_print_template`(0) / `erp_print_task`(0) / `erp_print_log`(0) / `erp_printer`(0) / `erp_printer_group`(0) | **5 张全 0 行** |

§0 的偏差是把**共用件** `PrintConfigController`/`SetPrintConfig`/`SetPrintConfigMapper` 算进了 v1。
`set_print_config` 实测 **2 行**、被 v2 的 `DocumentPrintServiceImpl` 使用 ⇒ 保留（已加进下方「未动清单」）。

### ② `hasTransactions` 是**死检查**，照抄等于没有保护

决策书 §2.2 的第 1 步是「校验引用：有未结单据/交易记录 → 拒绝（**复用 hasTransactions**）」。
但 `PartyMapper.java:15` 的实现是：

```sql
SELECT COUNT(*) FROM biz_party_transaction WHERE party_id = #{partyId} AND deleted = 0
```

**`biz_party_transaction` 实测 0 行** ⇒ 该方法**恒返回 false**。直接复用 = 一条引用也拦不住。

### ③ 「多角色只摘角色」这条分支**当前零数据会走到**

`SELECT count(*) FROM biz_party WHERE deleted=0 AND roles LIKE '%,%'` = **0**。roles 分布实测：

| roles | 行数 |
|---|---|
| `CUSTOMER` | 3392 |
| `SUPPLIER` | 234 |
| `LOGISTICS` | 68 |
| `null` | 2 |

⇒ 决策书 §2.2 的对称逻辑（照抄 `/api/supplier` 的 `detachSupplierRole`）**方向正确、但当下不产生任何效果**；
它解决的是"将来出现多身份主体"的问题，不是当前"两条入口裸删"的问题。要修当前问题，只能靠"级联 + 引用校验"。

> 附带一条：决策书把 `/api/supplier` 列为"✅ 已写对"的模板，但它**本身也没有引用校验**（只有"是不是供应商"的校验）。
> 所以"以供应商路径为模板"能拿到的只有「角色对称」与「级联扩展行」两条，第 1 条「有引用则拒绝」**拿不到**，得另做。

## 5.2 回答决策书 §2.3 悬着的那一点：「有引用就拒绝」会让多少主体删不掉

决策书说「有单据引用的占比未知」，我把它实测了。把"引用"定义为 29 张**真实业务单据**表
的 `customer_id` / `supplier_id` / `partner_id` 并集（销售/采购/收付款/出入库/应收应付/合同/调价/配送任务等）：

| 指标 | 实测 |
|---|---|
| `biz_party` 存活（`deleted=0`） | **3696** |
| 被真实单据引用过的主体 | **2521（68%）** |
| ├ 其中客户 | 2309 |
| └ 其中供应商 | 212 |
| `biz_party_transaction` | **0 行**（⇒ `hasTransactions` 恒 false） |
| 多角色主体 | **0** |

**⇒ 是的：按"有引用就拒绝"实现，会砍掉约 68% 主体的删除能力。**

### 但这条建议的前提在本仓不成立，三条反证

1. **本仓的"删除"是软删**（`@TableLogic`：`deleted=1`），不是物删；
2. **单据都存主体名快照**：`erp_receipt.customer_name` **42732/42732 全填**、
   `erp_sale_order.customer_name` 66/88、`erp_payment.supplier_name`、`erp_purchase_order.supplier_name`
   ⇒ **软删主体不会让历史单据变空白**，而这正是"有引用就拒绝"要防的最坏后果；
3. **零悬空**：`erp_receipt` 里 42732 条 `customer_id` 全部能在 `biz_party` 找到（实测 0 条悬空）
   ⇒ 历史上（含前几轮删表）没发生过"把被引用的主体删掉"。

### 我的建议（给这个决策点）

把原则①从「**有引用就拒绝**」改成「**有引用 → 拒绝物删，但允许软删（停用）**」：

- 真正的风险不是"删了"，而是**删完之后档案页/下拉/等级页找不到它**——那是**可用性**问题，
  用「删除文案改成『停用』+ 有引用时给 tooltip 引导」解决，不该一刀切拒绝 68%；
- 若确实要硬拒绝，必须**先定义并实现引用面**（上面那 29 张表），这是**中等工程**，
  且**不能复用 `hasTransactions`**（死检查）——决策书 §2.2 第 1 步需要重写；
- 而且要先回答"拒绝之后用户怎么办"：本仓没有"停用"入口（`status` 字段有，但没有单独的停用动作/文案），
  只堵不疏会把用户卡死。

> 这一条最终仍需产品拍板（可能随正在跑的业界调研调整），我没有据此改任何代码。

## 5.3 已落地：决策书落地清单的第 1 项与第 3 项

（这两项被标注为"无依赖、风险极低、可回退"）

### ① 打印 v1 打标记 —— 已完成

| 动作 | 位置 |
|---|---|
| 类级 `@Deprecated` + 类 javadoc 说明（含退役理由、观察期机制、decision 文档链接） | 4 个 v1 控制器 |
| `@Operation(deprecated = true, ...)` | 4 个控制器的 **33** 个端点（8+9+3+13） |
| `@Tag(description=...)` 补「（v1 已弃用，请用 /api/v2/print/*）」 | 同上 4 处 |
| 新增弃用观察器 `V1PrintDeprecationFilter` | `erp-printing/config/`（1 个新文件） |

**偏离说明（关于"在每个入口打 log.warn"）**：33 个端点逐方法写日志既**漏得掉**（将来新加的方法会忘）、
又要改 4 个文件 33 处；改为**一个 `OncePerRequestFilter` 覆盖 `/api/v1/print/` 全部端点**：
统一打 `WARN [DEPRECATED] v1 打印端点被调用: {method} {uri}` + 回标准 `Deprecation: true` 响应头
（调用方/自建打印客户端可据此自行发现）。**观察期的信号完全等价，且对将来的新方法自动生效。**

### ② Feature Flag 加「勿新增消费方」注释 —— 已完成

`utils/featureFlags.ts` 与 `composables/useFeatureFlag.ts` 两个文件头都写明了：
零业务消费方、6 个预置 flag 对应的功能大多不存在（脚手架残留）、纯前端 flag 是假开关、
替代方案（模块授权/权限码；紧急关停走 `sys_config`）、**勿新增消费方**。附决策文档路径。

### ③ 未执行（按决策书的依赖关系）

- 第 2 项「`biz_party` 收敛」→ 卡在 §5.2 那个业务确认；
- 第 4 项「v1 整链删 + DROP 5 张表」→ 需观察一个发布周期、`V1PrintDeprecationFilter` 的 WARN 零命中；
- 第 5 项「Feature Flag 两文件删除」→ 需产品确认无灰度需求。

**验证**：后端全量 `mvn -B -q compile -DskipTests` → **EXIT=0**（4 个控制器的
`@Deprecated` / 33 处 `@Operation(deprecated = true,` / 新增过滤器均编译通过；
`grep -c` 复核 33 处标记无遗漏、无畸形写法）。前端改动是纯注释，无类型影响。

## 5.4 执行第 2 步（v1 整链删）时**必须一并处理**的连带项（决策书标了"待查"，已查清）

| 连带项 | 位置 | 不处理的后果 |
|---|---|---|
| 权限码种子里把 **v1 路径写成 `api_path`** | `tools/gen-module-permission-seed.py:994+`（`/api/v1/print/logs` 等） | 权限码指向不存在的端点；重跑种子会与库里现有 `sys_permission.api_path` 不一致 |
| 鉴权校验脚本断言 **7 个 v1 端点** | `tools/verify-module-authz.cjs:230-236` | 删 v1 后该脚本必失败 |
| 孤儿前端组件引用 v1 | `frontend/packages/components/src/business/print-button/PrintPreview.vue:76`（`/api/v1/print/templates/preview`，全仓无 import） | 删 v1 后组件 404（组件本身也该删） |
| v1 单测 | `backend/erp/erp-printing/src/test/.../PrintTaskServiceImplTest.java` | 编译失败 |
| 权限码本体 | `print:template:*` / `print:task:*` / `print:log:*` / `print:printer:*`（由上面那个生成器产出） | 需确认 v2 是否复用同名码，再决定是否回收 |

---

# 批 6：按「根因处理」重做（2026-10-01）

用户裁定：**开发阶段，有问题就根因处理** —— 不要"加注释等确认""先观察一个发布周期"这类半措施。

## 6.0 先把共同根因说清楚

把四个议题放在一起看，它们是**同一个根因**：

> **同一个能力在本仓被重复实现或留下多份，却没有"唯一实现 + 防复发"的约束。**
>
> | 议题 | 表现形态 |
> |---|---|
> | `hasTransactions` | 能力建好了**没接线**（查的表没人写 ⇒ 恒 false） |
> | 三条删除路径 | 同一实体**三份权威实现**，语义还互不相同 |
> | Feature Flag | 整套框架**没接线**（零消费方） |
> | 打印 v1 | 旧实现**没退役**，与 v2 并存 |

⇒ 统一姿势：**收敛到唯一实现 → 删掉其余 → （必要时）加门禁防复发**。
本批即按此执行，并**撤回**我在 §5.2 里"软删即可 + 文案引导"的建议（那是权宜，不是根因）。

## 6.1 根因① Feature Flag —— 整块删除

**根因**：脚手架残留 + 纯前端假开关 + 与既有授权体系（模块授权 / 权限码）职责重叠。

处置（不是"加注释等产品确认"）：

| 动作 | 位置 |
|---|---|
| 删两个文件 | `utils/featureFlags.ts`、`composables/useFeatureFlag.ts` |
| 删再导出 | `composables/index.ts` 的 Feature Flag 段 |
| 删初始化与全局注入 | `main.ts`：`initFeatureFlags()`、`app.provide('featureFlagService', ...)`、对应 import |
| 复核 | `grep -rn "featureFlag\|FeatureFlag" src` → **空**（全仓零残留） |

> 先前批 3 只删了"服务层那份坏的同名导出"，那仍是半措施 —— 完整框架零消费方就该整块走。

## 6.2 根因② `hasTransactions` —— 修成一个真的检查

**根因**：`PartyMapper.hasTransactions` 查的是 `biz_party_transaction`，而该表**全仓无写入方、实测 0 行**
⇒ 恒返回 false，"检查往来单位是否有交易记录"是死能力。

处置：
1. `PartyMapper.hasTransactions` 改为 `SELECT EXISTS(...)`，直接查 **29 张真实业务单据表**
   的 `customer_id` / `supplier_id` / `partner_id` 并集（SQL 用文本块、逐域分组注释）；
2. 返回类型 `Long` → `boolean`，`PartyServiceImpl` 去掉无意义的 null 判空；
3. **实测验证**（不是推断）：正例 `party=2104502705480265728 → true`（88ms，含连接预热）、
   反例 `2079723652222652418 → false`（8ms）；
4. `finance_payable.supplier_id` / `finance_receivable.customer_id` 是 varchar，只对这两处 `::text`，
   其余 27 列保持 bigint 比较以免全表隐式转换丢索引；
5. **口径写明在方法 javadoc**：不按租户过滤（ID 是雪花全局唯一）、**不过滤 `deleted`**
   （软删单据仍引用该 id，删主体会让它的详情页失去档案）。

## 6.3 根因③ 三条删除入口 → `PartyService.removeParty(id, role)`

**根因**：同一实体三份权威实现 —— `/api/erp/md/customer` 与 `/api/erp/party` 是**同一行代码**
（裸 `removeById`：无引用校验、无级联、不分身份），`/api/supplier` 有身份语义；且批量删除走
`removeByIds` **完全绕过**校验。

处置：

| 动作 | 位置 |
|---|---|
| 新增接口方法 + 身份常量 | `PartyService.removeParty(Long, String)` + `ROLE_CUSTOMER/SUPPLIER/LOGISTICS` |
| 实现（三条语义） | `PartyServiceImpl.removeParty` |
| 单删改走统一入口 | `PartyController.delete(id, null)`、`MdCustomerController.delete(id, CUSTOMER)` |
| **批删也改走统一入口** | `MdCustomerController.batchDelete` 由 `removeByIds` 改为逐个 `removeParty`（否则校验被绕过） |
| 供应商侧收敛 | `SupplierServiceImpl.deleteSupplier` 改为 `partyService.removeParty(id, SUPPLIER)`，**删掉重复的 `detachSupplierRole`**；扩展行 `biz_party_supplier_ext` 仍由本模块软删（erp-partner 不依赖 supplier-portal，模块各管自己的扩展表） |
| 异常 → 可读文案 | 改用 `BusinessException.badRequest/notFound`（不是默认 500 的 `new BusinessException(msg)`），文案带编码+名称便于批量删除定位 |

三条语义：
1. **有引用则拒绝**（用修好的真实引用检查）→ 引导改用「停用」；
2. **多身份只摘身份、单身份才软删主体**（避免"从客户页删一次，供应商/物流身份一起消失"）；
3. **级联按归属**：单位级附属（`biz_party_contact` 关联、`erp_partner_attachment`）只在整体软删时级联；
   身份级附属（`biz_party_customer_grade` / `_supplier_grade` / `_logistics_grade`）在摘该身份时级联。
   ⚠️ 联系人是**独立实体**（可挂多个单位）⇒ 只软删**关联行**，不删联系人本体。

顺带修掉一个**前端的连带缺陷**：后端业务拒绝会按码映射成 HTTP 4xx，而前端错误拦截器
只按状态码弹通用文案（`请求错误 (400)`），把**可读原因整段丢掉** ⇒ 新拒绝路径对用户不可见。
已在 `utils/request.ts` 的 4xx/5xx 分支优先取响应体 `message`，无则回落原有文案。

## 6.4 根因④ 打印 v1 整链退役（不再是"打标记 + 观察"）

**根因**：v1 与 v2 两套实现并存，v1 零调用方。

**为什么可以直接退**：开发阶段没有"生产外部集成"需要观察；且独立复核确认 v1 是完全隔离的孤岛 ——
v2 只用 `SysPrintXxx`（实体/Mapper/MQ/调度器全属 v2）、全仓无跨模块引用、5 张表实测 0 行。

删除清单（**36 个文件**）：

| 类别 | 数量 | 备注 |
|---|---|---|
| v1 控制器 | 4 | `PrintTemplateController` / `PrintTaskController` / `PrintLogController` / `PrinterController` |
| v1 实体 | 5 | `PrintTemplate` / `PrintTask` / `PrintLog` / `Printer` / `PrinterGroup` |
| v1 Mapper | 5 | 同名 5 个 |
| v1 Service/Impl | 8 | 4 对 |
| 失去引用的 DTO/枚举 | 8 | `BatchPrintRequest`/`BatchPrintResult`/`PrinterStatusDTO`/`PrintLogDTO`/`PrintLogQueryRequest`/`PrintStatisticsDTO`/`PrintTaskCreateRequest`/`TaskStatus`（逐个人工核过引用数=0） |
| 单测 | 2 | `PrintTaskServiceImplTest` / `PrinterServiceImplTest` |
| 弃用观察器 | 1 | `V1PrintDeprecationFilter`（我在批 5 加的；既然直接退役，观察期不存在了，随链删除） |
| 前端孤儿组件 | 1 | `packages/components/.../PrintPreview.vue`（全仓无 import，引用 `/api/v1/print/templates/preview`） |
| **迁移** | 1 | `V11.580.0__Drop_Print_V1_Tables_And_Dead_Party_Transaction.sql` |

**同时清掉 `biz_party_transaction`**：根因②把它唯一的引用方改掉了 ⇒ 它成为真孤儿
（0 行 + 无实体 + 全仓零引用 + 不在 `safeCreateTable`），按既定三条前置 DROP，
并同步移除 `MyBatisPlusConfig.IGNORE_TENANT_TABLES` 里的条目（否则留下指向已删表的死条目，
这正是 `biz_party_address` 那次的教训）。

**保留（易被误圈）**：`PrintConfigController` + `SetPrintConfig` + `SetPrintConfigMapper` +
`PrintConfigService` + 表 `set_print_config`（2 行，被 v2 的 `DocumentPrintServiceImpl` 与
`PrintBehaviorApplier` 使用）。

**取号（并发环境下的特别处理）**：磁盘上 11.576/11.577 已被并行会话占用（库里才跑到 11.575），
故本文件**故意跳过 578/579** 取 **11.580.0** —— 挨着取号正是本仓撞过
`Found more than one migration with version ...`（解析阶段拒启）的原因。

**工具链连带（批 5 §5.4 列的"待查"项已全部处理）**：
- `tools/verify-module-authz.cjs`：删 7 条 `/v1/print/*` 探针（端点不存在了，探针会拿 404 而非 401/403）；
- `tools/gen-module-permission-seed.py`：删 `/api/v1/print/{logs,tasks,templates,printers}` 四段 `code_rules`；
- `PrintConfigController` 的类注释改为"v1 已退役、勿新增调用方"。

**权限码的残留（有意不清）**：`print:log:*`、`print:printer:*`、`print:printer-group:*`、
`print:task:create|print|retry|view`、`print:template:view` 现在**无人引用**，但仍留在
`sys_permission` —— 本仓门禁 `audit-permission-codes.py --check` 是「注解 → 库」单向对账，
库里有未被引用的码不算违规；回收与否建议单独立项（可能有外部集成方仍在申请这些码）。

## 6.5 验证

- 后端全量编译：根因②③ 一轮 **EXIT=0**；根因④（含 36 个文件删除 + 迁移）一轮 **EXIT=0**。
- `hasTransactions` 新 SQL **直接对着真库跑过**正/反例（见 §6.2）。
- v1 残留复核：`grep -rn "v1/print"` 在 backend/frontend/tools 下**只剩四处说明性注释**，无活引用；
  已删 Mapper 无 XML 残留（`erp-printing` 资源目录只有 v2 的 `SysPrintChainItemMapper.xml`）。
- **未跑真机启动/接口回归**（本轮只做代码与迁移，未起实例）：迁移实际 DROP 结果、
  删除接口的 400 文案在页面上的表现，需要在下次构建部署时确认。

### ⚠️ 部署前必读：现有 fat jar 仍含 v1 类

实测当前那份 `core-api-0.3.39-exec.jar`（09-30 18:38 构建）里，
`BOOT-INF/lib/erp-printing-0.3.39.jar` **仍然含 `PrintTemplateController/PrintTaskController/
PrintLogController/PrinterController` 与 `Printer/PrintTask/...` 等 v1 类** —— 这很正常（它早于本次改动），
但有两个直接后果：

1. **本次改动不会自动生效**：正在跑的实例（PID 67644，用的就是这份 jar）行为不变，v1 端点仍注册；
2. **下次构建必须带 `clean`**：本仓有"不带 clean 的 install 产出缺类 jar""旧内嵌模块 jar 被
   `-pl` 打进 fat jar"两个坑（见记忆 `build-incomplete-jar-and-zombie-lock` /
   `maven-pl-partial-build-stale-nested-jar`）—— 增量构建也可能**留下已删源文件的残类**，
   让 v1 端点复活（此时表已被迁移 DROP ⇒ 一旦被调用就 500）。
   ⇒ 用 `tools/build-backend.sh` 走全量，别用 `-pl`。
   本次 `erp-printing/target/classes` 已核实**无 v1 残类**（0 个），但那是巧合（期间有人 clean 过），
   不能依赖。

## 6.6 退役的独立验证 + 权限码残账（只核不清）

### ✅ 用仓库自带的打印接线检查验证（比 grep 强）

`python tools/check-print-wiring.py` → **全部通过**，其中两条正好覆盖本次退役的风险面：

- **② 打印模块前端权限码 → 库 `sys_permission`**：16 个码，库里缺 **0** 个；
- **③ 前端 `printingApi` 调用的路径 → 后端端点**：解析到 **34** 处调用，后端找不到 **0** 处。

⇒ "删掉 v1 会不会打断前端打印" 这个问题，由这个脚本独立答了「不会」。

### 权限码残账：21 个 v1 遗留码成了无引用（**未清，待批准**）

核账口径：`print:*` 库中 **54** 条 vs 代码注解仍引用的 **32** 条 ⇒ **21 条无引用**：

| 组 | 码 | 备注 |
|---|---|---|
| 日志 | `print:log:list` / `:view` / `:export` | 仅 v1 有 |
| 打印机 | `print:printer:{create,delete,detail,list,status,update,view}` | 仅 v1 有 |
| 打印机分组 | `print:printer-group:{assign,create,delete,detail,list,update}` | 仅 v1 有 |
| 任务 | `print:task:{create,print,retry,view}` | v1 独有（`:list/:detail/:cancel/:confirm/:execute` 被 v2 复用，保留） |
| 模板 | `print:template:view` | v1 独有（其余被 v2 复用） |

**为什么不直接清**（三条理由，缺一不可）：

1. **它属于本仓已有的「僵尸权限码批次」** —— 仓库自带 `tools/classify-zombie-permissions.py`
   专门做这件事，并明确分 A（端点存在只是没注解 → 补注解）与 B（端点不存在 → 删码）两类，
   文档写着"两种处置混着做必然出错"。本次退役**新增**了这 21 条到 B 类，应当并进那一批，
   而不是就地手删。
2. **每条都还被 3~6 个角色授予着**（`sys_role_permission`），删码要连带清授权，
   不是一条 `DELETE` 的事。
3. **`sys_permission` 是系统配置数据**，按本仓既定纪律（改系统配置数据前先出方案获批）应获批后再动。

> ⚠️ **一个反例，说明"无引用就删"不能机械执行**：`print:draft` 同样"后端零注解"，
> 看着也在可删之列（`classify-zombie-permissions.py` 的 B 类里就有它），
> 但它**前端 `views/system/role/permissionPresets.ts:113` 还在引用**（角色权限预设表）。
> 顺带一提，它其实是**改动前就存在的孤儿码** —— 迁移 `V11.465.0:55` 早就写明
> "`print:draft` 是孤儿码（无 api_path、无消费方），建议随僵尸码批次处理，本批不动"。
> ⇒ 清码时必须**同时**改 `permissionPresets.ts`，否则预设会指向不存在的码。

> ⚠️ 另外 `classify-zombie-permissions.py` 的 B 类清单是**基于改动前**的 `permission-effectivity.json`
> 生成的：v1 端点当时还在，所以这 21 条不在它的 B 类里。**重跑资产生成器后它们才会进 B 类。**

### 建议的下一步（一次做完，需你点头）

1. 重跑权限生效性资产（`tools/gen-permission-effectivity.py`）→ 重跑 `classify-zombie-permissions.py`
   确认这 21 条落到 B 类；
2. 一条迁移：把这 21 条的 `sys_permission` 行 + 其 `sys_role_permission` 授权置为软删；
   同步前端 `permissionPresets.ts` 与 `gen-module-permission-seed.py` 的对应条目；
3. 复跑 `tools/audit-permission-codes.py --check` 与 `tools/check-print-wiring.py` 应为 0 缺口。
   （`print:draft` 是否同批清，取决于第 1 步重跑后它的归类与 `permissionPresets.ts` 的处置。）

---

## 批 6 的整体验证汇总

| 项 | 结果 |
|---|---|
| 后端全量编译（根因②③） | **EXIT=0** |
| 后端全量编译（根因④：36 文件删除 + 迁移） | **EXIT=0** |
| `hasTransactions` 新 SQL | 真库直连跑过正/反例（true 88ms / false 8ms） |
| v1 引用残留 | `grep "v1/print"` 仅剩 4 处说明性注释，无活引用 |
| 已删 Mapper 的 XML 残留 | 无（`erp-printing` 资源目录仅 v2 的 `SysPrintChainItemMapper.xml`） |
| 前端打印接线（仓库自带脚本） | `check-print-wiring.py` **全部通过**（16 码齐全 / 34 路径全在） |
| 待办 | 21 个僵尸权限码（需批准）；真机启动与接口回归（需部署） |


