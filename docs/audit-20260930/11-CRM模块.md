# CRM 模块 · 单据状态 × 操作可用性检查报告

- **检查日期**：2026-09-30
- **检查范围**：`frontend/apps/pc-admin/src/views/crm/` 下 18 个页面（contract/form、contract/index、contract-approval/index、customer/form、customer/index、customer-analysis/index、customer-follow/index、customer-grade/index、customer-pool/index、funnel/index、lead/form、lead/index、lead-convert/index、opportunity/form、opportunity/index、opportunity-stage/index、quotation/form、quotation/index）；后端 `backend/crm` 的 Customer / CustomerLead / CustomerOpportunity / CustomerPool / CustomerFollowUp / Contract / Quotation 七组 Controller+ServiceImpl（只读，未修改任何代码）
- **检查方式**：静态阅读前端页面 + 后端 Controller/ServiceImpl
- **分级**：P0=会丢数据/状态错乱；P1=破坏一致性/有后门/用户必撞上；P2=入口不严/点了报错

## 一、模块概览

CRM 是本系统独有域（ql361 无 CRM），有 5 套状态机：

| 实体 | 状态字段 | 值域 | 门控载体 |
|---|---|---|---|
| 商机 CustomerOpportunity | `status` | 1 跟进中 / 2 赢单 / 3 输单 | 阶段 1-5 独立列 |
| 线索 CustomerLead | `leadStatus` + `convertedCustomerId` | 0 新线索 / 1 跟进中 / 2 已转化 / 3 已关闭 | 转化动作 |
| 合同 Contract | `status` | 0 草稿…10 已取消（11 态，`ContractStatus.java:4-14`） | 单级审批 |
| 报价单 Quotation | `status` | 0 草稿…8 已取消（`QuotationStatus`） | 单级审批 + 发送/接受/转单 |
| 客户池 CustomerPool | `status` | AVAILABLE / CLAIMED / RETURNED / EXPIRED | 领取/退回 |

**系统性结论（最重要）**：`crm/` 下 5 个表单页（lead/form、opportunity/form、contract/form、customer/form、quotation/form）中，**只有 `quotation/form.vue` 实现了只读门控**（自建 `editable`）；其余 4 页完全没有锁定机制。全模块**零处使用** `useBillForm` 的 `lockWhen` / `isLocked`（组件 `useBillForm.ts:63`），且 `useBasicForm.ts` 里根本没有 `lockWhen` 参数（grep 仅见 `mode`，`useBasicForm.ts:14-38`），即线索/商机/合同/客户表单页连「接线只读」的接口都不存在。

## 二、有状态流转的页面逐页核查

### 页面：views/crm/opportunity/index.vue → 后端 CustomerOpportunityController
- 状态机：`status` 1/2/3；阶段 `opportunityStage` 1-5；看板拖拽与「移动」弹窗共用 `PUT /{id}/stage`。
- 列表页按钮：
  - 查看 `opportunity/index.vue:302-309`（无条件，合理）；
  - **编辑** `:310-322`（`v-permission="'crm:opportunity:edit'"`，**无任何状态条件**）；
  - **移动阶段** `:323-335`（同上，无状态条件，仅 `handleMove` 内 `:1725-1735` 用 `isDraggable` 提示拒绝）；
  - 转订单 `:336-349`（`v-if="Number(record.opportunityStage) === 5"`，且 `handleConvert:1901-1908` 是 `Modal.info` 说明桩，不写库）；
  - 「更多」下拉 `:350-375`：**「关闭商机」菜单项无 `v-if`**（`:367-372`），对赢单/输单行同样可点。
  - 看板卡片「编辑/移动」`:254-267` 同样无条件。
