# 单据「状态 × 操作可用性」全栈检查报告

**日期**：2026-09-30
**触发**：用户反馈——销售出库单已过账（已完成）后，「过账/审核」按钮仍然显示可点；要求检查全系统所有模块的前后端页面，并检查同步数据完整性。
**性质**：**只读检查，未修改任何业务代码**（仅新增 4 个审计脚本 + 本报告）。
**分模块报告**：`docs/audit-20260930/`（00-总览与索引 + 01~14 各模块 + 15-数据完整性专项），入口见 `docs/audit-20260930/00-总览与索引.md`。

---

## 0. 结论摘要（先看这段）

| # | 问题 | 严重度 | 涉及范围 |
|---|---|---|---|
| 1 | **列表页行操作按钮没有按单据状态门控**：已过账/已完成单据上，「审核」「修改」「删除」照常显示可点 | **P0** | 全站 30+ 个单据列表页（扫描出 4 个流程类 + 20 个 CRUD 类零门控页面） |
| 2 | **列表页「删除」是死链**：前端调 `DELETE /api/erp/sale/outbound/{id}`，后端**没有该端点**，实测返回 **405** | **P0** | 销售出库单（同类写法可能蔓延，见 §5） |
| 3 | **批量删除端点无状态校验**：`DELETE /api/erp/sale/outbound/batch` 走 `removeBatchByIds()`，**已过账单据也能被删**；且不级联删明细（已产生 5 条孤儿明细） | **P0** | 后端 erp-sales（同类 removeBatchByIds 直删模式需全仓排查） |
| 4 | **业务错误返回 500**：修改已过账出库单实测 `HTTP 500「系统异常，请稍后重试」`，而非 400 + 「只有草稿状态的出库单可以修改」 | P1 | 出库单 Service 用 `RuntimeException`（全仓 1390 处已用工厂方法，此处是异类） |
| 5 | **同步存量数据明细整块缺失**：702 调拨单 5578/5589 无明细、807/809 预收款 25733/25745 无明细、903 费用单 2951/3015 无明细等 | **P0（数据）** | 18 个「主表↔明细」对（见 §6） |
| 6 | **孤儿明细**：主表已软删、明细没跟着删（601 出库单 5 条、605 退货申请 22 条、733 组装单 1 条、905 凭证 6 条） | P1（数据） | 删除未级联（与 #3 同源） |

**当前工作区状态（重要）**：git 工作区里有**另一个会话正在做的未提交改动**（51 个文件，914 增 / 334 删），内容正是「给各单据**表单页**加 `lockWhen` 只读锁定 + 组件层 provide 只读」。
→ 本报告的**表单页**结论已按这份最新代码复核；**列表页按钮门控**那份改动**没有覆盖**，正是本报告的重点。

---

## 1. 检查范围与方法

### 1.1 范围
- **前端**：`frontend/apps/pc-admin/src/views/**`（467 个 `.vue`，其中 312 个 `index.vue` 列表页、52 个 `form.vue` 表单页）
- **后端**：`backend/**` 403 个 Controller、Service/ServiceImpl 的状态校验
- **数据**：devdb 真实数据（租户 2104228493089542145）

### 1.2 方法
| 手段 | 工具 | 说明 |
|---|---|---|
| 前端按钮门控全量静态扫描 | `tools/audit-bill-button-gating.py` | **栈式解析** `#actionCell` 内的标签嵌套，收集每个按钮的**完整条件链**（含父级 `<template v-if>`） |
| 后端状态守卫扫描 | `tools/audit-backend-status-guard.py` | Controller 写端点 → 追踪调用的 ServiceImpl 方法 → 检查方法体内是否有状态校验 |
| 主表↔明细完整性 | `tools/audit-detail-integrity.py` | 依据同步注册表 `BILL_TYPE_TABLE_MAPPING` 逐对检查覆盖率/孤儿 |
| 同步字段完整性 | `tools/verify-sync-completeness.py`（既有） | 非空率 + 外键解析率，本次 50/50 通过 |
| 真机验证 | `tools/erp-login.py` + `tools/erp-api.py` | 用真实账号登录后调接口复现 |
| 对标取证 | `tools/ql361-sale-outbound-lock-probe.cjs` | 登录 ql361 实抓「已过账单据」的界面处理方式 |

### 1.3 方法论声明（避免误报）
第一版脚本只看按钮自身的 `v-if`，把 `finance/ar-ap-adjust`「记账」这类**父级已按 `record.status === 0` 门控**的按钮误报为"无条件"（77 个页面里大半是误报）。第二版改为条件链收集后收敛到 4 + 20 个页面。
**本报告所有结论均以「条件链 + 人工复核」为准，工具输出仅作线索。**

---

## 2. 典型案例：销售出库单（用户反馈的那张单）

### 2.1 单据状态机（前端 `views/sales/outbound/form.vue:227` 与 `index.vue:1055` 各定义了一份，内容一致）

`0 草稿 → 1 待审批 → 2 已审批 → 3 待拣货 → 4 拣货中 → 5 已拣货 → 6 待打包 → 7 打包中 → 8 已打包 → 9 待发货 → 10 已发货 → 11 已完成`，另有 `12 已取消`。

**真实数据分布**（`erp_sale_outbound`，deleted=0）：status=11 有 **132 条**、12 有 8 条、10 有 3 条、1/2/4/5 各 1~2 条、0 草稿 38 条。
→ **列表页绝大多数行是「已完成/已取消」**，所以用户一打开列表看到的就是这些状态下的按钮问题。

### 2.2 列表页按钮 × 状态矩阵（`views/sales/outbound/index.vue:359-404`）

| 按钮 | 代码条件 | 行号 | 实际行为 | 判定 |
|---|---|---|---|---|
| **审核** | **无任何条件** | L361-367 | 调 `handleView()` → 跳 `/sales/outbound/form/{id}`（**只是打开详情**，不是审核） | ❌ **P0**：文案与行为不符；已过账/已取消单据上也照常显示 |
| 修改 | `v-if="record.status === 0"` | L368-375 | 跳表单页 | ✅ 条件正确 |
| 删除 | `v-if="record.status === 0"` | L376-384 | 调 `outboundApi.delete(id)` → **后端无此端点，实测 405** | ❌ **P0**（死链） |
| 更多 ▾ → 修改 | `v-if="record.status > 0"` | L385-402 | 跳表单页（**但表单页已整页只读** → 死入口） | ❌ P1 |
| 更多 ▾ → 删除 | `v-if="record.status > 0"` | L385-402 | 同上 → **405** | ❌ **P0**（死链，且用户被引导去点） |

