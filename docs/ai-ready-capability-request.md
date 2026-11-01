# 企智连 × Wex 对接能力清单（对外）

> 对应：`ai-ready-requirements-20261021.md`
> 日期：2026-11-01　｜　接口版本：标准 ERP 接口（`/api/...`）
> 定位：**AI 只是“不需要人类前端界面的同事”，不是另一套系统。** AI 与人类共用同一套账号、角色、权限、租户和业务接口；不另建 AI 专用业务系统。
> 对话、理解客户、选工具、编排、话术都在 Wex。AI 以**普通操作员账号**登录，权限与普通用户完全一致。

## 0. 架构决定（2026-11-01）

- **同一套系统**：AI 操作员就是普通操作员，同一张 `sys_user`、同一套角色/权限/租户/数据范围；唯一区别是不需要人类前端，登录入口免图形验证码。
- **同一套接口**：业务调用一律走人类同款标准接口（`/api/erp/...`、`/api/dms/...` 等）；不维护 AI 专用业务接口。
- `/api/integration/v1` 只保留**登录**和**能力清单**（`ai-manifest`/`ai-guide`）两个薄壳；现有业务路径为过渡形态，清单切换完成后删除。
- **外部单号统一用标准字段**：销售订单 `thirdPartyOrderNo`，退货/换货 `thirdPartyNo`；不再使用 AI 专用的 `source` 前缀。
- **重复创建返回已有单据**（幂等 200），不报唯一键冲突。
- **外链同步是单号真源**：本系统新开单遇到已存在的同步单号时顺延到下一个可用号；如果同步后来覆盖同号本地单，以同步数据为准——**整单覆盖，含明细**（先按主表 ID 删除原明细，再写入同步明细）。
- 未开放/无权限的能力必须如实报错并转人工；禁止本地模拟或声称已完成。

---

## 1. 我们提供什么

| 项 | 内容 |
|---|---|
| 联调 base URL | 待填（HTTPS） |
| 登录（AI 操作员） | `POST /api/integration/v1/auth/login`，body：`{"username":"...","password":"...","tenantId":...}`，返回 token + `manifest_url` + `guide_url`（均为相对路径）；这是唯一的 AI 专属入口 |
| 业务调用 | 与人类同款标准接口（`/api/erp/...`、`/api/dms/...` 等），不另建 AI 专用业务接口 |
| 能力发现 | `GET /api/integration/v1/ai-manifest`（按账号权限过滤）、`GET /api/integration/v1/ai-guide`（Markdown） |
| 登录（普通用户） | `POST /api/user/login`（AI 账号也可用，但不会返回能力清单入口） |
| 调用方式 | `Authorization: Bearer <token>` |
| 接口文档 | 《AI 调用手册-20261021.md》（随本清单提供） |
| 账号/密码 | 由用户转交；**不要**写进文档或聊天 |
| 开发者入口 | 以《AI 调用手册》为准；生产环境不开放 Swagger |

> AI 账号由租户管理员在现有「用户管理」中创建、打开「AI 操作员」开关并分配角色；
> **一个租户可以有多个 AI 操作员**，每个账号独立密码、角色和会话；
> **用户名全局唯一**（跨租户也不能重名）；AI 不自助注册、不自助改密。
> 权限与普通用户完全一致，能力清单只反映该账号实际拥有的权限。

---

## 2. 能力勾选（对应你们第 2 节）

| # | 能力 | 现状 | 说明 |
|---:|---|---|---|
| 1 | 登录 / 会话 | **已有** | AI 账号用 `/api/integration/v1/auth/login`；登录后读 `ai-manifest`/`ai-guide`；同一账号默认单会话 |
| 2 | 商品查询（精确 SKU） | **已有** | `GET /products?sku=` |
| 3 | 商品搜索（名称/关键词/条码/品牌） | **已有** | `GET /products?keyword=`；名称/编码/条码/品牌/SKU 模糊匹配 |
| 4 | 商品规格/包装/单位 | **部分** | 返回 `spec`/`unit`/`barcode`/`image_url`；多单位换算与整件包装明细暂未单独下发 |
| 5 | 库存查询 | **已有** | `GET /stock?sku=&warehouse_id=`；多仓汇总 |
| 6 | 价格查询（单价） | **已有** | `GET /prices?sku=&customer_id=`；客户协议价/等级价优先 |
| 7 | 整件价/数量阶梯价/报价 | **部分** | `/prices` 与 `/orders/quote` 按数量走服务端取价；整件价/多单位包装的展示字段暂未单独下发 |
| 8 | 客户查询（手机号/编码/ID） | **已有** | `GET /customers?phone=|customer_code=|customer_id=` |
| 8b | 客户建档 | **已有（需权限）** | `POST /partners/customers`，`party_code` 幂等；审核/授信仍人工 |
| 9 | 销售订单创建（草稿） | **已有** | `POST /orders`；外部单号幂等 |
| 10 | 订单提交/取消/修改 | **部分** | 提交 `POST /orders/{id}/submit`、取消 `POST /orders/{id}/cancel` 已有（需权限）；**修改没有**，建议取消后重建 |
| 11 | 订单查询/状态 | **已有** | 按外部单号/ERP 单号回查 |
| 12 | 售后/退货/换货 | **已有（草稿）** | 创建退货申请单/换货单并回查；审批、收货、退款由 ERP 人工完成 |
| 13 | 工单/投诉/人工接管 | **已有** | `POST /handoffs` 建反馈工单，`GET /handoffs` 回查；处理仍人工 |
| 14 | 配送调度/运单/轨迹 | **已有（只读）** | `GET /delivery/tasks`、`/delivery/tasks/{id}`、`/delivery/tasks/{id}/tracking`；调度写操作未开放 |
| 15 | 采购询价/采购单/到货 | **已有（只读）** | 询价/报价/采购单/入库查询已开放；采购下单仍人工 |
| 15b | 供应商查询 | **已有（只读）** | `GET /partners/suppliers` |
| 16 | 支付/发票/物流/仓储 | **部分（只读）** | 收款/付款/发票/仓库/物流公司查询已开放（发票按租户隔离）；支付链接、开票、仓储作业未开放 |
| 16b | 对账单 | **已有（只读）** | `GET /finance/reconciliations`；创建/修改对账仍人工 |