- 表单页：列表页「编辑」打开的是页内 `FullScreenDetail` 弹窗（`:584-783`），无只读态、页脚永远是「保存」；独立路由表单 `crm/opportunity/form.vue` 用 `useBasicForm`（`:105-109`），页脚保存按钮无条件渲染（`:23-29`），状态类字段不在表单（`:9` 注释说明 status 只由 /win、/lose 改写），但金额/概率/赢单原因/输单原因均可改。
- 后端：`PUT /{id}`（`CustomerOpportunityController.java:71-75`）直接 `updateById`，无状态校验；`DELETE /{id}` `:80-82`、`DELETE /batch` `removeBatchByIds` `:87-89` 均无校验；`loseOpportunity`（`CustomerOpportunityServiceImpl.java:189-204`）**不校验当前是否已赢单**；`updateStage`（`:135-164`）对 `status==3`（输单）回拖阶段时**不清 status**（`:155-158` 只处理 `status==2`），可把一条输单商机直接拖到阶段 5 而变成赢单（`:149-154`）。
- 问题：
  - [P1] 已赢单商机可被「更多 → 关闭商机」改判为输单：前端菜单无门控（`opportunity/index.vue:367-372`），后端 `loseOpportunity` 无终态校验（`CustomerOpportunityServiceImpl.java:189-204`），`actualAmount` 保留而 `status/statusDesc` 被覆盖。
  - [P1] 已赢单/已输单商机列表仍显示可点的「编辑」「移动阶段」（`:310-335`），编辑弹窗无只读（`:584-783`），`PUT /{id}` 无状态校验（`CustomerOpportunityController.java:71-75`）。
  - [P2] 后端 `DELETE /batch` 用 `removeBatchByIds` 直删（`:87-89`），前端无删除入口 → 纯后门。
  - [P2] 输单商机回拖阶段仍保持 `status=3` 而 `opportunityStage` 变 1-4，阶段与状态自相矛盾（`CustomerOpportunityServiceImpl.java:135-164`）。

### 页面：views/crm/opportunity-stage/index.vue → 同上
- 列表页按钮：推进 `:204-211`（`:disabled="!isActive(record) || !record.opportunityStage || Number(record.opportunityStage) >= 5"`）、赢单 `:212-219`（`:disabled="!isActive(record)"`）、输单 `:220-228`（同）。`isActive` 定义在 `:370-373`（`status !== 2 && status !== 3`）。
- 结论：**本页门控齐备**，是模块内正面样例；但挡不住「整行按钮」以外的后门（同上的后端缺口）。

### 页面：views/crm/lead/index.vue + lead/form.vue → 后端 CustomerLeadController
- 状态机：`leadStatus` 0/1/2/3，转化以 `convertedCustomerId/convertedTime` 为准（列表 `:465-469`）。
- 列表页按钮（`lead/index.vue`）：
  - **修改** `:297-304`（`v-permission`，**无状态门控**）；
  - **删除** `:305-318`（`a-popconfirm`，**无状态门控**）；
  - 分配 `:319-326`（无状态门控）；
  - 转化 `:327-335`（`v-if="canConvert(record)"`，`:472-476` 排除已转化与已关闭 —— 这条是好的）。
  - 工具栏「批量分配」`:46-54` /「批量转化」`:55-63` 只按勾选数 disabled；`handleBatchConvert:809-844` 会先过滤 `canConvert`（正确）；`handleAssignConfirm:754-786` 不过滤状态（已转化/已关闭线索可被重新分配）。
- 表单页：`lead/form.vue` 用 `useBasicForm`（`:148-152`），页脚「保存/提交」无条件渲染（`:41-58`），且表单含 `leadStatus` 下拉（`:136-144`，可选「新线索/跟进中/已转化/已关闭」）→ 已转化线索可被手工改回「跟进中」。
- 后端：`PUT /{id}`（`CustomerLeadController.java:70-74`）直接 `updateById`，无校验；`DELETE /{id}` `:79-81`、`DELETE /batch` `removeBatchByIds` `:86-88` 直删，无校验、无级联；`convertToCustomer`（`CustomerLeadServiceImpl.java:102-145`）**有**重复转化校验（`:108-110` 判 `convertedCustomerId != null`），这一点是好的。
- 问题：
  - [P1] 已转化线索仍可「修改/删除/分配」（`lead/index.vue:297-326`），后端 `PUT/DELETE` 无校验（`CustomerLeadController.java:70-88`）→ 转化产生的客户已落库，线索行被改状态或直接删掉，形成「客户存在但来源线索消失」。
  - [P1] 线索删除不级联：`CustomerFollowUp.leadId`、`CustomerOpportunity.leadId` 变孤儿（`CustomerLeadController.java:79-88` 无级联代码，跟进/商机表也未做引用校验）。
  - [P2] `lead/form.vue` 无只读门控（`useBasicForm` 不支持 `lockWhen`），已转化线索可手工改回「跟进中」（`:136-144`）。