> **用户说的「过账按钮」在列表页就是那个「审核」按钮**（L361）。它对 status 完全不判断，且 click 只是打开详情——所以「已完成后仍能点」正是这里。

### 2.3 表单页（`views/sales/outbound/form.vue`）——已由并行会话修复

| 检查项 | 现状 | 位置 |
|---|---|---|
| 只读判定 | `lockWhen: fd => !isNew.value && Number(fd?.status ?? 0) !== 0` | form.vue:332 |
| 整页只读 | `:mode="isLocked ? 'view' : undefined"` | form.vue:17 |
| 只读提示条 | `<a-alert v-if="isLocked">` 文案「已进入审批/执行流程，内容不可修改」 | form.vue:6-14 |
| 表头按钮 | 锁定时隐藏「导入」「保存草稿」 | form.vue:632/634 |
| 明细表格 | `:view-mode="isLocked"`（另有组件层 `provide('billFormReadonly')` 兜底） | form.vue:40 |
| 页脚按钮 | 锁定时 `draftBtnText/primaryBtnText = undefined`（「保存草稿」「记账」都不再渲染） | form.vue:785-788 |
| 提交兜底 | `doSubmit` 内 `if (isLocked) { message.warning; return }` | useBillForm.ts:347 |

**结论**：表单页的「记账」按钮问题**在本工作区最新代码里已经修好**（未提交）。列表页没有修。

### 2.4 后端（`backend/erp/erp-sales/.../outbound/`）

| 接口 | 状态校验 | 证据 |
|---|---|---|
| `PUT /{id}` 修改 | ✅ 有：`status != DRAFT` 抛「只有草稿状态的出库单可以修改」 | SaleOutboundServiceImpl.java:998 |
| `POST /{id}/submit` | ✅ 有（仅草稿可提交） | :1038 |
| `POST /{id}/approve` | ✅ 有（仅待审批可审批） | :1101 |
| `POST /{id}/reject` | ✅ 有 | :1119 |
| 明细增/改/删 | ✅ 有（仅草稿） | :1558 / :1583 / :1602 |
| `DELETE /{id}` | ⚠ **端点不存在**（前端在调）→ 实测 **HTTP 405** | 全类只有 `@DeleteMapping("/{id}/items/{itemId}")` 与 `@DeleteMapping("/batch")` |
| `DELETE /batch` | ❌ **无任何状态校验**：直接 `removeBatchByIds(ids)` | Controller:296-301 |
| 写端点的错误类型 | ⚠ 用 `RuntimeException` → 被兜底成 **HTTP 500** | ServiceImpl:999 等 |

**真机复现**（账号 15095664266，租户 2104228493089542145，单据 `XSCKD-20260930-124` status=11）：

```
① DELETE /api/erp/sale/outbound/2105249191511977984
   → HTTP 405 {"message":"请求方法不支持，请使用 PUT,GET"}     # 前端「删除」按钮必然失败
② PUT    /api/erp/sale/outbound/2105249191511977984 {status:11,...}
   → HTTP 500 {"message":"系统异常，请稍后重试"}               # 后端确实拦住了，但文案/状态码都不对
③ DELETE /api/erp/sale/outbound/batch  []（空数组，不删数据）
   → HTTP 200 false                                           # 端点真实存在（证明 ② 的 405 是"方法/路由"级拒绝）
```

### 2.5 附带发现：出库单状态机在 UI 上只走到「待审批」

前端全仓 **没有任何地方调用** `outboundApi.approve / reject / submit / cancel / complete`（`api/erp.ts:339-342` 定义了但无人使用）。
表单页「记账」按钮 = `doSubmit(1)` → 单据置为 **status=1 待审批**，此后再无 UI 入口推进到 2~11。
`status ≥ 2` 的单据目前只能来自：外部 WMS 回调（`ErpSaleOutConfirmController` → status=10）或同步引擎。
→ 一个「功能已实现但没接线」的典型（详见 `MASTER_TODO` 类问题），建议一并确认产品意图。

---

## 3. 列表页按钮门控：全量扫描结果

扫描口径：`#actionCell` 插槽内的每一个按钮，取其**完整条件链**（按钮自带 `v-if/:disabled` + 所有祖先 `<template>/<a-space>` 的条件）。
共 728 个按钮，**条件链为空**（既不判状态、也不判是否禁用）的有 132 个。

### 3.1 流程类按钮零门控（4 个页面）——必须处理

| 页面 | 按钮 | 判定 |
|---|---|---|
| `views/sales/outbound/index.vue:361` | 审核 | ❌ **真缺陷**（见 §2.2） |
| `views/sales/order-center/index.vue:77` | 发货 | ⚠ 按钮组在 `v-if="mainTab === 'picking'"` 内（按阶段 Tab 分组），**需确认 picking Tab 是否只含待发货单**；若同 Tab 混有已完成单则同样是缺陷 |
| `views/analytics/pending-approval/index.vue:202` | 审核 | ⚠ 「待审批工作台」，需确认列表数据源是否已按状态过滤（若含已办结单据则为缺陷） |
| `views/admin/data/sync/index.vue:238` | 执行 | ➖ 数据同步任务，无单据状态机，可接受 |
| `views/set/accounting-period/index.vue:123` | `{{ status===1 ? '关闭' : '开启' }}` | ✅ 按钮文案本身随状态反转，属正常的双态切换 |

### 3.2 CRUD 类零门控（20 个页面）——需按页面类型区分

**判定原则**：档案/主数据页没有"已过账"这类状态机，删除/修改随时可用是**业界常态**（其删除约束应来自「被引用保护」，由后端校验）；**单据页**则必须按状态门控。

**A. 单据页（有状态机）——需修：**

| 页面 | 按钮 | 说明 |
|---|---|---|
| `views/sales/pre-order/index.vue:322` | 编辑 | 预订货单有状态机（同页有 `rowWorkflowActions(record)` 的提交/审核/订货流转），「编辑」却无条件 → 已审核/已订货的单据仍可进编辑 |
| `views/dispatch/dispatch-order/index.vue:421` | 删除 | 同页「反审核」「取消」都有条件（取消限 `[0,1]`），唯独「删除」无条件 |
| `views/md/product-price/index.vue:373,380,407,414,441,448` | 修改、删除 | 商品价格有生效/审批语义，需确认是否应限定 |
| `views/set/initial-finance/index.vue:293,300` | 删除、编辑 | 财务期初可能已「启用/结账」后不可改 |
| `views/workflow/designer/index.vue:215` | 删除 | 流程定义可能已发布/有在途实例 |
| `views/quality/certificate/list.vue:98,100` | 删除、编辑 | 需确认是否有有效期/归档态 |

