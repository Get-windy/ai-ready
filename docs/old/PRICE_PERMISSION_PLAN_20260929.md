# 价格与敏感信息权限 · 改造方案（2026-09-29）

> 起因：2026-09-29 用户反馈「权限配置操作复杂但覆盖不足，比如不给某个角色某个等级价格查看、调价，好像做不到」。
> 本文给出**根因取证**与**分阶段改法**。展示层（聚合入口）已在本次做完，见 §5；
> 需要动实体注解与权限种子的部分**待拍板后执行**（见 §7）。

---

## 1. 结论先行

「不给某角色看某一级价格」这件事，**机制已经齐备，缺的是三处接线**：

| 环节 | 现状 |
|---|---|
| 数据模型 | 价格等级是**列**（`grade_price_1..8` / `price_level1..8`），天然就是字段级权限的粒度 |
| 字段级权限引擎 | 齐全：`sys_field_permission(role_id, target_table, target_field, visible, mask_type)` + 读写双闸 + 前端配置面板 |
| 价格字段的注解 | **0 个**（全仓只有 13 个字段打了 `@DataMask*`，都在 `Party` / `HrEmployee` 上） |
| Map 直出旁路 | **62 处 / 6 文件**，不走实体序列化，打注解也拦不住 |
| 前端字段字典 | 只收录 `biz_party` / `hr_employee`，价格字段选不到 |

所以「配了不生效」不是设计缺失，是**最后一公里没接**。

---

## 2. 取证：价格字段到底长什么样

### 2.1 价格等级 = 列（不是行）

| 位置 | 载体 | 证据 |
|---|---|---|
| 商品单位 | `erp_product_unit.grade_price_1..8` → `ProductUnit.gradePrice1..8` | `backend/erp/erp-stock/.../entity/ProductUnit.java:85-106` |
| 商品 | `erp_product.price_level1..8` | `V10.0.0__Create_Sale_PreOrder_Tables.sql:204-211` |
| 单据明细 | 多张明细表都有 `price_level1..8` | `V10.0.0`、`V11.0.1__Add_Sale_Return_Doc_Item_Full_Fields.sql:70-77` |
| 单据明细（昵称列） | 8 个昵称列：`restaurant / canteen / outRestaurant / vipSelf / largeGroup / vipLevel1 / vipLevel2 / specialCustomer` | `V9.52.0__Add_SaleOrder_Item_PriceGrade_Booleans.sql`、`V11.17.0`、`V11.44.0`；前端定义见 `frontend/apps/pc-admin/src/.../priceLevelConfig.ts` |
| 行表（两套） | `erp_product_grade_price`、`erp_customer_grade_price` | `ProductGradePrice.java` / `CustomerGradePrice.java` |

**关键推论：等级是列 ⇒ 「某一级价格的可见性」= 一条字段级权限规则**（`角色 × erp_product_unit × gradePrice3`）。
不需要新建模型。而且这比 ql361 更细——ql361 的「价格权限」18 项是
「成本查看 / 批发价查看」这种**整类开关**，管不到具体某一级。

### 2.2 字段级权限引擎（已具备，只差接入）

- 表：`sys_field_permission(role_id, target_table, target_field, visible, mask_type, keep_digits…)`
  —— DDL 见 `V9.34.0__Backfill_Missing_Tables.sql:993-1010`；**库内 0 行**（从未配置过）。
- 注解：`@DataMask`（字符串，支持部分打码）/ `@DataMaskNumber`（数字，**只支持隐藏**，
  `DataMaskNumber.java` 类注释明确写了「把 12800.00 打成 12\*\*\*.00 没有业务意义」）。
- 读写双闸：读由 `DataMaskSerializer` / `NumberDataMaskSerializer` 置 null；
  写由 `DataMaskDeserializer` / `NumberDataMaskDeserializer` 对"隐藏且提交非空"抛 400。
- 缓存：`FieldPermissionCache`（按角色加载，注意 **不可跨用户复用**）。
- 前端配置面板：`RoleFieldPermissionTab.vue`（表 + 字段 + 能看到吗 + 打码方式）；
  「字段可见性」矩阵在 `effective.vue`（字段 × 角色）。

