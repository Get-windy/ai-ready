# ERP（AI-Ready）接口需求清单

| 项 | 值 |
|---|---|
| 提出方 | we-x（渠道接入 / 执行层） |
| 接收方 | AI-Ready ERP 研发 |
| 日期 | 2026-11-02 |
| 依据 | `docs/we-x-ai-ready-manual.md`、2026-11-02 实测日志与真实库统计 |
| 边界 | **ERP 是商品、库存、价格、客户、订单、账务的唯一真相；we-x 不重复建这些能力。** |

> 本文只列 we-x 在“接单执行”中**必须依赖 ERP、但当前缺失或语义不清**的接口。
> 不要求 ERP 做渠道接入、消息存储、客户沟通、提醒；这些是 we-x 的职责。

---

## 0. 为什么提这些需求

当前 we-x 已经能接消息、识别要货、生成订单草稿，但真实数据卡在三处：

| 现象 | 实测证据 | 影响 |
|---|---|---|
| 商品模糊搜索不可用 | 日志反复出现 `ERP /api/erp/product/page 未按 keyword=火腿肠 过滤；本次候选作废，转人工` | 客户说品名时无法得到可信 SKU，接单断在第一公里 |
| 订单创建后回查 404 | 本地 3 张单 `external_no` 有值，`order.by_external_id` 返回 404 | 状态无法同步，客户收不到“已接单/已发货” |
| 创建响应缺 ERP 内部单号 | we-x `orders` 表只能保存 `external_no`，没有 `erp_order_id` | 无法用 `order.status` 查状态，只能靠外部单号猜 |
| 状态/库存错误语义不清 | 无库存返回 `HTTP 200 + code 500`；商品接口不按 keyword 过滤 | 调用方无法区分“没货/没找到/参数错”，只能转人工 |

---

## 1. P0：商品关键词搜索（当前最阻塞）

### 问题

手册已定义 `product.search`，但 `/api/erp/product/page` 当前不按 `keyword` 过滤。we-x 只能拿到一页全量商品再做包含过滤，候选不可靠；生产上只能按 SKU/条码查或转人工。

### 需求

`GET /api/erp/product/page`

| 参数 | 必填 | 说明 |
|---|---|---|
| `pageNum` | 是 | 从 1 开始 |
| `pageSize` | 是 | 建议上限 50 |
| `keyword` | 否 | 按标准名 / 条码 / 品牌 / 规格模糊匹配；空才返回全量 |
| `status` | 否 | `1` = 启用；停用商品默认不返回 |

响应：

```json
{
  "code": 200,
  "data": {
    "items": [
      {
        "product_id": 2111045527876399104,
        "sku": "77618544",
        "product_code": "P0001",
        "product_name": "火腿肠 1.8kg",
        "spec": "1.8kg/袋",
        "unit": "袋",
        "barcode": "6900000000000",
        "brand": "示例品牌",
        "status": "1"
      }
    ],
    "page": 1,
    "size": 20,
    "total": 1
  },
  "request_id": "..."
}
```

要求：

1. `keyword` 对 `product_name / barcode / brand / spec` 做 OR 模糊匹配；
2. 排序：精确匹配 > 前缀匹配 > 包含匹配；
3. 只返回 `status=1`（除非显式传其他 status）；
4. 无结果返回 `items=[]`、`total=0`，不要返回全量；
5. 不要返回与 keyword 无关的商品来“凑页”。

### 验收

```bash
# 只返回火腿肠相关
curl "$BASE/api/erp/product/page?pageNum=1&pageSize=20&keyword=火腿肠&status=1"

# 不存在的词必须为空
curl "$BASE/api/erp/product/page?pageNum=1&pageSize=20&keyword=不存在的商品xyz"
# 期望 data.items == [], data.total == 0
```

---

## 2. P0：客户查询与稳定 customer_id

### 问题

we-x 需要把微信/企微会话映射到 ERP 客户，但当前客户查询只按 ID/编码/手机号精确查；名称模糊查询、重名候选、信用字段的语义需要明确。

### 需求

`GET /api/erp/md/customer/page`

| 参数 | 必填 | 说明 |
|---|---|---|
| `keyword` | 否 | 客户名称模糊 |
| `customer_id` | 否 | 精确 |
| `customer_code` | 否 | 精确 |
| `phone` | 否 | 精确 |
| `pageNum/pageSize` | 是 | 分页 |

返回字段至少：