**B. 档案/主数据页——无门控属正常（不需要改）：**
`md/partner|logistics|payment-method|product-supplement`、`dms/channel|rider`、`dms/route`（围栏档案，按钮本身是启用/停用双态）、`system/dict|position`、`agreement/term-option`、`admin/data/backup|sync`、`purchase/price-track`（台账）、`quality/standard`。

### 3.3 扫描工具自身的两个坑（供复现者注意）
1. 必须收集**条件链**而不是只读按钮属性，否则会把"父级 `<template v-if="record.status===0">` 包裹"的按钮误判为无门控（v1 误报 77 页 → v2 收敛到 20 页）。
2. 档案页与单据页在静态上是**同一种形状**，无法靠正则区分——必须人工按「该表有没有状态机」分类，否则会得到一份"要求给客户档案加过账门控"的荒唐清单。

---

## 4. 表单页只读锁定：全量结果

52 个 `form.vue` 中：

### 4.1 已接入统一机制（`useBillForm.lockWhen` + `isLocked`）——40 个
覆盖：销售（outbound/pre-order/retail/exchange/return-apply/return-doc）、采购（inbound/return/exchange/cost-sharing）、仓储（stock-in/out/damage/overflow/transfer/cost-adjust/stocktake、wh 的 7 张单）、财务（voucher/receipt-doc/payment-doc/advance-*/ar-ap-adjust/cash-transfer/expense-doc/other-income-doc/budget-plan）、erp/ 下的 sale/purchase/return/shipment、quality/inspection、crm/quotation。
**注**：这批是本工作区**未提交**的改动（另一会话正在做）。

### 4.2 仍未接入锁定的**单据类**表单页——建议补（重点）

| 页面 | 风险 |
|---|---|
| `views/erp/stock-assemble/form.vue`（组装单） | 有 `status` 状态机（0 草稿…5 已取消），全页既无 `lockWhen` 也无 `isLocked` → **已审核/已完成的组装单可继续改** |
| `views/erp/stock-split/form.vue`（拆分单） | 同上 |
| `views/erp/purchase-contract/form.vue`（采购合同） | 合同有 0 草稿/1 待审核/2 已生效 状态 |
| `views/erp/mall/user-audit/form.vue` | 审核表单，需确认是"审核操作页"还是"可改单据" |
| `views/finance/invoice/form.vue`（发票） | 无 `lockWhen`、无 `isLocked` |
| `views/crm/contract|lead|opportunity/form.vue` | 合同/线索/商机有状态流转 |
| `views/purchase/inquiry/form.vue`（询价单） | 需确认是否有状态机 |

### 4.3 无状态机的档案表单——不需要锁定
`md/customer|supplier|partner|logistics`、`dms/rider|vehicle`、`erp/product`、`quality/standard`、`set/audit-config`、`crm/customer`。

### 4.4 机制层面的观察（供同事参考）
- 当前锁定是**页面级各写各的 `lockWhen` 条件**，同一个"已过账不可改"的语义在 40 个页面里被重复表达 40 次，条件还各不相同（有的判 `status !== 0`，有的列举允许编辑的状态）。
- 建议下沉为**单据状态机驱动**：一张表（或枚举）声明「状态 → 允许的操作集合」，页面只声明自己的单据类型。否则新增单据/新增状态时必然再次漏配——这正是本次问题的结构性原因。
- `BillDetailTable` 已支持经 `provide('billFormReadonly')` 自动只读，页面只需给 `BillFormPage` 传 `mode='view'`，不必再手写 `:view-mode`（新写法已就绪，老页面可逐步迁移）。

---

## 5. 后端：状态校验与删除保护

### 5.1 系统内的「标杆写法」——会计凭证（可作为同事的参照模板）

- **列表页**（`views/finance/voucher/index.vue:147-155`）按状态逐个按钮门控：
  `修改 v-if="status==='draft'"`、`记账 v-if="status==='draft'||status==='audited'"`、`删除 v-if="status==='draft'" danger`、`查看` 无条件。
- **后端**（`VoucherServiceImpl.deleteBatch:361-373`）**逐个**校验状态，并用业务异常给出可读文案：
  `if (!"draft".equals(status)) throw BusinessException.badRequest("只有草稿状态的凭证才能删除，当前状态: …")`。
- 前后端一致、文案可读、状态码正确（400 而非 500）。**这套写法应当在全站推广**。

### 5.2 销售出库单的对照——三处偏离标杆

| 维度 | 凭证（标杆） | 出库单（现状） |
|---|---|---|
| 列表页按钮 | 按状态门控 | 「审核」无条件；已过账行「更多」里还给「修改/删除」 |
| 批量删除 | 逐个校验状态 | `removeBatchByIds(ids)` 直接删，**无校验**（Controller:300） |
| 错误类型 | `BusinessException.badRequest` → 400 + 文案 | `RuntimeException` → **500「系统异常，请稍后重试」**（ServiceImpl:999） |

### 5.3 全仓批量删除端点的普查（**这是系统性风险点**）

- 全仓 `@DeleteMapping("/batch")` 共 **47 处**（其中 33 处带 `@SaCheckPermission`，权限有；问题在状态校验）。
- **24 处** Controller 直接调用 MyBatis-Plus 的 `removeBatchByIds/removeByIds`，**完全绕过了 Service 的状态校验**，涉及：

| 模块 | 端点示例 | 说明 |
|---|---|---|
| 销售 | `SaleOutboundController:300` `/erp/sale/outbound/batch` | ❌ 无校验（本次实证 200） |
| 采购 | `PurchaseInboundController:223`、`PurchaseReturnController:193`、`PurchaseExchangeController:91` | 采购入库/退货/换货 |
| 财务 | `PaymentController:278`（付款单）、`ReconciliationController:110`（对账） | |
| 合同 | `ContractController:212`、`QuotationController:268` | |
| CRM | `CustomerController:92`、`CustomerLeadController:87`、`CustomerOpportunityController:88` | |
| 其它 | `DictItemController:168`、`NotificationController:181`、`LinkedAccountController:281`、`MdCustomerController:777` | |

**反例（做对了的）**：`SaleOrderController:187` 的 `/batch` 是 `for (id : ids) saleOrderService.deleteOrder(id)` —— 逐个走带校验的 Service。建议全仓按此改造。