价格是 `BigDecimal` ⇒ 必须用 `@DataMaskNumber`（用字符串版会在序列化时出问题）。

### 2.3 真正的拦路虎：Map 直出旁路（62 处）

价格字段大量以 `Map.put("costPrice", …)` 平铺输出，**绕过实体序列化**：

| 文件 | 命中数 |
|---|---|
| `erp-stock/.../controller/ProductPriceController.java` | 20 |
| `erp-sales/.../outbound/service/impl/SaleOutboundServiceImpl.java` | 12 |
| `erp-sales/.../service/impl/SalesDetailQueryServiceImpl.java` | 11 |
| `erp-sales/.../preorder/service/SalePreOrderServiceImpl.java` | 11 |
| `erp-sales/.../retail/service/impl/RetailOrderServiceImpl.java` | 6 |
| `core/agent/.../PartyCapabilityProvider.java` | 2 |

（统计口径：这些文件里 `put("costPrice"|"wholesalePrice"|"purchasePrice"|"retailPrice"|"priceLevel*"|"gradePrice*"` 的出现次数。）

**只给实体打注解 = 列表/详情/导出继续泄露成本价**，这是本方案最容易做半截的地方。

### 2.4 业务语义权限码：登记了，但基本没接线

`V11.432.0__Seed_Fine_Grained_Business_Permissions.sql` 按 ql361 的「价格权限 / 特殊权限」种了 18 条业务语义码。
实测（`tools/gen-permission-effectivity.py` 重跑 + 全仓引用扫描）：

- **6 条已被清理迁移删掉**：`doc:date:edit`、`doc:unapprove`、`finance:balance:view`、
  `sale:discount:edit`、`sale:settle:force`（`V11.452.0` 软删）；`partner:merge` 已不存在。
- **12 条存活**，其中 **11 条「未生效」**（无任何后端注解 / 前端指令消费）。
- 唯一被消费的是 `sale:price:edit`（7 处后端 + 3 处前端），而它被当成
  「销售价格跟踪」整页的入口码用（`SalesPriceTrackController.java:35` 自认读端点也走这个写码）。
- `purchase:price:edit` 已被 `V11.460.0` 的 `purchase:price-track:*` 取代，属遗留死码。

### 2.5 与 ql361 / 业界的差别（一句话）

ql361 只有一套**业务语义**词表，且开关背后真生效；我方有两套并行词表
（`资源:动作` 生效码 + 后补的业务语义码），后者基本是装饰。复杂度来自两套并存，覆盖不足来自
**两套都没覆盖「某一级价格」**。

业界对标（详见对话记录，此处只留结论）：
- 用友 U8：三层（功能/数据/字段）+「敏感数据维护工具」把散落各单据的价格字段
  **聚合成一个敏感对象「销售保密数据」+ 敏感属性「销售价格」**，一次控制。
- 金蝶云星空：有独立「字段授权」，8.1.0 起有「字段批量授权」，一次给多单据的金额/单价/折扣设无权；
  多角色冲突时「禁止」优先级最高。
- SAP：授权对象到字段值级，价格走 `V_KONH_VKS` 按条件类型控制。
- Salesforce：Set Field-Level Security = 字段 × Profile 的 Read/Edit 矩阵。
- Odoo：字段级是**代码声明**（字段 `groups`），Groups 界面里没有入口。
- 规律：**平台型产品把字段级做成可视化界面；框架/ORM 型倾向模型层声明。**
  我方已有可视化界面（`RoleFieldPermissionTab`），走前一条路线是对的。

---

## 3. 阶段 A：让「某一级价格不可见」真正生效

### A1 不改模型

价格等级是列 ⇒ 一条字段级规则 = 一级价格的可见性。**不新建表、不新建权限码。**

### A2 后端：给价格字段打注解

`@DataMaskNumber(table = "...")`，`table` 必须与 `sys_field_permission.target_table` 完全一致。

必接清单（按优先级）：