---

## 3. P0 开单闭环（现在就能对接）

```
登录 → 客户查询 → 商品搜索/精确 SKU → 库存 → 单价
     → 报价（含促销/券/运费/总额 + 信用是否足够）
     → 创建订单草稿 → 回查状态 → （有权限时）提交/取消
```

对应接口：

| 动作 | 接口 | 权限 |
|---|---|---|
| 登录 | `POST /api/user/login` | — |
| 客户查询 | `GET /customers` | `md:customer:list` |
| 商品搜索 | `GET /products?keyword=` | `erp:product:list` |
| 库存 | `GET /stock` | `stock:detail` |
| 单价 | `GET /prices` | `erp:product:view` |
| 报价 | `POST /orders/quote` | `sale:order:create` |
| 创建草稿 | `POST /orders` | `sale:order:create` |
| 回查 | `GET /orders/by-external-id/{id}` | `sale:order:view` |
| 状态 | `GET /orders/{id}/status` | `sale:order:view` |
| 提交（可选） | `POST /orders/{id}/submit` | `sale:order:submit` |
| 取消（可选） | `POST /orders/{id}/cancel` | `sale:order:cancel` |

售后（P1，已可用草稿）：

| 动作 | 接口 | 权限 |
|---|---|---|
| 创建退货申请 | `POST /after-sales/returns` | `sale:return:create` |
| 查退货 | `GET /after-sales/returns/by-external-id/{id}` | `sale:return:detail` |
| 创建换货 | `POST /after-sales/exchanges` | `sale:exchange:create` |
| 查换货 | `GET /after-sales/exchanges/by-external-id/{id}` | `sale:exchange:detail` |

扩展能力（只读为主）：

| 动作 | 接口 | 权限 |
|---|---|---|
| 客户建档 | `POST /partners/customers` | `md:customer:create` |
| 供应商查询 | `GET /partners/suppliers` | `supplier:list` |
| 物流公司查询 | `GET /partners/logistics` | `party:view` |
| 仓库列表 | `GET /warehouses` | `wms:warehouse:view` |
| 创建人工接管 | `POST /handoffs` | 登录即可 |
| 回查人工接管 | `GET /handoffs`、`GET /handoffs/{id}` | `system:feedback:list/detail` |
| 采购询价/报价/采购单/入库 | `GET /purchase/inquiries`、`/purchase/quotes`、`/purchase/orders`、`/purchase/inbounds` | `purchase:*:list/detail` |
| 配送任务/轨迹 | `GET /delivery/tasks`、`/delivery/tasks/{id}/tracking` | `dms:task:*`、`dms:tracking:detail` |
| 收款/付款/发票/对账 | `GET /finance/receipts`、`/finance/payments`、`/finance/invoices`、`/finance/reconciliations` | `finance:*`、`invoice:view` |

---

## 4. 权限与数据范围

基础角色（至少）：

```
erp:product:list
erp:product:view
stock:detail
md:customer:list
sale:order:create
sale:order:view
```

按需追加：

```
sale:order:submit
sale:order:cancel
sale:return:create
sale:return:detail
sale:exchange:create
sale:exchange:detail
```

扩展能力按业务场景追加（不授予则对应接口 403）：

```
# 客户/主数据
md:customer:create
supplier:list
party:view
wms:warehouse:view

# 人工接管
system:feedback:list
system:feedback:detail

# 采购只读
purchase:inquiry:list
purchase:inquiry:detail
purchase:quote:detail
purchase:order:list
purchase:order:detail
purchase:inbound:list
purchase:inbound:detail

# 配送只读
dms:task:list
dms:task:detail
dms:tracking:detail

# 财务只读
finance:receipt:list
finance:payment:list
invoice:view
finance:reconciliation:view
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
- [ ] `ai-manifest` 只返回该账号有权限的能力；
- [ ] 未勾选 AI 的账号调 AI 登录返回 403；
- [ ] 账号的订单/售后数据范围设为「仅本人」；
- [ ] 已有可用于联调的 3 个商品 SKU、1 个客户、1 个仓库（不需要新建测试数据）；
- [ ] 密码通过安全渠道转交，不写进文档/聊天；
- [ ] 联调联系人 + 可部署窗口；
- [ ] 双方确认使用 `X-Request-Id` 做对账。

详细字段、示例、错误码、幂等与状态映射见《AI 调用手册-20261021.md》。