```json
{
  "customer_id": 2104228493089542145,
  "customer_name": "肃州区某某餐饮店",
  "customer_code": "C0001",
  "phone": "138****0000",
  "credit_limit": 10000,
  "available_credit": 8000,
  "status": "1"
}
```

要求：

1. `customer_id` 全局稳定、可长期作为 we-x 的映射锚点；
2. 名称/手机号/编码支持模糊或精确查询；
3. 重名/多候选时返回多条，不要自动选第一条；
4. 查不到返回 `items=[]`，不要返回 500。

### 验收

- 按名称“皇朝”能返回候选列表；
- 按手机号能返回唯一客户；
- 重名客户返回多条，调用方自行让客户确认。

---

## 3. P0：订单创建返回 erp_order_id，且回查可用

### 问题

we-x 创建订单后只拿到 `external_no`；用 `order.by_external_id` 回查 404，无法进入 `order.status`，状态永远停在“已提交”。

### 需求 3.1：创建响应必须带 ERP 内部单号

`POST /api/erp/sale/order`

请求（与现有一致）：

```json
{
  "thirdPartyOrderNo": "wex-order-123",
  "source": "WEX",
  "customerId": 2104228493089542145,
  "items": [{"sku": "77618544", "quantity": "5"}],
  "remark": "we-x 代客下单"
}
```

响应必须包含：

```json
{
  "erpOrderId": 2117062668918063105,
  "orderNo": "SO202611020001",
  "status": "DRAFT",
  "total": 123.45,
  "createdAt": "2026-11-02 09:14:06"
}
```

要求：

1. `erpOrderId` 必须返回，且可用于 `GET /api/erp/sale/order/{erpOrderId}/status`；
2. `orderNo` 是业务单号，可与 `erpOrderId` 不同；
3. 金额由 ERP 计算，we-x 不自己算；
4. 幂等：同一 `source + thirdPartyOrderNo` 重复 POST，返回原单，建议带 `idempotent: true`，不要报唯一键冲突。

### 需求 3.2：按外部单号回查必须能查到刚创建的单

`GET /api/erp/sale/order/by-third-party-no/{thirdPartyOrderNo}?source=WEX`

要求：

1. 与创建时写入的 `thirdPartyOrderNo` 完全一致；
2. 明确存储格式（是 `WEX:wex-order-123` 还是 `wex-order-123`），并在文档中写死；
3. 查不到返回 404 + `ORDER_NOT_FOUND`，不要返回空 200；
4. 刚创建后立即可查（避免事务可见性导致 404）。

### 需求 3.3：按 ERP 单号查状态

`GET /api/erp/sale/order/{erpOrderId}/status`

返回：

```json
{
  "erpOrderId": 2117062668918063105,
  "orderNo": "SO202611020001",
  "thirdPartyOrderNo": "wex-order-123",
  "statusCode": "DRAFT",
  "statusName": "草稿",
  "paid": false,
  "shipped": false,
  "delivered": false,
  "cancelled": false,
  "updatedAt": "2026-11-02 09:14:06"
}
```

要求：

1. 状态枚举固定为：`DRAFT / SUBMITTED / CONFIRMED / SHIPPED / COMPLETED / CANCELLED`（或给出等价映射表）；
2. 没有物流信息时返回 `null`，不要编造；
3. 幂等、可重复查询。

### 验收

1. `POST /orders` 拿到 `erpOrderId`；
2. 用 `erpOrderId` 调 `order.status` 能查到同一单；
3. 用 `thirdPartyOrderNo` 调 `by-third-party-no` 能查到同一单；
4. 重复 POST 同一 `thirdPartyOrderNo` 不新增订单；
5. 上述三步在创建后 1 分钟内全部可用。

---

## 4. P0：订单状态变更通知（webhook 或增量查询）

### 问题

we-x 不应自己维护订单状态机。现在只能轮询 `order.status`，且 404 后无法判断是“没建单”还是“同步延迟”。

### 需求（二选一，优先 A）

**A. Webhook**

状态变化时，ERP 主动 POST 到 we-x：

```json
{
  "event": "order.status_changed",
  "erpOrderId": 2117062668918063105,
  "orderNo": "SO202611020001",
  "thirdPartyOrderNo": "wex-order-123",
  "statusCode": "SHIPPED",
  "statusName": "已发货",
  "occurredAt": "2026-11-02 15:20:00",
  "logistics": {"company": "顺丰", "trackingNo": "SF123"}
}
```

