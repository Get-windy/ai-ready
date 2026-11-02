# 企智连 × 外部 AI 对接说明（标准接口版）

> 对应：`ai-ready-requirements-20261021.md`
> 日期：2026-11-01
> 定位：**AI 只是“不需要人类前端界面的同事”，不是另一套系统。** AI 与人类共用同一套账号、角色、权限、租户和标准接口。

---

## 0. 一句话接入

```
登录 → 读取 ai-manifest 能力清单 → 按清单调用标准接口
```

- 清单是唯一事实源：`GET /api/integration/v1/ai-manifest`。
- 清单按账号权限过滤；换一个外部 AI 系统登录同一账号，读同一份清单即可。
- 不要硬编码接口路径，不要另建一套 AI 专用接口。

### 0.1 发现入口（登录前，匿名）

```http
GET /.well-known/agent-card.json
```

A2A 风格 Agent Card：服务名、描述、认证方式、技能分组，以及 `capabilityDiscovery`（登录、能力清单、指南地址）。外部 AI 可以先读卡再登录，也可以直接登录后从响应里拿同样的入口。

> 如果网关拦了 `/.well-known/`，用备用地址 `GET /api/integration/v1/agent-card`（内容相同）。
> 同一 AI 账号默认单会话：重复登录会顶掉旧 Token；并发 worker 请使用不同的 AI 操作员账号。

登录响应会额外返回：

```json
{
  "capability_protocol": "mcp-like/v1",
  "agent_card_url": "/.well-known/agent-card.json",
  "capability_manifest_url": "/api/integration/v1/ai-manifest",
  "capability_guide_url": "/api/integration/v1/ai-guide"
}
```

---

## 1. 我们提供什么

| 项 | 内容 |
|---|---|
| 联调 base URL | 待填（HTTPS） |
| 发现入口（匿名） | `GET /.well-known/agent-card.json`（A2A 风格 Agent Card） |
| 登录（AI 操作员） | `POST /api/integration/v1/auth/login`，body `{"username","password"}` |
| 能力清单 | `GET /api/integration/v1/ai-manifest`（机器可读）、`GET /api/integration/v1/ai-guide`（Markdown） |
| 业务接口 | 标准接口（`/api/erp/...`、`/api/dms/...` 等），`path` 为绝对路径 |
| 认证 | `Authorization: Bearer <token>` |
| 详细字段/示例 | 《AI 调用手册-20261021.md》 |
| 账号/密码 | 由集成方通过安全渠道转交；**不要**写进文档或聊天 |

> AI 账号由租户管理员在现有「用户管理」中创建、打开「AI 操作员」开关并分配角色。
> 权限与普通用户完全一致；能力清单只反映该账号实际拥有的权限。

---

## 2. 能力范围

> 下列为标准接口全集；实际可用能力以登录后 `ai-manifest` 返回的 `operations` 为准。
> 没有对应权限的能力不会出现在清单里。

### 2.1 核心开单闭环

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 客户查询 | `GET /api/erp/md/customer/page` | `md:customer:list` |
| 商品按 SKU 查询 | `GET /api/erp/product/by-sku/{sku}` | `erp:product:view` |
| 库存查询 | `GET /api/erp/stock/by-product/{productId}` | `stock:detail` |
| 服务端取价 | `GET /api/erp/pricing/resolve` | `pricing:price:view` |
| 报价（不落单） | `POST /api/erp/sale/order/quote` | `sale:order:create` |
| 创建订单草稿（幂等） | `POST /api/erp/sale/order` | `sale:order:create` |
| 按外部单号回查 | `GET /api/erp/sale/order/by-third-party-no/{thirdPartyOrderNo}?source=WEX` | `sale:order:detail` |
| 订单详情 | `GET /api/erp/sale/order/{id}` | `sale:order:detail` |
| 订单状态 | `GET /api/erp/sale/order/{id}/status` | `sale:order:detail` |
| 增量状态查询 | `GET /api/erp/sale/order/changes?since=&pageNum=&pageSize=` | `sale:order:list` |
| 客户常用商品 | `GET /api/erp/md/customer/{id}/frequent-products?limit=20` | `md:customer:list` |
| 提交审批 | `POST /api/erp/sale/order/{id}/submit` | `sale:order:submit` |
| 取消订单 | `POST /api/erp/sale/order/{id}/cancel` | `sale:order:cancel` |

### 2.2 售后

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 创建退货申请单（幂等） | `POST /api/erp/sale/return` | `sale:return:create` |
| 按外部单号回查退货 | `GET /api/erp/sale/return/by-third-party-no/{thirdPartyNo}` | `sale:return:detail` |
| 创建换货单（幂等） | `POST /api/erp/sale/exchange` | `sale:exchange:create` |
| 按外部单号回查换货 | `GET /api/erp/sale/exchange/by-third-party-no/{thirdPartyNo}` | `sale:exchange:detail` |

### 2.3 主数据 / 人工接管

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 客户建档 | `POST /api/erp/md/customer` | `md:customer:create` |
| 仓库列表 | `GET /api/wms/warehouse/list-all` | `wms:warehouse:view` |
| 供应商分页 | `POST /api/supplier/page` | `supplier:list` |
| 物流公司查询 | `GET /api/erp/party/search?partyType=3` | `party:view` |
| 创建人工接管/投诉 | `POST /api/feedback/submit` | 登录即可 |
| 人工接管列表/详情 | `GET /api/feedback/list`、`/{id}` | `system:feedback:list/detail` |