### 页面：views/crm/quotation/index.vue + form.vue → 后端 QuotationController
- 状态机：0 草稿 / 1 待审批 / 2 已审批 / 3 已发送 / 4 已接受 / 5 已拒绝 / 6 已过期 / 7 已转订单 / 8 已取消（`:844-854`）。
- 列表页按钮（`quotation/index.vue:338-461`）：查看（无条件）、编辑 `v-if="record.status === 0"` `:351-359`、提交审批 `status===0` `:360-367`、审批通过 `status===1` `:368-375`、发送 `status===2` `:376-384`、标记已接受 `status===3` `:385-392`、转订单 `status===4` `:393-401`；「更多」里拒绝 `status===1` `:412-417`、客户拒绝 `status===3` `:418-423`、复制（无条件，合理）、版本历史（无条件）、取消 `v-if="record.status !== 7 && record.status !== 8"` `:430-435`、删除 `v-if="record.status === 0"` `:440-446`。
  - **工具栏「批量删除」`:45-53` 只有 `:disabled="selectedIds.size === 0"`，无状态门控**；`handleBatchDelete:1454-1473` 不再过滤状态。
- 表单页：`quotation/form.vue` 自建 `editable = computed(() => !form.id || Number(form.status) === 0)`（`:1021`），并据此 `:disabled="!editable"`（`:45,51,237…476`）、`:view-mode="!editable"`（`:499`）、明细增删 `v-if="editable"`（`:505-629`）、快捷键守卫（`:1790-1808`）→ **本页是全模块唯一接线完整的只读门控**。
- 后端：状态机校验齐全（`QuotationServiceImpl.submitForApproval:257-268`、`approve:272-286`、`reject:290-304`、`sendToCustomer:308-322`、`markAccepted:326-340`、`markRejected:344-358`、`convertToOrder:362-382`、`cancel:435-447`、`updateQuotation:227-253` 均校验前置状态）；但 `QuotationController.java:258-269` 的 `DELETE /{id}`（`removeById`）与 `DELETE /batch`（`removeBatchByIds`）**无状态校验**，且**不删除 `quotation_item` 明细**（只有 `updateQuotation:237-250` 才删旧明细）。
- 问题：
  - [P1] 「批量删除」可删任意状态报价单（含已接受 status=4、已转订单 status=7）：前端 `:45-53` 无状态门控 + 后端 `QuotationController.java:264-269` 无校验 → 已转订单的报价单被清掉后，销售订单失去来源；
  - [P1] 删除不级联明细：`quotation_item.quotation_id` 成孤儿（后端仅 `removeById/removeBatchByIds`，`QuotationController.java:258-269`），且报价单「金额/明细」随之不可追溯。

### 页面：views/crm/contract/index.vue + contract/form.vue + contract-approval/index.vue → 后端 ContractController
- 状态机：`ContractStatus` 0 草稿 / 1 待审批 / 2 已审批 / 3 待签署 / 4 已签署 / 5 生效中 / 6 执行中 / 7 已完成 / 8 已终止 / 9 已过期 / 10 已取消（`ContractStatus.java:4-14`）。
- 列表页按钮（`contract/index.vue`）：查看 `:297-309`（无条件）、打印 `:310-317`、提交审批 `v-if="Number(record.status) === 0"` `:318-331`、编辑 `status === 0` `:332-345`、审批 `status === 1` `:346-359`、签订 `status === 2 || status === 3` `:360-373`、**终止 `v-if="Number(record.status) >= 5"` `:374-387`**。
- 表单页：`contract/form.vue` 自持 `formData`（未用 `useBasicForm`，`:170-175`），无 `lockWhen`/只读态；`status` 仅 `disabled` 回显（`:150-152`）；页脚保存无条件。
- 审批页：`contract-approval/index.vue:212-249` 按 `status===1` 出「通过/驳回」、`status===0` 出「提交审批」、其余显示「—」→ **门控齐备**。
- 后端：`updateContract:157-168`（仅草稿可改）、`submitForApproval:172-183`（仅草稿）、`approve:187-201`（仅待审批）、`reject:205-216`（仅待审批）、`sign:220-234`（仅已审批/待签署）、`makeEffective:238-251`（仅已签署）、`cancel:283-295`（生效中/执行中不可取消）均有校验；但 `complete:253-264`、`terminate:268-279`、`renew:299-308`、`updateExecutionProgress:334-348` **无任何状态校验**；`ContractController.java:209-213` `DELETE /batch` 用 `removeBatchByIds`，无校验、不级联 clause/attachment/payment/change 四张子表。
- 问题：
  - [P2] 「终止」按钮对已完成(7)/已终止(8)/已过期(9)/已取消(10) 合同同样显示（`contract/index.vue:375` 只判 `>= 5`），后端 `terminate` 无状态校验（`ContractServiceImpl.java:268-279`）→ 已完成合同可被改成「已终止」，已完成/终止痕迹被覆盖。
  - [P2] `complete`/`renew` 无状态校验（`:253-264,299-308`）：任意状态（含已终止、已取消）可被置为「已完成」或改结束日期。
  - [P2] `DELETE /batch` 直删且不级联（`ContractController.java:209-213`）：条款/附件/付款计划/变更记录全部变孤儿；前端无入口（后门）。
  - [P2] `contract/form.vue` 无只读锁定：非草稿合同可填完表单再提交，靠后端 `:162-164` 抛 400 兜底（用户填完才被拒）；列表编辑按钮已用 `status===0` 挡住主路径，仅 URL 直达可绕过。

