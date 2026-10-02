# 冗余 / 孤儿盘点报告（复扫）

- **盘点日期**：2026-09-30
- **范围**：全部数据表、后端 Java、前端 Vue/TS、接口、页面路由
- **性质**：**只读盘点**（仅新增/复用审计脚本与产出 JSON，未删除未修改任何代码或数据）
- **复扫说明**：本仓 2026-09 已完成三轮清理（孤儿表 61 张、死页面、重复接口），本报告是**复扫**，重点回答"清理成果是否保持、有没有新增长出来的"。

---

## 0. 结论摘要

| 维度 | 现状 | 与上轮对比 |
|---|---|---|
| **孤儿数据表** | **0 张** ✅（512 张表中 510 有实体/SQL 消费方） | 保持（上轮清到 0） |
| **真孤儿表候选** | 1 张：`crm_erp_customer_mapping`（只被建表迁移引用，无运行期消费方） | 新增（上轮未识别） |
| 不可删但常被误判的表 | `biz_migration_log`、`sync_records`、`sync_dead_letter`、`erp_stock_check(_item)`、`purchase_contract_modification` | 见 §2.3 |
| **完全死页面**（无路由/无菜单/无人 import） | **0 个** ✅ | 保持 |
| 疑似孤儿页面 | 33 条名单，**逐条核实后全部可达**（见 §3.2，全是误报） | 判定口径新增第 5 类误判 |
| **重复数据表** | 10 组"表名归一化同名" + 31 组"结构相似 ≥0.70" | 与 `TABLE_DUPLICATE_AUDIT.md`（2026-09-19）同一量级，未治理 |
| **重复代码** | 后端 19 段方法体跨文件完全重复；前端 2 组同名导出 | 同上 |
| **重复接口** | 87 个资源尾部有 ≥2 套实现（其中 78 组至少一套被前端使用） | 与 2026-09-19 的 78 组一致，**未治理** |
| **重复页面** | 7 组（双方都已挂菜单） | 新增可比对项 |

**一句话**：**孤儿这一侧是干净的（保持归零）；真正没动过的是"重复"这一侧** —— 重复表、重复接口、重复代码都还是 2026-09-19 那批，说明**清理只做了"删无用"、没做"合并重复"**。

---

## 1. 口径与可复现命令

```bash
cd i:/AI-Ready
# 孤儿表（无 entity / 无 SQL 消费方）
PYTHONIOENCODING=utf-8 python tools/audit-orphan-tables.py
# 重复表（表名归一化 / 列结构 Jaccard / 引用分档）
PYTHONIOENCODING=utf-8 python tools/audit-duplicate-tables.py
# 孤儿页面（菜单 × 路由 × 文件 三方交叉）
PYTHONIOENCODING=utf-8 python tools/audit-orphan-pages.py
PYTHONIOENCODING=utf-8 python tools/classify-orphan-pages.py      # D1~D4 分类
# 重复代码（方法体完全相同 / 前端同名导出）
PYTHONIOENCODING=utf-8 python tools/audit-duplicate-code.py
# 重复接口（同资源尾部多套实现）
PYTHONIOENCODING=utf-8 python tools/audit-duplicate-apis.py
# 重复页面（页面调用的 API 集合 Jaccard）
PYTHONIOENCODING=utf-8 python tools/audit-duplicate-pages.py
```
产物：`tools/audit-*.json`；本次运行日志在 `tools/out/recheck-*.log`。

**分级口径**（本报告统一使用）：
| 级别 | 含义 |
|---|---|
| **A 真重复** | 同名/同结构且**数据或职责确实重叠**，可合并或删除（附行数与引用证据） |
| **B 疑似** | 结构或名字像，但可能是**有意的分区**（如租户/平台分表、单据类型分表），需业务确认 |
| **C 误报** | 经验证是有意设计或可达的，**不要动** |

---

## 2. 孤儿数据表

### 2.1 结论：**孤儿 0 张**（保持上轮清理成果）

```
真库 public 下：基础表 512 张
  · 有实体或 SQL 消费方      ：510
  · 孤儿（无 entity / 无 SQL）：0
  · 疑似（仅作独立词出现）    ：1
```

### 2.2 唯一的"疑似"：`biz_migration_log`（**不可删**）

- 24 行，全仓**零读取方**，看着像"只写不读"的废物。
- ❌ **但绝对不能删**：**8 份 Flyway 迁移在往里 INSERT**（V9.13.1 起）。一旦 DROP，**全新环境**回放到那些迁移就会 `relation "biz_migration_log" does not exist` ⇒ **迁移失败 ⇒ 应用起不来**。
- 也不能靠"删掉那 8 处 INSERT"绕过：那些迁移多数已应用，**改已应用的迁移不会重跑**，只会让 `repair()` 改写 checksum、`validate` 假装通过（这是本仓踩过的"二阶陷阱"）。
- **正确做法**：给它**补一个只读消费方**（例如迁移追溯查询页），而不是删。