1. `erp_product_unit`：`ProductUnit.gradePrice1..8`（商品各级价格的主数据）
2. `erp_product`：`costPrice / wholesalePrice / purchasePrice / retailPrice`
3. 单据明细（**录单/查单时看得到的价格**）：
   `SaleOrderItem`、`SaleReturnDocItem`、`SalePreOrderItem`、`PurchaseReturnItem`、
   `SaleExchangeItem`、`WmsBorrowOrderItem` 等的 `costPrice / wholesalePrice / priceLevel1..8 / 昵称列`
4. ⚠️ 逐表确认昵称列（restaurant 等）是 `boolean` 还是 `decimal`：
   布尔用 `@DataMask`，金额用 `@DataMaskNumber`。（`V9.52.0` 的建表语句可作依据。）

### A3 后端：堵住 62 处 Map 旁路（本方案的难点）

推荐**方案①：统一出口过一道掩码**。

- 在 `FieldPermissionCache`（或新建 `FieldPermissionMasker`）暴露
  `maskMap(String table, Map<String, Object> row)`，按当前用户角色的
  `sys_field_permission` 决定「删除键 / 置 null」。
- 在 6 个文件的**统一出参处**调用（不是每个 `put` 处），避免 62 处逐个改、也避免漏。
- 必须**按当前登录用户判定**，结果不可跨用户缓存（`FieldPermissionCache` 已按角色缓存，
  复用时注意租户/角色维度）。
- 导出路径（`ProductPriceController` 的 CSV/xlsx 导出吞掉 20 处 Map）**必须同口径**，
  否则「界面看不见、导出能看到」等于没拦。

被否决的两条：
- 方案②「把 Map 改成 VO + 注解」：改动面 62 处以上，且新写的 Map 会继续漏。
- 方案③「只在前端藏列」：**不构成安全边界**（对齐 Odoo：视图上的 `groups` 只是 UX），
  直连接口即可绕过。前端藏列可做，但只能作为 A2+A3 之上的体验层。

### A4 前端：把价格字段登记进字典

`frontend/apps/pc-admin/src/utils/businessObjects.ts` 增加业务对象：

- 「商品（erp_product）」→ 成本价 / 批发价 / 进货价 / 零售价
- 「商品单位（erp_product_unit）」→ 价格等级 1~8（业务名用 `priceLevelConfig.ts` 的 8 个昵称：
  餐饮店 / 食堂团餐 / 外围餐饮店 / 自助vip / 大团餐 / 重点|vip01 / 连锁|vip / 特价客户）

登记后：`RoleFieldPermissionTab` 的字段下拉自动可选，
`effective.vue` 的「字段可见性」矩阵自动带出这些列。
该文件顶部已写明硬约束——**没打注解的字段不得登记**（登记了就是"配了就行"的假象），
所以 A4 必须在 A2 之后做。

### A5 门禁：防回流

新增 `tools/audit-price-field-masking.py`（exit-code 门禁，接进现有 build 脚本）：

1. 扫实体：列名命中 `cost|wholesale|purchase_price|retail|price_level|grade_price`
   的字段，若所在实体**没有**对应 `@DataMask*` → 报出（白名单登记已确认豁免的）。
2. 扫旁路：出现 `put("costPrice"|…)` 的文件，若未调用 `maskMap(` → 报出。
3. 与既有两道门禁一起跑：
   `tools/audit-permission-codes.py --check`、`tools/audit-module-ownership.py --check`。

---

## 4. 阶段 B：把「价格权限」提升为一等公民

展示层已做（见 §5）。剩下两件：

### B1 待拍板：4 条价格查看码与字段级权限重叠

`product:cost:view / purchase-price:view / wholesale-price:view / retail-price:view`
与字段级权限（`erp_product.costPrice` 等）表达的是同一件事。两条出路：

- **出路 A（建议）**：码保留，语义定为「**整类开关**」——勾 `product:wholesale-price:view`
  等于一次性授予该类价格的可见性（落地为一个"码 → 字段集合"的映射，勾码时自动写
  `sys_field_permission` 行）。字段级负责**具体某一级**。两者分层，与 ql361 的整类开关兼容。
- **出路 B**：删码，只留字段级（更贴业界：Odoo 没有「批发价查看」这种码）。
  代价：ql361 对标的「价格权限」分组在矩阵里就没有对应物了。