### 页面：views/crm/customer/index.vue + customer/form.vue → 后端 CustomerController
- 状态机：`Customer.status`（1 正常 / 0 已入公海，见 `CustomerPoolServiceImpl.java:103,124,157`）；**无编辑类状态门控**。
- 列表页按钮：查看 `:411-425`、编辑 `:426-440`、跟进 `:441-455`（均无条件）、「更多 → 删除」`:478-483`（**无条件**）；工具栏「批量删除」`:86-89` + `handleBatchDelete:1374-1381` 只判勾选数。
- 后端：`PUT /{id}` `:74-79` 直接 `updateById`；`DELETE /{id}` `:81-86` `removeById`、`DELETE /batch` `:88-93` `removeBatchByIds`，均无校验、不级联；另有 `PUT /{id}/status`（`:150-161`）把 `@RequestParam Integer status` **原样写入**，无值域/迁移校验。
- 问题：
  - [P1] 客户删除无门控且不级联：`CustomerController.java:81-93` 直删，`crm_opportunity/crm_quotation/crm_contract/crm_follow_up/crm_customer_pool` 全部留下悬空 `customer_id`（同模块 `ContractServiceImpl` 等均未做删除前引用检查）。
  - [P2] 已「入公海（status=0）」的客户仍可被删除、编辑（`customer/index.vue:426-483` 无条件），公海池记录变成指向不存在客户的脏数据。

### 页面：views/crm/customer-pool/index.vue → 后端 CustomerPoolController
- 状态机：AVAILABLE / CLAIMED / RETURNED / EXPIRED。
- 列表页按钮：`v-if="record.status === 1"` 领取 `:195-203`、`v-if="record.status === 1 || record.status === 2"` 退回 `:204-218`，其余显示「-」。
- 后端：`claimFromPool:110-131` 校验 `AVAILABLE` 并同步 `customer.status=1`；`returnToPool:131-160` 同步 `status=0`；`autoRecovery:178-209` 有「已挂池跳过」幂等守卫。
- 结论：**门控齐备，未发现问题**。

### 页面：views/crm/lead-convert/index.vue
- 列表页按钮：转化 `v-if="canConvert(record)"` `:254-262`，否则显示「已转化」标签；批量转化 `:38-46` → `handleBatchConvert`。
- 结论：**门控齐备**（复用与 lead/index 相同的 `canConvert`）。

### 页面：views/crm/customer-follow/index.vue → 后端 CustomerFollowUpController
- 跟进流水记录，无状态字段；行内无操作按钮（操作仅工具栏新增/刷新/打印/导出 `:20-65`）；后端 `PUT /{id}`、`DELETE /{id}`（`CustomerFollowUpController.java:61-75`）为常规 CRUD。
- 结论：**无状态机、无需门控**（但删除跟进记录无审计，属产品取舍）。

### 页面：views/crm/customer-grade/index.vue、customer-analysis/index.vue、funnel/index.vue
- 等级配置（`openLevelModal:174-181`，配置类 CRUD）、客户分析（纯前端聚合只读，页面自述后端无 `/statistics` 端点）、漏斗图（只读图表 `:75-102`）。
- 结论：**无状态机、无需门控**。

## 三、问题清单（表格）