**风险**：这些端点只要被前端某个"批量删除"按钮接上（前端已定义 `api/erp.ts:598` 退货单、`:764` 调拨单、`:1142` 成本调价、`:1457` 销售订单、`api/finance/index.ts:58` 凭证 等 `batchDelete`），用户就能把**已过账/已审核的单据删掉**，且**明细不级联**（MP 只软删主表）→ 直接产生孤儿明细（本次已观测到 601 有 5 条）。

### 5.4 后端扫描工具的局限（诚实声明）

`tools/audit-backend-status-guard.py` 会做 Controller → ServiceImpl 调用追踪，但受限于：
① 重载方法（已修）、② 变量名与接口名不一致（如 `logisticsService`）、③ 校验可能写在下层 mapper/注解/AOP。
→ 它给出的是**线索清单不是判决书**；上面的结论全部经过人工逐方法复核或真机复现。

---

## 6. 数据完整性检查

### 6.1 同步链路本身：健康
`tools/verify-sync-completeness.py`（既有的同步验收脚本）：**通过 50 / 失败 0**。
6 张主表的客户/供应商外键解析率 100%（不再挂在 0 上）；仅 `erp_sale_order.salesman_name` 非空率 46/51（warn）。

### 6.2 主表 ↔ 明细：18 个对存在问题（**本次最大的一块数据问题**）

工具：`tools/audit-detail-integrity.py`（依据同步引擎的权威注册表 `BILL_TYPE_TABLE_MAPPING` 逐对检查）。

| 单据 | 主表行 | 有明细 | 无明细 | 孤儿明细 |
|---|---|---|---|---|
| 601 销售出库单 | 186 | 185 | 1（status=11） | **5** |
| 603 销售换货单 | 104 | 103 | 1 | 0 |
| 604 销售订单 | 58 | 57 | 1 | 0 |
| 607 零售单 | 17 | 14 | 3 | 0 |
| 501 采购入库单 | 5204 | 5196 | 8（全 status=0） | 0 |
| 502 采购退货单 | 30 | 10 | **20** | 0 |
| **702 调拨单** | 5589 | 11 | **5578（99.8%）** | 0 |
| **705 报损单** | 1863 | 11 | **1852** | 0 |
| **706 报溢单** | 1310 | 11 | **1299** | 0 |
| 707 成本调价单 | 17 | 11 | 6 | 0 |
| **709 盘点单** | 420 | 10 | **410** | 0 |
| **807/809 预收款单** | 25745 | 12 | **25733** | 0 |
| **808 预付款单** | 2998 | 9 | **2989** | 0 |
| **901 提现存现转款单** | 2044 | 11 | **2033** | 0 |
| **903 费用单** | 3015 | 64 | **2951** | 0 |
| 904 其他收入单 | 367 | 10 | **357** | 0 |
| 605 销售退货申请 | 5 | 5 | 0 | **22** |
| 733 组装单 | 2177 | 2177 | 0 | **1** |
| **905 会计凭证** | 46446 | 46417 | **29** | **6** |

**成因分两类，修法完全不同，务必分开处理：**

1. **孤儿明细（明细的主表已软删 / 不存在，明细没删）** —— 与 §5.3「批量删除不级联」同源。
   实测 601 的 5 条孤儿明细 **100% 是「主表存在但已软删」**。
   → 修法：删除主表时级联软删明细；补一次存量清理脚本。

2. **主表有单、明细一条都没有** —— 抽样特征显示**多数是批量灌入的历史/脚本数据**，不是同步实时缺陷：
   - `erp_stock_transfer` 无明细的 5578 条：`source_bill_no` 全空（非同步来源）、`create_by` 全空、`create_time` **全部集中在 2026-09-29 20:24:03 同一秒**、编号形如 `DBD-20221223-001`（2022 年的历史单）。
   - `erp_cash_transfer` 无明细的 2033 条：`create_by` 全空、集中在 1 天内创建。
   - `erp_stock_damage` 无明细的 1852 条：`status` **全为 NULL**、`create_by` 全空、集中在 1 天内。
   - `erp_pre_receipt` 无明细的 25733 条：`amount = 0.00`、`status=0`、`create_by` 全空。
   → 修法：**先做业务确认这批数据是否该留在库里**（很可能是实施期灌入的演示/历史数据），再决定"补明细 / 标记为历史单 / 清理"。**不要直接当成同步 bug 去重跑同步**。

3. **905 会计凭证里 6 张已过账（status=posted）却没有任何分录**，金额各 540.00：
   `KJPZ-20260910-059/060/061/044/045/046`。
   **已过账凭证无分录 = 借贷明细为零**，会直接造成总账/明细账/报表数据不一致（与此前财务审计发现的「总账≠凭证分录」同类）。
   → 修法：先确认这 6 张是否有效单据；若是，需补齐分录或作废重开；同时排查 `deleteBatch` 之外是否还有"只删分录不删主表""只改主表不写分录"的路径。

### 6.3 销售出库单自身的对账结果
- 明细孤儿 5 条（见上）
- 已过账（status≠0）但表头金额 ≠ 明细合计：**1 条**
- 已过账但无任何明细：**1 条**
- 卡在中间状态（非 0/11/12，即 1~10）：8 条 → 与 §2.5「UI 无法推进状态」互为佐证

---

## 7. 业界对标：应该怎么做

### 7.1 对标系统 ql361 的实际做法（**从它自己的前端源码读出来的，不是推测**）

探针抓到了 ql361 的单据公共模块 `desktop/application/BillOperation.js`（产物：`tool-results/ql361/sale-outbound-lock/BillOperation.js`）。核心逻辑原文：

```js
getStatusForBillOperation: "cc.erp.bll.bill.billbllmanager.getstatusforbilloperation",
...
p(this.getStatusForBillOperation, { billtype: e.billtype, billid: e.billid, auditcancel: e.auditcancel }, true)
 .then(function (e) {
    var i = { canverify:"", candofh:"", candosh:"", candopost:"", candosk:"", candofk:"",
              candosdj:"", candofdj:"", candopicking:"", candodelete:"", candocancel:"", candoreturn:"" };
    if (null != e && 19 != e.status) {           // 19 = 终态，终态时全部保持空
        var l = e; for (key in l) { ... }        // 归一化成 0/1
    }
    o.visibleOperation.set("canverify",   !!i.canverify);   // 能否审核
    o.visibleOperation.set("candofh",     !!i.candofh);     // 能否发货
    o.visibleOperation.set("candopost",   !!i.candopost);   // 能否过账
    o.visibleOperation.set("candodelete", !!i.candodelete); // 能否删除
    o.visibleOperation.set("candocancel", !!i.candocancel); // 能否取消
    ...
 });
hideMenuOperation: function () {   // 没有选中单据 → 全部操作置 false
    this.visibleOperation.set("candopost", !1); ...
},
```