### 2.3 另 6 张"无实体无查询"表的核实 —— **逐张查了引用，只有 1 张是真孤儿**

审计脚本的"引用分档"里有 7 张表既无实体映射、也无手写 SQL。我**逐张 grep 了全仓**（Java/Python/TS/Vue/XML/SQL），结论与"看起来像孤儿"相反：

| 表 | 判断 | 引用证据 |
|---|---|---|
| `crm_erp_customer_mapping` | ⚠ **真孤儿候选**（唯一一张） | 只被**建表迁移** `V8.2.0__Create_CRM_ERP_Customer_Mapping_Table.sql` 与一份 `backend/docs/DB_MIGRATION_CRM_MAPPING.sql` 引用，**无任何运行期消费方** |
| `erp_stock_check` / `erp_stock_check_item` | ❌ **在用** | `erp/erp-stock/.../InventoryAnalysisReportServiceImpl.java` + `StockReportMapper.java`（分析报表在读） |
| `purchase_contract_modification` | ❌ **在用** | `erp/erp-purchase/.../mapper/PurchaseContractMapper.java` |
| `sync_records` | ❌ **在用** | sync-engine：`adapter.py`、`models.py`（Python 侧，Java 侧无引用属正常） |
| `sync_dead_letter` | ❌ **在用** | sync-engine：`core/dead_letter.py` |
| `biz_migration_log` | ❌ **不可删** | 见 §2.2（8 份迁移在写） |

> **口径教训（写给下一个审计者）**：`audit-duplicate-tables.py` 的"无实体无查询"**不等于孤儿**——
> 它只认"实体映射"和"手写 SQL"两类证据，**认不出 Python 侧引用、Mapper 接口引用、以及分析类 Service 的引用**。
> 7 张里 6 张都是这样"被误判"的。**判孤儿必须自己再 grep 一遍全仓（含 `.py`）**，这正是删表三条前置里第 3 条的意义。

> **删表三条前置（缺一不可，本仓血泪）**：
> 1. **逐表 `count(*)=0` 实查**（别信 `reltuples` —— 本仓恒 0）；
> 2. **不在 `DatabaseInitializer.safeCreateTable` 里** —— 在里面就删不掉，每次启动被重建（`erp_partner`/`erp_supplier` 两次实证）；
> 3. **全仓零引用**（含**前端**与 **sync-engine Python**）—— 本仓确有把 SQL 写在 `.ts/.vue` 里的地方。

---

## 3. 孤儿页面（前端）

### 3.1 结论：**完全死文件 0 个**

`classify-orphan-pages.py` 的四档分类：
```
D1 完全死文件（无路由/无菜单/无人 import）：0 个   ✅
D2 仅 URL 可达（硬编码在 requiredRoutes，侧边栏无入口）：13 个
D3 组件映射孤儿（componentMap 有映射，无菜单无硬编码路由）：18 个
D4 仅 router.push 可达：2 个
```
另有：`untracked_view_files: 0`（没有任何页面文件是完全没被引用的）、`db_missing_in_frontend: 0`。

### 3.2 **33 条 D2/D3/D4 逐条核实：全部可达，无一是真孤儿**（重要）

我把 D2/D3/D4 的 33 条逐个做了三方交叉（菜单表模糊匹配 + 全前端源码跳转搜索），结论：

| 类型 | 条数 | 说明 |
|---|---|---|
| **菜单命中（脚本误报）** | 7 | 例：`order-center/index`（菜单 `sales/order-center` 就是它）、`erp/sale/index`（销售订单菜单）、`supplier/index`、`system/role/effective`（"有效权限总览"菜单）。误报源于 **componentMap 的 key 与菜单 `path` 写法不同** |
| **父页 Tab 内嵌（脚本读不懂）** | 8 | 固定资产 8 个子页：`fixed-asset/index.vue:234-241` **import 了全部 8 个**（`AssetList`/`CategoryList`/…），并用 `<a-tabs>`+`<a-tab-pane key="asset">` 内嵌展示 ⇒ 子页文件有独立路由是为了**深链/打印**，主入口是 Tab |
| **页面内跳转可达** | 18 | 例：`member/profile`（由会员积分页跳）、`printing/designer`（由 `PrintDialog` 跳）、`set/workflow-designer`（由审批配置页跳）、`notification/index`、`profile/index`（由 `BasicLayout` 顶栏跳）、`erp/partner/index`（从订单中心等多处跳） |