要求：签名校验、失败重试、幂等（同一 `erpOrderId + statusCode + occurredAt` 只算一次）。

**B. 增量查询**

`GET /api/erp/sale/order/changes?since=2026-11-02T00:00:00&pageNum=1&pageSize=100`

返回自 `since` 之后状态变化的订单列表，字段同上。

### 验收

状态变更后 1 分钟内，we-x 能通过 webhook 或增量接口拿到；重复通知不重复处理。

---

## 5. P1：客户最近订单 / 常用商品（“老样子”）

### 问题

客户说“老样子/和上次一样/照旧”，we-x 目前只能从聊天里猜。手册边界也要求 we-x 不建商品映射。最合适的来源是 ERP 的客户历史订单。

### 需求

二选一：

**A. 客户最近订单**

`GET /api/erp/sale/order/page?customerId=<id>&pageNum=1&pageSize=20`

**B. 客户常用商品**

`GET /api/erp/md/customer/{customerId}/frequent-products?limit=20`

返回字段至少：

```json
{
  "product_id": 2111045527876399104,
  "sku": "77618544",
  "product_name": "火腿肠 1.8kg",
  "spec": "1.8kg/袋",
  "unit": "袋",
  "last_qty": "5",
  "last_price": 23.5,
  "order_count": 12,
  "last_order_at": "2026-10-28 10:12:00"
}
```

要求：

1. 按客户维度返回最近订单/常用商品；
2. 没有历史返回空数组，不要编造；
3. we-x 只用它做“上次订单”候选，最终仍要客户/业务员确认。

### 验收

给定一个真实客户，返回最近 20 单或常用商品；无历史客户返回空。

---

## 6. P1：库存 / 价格的错误语义

### 问题

- 商品无库存行时 ERP 返回 `HTTP 200 + code 500`（“该产品暂无库存记录”），调用方无法区分“没货”和“接口故障”；
- 价格缺失时同样需要明确语义。

### 需求

1. `stock.query`：
   - SKU 存在但无库存行：`found=true`、`available_quantity=0`，HTTP 200；
   - SKU 不存在：`PRODUCT_NOT_FOUND`；
   - 接口故障：HTTP 5xx + 明确 code。
2. `price.query`：
   - 无价格：`found=false`、`price=null`，HTTP 200；
   - 客户专属价/促销价要能区分字段。
3. 统一错误码（建议）：

| code | 场景 |
|---|---|
| `PRODUCT_NOT_FOUND` | 商品/SKU 不存在 |
| `STOCK_EMPTY` | 商品存在但可用库存为 0 |
| `PRICE_NOT_FOUND` | 商品存在但未配置价格 |
| `CUSTOMER_NOT_FOUND` | 客户不存在 |
| `ORDER_STATE_INVALID` | 当前状态不允许操作 |
| `DUPLICATE_ORDER` | 幂等重复（附原单 ID） |
| `TENANT_REQUIRED` | 多租户需指定企业 |
| `RATE_LIMITED` | 触发限流 |

### 验收

用三个场景验证：有库存、无库存、无价格；调用方能只靠 `code` 分支，不需要解析中文 message。

---

## 7. P1：到货 / 入库数据

### 问题

we-x 的到货通知需要“哪个商品到货、到什么仓、什么时间”，目前只能靠本地手工记录，容易过期。ERP 应作为到货真相。

### 需求

`GET /api/erp/stock/arrival/page?dateFrom=&dateTo=&keyword=&pageNum=&pageSize=`

返回：

```json
{
  "product_id": 2111045527876399104,
  "sku": "77618544",
  "product_name": "火腿肠 1.8kg",
  "qty": "100",
  "unit": "袋",
  "warehouse": "兰州仓",
  "arrivalAt": "2026-11-02 08:30:00",
  "sourceNo": "RK202611020001"
}
```

要求：按日期/商品/仓库筛选；只读；无数据返回空。

### 验收

按当天日期能查到到货记录；按商品名能筛选。

---

## 8. P1：客户外部身份映射（可选）

### 问题

we-x 需要把企微 `external_userid`、微信 `wxid`、手机号映射到 ERP `customer_id`。当前靠 we-x 本地 `erp_customer_map` 维护。

### 需求（二选一）

**A. ERP 支持外部 ID 查询**

`GET /api/erp/md/customer/by-external?channel=wecom&external_userid=...`