**要点**：
1. **服务端提供能力接口 `getstatusforbilloperation`**，入参 `(billtype, billid, auditcancel)`，返回 `{canverify, candofh, candosh, candopost, candodelete, candocancel, candopicking, candoreturn, ...}`。
2. 前端把所有按钮的显隐**统一绑到 `visibleOperation` 这个响应式集合**，**页面里不出现任何 `status === x` 的业务判断**。
3. **终态（status=19）时服务端返回空 ⇒ 所有操作自动全部不可用**——不是每个页面各自记得去隐藏按钮。
4. 单据基类（`BillBase`）里还有全局的 `_readonly` 位。
5. 该接口返回的**不只有按钮开关**，还带业务态标记（如 `hasdeliverytask` = 是否有在途配送任务），说明它是"**这张单据当前能做什么**"的通用查询，而不是给某个按钮打的补丁。

> 这套设计的价值：**新增状态、或者某个状态下要收掉某个操作时，只改服务端一处**；前端 300+ 个单据页不可能漏配。

### 7.2 主流 ERP 的通行做法（SAP / Oracle / 金蝶 / 用友 / Odoo）

| 系统 | 机制 | 与本系统相关的启示 |
|---|---|---|
| **SAP** | 过账（Post）后单据进入不可改状态，界面只能 Display；系统状态（System Status）由业务动作自动置位，用户状态（User Status）用状态参数文件（Status Profile）配置"此状态下允许/禁止哪些业务事务" | 状态与"允许的操作"是**配置/元数据**，不是散落在界面的 if |
| **Oracle EBS/Cloud** | 单据状态 + 审批动作列表（Actions）由服务端返回，界面只渲染可用动作 | 同上（服务端下发可用动作） |
| **金蝶（K3/Cloud）** | 审核后「修改/删除」置灰，必须先「反审核」；按钮可用性受"单据类型 + 业务流程"集中配置 | **禁用 + 解释**比"隐藏"更常见；危险动作要前置条件 |
| **用友（U8/NC）** | 单据动作由业务流/单据模板驱动；已审核只能弃审后改 | 同上 |
| **Odoo** | 字段/按钮声明 `states={'draft': [('readonly', False)]}`，或新版由 `state` 计算 `invisible/readonly`；约束在模型层 `@api.constrains` 服务端强制 | 状态机在**模型层**集中声明 |

### 7.3 提炼成 5 条可直接执行的原则（建议作为本系统的规范）

1. **单一真相来源**：单据的「状态 → 允许的操作」由**服务端**定义并下发（ql361 的 `can*` 能力集），前端不重复推导业务规则。
2. **不可执行 = 禁用并说明原因**（危险动作如"删除已过账"则**直接不渲染**）；不要留一个点了报错的按钮。
3. **前端只是体验层**：服务端必须独立校验状态（本系统凭证做到了、出库单的批量删除没做到）。
4. **错误用 4xx + 业务文案**：`BusinessException.badRequest("只有草稿状态的凭证才能删除…")`；不要 `RuntimeException` → 500「系统异常」。
5. **状态流转可审计 + 幂等**：谁、何时、从什么状态到什么状态要留痕；重复提交不能重复过账（乐观锁 version，本系统出库单已有 `versionNo`）。

> 结论一句话：**本系统的问题不是"某个按钮忘了加 v-if"，而是"按钮可用性没有单一来源，被复制到 300+ 个页面里各写一遍"**。逐个补 `v-if` 能治标，但下一次加单据/加状态一定复发。建议同事在修本轮问题的同时，把 §7.3 第 1 条作为改造方向（可先只覆盖单据列表页，档案页不涉及）。

---

## 8. 完整问题清单

> 来源标记：`[自验]` = 本人实读代码或真机复现；`[子代理]` = 分域子代理逐页核查（附 file:line，关键条目已抽验）。
> 抽验记录：销售退货申请 `DELETE /{id}`/`/batch` 无校验且权限仅 `@SaCheckLogin` ✅属实；退货申请明细 Tab 批量删除误用 itemId ✅属实；配送员 `copyEditableFields` 直写 status ✅属实。

### 8.1 P0 —— 会造成数据丢失 / 状态错乱

| # | 问题 | 证据 | 来源 |
|---|---|---|---|
| P0-1 | **销售出库单列表页「审核」按钮无状态门控**，已过账/已取消单据照常显示可点；且它只是打开详情页（文案与行为不符） | `views/sales/outbound/index.vue:361-367` | [自验] |
| P0-2 | **销售出库单列表页「删除」是死链**：已过账行在「更多」里还给「删除」，前端调 `DELETE /erp/sale/outbound/{id}`，后端无该端点 → 实测 **405** | `index.vue:376-384、397-399`；`api/erp.ts:338`；真机 405 | [自验] |
| P0-3 | **销售出库单 `DELETE /batch` 无状态校验**：`removeBatchByIds(ids)` 直接删，已过账可删；真机空数组实测 200（证明端点存在） | `SaleOutboundController.java:296-301` | [自验] |
| P0-4 | **销售退货申请列表页「批量删除」在「按明细」Tab 会把明细 id 当单据 id 删除**：按钮只判 `selectedRowKeys.length>0`（缺少相邻按钮都有的 `activeTab==='doc'` 守卫），而表格 row-key 在明细 Tab 是 `itemId` → 会删掉 id 恰好等于这些明细 id 的**其它单据** | `views/sales/return-apply/index.vue:92`（按钮）、`:389`（row-key） | [子代理] |
| P0-5 | **销售退货申请/退货单/预订货单的单条+批量删除零状态校验**，且权限注解仅 `@SaCheckLogin`（登录即可删，连权限码都没要） | `SaleReturnController.java:195-208`；同类 `SaleReturnDocController.java:239/248`、`SalePreOrderController.java:240` | [子代理+自验] |
| P0-6 | **采购入库/退货/换货的删除零状态校验**：`removeBatchByIds` / `removeById` 直删，已入库/已完成单据可被删 | `PurchaseInboundController.java:220-224`、`PurchaseReturnController.java:190-194`、`PurchaseExchangeController.java:82,90` | [子代理] |
| P0-7 | **采购收货行级「收货」无状态门控**：已收满/已取消/已完成的采购订单点「收货」会生成 0 明细的草稿入库单（后端也不校验订单状态） | `dispatch/purchase-receive/index.vue:223,792`；`PurchaseInboundServiceImpl.java:225-227,186-210` | [子代理] |
| P0-8 | **删除主表不级联删明细** → 已产生孤儿明细（601 出库单 5 条、605 退货申请 22 条、733 组装单 1 条、905 凭证 6 条） | `tools/audit-detail-integrity.py` 输出；601 的 5 条经查 100% 是"主表已软删、明细未删" | [自验] |
| P0-9 | **6 张已过账会计凭证没有任何分录**（`KJPZ-20260910-044/045/046/059/060/061`，各 540.00）→ 总账/明细账/报表必然不一致 | SQL 实测（§6.2） | [自验] |
| P0-10 | **同步/历史数据明细整块缺失**（702 调拨 5578/5589、807+809 预收款 25733/25745、903 费用单 2951/3015、705/706/709/808/901/904/502 同型）——**需先做业务确认再动手**（抽样显示多为批量灌入的空壳数据） | `tools/audit-detail-integrity.py`（§6.2） | [自验] |