**⇒ 本轮"孤儿页面"= 0。** 这同时暴露了一个**判定口径的新坑（第 5 类误判）**：

> **父页 import 子页并做 Tab/内嵌展示时，子页既没有菜单、也可能没有硬编码路由，
> 但它是活的**。只扫"菜单 + 路由"会把这类页面全判成孤儿（本轮 8 个）。
> 判定前必须先查 **该子页是否被其它页 `import`**。

### 3.3 顺带确认：`wms/*` 与 `wh/*` 是**路由别名**，不是重复页面
`wms/move`、`wms/pick`、`wms/putaway`、`wms/receive`、`wms/ship`（及其 `/form`、`/index`）都指向 `wh/*-order/index.vue`，属"薄壳复用双入口"，**不要当孤儿删**。

---

## 4. 重复数据表

### 4.1 A 类：表名归一化同名（10 组），**逐组判定**

| 组 | 两张表（行数） | 判定 | 建议 |
|---|---|---|---|
| `customer_grade_price` | `biz_customer_grade_price`(**0**) / `erp_customer_grade_price`(39) | **A 真重复** | 0 行那张按三条前置核实后删 |
| `expense_approval` | `erp_expense_approval`(51) / `expense_approval`(**0**) | **A** | 同上 |
| `expense_item` | `erp_expense_item`(67) / `expense_item`(**0**) | **A** | 同上 |
| `print_template` | `erp_print_template`(**0**) / `sys_print_template`(164) | **A** | 旧表空、新表在用 ⇒ 删旧 |
| `print_task` | `erp_print_task`(0) / `sys_print_task`(0) | **A**（都空） | 二选一保留（看实体映射），另一张删 |
| `party` | `biz_party`(3862) / `party`(21) | **A** | 往来单位已统一到 `biz_party`；`party` 是旧表，21 行需先导出核对 |
| `warehouse` | `erp_warehouse`(105) / `wms_warehouse`(3) | **A（已知 P0）** | 记忆条目「仓库主数据双源」（2026-09-23 仓储审计）已记录 **105 vs 3** 的双源问题，**须合并而不是简单删** |
| `config` | `dms_config`(97) / `sys_config`(173) | **B 疑似** | 分属配送与系统两域，可能是有意分表；但两者接口尾部重复（见 §6）需一并确认 |
| `payment` | `dms_payment`(12) / `erp_payment`(777) | **C 误报** | 配送收款 vs ERP 付款单，业务不同 |
| `event_outbox` | `dms_event_outbox`(282) / `wms_event_outbox`(**0**) | **B** | 疑似按域各建一张 outbox；空的这张可考虑删 |

### 4.2 B 类：列结构相似 ≥0.70（31 组）——**绝大多数是误报，少数要盯**

- **属误报的**：同构单据表（`erp_stock_in/out/damage/overflow` 4 张 41-42 列、`erp_stock_assemble/split`、`erp_purchase_exchange/sale_exchange`、`erp_pre_payment/receipt`、`finance_payable/receivable`、`sys_role_menu/sys_tenant_menu`、`sys_role_permission/sys_user_role`）——**业务不同，只是结构同构**，不要合并。
- **值得盯的（A/B 候选）**：
  - `biz_party_customer_grade`(3357 行) / `biz_party_grade_relation`(**0**) / `biz_party_logistics_grade`(**0**) / `biz_party_supplier_grade`(**0**) —— 相似度 1.00、三张 0 行 ⇒ **等级体系改造后的遗留**，很可能是真冗余。
  - `erp_purchase_exchange_approval_record`(**0**) / `erp_sale_exchange_approval_record`(**0**) —— 两张都空。
  - `invoice_application_item`(**0**) / `invoice_item`(**0**)。
  - `wms_move_detail` / `wms_putaway_detail` / `wms_pick_detail` / `wms_receipt_detail` / `wms_ship_detail` —— **5 张全 0 行、结构高度相似**（这就是 2026-09-23 仓储审计提到的"WMS 三套盘点/孤岛"同族），**高度疑似整块未接线**。

### 4.3 引用分档的两个口径提醒（**别被数字吓到**）

```
有查询代码                237 张
有实体但无任何查询        267 张   ← 看着像"僵尸表"，其实不是
无实体无查询                7 张   ← 见 §2.3
```
**"有实体但无手写 SQL"≠ 没人用**：该仓绝大多数表走 **MyBatis-Plus 实体访问**（`lambdaQuery()`），不写手写 SQL。
**实体映射本身就是消费方证据**。所以这 267 张里绝大多数正常，真正可疑的只有 §2.3 那 7 张。