### B2 非价格码要么接线要么删

`doc:reverse / doc:void / doc:draft:view-others / print:draft /
receipt:account:select / payment:account:select` 目前 100% 未生效。
逐个决定：接消费点（ql361 是接线的），或按 `V11.452.0` 的既有做法清理。
注意 `finance:voucher:reverse`（`VoucherController.java:121`）是**另一个已经在生效的**红冲码，
处理 `doc:reverse` 时要先确认二者关系，别造成"两个码管一件事"。

### B3 数据侧：预置角色是否给默认值

参考 ql361：预置岗位（系统管理员 / 业务员）不可修改，其价格权限默认开关状态是产品决策。
我方 `TenantRoleInitializer` 在开通租户时复制预置角色，若要给「业务员」默认关闭成本价查看，
需在同批迁移里补 `sys_field_permission` 种子（并登记到 §7 的拍板项）。

---

## 5. 本次已完成（展示层，零数据风险）

| 改动 | 文件 |
|---|---|
| 新增「价格与敏感信息」预设（4 组 12 项，业务名 + 白话说明 + 原属模块） | `frontend/apps/pc-admin/src/views/system/role/permissionPresets.ts`（新建） |
| 新增单列开关式面板（对齐 ql361「价格权限」的单列「允许」形态） | `.../role/components/PriceSensitivePanel.vue`（新建） |
| 角色权限页左侧导航新增第 3 组「价格与敏感信息」；勾选复用 `permCheckedIds`，保存链路不变 | `.../role/permission.vue` |
| 重新生成生效性清单（原文件停留在 2026-09-21，`purchase:price:edit` 换码后徽标是错的） | `backend/core/base/core-base/src/main/resources/permission-effectivity.json` |

**设计要点**

- 面板是**展示层聚合**：写的是同一批 `sys_role_permission` 行，
  所以不存在「面板与矩阵两处勾选不同步」的可能。
- **不套用矩阵的「查看必备」联动**：矩阵那条规则针对"同一功能点的多列能力"，
  而价格开关互相独立（只想给改价权，不该被自动授成本查看）。
- 预设里登记但库里查不到的码**整行不渲染**，并在面板顶部汇总提示条数
  （避免"能力本来就没了"被静默当成"没这项能力"）。
- 未生效判定来自后端 `/permission/effectivity`，**不在前端写死**。当前实测：
  12 项里 11 项会显示「未生效」——这正好把 §2.4 的事实摆在管理员眼前。

---

## 6. 验收口径（阶段 A 落地后跑）

1. **读**：角色 A 配 `erp_product_unit.gradePrice3 = 隐藏` → A 登录查商品列表/详情，
   断言接口响应该字段为 `null`（不是 0）。
2. **写**：A 提交带 `gradePrice3` 非空值的请求 → 断言 400（不是静默忽略）。
3. **旁路**：A 打开销售单据明细、价格跟踪、采购入库明细，
   断言这些**以 Map 输出**的接口同样看不到该字段（专治 A3）。
4. **导出**：A 导出价格管理 xlsx → 断言表头不含该列 / 该列为空。
5. **反例**：角色 B 未配该字段 → 同样的断言应看到正常数值（防"一刀切全隐藏"的假绿）。
6. **矩阵一致性**：`effective.vue` 的「字段可见性」矩阵里 A 行该格显示「隐藏」。

> 注意：本仓 E2E 断言必须带租户/角色作用域，且共享库上按全表计数会假失败
> （见 `docs`/记忆中的 `shared-db-e2e-scoping`）。

---

## 7. 待拍板（不擅自决定）

1. **§4 B1**：4 条价格查看码与字段级权限重叠 —— 走出路 A（码=整类开关）还是出路 B（删码）？
   建议 A。
2. **§4 B2**：`doc:*` / `*:account:select` 这 6 条未生效码，接线还是清理？
3. **§4 B3**：预置角色要不要带价格可见性的默认值？（要则同批补种子）
4. **范围**：单据明细上的 8 级昵称列是否纳入第一阶段（它们是"录单时看得到的价格"，
   不做则单据页仍能看到该等级价格）。