### 8.2 P1 —— 破坏一致性 / 有后门 / 用户会撞上

| # | 问题 | 证据 | 来源 |
|---|---|---|---|
| P1-1 | 出库单状态校验用 `RuntimeException` → **HTTP 500「系统异常」**，而非 400 +「只有草稿状态的出库单可以修改」（真机复现） | `SaleOutboundServiceImpl.java:999`；真机 500 | [自验] |
| P1-2 | `erp/shipment` 列表「审核」「出库」按钮调 **PUT**，后端是 **POST** → 405 必报错 | `views/erp/shipment/index.vue:1396,1420` vs `SaleOutboundController.java:150,218` | [子代理] |
| P1-3 | `retail/form.vue` 空格 / F3 快捷键**绕过 `isLocked`** 直接 PUT（锁定单仍可改） | `views/sales/retail/form.vue:1915-1917,1894-1896` | [子代理] |
| P1-4 | `erp/sale` 发货**硬编码 `warehouseId=0`**，后端按仓库扣库存且异常被吞 → 单据置「已发货」但**库存没扣**（账实不符） | `views/erp/sale/index.vue:1557,1337` | [子代理] |
| P1-5 | **采购「整单备注」后门**：单据查询页的备注按钮无条件，后端对 INBOUND/RETURN/EXCHANGE 直接 `updateById` 改备注，**无状态校验**，绕过表单 lockWhen | `views/purchase/doc-query/index.vue:305`；`UnifiedPurchaseDocQueryController.java:65-95` | [子代理] |
| P1-6 | **采购合同**：表单全文无只读（非草稿也能改字段/增删明细/上传附件）+ 后端 submit/approve/activate/terminate/archive **全无状态前置**（归档单可再审批、草稿可被直接激活） | `views/erp/purchase-contract/form.vue`；`PurchaseContractServiceImpl.java:59,74,90,132,147` | [子代理] |
| P1-7 | **WMS 通用 update/delete 全程无状态校验**：已完成任务可被改/删（`/api/wms/move/update`、`DELETE /api/wms/receipt/{id}` 等） | `MoveServiceImpl.java:48,66`、`ReceiptServiceImpl.java:66,126`、`ShipServiceImpl.java:49,93`、`PickServiceImpl.java:77,115,127` | [子代理] |
| P1-8 | **调拨单待审批态无审批入口**：列表无 `status===1` 的审批按钮、表单 `getAvailableActions(1)` 返回空；而「记帐」串联 `submit→approve→execute`，中途失败即**永久卡单** | `views/erp/stock-transfer/index.vue:286-295`、`form.vue:268-278`、`index.vue:805-823` | [子代理] |
| P1-9 | **质量证书编辑/删除/批量删除无状态校验**：已生效/已撤销证书可直接改删（前端无门控 + 后端无校验） | `views/quality/certificate/list.vue:7,98,100`；`QualityCertificateServiceImpl.java:36-46` | [子代理] |
| P1-10 | **收/付款 `completeVerify` 无状态前置**：任意状态可直跳「已核销」，批量接口同样放行 | `ReceiptServiceImpl.java:502`、`PaymentServiceImpl.java:455`；`ReceiptController.java:71,266` | [子代理] |
| P1-11 | **发票 `update`/`void` 无状态守卫**：已付款(PAID)发票可改可作废 | `InvoiceServiceImpl.java:44,274`；`views/finance/invoice/form.vue:1117` | [子代理] |
| P1-12 | **收/付款 `cancel` 只挡「已完成」**：已核销(6)可取消且**不回滚资金流水** | `ReceiptServiceImpl.java:534`、`PaymentServiceImpl.java:487` | [子代理] |
| P1-13 | **配送员可自改接单状态**：编辑表单能改 `status`，Service 直写且状态合法性校验被 `isCreate &&` 短路 → 未审核/证照过期者能把自己置成「空闲」接单（与页面自述的"后端状态机强制"不符） | `views/dms/rider/form.vue:115`；`RiderService.java:234-236,280` | [子代理+自验] |
| P1-14 | `dispatch` 配送单后端 `update()` 无状态校验（前端表单锁只在 UI） | `TaskService.java:561-565` | [子代理] |
| P1-15 | 采购询价单后端**全无状态校验**（update/publish/close/cancel/delete 纯靠前端拦） | `PurchaseInquiryServiceImpl.java:36-92,140` | [子代理] |
| P1-16 | 采购换货 `cancel` 只挡 `status==6`，**已完成(4)可被取消** | `PurchaseExchangeServiceImpl.java:316` | [子代理] |
| P1-17 | 采购合同列表「删除」在 `DRAFT\|REJECTED` 显示，后端只允许 DRAFT → 已驳回点删除必报错 | `views/erp/purchase-contract/index.vue:329` vs `PurchaseContractServiceImpl.java:369` | [子代理] |
| P1-18 | 「按单付款/按单收款」工作台的「对账/付款」按钮只看 `activeTab`，不看 `record.settlementStatus`（列上已渲染"已结算"） | `views/finance/payment-by-doc/index.vue:177,183`、`receipt-by-doc/index.vue:207` | [子代理] |

### 8.3 P2 / P3 —— 入口不严、点了报错、体验问题（不逐一展开）

