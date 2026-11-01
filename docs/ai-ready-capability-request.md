# 企智连 × Wex 对接能力清单（标准接口版）

> 对应：`ai-ready-requirements-20261021.md`
> 日期：2026-11-01
> 定位：**AI 只是“不需要人类前端界面的同事”，不是另一套系统。** AI 与人类共用同一套账号、角色、权限、租户和业务接口；不另建 AI 专用业务系统。

---

## 0. 架构决定

- **同一套系统**：AI 操作员就是普通操作员，同一张 `sys_user`、同一套角色/权限/租户/数据范围。
- **同一套接口**：业务调用一律走标准接口（`/api/erp/...`、`/api/dms/...` 等）；不维护 AI 专用业务接口。
- **只有两个 AI 薄壳**：登录（免图形验证码）和能力清单（`ai-manifest`/`ai-guide`）。
- **外部单号统一标准字段**：销售订单 `thirdPartyOrderNo`，退货/换货 `thirdPartyNo`。
- **重复创建返回已有单据**（幂等 200）。
- **外链同步是单号真源**：同步单号与本系统新开单号重复时，本系统新单顺延；同步后来覆盖同号本地单时，以同步数据为准（整单覆盖，含明细）。
- 未开放/无权限的能力必须如实报错并转人工；禁止本地模拟或声称已完成。

---

## 1. 我们提供什么

| 项 | 内容 |
|---|---|
| 联调 base URL | 待填（HTTPS） |
| 登录（AI 操作员） | `POST /api/integration/v1/auth/login`，body `{"username","password"}`；返回 token + `manifest_url` + `guide_url` |
| 业务调用 | 标准接口（`/api/erp/...`、`/api/dms/...` 等），path 为绝对路径 |
| 能力发现 | `GET /api/integration/v1/ai-manifest`（按账号权限过滤）、`GET /api/integration/v1/ai-guide` |
| 登录（普通用户） | `POST /api/user/login`（AI 账号也可用，但不会返回能力清单入口） |
| 调用方式 | `Authorization: Bearer <token>` |
| 接口文档 | 《AI 调用手册-20261021.md》 |
| 账号/密码 | 由用户转交；**不要**写进文档或聊天 |

> AI 账号由租户管理员在现有「用户管理」中创建、打开「AI 操作员」开关并分配角色。
> 权限与普通用户完全一致，能力清单只反映该账号实际拥有的权限。

---

## 2. 能力清单（标准接口）

### 2.1 商品 / 库存 / 价格

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 商品分页 | `GET /api/erp/product/page` | `erp:product:list` |
| 按商品编码取商品 | `GET /api/erp/product/by-code/{productCode}` | `erp:product:view` |
| 按 SKU 取商品 | `GET /api/erp/product/by-sku/{sku}` | `erp:product:view` |
| 按商品查库存 | `GET /api/erp/stock/by-product/{productId}` | `stock:detail` |
| 服务端取价 | `GET /api/erp/pricing/resolve` | `pricing:price:view` |

### 2.2 客户

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 客户分页/搜索 | `GET /api/erp/md/customer/page` | `md:customer:list` |
| 客户详情 | `GET /api/erp/md/customer/{id}` | `md:customer:detail` |
| 客户建档 | `POST /api/erp/md/customer` | `md:customer:create` |

### 2.3 销售订单

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 报价（算价，不落单） | `POST /api/erp/sale/order/quote` | `sale:order:create` |
| 创建订单（草稿，幂等） | `POST /api/erp/sale/order` | `sale:order:create` |
| 按外部单号回查 | `GET /api/erp/sale/order/by-third-party-no/{thirdPartyOrderNo}` | `sale:order:detail` |
| 订单详情/状态 | `GET /api/erp/sale/order/{id}` | `sale:order:detail` |
| 提交审批 | `POST /api/erp/sale/order/{id}/submit` | `sale:order:submit` |
| 取消订单 | `POST /api/erp/sale/order/{id}/cancel` | `sale:order:cancel` |

### 2.4 售后

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 创建退货申请单（幂等） | `POST /api/erp/sale/return` | `sale:return:create` |
| 按外部单号回查退货 | `GET /api/erp/sale/return/by-third-party-no/{thirdPartyNo}` | `sale:return:detail` |
| 退货详情 | `GET /api/erp/sale/return/{id}` | `sale:return:detail` |
| 创建换货单（幂等） | `POST /api/erp/sale/exchange` | `sale:exchange:create` |
| 按外部单号回查换货 | `GET /api/erp/sale/exchange/by-third-party-no/{thirdPartyNo}` | `sale:exchange:detail` |
| 换货详情 | `GET /api/erp/sale/exchange/{id}` | `sale:exchange:detail` |

> 退货请求体：`thirdPartyNo`、`sourceOrder?`、`customerName?`、`items[{productId, returnQuantity, reason?, remark?}]`。
> 换货请求体：`thirdPartyNo`、`originalOrderNo?`/`originalOrderId?`、`customerName?`、`inWarehouseId?`、`outWarehouseId?`、`items[{warehouseType:1|2, productId, quantity, remark?}]`。

### 2.5 主数据 / 人工接管

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 仓库列表 | `GET /api/wms/warehouse/list-all` | `wms:warehouse:view` |
| 供应商分页 | `POST /api/supplier/page`，body `{pageNum,pageSize,keyword}` | `supplier:list` |
| 物流公司查询 | `GET /api/erp/party/search?partyType=3` | `party:view` |
| 创建人工接管/投诉 | `POST /api/feedback/submit`，body `{title,content?,type?,priority?,contactInfo?,module?}` | 登录即可 |
| 人工接管列表 | `GET /api/feedback/list?page=&pageSize=` | `system:feedback:list` |
| 人工接管详情 | `GET /api/feedback/{id}` | `system:feedback:detail` |