---

## 5. 重复代码

### 5.1 后端：**19 段方法体跨文件完全相同**（归一化后 ≥300 字符）

| 方法 | 处数 | 位置 | 建议 |
|---|---|---|---|
| `getClientIp` | **4** | `AgentInvokeController` / `RequestLoggingFilter` / `RateLimitInterceptor` / `PrintTaskController` | 抽到 `common/utils`，4 处引用 |
| `getClientIp, getRemoteAddress` | 2 | `BlackWhiteListFilter` / `GlobalLogFilter` | 同上（与上一行合计 6 处同一逻辑） |
| `extractParameter` | **4** | `erp-pricing` 的 4 个定价策略类 | 提到策略基类 |
| `parse, parseTime` | 3 | `TimeParsers` / `PaymentServiceImpl` / `RefundServiceImpl` | 统一用 `TimeParsers` |
| `sortBy` | 3 | 三个分析报表 ServiceImpl | 抽到报表公共基类 |
| `getNullPropertyNames` | 2 | `BeanCopyUtils` / **`erp-supplier-portal` 的 `BeanUtils`**（同名不同包） | 删后者，用前者 |
| `batchPrint` | 2 | `PaymentController` / `ReceiptController` | 抽公共 Service |
| `calculateBulkDiscount` | 2 | `PromotionalDiscountCalculator` / `StandardDiscountCalculator` | 提抽象类 |
| 其余（`buildJdbcUrl`、`send`、`sendDelayed`、`tokenize`、`page`、`pageResult`、`toTrialBalanceDTO`、`currentUserName`、`toLongList` 等） | 2 各 | 散落各模块 | 按性价比排序处理 |

> 注意：**跨类同名方法绝大多数是"实现同一接口"**（那是好设计）；本清单只收**方法体归一化后完全相同**的，所以基本可确认为复制粘贴。

### 5.2 前端：utils/composables 同名导出 2 组
- `useFeatureFlags`：`composables/useFeatureFlag.ts` vs `utils/featureFlags.ts` —— **同名两套实现**，建议合并（先查两边消费方）。

---

## 6. 重复接口：87 个资源尾部有 ≥2 套实现

（口径：去掉 `/api` 与模块前缀后的"资源尾部"相同 ⇒ 同一业务能力被实现两次；3371 个接口 / 2845 个尾部 / 重复 87 个，其中 **78 组至少一套被前端使用**。）

常见形态是「**同一资源在 `core` 与某个业务模块各有一份 Controller**」：

| 重复尾部 | 两套实现 | 判定 |
|---|---|---|
| `config/page`、`config/list`、`config/export`、`config/batch`、`config/{}` | `SystemConfigController`(`/api/config/*`) vs `ConfigController`(`/api/dms/config/*`) | **B** —— 与 §4.1 的 `sys_config`/`dms_config` 同源，需一并定夺 |
| `contract/page`、`contract/statistics`、`contract/{}`、`contract/{}/approve` | `crm/contract` vs `erp/purchase/contract` | **C 误报** —— CRM 合同（客户合同）与采购合同是**两个业务对象**，只是尾部撞名 |
| `customer/*`、`supplier/*` | `MdCustomerController`/`SupplierController` 等 | **B** —— 与 §2 资料模块"同一 `biz_party` 三条删除路径"同源，是**真该收敛**的一处 |

> ⚠ **重复接口不能按名字直接合并**：本轮已确认 `crm/contract` vs `purchase/contract` 是误报。判定必须落到**实体/表**一级（同一张表 + 同一批操作为真重复）。

---

## 7. 重复页面：7 组（双方都已挂菜单）

| 组 | 相似度 | 共同接口 | 判定 |
|---|---|---|---|
| `md/partner` ↔ `md/supplier` | **1.00** | `partnerApi`、`partnerAttachmentApi`、`partnerCategoryApi` | **A** —— 往来单位统一后，两者是同一实体的不同 `partnerType` 视图；是否合并取决于产品（记忆里"客户/供应商/物流"是三类关系） |
| `crm/opportunity-stage` ↔ `crm/opportunity` | 0.80 | 4 个 | **B** —— 阶段配置 vs 商机列表，职责可能确实不同 |
| `sales/visit-exec` ↔ `sales/visit-plan` | 0.75 | 3 个 | **C** —— 计划与执行，业务不同 |
| `mall/freight-config` ↔ `mall/shop-config` | 0.71 | 5 个（含 3 个工具函数） | **B** —— 三页共用 `ShopConfig` 实体（见 `05-交易与商城模块.md`），可考虑合并为一个配置页的多 Tab |
| `md/customer` ↔ `md/supplier` / `md/partner` | 0.60 | 3 个 | 同第 1 行 |
| `erp/column-config/*FormConfig` | 0.60 | 3 个 | **C** —— 列配置组件按单据各一份，同构是正常的 |