或

**B. ERP 保证 `customer_id` 稳定 + 支持手机号/名称查询**

we-x 继续维护 `erp_customer_map`，但 ERP 必须保证：
- `customer_id` 不随改名/换手机号变化；
- 手机号/名称能查到同一客户。

### 验收

同一客户在企微/微信两个渠道，最终能落到同一个 `customer_id`。

---

## 9. P2：报价与限流规范

### 9.1 报价

`POST /api/erp/sale/order/quote` 返回：

```json
{
  "items": [{"sku": "...", "unitPrice": 23.5, "lineTotal": 117.5}],
  "promotion": 0,
  "shipping": 0,
  "total": 117.5,
  "creditOk": true,
  "availableCredit": 8000
}
```

要求：报价金额与随后 `order.create` 的金额一致；`creditOk=false` 仍可报价，但 we-x 会转人工/审批。

### 9.2 限流与重试

- 建议按租户限制：查询 60 次/分钟，写操作 20 次/分钟；
- 触发时返回 `429 + Retry-After` + `RATE_LIMITED`；
- 所有响应带 `request_id`，便于联调排查；
- 幂等接口重复调用不产生副作用。

---

## 10. we-x 不需要 ERP 做的事

为了避免重复建设，明确边界：

- 不需要 ERP 做微信/企微/钉钉的渠道接入；
- 不需要 ERP 存聊天消息、做提醒、做客户沟通；
- 不需要 ERP 提供 AI 话术/画像/需求分析（这些由 WoJing / we-x 侧处理）；
- we-x 不会在本地重建商品目录、客户主数据、订单状态机；本地只保留：
  - 渠道身份 ↔ ERP `customer_id` 映射；
  - 订单执行台账（`thirdPartyOrderNo`、`erpOrderId`、幂等键、回执）；
  - 消息上下文与审计。

---

## 11. 联调顺序与验收清单

| 顺序 | 内容 | 验收 |
|---|---|---|
| 1 | 商品 keyword 搜索 | `keyword=火腿肠` 只返回相关；不存在词返回空 |
| 2 | 客户查询 | 名称/手机号/编码能查；重名返回多条 |
| 3 | 订单 create 返回 `erpOrderId` | 创建后可用 `order.status` 查到 |
| 4 | `by-third-party-no` 修复 | 创建后能按外部单号查到 |
| 5 | 订单状态/增量通知 | 状态变更 1 分钟内可见 |
| 6 | 客户常用商品/最近订单 | “老样子”能带出上次订单 |
| 7 | 库存/价格错误语义 | 无库存/无价格可区分，不返回 500 |
| 8 | 到货/入库查询 | 按日期/商品能查到到货 |
| 9 | 外部 ID 映射（可选） | 同一客户跨渠道落到同一 customer_id |

### 最小联调样例

```bash
# 1. 登录拿 token（略）
# 2. 商品搜索
curl "$BASE/api/erp/product/page?pageNum=1&pageSize=10&keyword=火腿肠&status=1"

# 3. 客户查询
curl "$BASE/api/erp/md/customer/page?keyword=皇朝&pageNum=1&pageSize=10"

# 4. 创建订单
curl -X POST "$BASE/api/erp/sale/order" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"thirdPartyOrderNo":"wex-order-test-1","source":"WEX","customerId":123,"items":[{"sku":"77618544","quantity":"5"}]}'

# 5. 用返回的 erpOrderId 查状态
curl "$BASE/api/erp/sale/order/<erpOrderId>/status"

# 6. 按外部单号回查
curl "$BASE/api/erp/sale/order/by-third-party-no/wex-order-test-1?source=WEX"
```

---

## 12. 需要 ERP 侧确认的问题

1. `/products?keyword=` 能否按本清单实现？预计排期？
2. `order.create` 返回 `erpOrderId` 是否已有字段，只是 we-x 未取？
3. `by-third-party-no` 的存储格式是 `WEX:wex-order-N` 还是 `wex-order-N`？当前 404 是否因为这个？
4. 订单状态变更是否有 webhook/事件？没有的话能否提供 `changes?since=` 增量接口？
5. 客户常用商品/最近订单是否已有接口？没有的话能否提供？
6. 到货/入库数据是否已有查询接口？
7. 是否有企微/微信外部 ID 映射能力？没有的话 we-x 继续维护映射表，ERP 只需保证 `customer_id` 稳定。