| 级别 | 问题 | 证据 | 建议 |
|---|---|---|---|
| P1 | 已赢单商机可被「关闭商机」改判输单（前端菜单无门控 + 后端无终态校验） | `crm/opportunity/index.vue:367-372`；`CustomerOpportunityServiceImpl.java:189-204` | 菜单项加 `v-if="Number(record.status) === 1"`；`loseOpportunity` 前置校验 status 非终态 |
| P1 | 终态商机仍显示可点「编辑/移动阶段」，编辑弹窗可提交 | `crm/opportunity/index.vue:310-335`；`CustomerOpportunityController.java:71-75` | 按钮加状态门控；`PUT` 校验 status、终态禁用 |
| P1 | 报价单「批量删除」无状态门控，可删已接受/已转订单报价单；后端直删且不删明细 | `crm/quotation/index.vue:45-53,1454-1473`；`QuotationController.java:264-269` | 批量删除前过滤 `status===0`；后端校验状态并级联删 `quotation_item` |
| P1 | 线索已转化仍可改/删/分配；删除不级联跟进与商机 | `crm/lead/index.vue:297-326`；`CustomerLeadController.java:70-88` | 已转化线索禁用改/删；删除前处理引用或改逻辑删除 + 保留客户来源 |
| P1 | CRM 客户删除/批量删除无门控、不级联，产生大量悬空外键 | `crm/customer/index.vue:86-89,478-483`；`CustomerController.java:81-93` | 删除前校验在途合同/报价/商机；改为停用而非物理删 |
| P2 | 合同「终止」对已完成/已终止/已过期/已取消显示；后端 `terminate/complete/renew` 无状态校验 | `crm/contract/index.vue:374-387`；`ContractServiceImpl.java:253-279,299-308` | 按钮按「生效中/执行中」精确门控；后端补状态前置校验 |
| P2 | 合同 `DELETE /batch` 用 `removeBatchByIds` 直删，条款/附件/付款计划/变更全留孤儿 | `ContractController.java:209-213` | 删除前校验子表引用，或改「取消/终止」语义 |
| P2 | 商机 `DELETE /batch` 直删（前端无入口，后门） | `CustomerOpportunityController.java:87-89` | 同上 |
| P2 | 输单商机回拖阶段不清 status，阶段与状态矛盾；可经 `/stage` 把输单改赢单 | `CustomerOpportunityServiceImpl.java:135-164` | 终态商机拒绝 `updateStage`；或统一由 status 派生阶段 |
| P2 | 商机/线索/合同/客户 4 个表单页无只读锁定（未接 `lockWhen`，`useBasicForm` 也不支持） | `useBillForm.ts:63`；`useBasicForm.ts:14-38`；`crm/opportunity/form.vue:23-29,105-109`；`crm/lead/form.vue:41-58,148-152`；`crm/contract/form.vue:170-175` | 给 `useBasicForm` 补 `lockWhen`；页面按状态传 `mode='view'` 并隐藏页脚 |
| P2 | 线索已转化仍可手工改回「跟进中」 | `crm/lead/form.vue:136-144` | 编辑态禁用/隐藏 `leadStatus` |
| P2 | CRM 客户状态变更端点无值域/迁移校验，可写入任意整数 | `CustomerController.java:150-161` | 校验 status 值域（0/1）与迁移方向 |

## 四、确认「无状态机、无需门控」的页面（明确列出）
- `crm/customer-follow/index.vue`（跟进流水，行内无操作按钮）
- `crm/customer-grade/index.vue`（客户等级主数据配置）
- `crm/customer-analysis/index.vue`（只读分析，前端聚合）
- `crm/funnel/index.vue`（只读漏斗图）
- `crm/customer/form.vue`（客户主数据，无编辑类状态；但删除入口另见上表 P1）

## 五、未覆盖清单
- `crm/customer/form.vue` 的字段级提交体未逐字段核对（本次只确认其无只读门控）。
- 后端 `CustomerController.java:150-161` 的 `PUT /{id}/status` 端点未在前端找到调用方（其自身问题已列入问题清单）。
- `crm/opportunity/index.vue` 统计视图的 4 张卡片口径未核（与状态门控无关）。
- 未运行接口实测；所有「必然 400/403」类结论均来自 Controller/ServiceImpl 的静态分支。

## 六、共性观察
1. **前端「批量」入口是门控重灾区**：单行按钮普遍写了 `v-if="record.status === …"`，但工具栏的「批量删除/批量分配」只判勾选数（`quotation/index.vue:45-53`、`customer/index.vue:86`、`lead/index.vue:46-63`），等于给同类操作留了一条绕过路径。
2. **模板方法已存在但未被使用**：`useBillForm.ts:55-63` 明确写了 `lockWhen → isLocked → mode='view'` 的标准接法，CRM 5 个表单页无一采用；`useBasicForm` 反而连参数都没有。建议先补 composable 能力，再逐页接线。
3. **后端「动作端点」普遍有校验、「CRUD 端点」普遍没有**：quotation/contract 的审批/发送动作都校验了前置状态，但同一个 Controller 里的 `DELETE /batch` 一律 `removeBatchByIds` 直删（`CustomerLeadController:86-88`、`CustomerOpportunityController:87-89`、`ContractController:209-213`、`QuotationController:264-269`、`CustomerController:88-93`），构成本模块最集中的后门。
4. **删除不级联**在 CRM 全域成立（线索→跟进/商机、报价→明细、合同→4 张子表、客户→5 张子表），且这些子表都没有反向引用校验，删一次就留下永久孤儿行。