### 2.4 采购 / 配送（只读）

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 询价单分页/详情 | `GET /api/erp/purchase/inquiry/page`、`/{id}` | `purchase:inquiry:list/detail` |
| 询价报价 | `GET /api/erp/purchase/quote/inquiry/{inquiryId}` | `purchase:quote:detail` |
| 采购单分页/详情 | `GET /api/erp/purchase/order/page`、`/{id}` | `purchase:order:list/detail` |
| 入库单分页/详情 | `GET /api/erp/purchase/inbound/page`、`/{id}` | `purchase:inbound:list/detail` |
| 配送任务分页/详情 | `GET /api/dms/task/page`、`/{id}` | `dms:task:list/detail` |
| 配送轨迹 | `GET /api/dms/tracking/task-vo/{taskId}` | `dms:tracking:detail` |

### 2.5 财务

| 能力 | 标准接口 | 权限 |
|---|---|---|
| 收款单分页/详情 | `GET /api/erp/receipt/page`、`/{id}` | `finance:receipt:list/detail` |
| 创建收款单 | `POST /api/erp/receipt` | `finance:receipt:create` |
| 从订单创建收款单 | `POST /api/erp/receipt/from-order/{orderId}` | `finance:receipt:create` |
| 提交收款单 | `POST /api/erp/receipt/{id}/submit` | `finance:receipt:submit` |
| 付款单分页 | `GET /api/erp/payment/page` | `finance:payment:list` |
| 发票查询 | `GET /api/erp/invoice/query` | `invoice:view` |
| 对账单列表 | `POST /api/erp/finance/reconciliation/list` | `finance:reconciliation:view` |

---

## 3. 幂等与外部单号

- 销售订单：`thirdPartyOrderNo`
- 退货/换货：`thirdPartyNo`
- 重复提交同一外部单号：返回已有单据，不重复落库。
- 查询同样按外部单号：`by-third-party-no/{no}`。
- 外部单号请使用调用方自己的稳定单号，不要用时间戳/随机数。
- **存储格式**：`third_party_order_no` 原样保存传入值，不自动拼接 `source:`；
  历史数据若为 `<source>:<no>`，回查时带 `?source=WEX` 兼容。
- 创建订单响应返回 `erpOrderId/orderNo/statusCode/statusName/total/createdAt/idempotent`，
  `items` 每行可传 `productId` 或 `sku`。

---

## 4. 权限与数据范围建议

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
sale:order:list          # 增量状态查询 /changes
purchase:inbound:list    # 到货/入库查询（按需）
```

> 到货/入库单默认只看本人经手；若 AI 需要看到采购员创建的单据，再按需追加
> `doc:view-others`（非草稿）与 `doc:draft:view-others`（草稿）。
> 这两个是**同一套单据数据权限**，不是 AI 专用权限，授权后对其他单据同样生效。

> **预置角色（V11.680.0 / V11.681.0）**：已新增 **接单员（`ORDER_TAKER`）**，人类接单员与
> AI 操作员共用。该角色包含接单闭环所需的 18 个权限码：
>
> ```
> erp:product:list  erp:product:view  stock:detail  pricing:price:view
> md:customer:list  md:customer:detail
> sale:order:create  sale:order:detail  sale:order:list
> purchase:inbound:list  purchase:inbound:detail
> wms:warehouse:view
> supplier:list  party:view
> dms:task:list  dms:task:detail  dms:tracking:detail
> doc:view-others
> ```
>
> 含 `doc:view-others`（用于查看到货单），不含审批、收付款、删除、商品/客户写操作。
> 现有租户由 V11.680.0 直接创建，新租户由 `TenantRoleInitializer` 自动复制。
>
> `system:feedback:list/detail` **没有**加进该角色：它们归属 system 模块（平台专属），
> 租户级预置角色不得持有；人工接管创建走 `POST /api/feedback/submit`，登录即可。
>
> 若不允许查看他人单据，从该角色移除 `doc:view-others` 即可；到货单默认由采购员创建，
> 移除后将看不到采购员的入库单。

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

## 5. 暂未开放（请转人工或后续排期）

- 订单修改（可取消后重建）；
- 售后审批/完成/退款；
- 配送调度写操作（派单/改派/取消）；
- 采购下单、付款、开票、对账的写操作（查询已开放）；
- 支付链接、发票文件/附件、仓储作业；
- 多单位换算与整件包装明细；
- 主动 webhook 推送（当前用单笔状态查询 + `/changes` 增量轮询，不再要求全量刷单）。

> 以上不是权限问题，是接口尚未开放。请勿用其他接口拼凑或编造结果。

---

## 6. 联调前 checklist

- [ ] 联调 base URL（HTTPS）已填写；
- [ ] AI 账号已创建、开启「AI 操作员」并分配角色；
- [ ] 登录返回 `token`、`manifest_url`、`guide_url`；
- [ ] `ai-manifest` 只返回该账号有权限的能力，且 `path` 为标准接口绝对路径；
- [ ] 未开启 AI 的账号调用 AI 登录返回 403；
- [ ] 订单/售后数据范围按需设为「仅本人」；
- [ ] 已准备联调用的商品 SKU、客户、仓库；
- [ ] 密码通过安全渠道转交，不写进文档/聊天；
- [ ] 双方确认使用 `X-Request-Id` 做对账。

详细字段、示例、错误码、幂等与分页说明见《AI 调用手册-20261021.md》。