### 2.6 采购 / 配送（只读）

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 询价单分页/详情 | `GET /api/erp/purchase/inquiry/page`、`/{id}` | `purchase:inquiry:list/detail` |
| 询价报价 | `GET /api/erp/purchase/quote/inquiry/{inquiryId}` | `purchase:quote:detail` |
| 采购单分页/详情 | `GET /api/erp/purchase/order/page`、`/{id}` | `purchase:order:list/detail` |
| 入库单分页/详情 | `GET /api/erp/purchase/inbound/page`、`/{id}` | `purchase:inbound:list/detail` |
| 配送任务分页/详情 | `GET /api/dms/task/page`、`/{id}` | `dms:task:list/detail` |
| 配送轨迹 | `GET /api/dms/tracking/task-vo/{taskId}` | `dms:tracking:detail` |

### 2.7 财务

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 收款单分页/详情 | `GET /api/erp/receipt/page`、`/{id}` | `finance:receipt:list/detail` |
| 创建收款单 | `POST /api/erp/receipt` | `finance:receipt:create` |
| 从订单创建收款单 | `POST /api/erp/receipt/from-order/{orderId}` | `finance:receipt:create` |
| 提交收款单 | `POST /api/erp/receipt/{id}/submit` | `finance:receipt:submit` |
| 付款单分页 | `GET /api/erp/payment/page` | `finance:payment:list` |
| 发票查询 | `GET /api/erp/invoice/query` | `invoice:view` |
| 对账单列表 | `POST /api/erp/finance/reconciliation/list`，body `{reconciliationType,targetId,status,startDateStart,startDateEnd,endDateStart,endDateEnd,pageNum,pageSize}` | `finance:reconciliation:view` |

> **分页参数按控制器而异**：商品/客户/收款/付款/采购询价/入库用 `pageNum/pageSize`；
> 采购单/配送任务用 `current/size`；发票用 `page/size`（`page` 从 0 起）。

---

## 3. P0 开单闭环

```
登录 → 客户查询 → 商品按 SKU 取 productId → 库存 → 取价
     → 报价（含促销/券/运费/总额 + 信用是否足够）
     → 创建订单草稿（thirdPartyOrderNo 幂等）
     → 按外部单号回查 → （有权限时）提交/取消
```

| 动作 | 标准接口 | 权限 |
|---|---|---|
| 登录 | `POST /api/integration/v1/auth/login` | — |
| 客户查询 | `GET /api/erp/md/customer/page` | `md:customer:list` |
| 商品 | `GET /api/erp/product/by-sku/{sku}` | `erp:product:view` |
| 库存 | `GET /api/erp/stock/by-product/{productId}` | `stock:detail` |
| 取价 | `GET /api/erp/pricing/resolve` | `pricing:price:view` |
| 报价 | `POST /api/erp/sale/order/quote` | `sale:order:create` |
| 创建草稿 | `POST /api/erp/sale/order` | `sale:order:create` |
| 回查 | `GET /api/erp/sale/order/by-third-party-no/{thirdPartyOrderNo}` | `sale:order:detail` |
| 详情/状态 | `GET /api/erp/sale/order/{id}` | `sale:order:detail` |
| 提交（可选） | `POST /api/erp/sale/order/{id}/submit` | `sale:order:submit` |
| 取消（可选） | `POST /api/erp/sale/order/{id}/cancel` | `sale:order:cancel` |

---

## 4. 权限与数据范围

基础角色（至少）：

```
erp:product:list
erp:product:view
stock:detail
pricing:price:view
md:customer:list
md:customer:detail
sale:order:create
sale:order:detail
```

按需追加：

```
sale:order:submit
sale:order:cancel
sale:return:create
sale:return:detail
sale:exchange:create
sale:exchange:detail
finance:receipt:create
finance:receipt:submit
```

建议数据范围：

- 订单/售后：**仅本人**（AI 只能看自己创建的单）；
- 商品/库存/客户：**全部**（按租户）；
- 手机号/授信/欠款按 `sys_field_permission` 脱敏，AI 与普通用户一致。

---

## 5. 暂未开放（请 Wex 转人工或后续排期）

- 订单修改（可取消后重建）；
- 售后审批/完成/退款；
- 配送调度写操作（派单/改派/取消）；
- 采购下单、付款、开票、对账的写操作（查询已开放）；
- 支付链接、发票文件/附件、仓储作业；
- 多单位换算与整件包装明细；
- 状态事件/增量推送（当前用单笔回查 + 轮询）。

> 以上不是权限问题，是接口尚未开放。请勿用其他接口拼凑或编造结果。

---

## 6. 联调前请确认

- [ ] 联调 base URL（HTTPS）；
- [ ] 租户管理员已创建账号、打开「AI 操作员」开关，并分配上述权限；
- [ ] AI 登录返回 `token`、`manifest_url`、`guide_url`；
- [ ] `ai-manifest` 只返回该账号有权限的能力，且 `path` 为标准接口绝对路径；
- [ ] 未勾选 AI 的账号调 AI 登录返回 403；
- [ ] 账号的订单/售后数据范围设为「仅本人」；
- [ ] 已有可用于联调的 3 个商品 SKU、1 个客户、1 个仓库；
- [ ] 密码通过安全渠道转交，不写进文档/聊天；
- [ ] 联调联系人 + 可部署窗口；
- [ ] 双方确认使用 `X-Request-Id` 做对账。

详细字段、示例、错误码、幂等与状态映射见《AI 调用手册-20261021.md》。