- 表单页头部「选择源单」无条件，锁定单仍能重选源单改写表头+明细（`purchase/inbound/form.vue:787,1192`、`purchase/return/form.vue:645,901`）[子代理]
- `stock-bom` 列表编辑/删除无条件 + 后端无校验 [子代理]
- `wh/receiving-order`、`wh/putaway-order`「生成质检单」无条件，已入库可反复生成 [子代理]
- `wms/wave` 列表「编辑」无条件（已完成/已取消波次仍可编辑）[子代理]
- `dispatch/dispatch-order` 行「删除」无条件（点击必失败）、`dms/vehicle` 删除/状态变更无条件（后端拦，入口不严）[子代理]
- `crm/opportunity` 输单商机可被拖回「进行中」且不清 `status=3` → stage 与 status 矛盾 [子代理]
- `crm/lead` 已转化线索仍可改/删 [子代理]
- `analytics/pending-approval` 行级「审核」未用 `canDo`（同页批量用了），STOCK_DAMAGE 类型点了只 warn「不支持该操作」[子代理]
- 财务：`writeOff` 只挡 7/8（草稿可直接核销）、`AnnualBudget.delete` 单条无校验、`Reconciliation.deleteReconciliation` 硬删无校验、`FinanceTransaction.revokeTransaction` 无校验且不回滚余额 [子代理]
- 系统设置：`set/initial-finance`、`workflow/designer` 删除/编辑无条件 [自验]；`md/product-price` 修改/删除无条件 [自验]
- 采购/销售多条**死链 API**（前端有定义、后端无端点）：`inboundApi.delete`、`returnApi.delete`、`outboundApi.delete`、`shipment` 的 PUT approve/ship 等 [自验+子代理]
- `sales/visit-plan` 已完成/已取消的拜访计划**仍可编辑、删除**，前后端都不拦（`VisitController.java:63-68` updatePlan、`:72-75` deletePlan 直接 `updateById/removeById`）[子代理]
- `sales/exchange` 表单 `lockWhen` 为 `status !== 0`，而 `reject` 把状态置 5 且**没有回退端点** ⇒ 已拒绝的换货单**永久不可编辑**（前后端口径一致，属业务缺口而非 bug）[子代理]
- `erp/sale` 列表「取消」「修改」无 `v-if`（后端有校验，点了报错）[子代理]
- `sales/retail` 表单 `lockWhen` 漏了 `status===2`（挂单态仍可编辑）[子代理]
- 采购换货单已完成的取消漏洞、采购合同列表删除条件宽于后端（见 §8.2 P1-16/P1-17）[子代理]

---

## 9. 给同事的施工建议（分批，按性价比排序）

### 第 1 批：止血（P0，改动小而收益大）
1. **销售出库单列表页**（`views/sales/outbound/index.vue`）
   - L361「审核」→ 改名「查看」并去掉误导；如需保留审核入口，改为 `v-if="record.status === 1"`（待审批才可审）并接 `outboundApi.approve`。
   - L397-399 已过账行的「更多」里删掉「修改」「删除」（表单已只读、删除是死链）。
   - L376 的删除按钮：先补后端 `@DeleteMapping("/{id}")`（走带校验的 Service），或暂时隐藏入口。
2. **后端删除保护统一化**
   - `SaleOutboundController:296-301` 的 `batchDelete` 改为逐个调带校验的 Service（照抄 `SaleOrderController:187` 的写法）。
   - 全仓 24 处 `removeBatchByIds/removeByIds`（§5.3 表）逐个加状态校验或改走 Service。
   - 删除时**级联软删明细**（治 P0-8 孤儿）。
3. **修 P0-4**：`views/sales/return-apply/index.vue:92` 的批量删除补 `activeTab === 'doc' &&`。
4. **补 P0-5/P0-6** 的删除状态校验；顺手把 `@SaCheckLogin` 换成对应权限码。
5. **P0-9 的 6 张无分录凭证**：先确认单据有效性，再补分录或作废重开。

### 第 2 批：堵后门（P1 后端校验）
按 §8.2 的 P1-5/6/7/10/11/12/13/14/15/16 逐个 Service 补 `status` 前置校验，错误一律用 `BusinessException.badRequest("只有…才能…")`（**照抄 `VoucherServiceImpl.deleteBatch:361` 的写法**）。

### 第 3 批：前端入口与文案
- 死链按钮（P1-2 及 §8.3 的死链 API）：要么补后端端点，要么撤掉前端入口。
- `retail/form.vue` 快捷键绕过（P1-3）→ 在快捷键处理器里加 `if (isLocked) return`（`useBillForm.handleKeydown:376` 已有此写法，照抄）。
- `erp/sale` 硬编码 `warehouseId=0`（P1-4）→ 改为取行上的仓库。
- 逐个把 §8.3 的「无条件按钮」补 `v-if`/`:disabled`。

### 第 4 批：结构性改造（建议，非本次必须）
- 按 §7.3 **把"当前单据可执行哪些操作"下沉为服务端能力接口**（可先覆盖销售出库单一个单据类型做样板），前端按钮统一绑 `visibleOperations` 集合。
- 把 `useBillForm.lockWhen` 的条件也改为消费同一份能力集，避免"前端锁了、列表没锁"的不一致。
- 给 `BillDetailTable` 的 `provide('billFormReadonly')` 模式补文档，让后续新页面默认走它。

---

## 10. 附录

### 10.1 本次新增/使用的工具（均为只读）
| 工具 | 用途 |
|---|---|
| `tools/audit-bill-button-gating.py` | 前端 `#actionCell` 按钮完整条件链扫描（栈式解析），输出 `tools/audit-bill-button-gating.json` |
| `tools/audit-backend-status-guard.py` | Controller 写端点 → ServiceImpl 方法体的状态守卫追踪（**粗筛，需人工复核**） |
| `tools/audit-detail-integrity.py` | 依据 `BILL_TYPE_TABLE_MAPPING` 的主表↔明细覆盖率/孤儿体检 |
| `tools/verify-sync-completeness.py`（既有） | 同步字段非空率 + 外键解析率 |
| `tools/erp-login.py` / `tools/erp-api.py`（既有） | 真机登录与接口复现（注意 Git Bash 下要加 `MSYS_NO_PATHCONV=1`，否则路径被转成 `C:/Program Files/Git/...`） |
| `tools/ql361-sale-outbound-lock-probe.cjs` | ql361 对标探针（需 `NODE_PATH=i:/AI-Ready/frontend/node_modules`） |
| `tools/audit-selection-binding.py` | 列表页「选中态回填」体检（找出"勾选永远不生效 → 批量按钮是死的"） |
| 子代理分域报告原件 | `tools/out/subagent-{sales,purchase,wh_wms_stock,finance,dms_dispatch_其它}.md` |