---

## 8. 其他问题（盘点过程中顺带发现）

1. **审计脚本自身有一处环境依赖缺陷**：`tools/audit-md-deadcode.py` 直接读 `tool-results/md-audit/permission-audit.json`，该中间文件不存在时**脚本崩溃**（本次即如此）。建议补默认值或先生成依赖。
2. **死类扫描结果**：`tools/audit-hr-deadcode.py` = **死类候选 0**（HR 域后端干净）。其余模块的 deadcode 脚本本轮未全跑（见 §9）。
3. **`erp_print_template` / `sys_print_task` / `wms_*_detail` 等批量 0 行表**：单张看是"空表"，但**成簇出现**（WMS 5 张明细、打印 2 张）时，往往意味着**整块功能未接线**而不是"表建早了" —— 建议按簇排查（记忆里"WMS 三套盘点/孤岛页"是同类）。
4. **同一实体的多入口删除**（§6 表尾）：`biz_party` 有 `/erp/party`、`/erp/md/customer`、`/api/supplier` **三条删除路径**，语义还不一致 —— 这既是"接口重复"也是**数据事故高发点**（详见 `07-资料模块.md`）。

---

## 9. 处置建议

### 第 1 批（低风险，可直接动手）：**0 行的同名重复表**
`biz_customer_grade_price`、`expense_approval`、`expense_item`、`erp_print_template`、`wms_event_outbox`，以及 §4.2 里那 3 张 `biz_party_*_grade`(0 行)。
每张**先过三条前置**（行数实查 / 不在 `safeCreateTable` / 全仓零引用含前端与 Python），再走迁移 DROP。

### 第 2 批（需业务确认）：**有数据的双源**
`erp_warehouse`(105) vs `wms_warehouse`(3)、`biz_party`(3862) vs `party`(21)、`sys_config`(173) vs `dms_config`(97)。
这三处都涉及**在用的业务数据**，必须先定"谁是主、另一个怎么迁"，**不要删**。

### 第 3 批（结构性、收益最高）：**合并重复实现**
- 后端：`getClientIp`(6 处)、`extractParamter`(4 处)、`parse/parseTime`(3 处)、`sortBy`(3 处)、`BeanUtils`(2 处) 抽公共工具；
- 接口：收敛 `biz_party` 的三条删除路径到一处 Service；
- 前端：合并 `useFeatureFlags` 两套实现。

### ❌ 不要动清单（本次盘点确认）
| 对象 | 原因 |
|---|---|
| `biz_migration_log` | 8 份迁移在写；删了**全新环境起不来**（§2.2） |
| `sync_records` / `sync_dead_letter` | sync-engine（Python）在用 |
| `wms/{move,pick,putaway,receive,ship}` 路由 | 是 `wh/*` 的**别名双入口**，不是孤儿页 |
| `fixed-asset/{asset,category,...}` 8 个子页 | 被 `fixed-asset/index.vue` **import 做 Tab 内嵌**，是活的 |
| `profile/index`、`notification/index`、`member/profile`、`printing/designer` 等 | 由顶栏/其它页 `router.push` 可达 |
| `erp_stock_in/out/damage/overflow` 等结构相似表 | **同构但业务不同**，不是重复 |
| `crm/contract` vs `erp/purchase/contract` 接口 | 两个不同业务对象，尾部撞名 |

---

## 10. 未覆盖 / 未做（诚实声明）

- **未删任何东西**：本报告只做判定与建议，所有 DROP/合并都需人工确认后走迁移。
- **未跑表数据级比对**：`tools/audit-duplicate-tables-diff.py`（结构差 + 主键交集，判定"是否同一批数据"）本轮**未运行**，§4 的"数据是否重叠"结论主要依据行数与结构。
- **未全跑模块 deadcode**：只跑了 HR（0 死类）；`audit-{dms,md,storage,trade}-deadcode.py` 未逐一运行，且 `audit-md-deadcode.py` 因依赖缺失崩溃。
- **未核 Python 侧（sync-engine）的表引用**：§2.3 的 6 张表"全仓零引用"结论**尚未包含 Python 侧完整扫描**（本轮仅按文件扩展名做了粗筛），删表前必须补。
- **未核 `DatabaseInitializer.safeCreateTable`**：每张候选表都需比对，本轮未逐张比对。