> **对标取证的说明**：ql361 的 UI 截图本次**未能取得**——探针登录后反复弹出「账号从别处登录，请输入密码重新登录」（同账号互踢，疑有并行会话在用同一账号），脚本自愈重登后再次被踢，业务页始终没渲染出来。
> 但**更硬的证据已经拿到**：ql361 的单据公共模块源码 `desktop/application/BillOperation.js`（§7.1 的 `getstatusforbilloperation` 能力集），这是**架构级**证据，比截图更能说明问题。

### 10.2 复现命令
```bash
cd i:/AI-Ready
PYTHONIOENCODING=utf-8 python tools/audit-bill-button-gating.py
PYTHONIOENCODING=utf-8 python tools/audit-detail-integrity.py
PYTHONIOENCODING=utf-8 python tools/verify-sync-completeness.py
PYTHONIOENCODING=utf-8 python tools/audit-backend-status-guard.py --domain erp-sales
PYTHONIOENCODING=utf-8 python tools/erp-login.py
MSYS_NO_PATHCONV=1 PYTHONIOENCODING=utf-8 python tools/erp-api.py DELETE /erp/sale/outbound/<已过账id> --raw   # 复现 405
NODE_PATH="i:/AI-Ready/frontend/node_modules" node tools/ql361-sale-outbound-lock-probe.cjs
```

### 10.3 检查覆盖度声明
- **已覆盖**：销售（含出库单逐状态矩阵）、采购、仓储/WMS/库内作业、财务、配送 DMS、CRM、质量、商城部分、系统设置（按钮层）、全站列表页机械扫描、主表↔明细数据完整性、同步字段完整性。
- **未逐页覆盖**（子代理明确列出）：`views/wms/{inventory,location,move,pick,putaway,ship}` 为空目录（真实页面在 `wh/`）；营销活动类多数页面（活动配置无单据状态机）；`crm/customer*`、`mall/*` 的 11 个页面、部分详情子组件。
- **未做**：生产环境数据核对（本次全部基于 devdb）；性能与并发压测；权限矩阵复测（另见 `PERMISSION_MODEL_RESEARCH_20260927.md`）。

### 10.4 一句话总结
**用户看到的"已过账单据上过账按钮还在"，只是冰山一角。真正的问题有两层：**
1. **表层**：全站 30+ 处按钮没有按状态门控、10+ 处删除接口服务端零校验、多处删除不级联 → 已过账数据可被改/删（部分已产生孤儿数据）。
2. **结构层**：按钮可用性没有单一来源——ql361 用**服务端 `can*` 能力集**统一驱动，本系统把它复制成了 300+ 个页面里的 `status === x` 判断。补 `v-if` 只能治标。


---

## 十一、2026-10-06 复测（本报告多数条目已过时，以本节为准）

用同一扫描器（`tools/audit-bill-button-gating.py`）在**当前树**重跑，结果与本报告正文差异很大，
说明正文的现状列已过时（上一次复测见 `docs/audit-20260930/16-修复进度.md`）：

| 指标 | 报告正文 | 2026-10-06 实测 |
|---|---|---|
| actionCell 内按钮总数 | 728 | **725** |
| 完整条件链为空 | 132 | **128** |
| ① 流程类无条件 | 5 页 | **2 页** |

### 11.1 流程类：已收敛到 2 页，且都是"可接受"

- `admin/data/sync/index.vue`「执行」——数据同步任务，无单据状态机；
- `set/accounting-period/index.vue`——按钮文案随 `status` 反转的双态切换。

报告正文点名的 `sales/outbound`（P0「审核」）、`sales/order-center`「发货」、`analytics/pending-approval`「审核」
**已不再是无条件按钮**。其中 `sales/outbound` 已改为：文案"查看"与行为一致 + 修改/删除由服务端
`GET /status-machine` 能力集驱动（`canDo()`），即**该页已是"单一来源"的正例样板**。

### 11.2 CRUD 类：18 页 / 33 按钮，但绝大多数**不该改**

其中档案/主数据页（`system/dict|position`、`dms/channel|rider|route`、`md/*`、`agreement/term-option`、
`admin/data/backup|sync`、`quality/standard`、`purchase/price-track` 等）无"已过账"语义，
删除/修改随时可用属业界常态（约束应由后端"被引用保护"承担）。`md/product-price` 页面**没有 status 字段**。

### 11.3 真正待判定的只剩 4 页（均需产品/状态机确认，**不要猜着补 v-if**）

| 页面 | 无条件按钮 | 待确认的问题 |
|---|---|---|
| `views/dispatch/dispatch-order/index.vue` | 删除 | 同页「取消」限 `status∈[0,1]`，删除是否也该限？已派单/已签收可否删？ |
| `views/workflow/designer/index.vue` | 删除 | 已发布/有在途实例的流程定义可否删？ |
| `views/set/initial-finance/index.vue` | 删除、编辑 | 目标年度关账后，期初记录是否还允许改删？ |
| `views/md/product-price/index.vue` | 修改、删除 | 价格有"生效/审批"语义，但页面无 status 字段——语义落在哪里？ |

> 提醒：本仓 **`status` 语义逐表不同**（甚至同名字段"0=启用"vs"1=启用"相反）。补门控前必须先确认
> 该表 status 的取值含义，否则会做出"给客户档案加过账门控"式的错判。

### 11.4 2026-10-06 续：4 页已全部定性（2 修 / 2 无需改）

按对标文档逐页核对（详见 `docs/reports/module-map-and-tenant-ignore-audit-20261006.md` §三）：

- `dispatch-order` 删除：文档《配送单开发文档》§5.2-7「仅 0/1/7 可删」⇒ **已修**（前端补 `v-if`；后端本有枚举守卫）；
- `initial-finance` 编辑/删除：文档《财务期初开发文档》「该年度存在任一开启期间即可编辑」⇒ **已修**（`:disabled="!yearEditable"` + tooltip）；
- `product-price`：文档 4 子标签全文**无 status/审批/生效**（"审批"是另一页）⇒ **无需改**；
- `workflow/designer`：删除的权威守卫是「有实例引用→400」（后端 `WorkflowController.java:168` 已实现），**非状态门控** ⇒ **无需改**。
