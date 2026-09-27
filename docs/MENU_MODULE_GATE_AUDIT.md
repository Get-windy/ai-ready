# 菜单层模块门盘点

口径：`menu_code` 以 `permission_prefix` 开头（忽略大小写、最长优先、同长取 sort 小）→ 模块 → 该租户已开通。
派生不出模块的菜单记为 **fail-open**，会被模块门放行。

## 1. 前缀规则（sys_module_permission）

| 模块 | 前缀 |
| --- | --- |
| `agreement` | `agreement:` |
| `analytics` | `analytics:` |
| `crm` | `crm:` |
| `dms` | `delivery:`, `dms:` |
| `finance` | `erp:expense:`, `fixed-asset:`, `finance:`, `invoice:`, `payment:`, `receipt:`, `budget:`, `doc:` |
| `hr` | `hr:` |
| `marketing` | `marketing:` |
| `master-data` | `erp:product:`, `supplier:`, `pricing:`, `product:`, `party:`, `md:` |
| `purchase` | `purchase:` |
| `sale` | `sale:` |
| `settings` | `custom-field:`, `notification:`, `tenant-admin:`, `automation:`, `signature:`, `workflow:`, `kanban:`, `print:`, `set:` |
| `system` | `agreement:platform:`, `datasource:`, `platform:`, `metrics:`, `monitor:`, `system:`, `tenant:`, `log:` |
| `trade` | `trade:`, `mall:` |
| `warehouse` | `erp:serial:`, `erp:batch:`, `quality:`, `stock:`, `wms:` |

- 同长前缀互为前缀的歧义：无

## 2. 全局归属覆盖（所有 client_type）

- 菜单总数：413（deleted=0 / status=1 / visible=1）
- 能派生出模块：210
- fail-open（派生不出）：203（占 49.2%）

## 3. 各 client_type 的覆盖情况

| clientType | 菜单数 | 派生成功 | fail-open | fail-open 首段分布 |
| --- | --- | --- | --- | --- |
| `system-admin` | 43 | 34 | 9 | `mega`×9 |
| `tenant-admin` | 370 | 176 | 194 | `mega`×89, `ana`×29, `mkt`×19, `erp`×12, `sales`×11, `wh`×8, `dispatch`×7, `dashboard`×3 |

## 4. fail-open 明细（导航节点 menu_type ∈ {0,1}）

### `system-admin`（9 条）

| id | menu_code | 名称 | type | level | parent |
| --- | --- | --- | --- | --- | --- |
| 60013 | `mega:system` | 系统 | 0 | 1 | 0 |
| 61301 | `mega:sys:tenant` | 租户管理 | 0 | 1 | 60013 |
| 61302 | `mega:sys:module` | 模块管理 | 0 | 1 | 60013 |
| 61303 | `mega:sys:monitor` | 系统监控 | 0 | 1 | 60013 |
| 61304 | `mega:sys:data` | 数据管理 | 0 | 1 | 60013 |
| 61305 | `mega:sys:devtools` | 开发工具 | 0 | 1 | 60013 |
| 61306 | `mega:sys:platform` | 平台设置 | 0 | 1 | 60013 |
| 61307 | `mega:sys:admin` | 系统管理 | 0 | 0 | 60013 |
| 61308 | `mega:sys:agreement` | 协议契约 | 0 | 0 | 60013 |

### `tenant-admin`（185 条）

| id | menu_code | 名称 | type | level | parent |
| --- | --- | --- | --- | --- | --- |
| 50010 | `dashboard` | 工作台 | 0 | 0 | 0 |
| 60001 | `mega:sale` | 销售 | 0 | 0 | 0 |
| 60002 | `mega:purchase` | 采购 | 0 | 0 | 0 |
| 60003 | `mega:warehouse` | 仓储 | 0 | 0 | 0 |
| 60005 | `mega:delivery` | 配送 | 0 | 0 | 0 |
| 60006 | `mega:finance` | 财务 | 0 | 0 | 0 |
| 60007 | `mega:crm` | CRM | 0 | 0 | 0 |
| 60008 | `mega:marketing` | 营销 | 0 | 0 | 0 |
| 60010 | `mega:analytics` | 分析 | 0 | 0 | 0 |
| 60011 | `mega:master-data` | 资料 | 0 | 0 | 0 |
| 60012 | `mega:settings` | 设置 | 0 | 0 | 0 |
| 60014 | `mega:hr` | 人力资源 | 0 | 0 | 0 |
| 60015 | `mega:trade` | 交易 | 0 | 0 | 0 |
| 50011 | `dashboard:index` | 工作台 | 1 | 0 | 50010 |
| 81015 | `dashboard:erp` | ERP 仪表盘 | 1 | 0 | 50010 |
| 60102 | `mega:sale:order` | 订货业务 | 0 | 0 | 60001 |
| 60103 | `mega:sale:transact` | 销售业务 | 0 | 0 | 60001 |
| 60104 | `mega:sale:query` | 销售查询 | 0 | 0 | 60001 |
| 60105 | `mega:sale:order-center` | 订单中心 | 0 | 0 | 60001 |
| 60201 | `mega:purchase:prepare` | 采购准备 | 0 | 0 | 60002 |
| 60202 | `mega:purchase:biz` | 采购业务 | 0 | 0 | 60002 |
| 60203 | `mega:purchase:query` | 采购查询 | 0 | 0 | 60002 |
| 60301 | `mega:wh:other-io` | 其他出入库 | 0 | 0 | 60003 |
| 60302 | `mega:wh:stocktake` | 盘点 | 0 | 0 | 60003 |
| 60303 | `mega:wh:production` | 生产 | 0 | 0 | 60003 |
| 60304 | `mega:wh:alert` | 库存预警 | 0 | 0 | 60003 |
| 60305 | `mega:wh:lend` | 借进借出 | 0 | 0 | 60003 |
| 60311 | `mega:wh:quality` | 质量管理 | 0 | 0 | 60003 |
| 60312 | `mega:wh:inventory-work` | 库内作业 | 0 | 0 | 60003 |
| 60401 | `mega:dr:dispatch` | 配送业务 | 0 | 0 | 60005 |
| 60402 | `mega:dr:ship` | 物流配送 | 0 | 0 | 60005 |
| 60403 | `mega:wh:receive` | 收货业务 | 0 | 0 | 60005 |
| 60501 | `mega:dms:route` | 配送路线 | 0 | 0 | 60005 |
| 60502 | `mega:dms:people-vehicle` | 人车管理 | 0 | 0 | 60005 |
| 60504 | `mega:dms:dispatch` | 调度管理 | 0 | 0 | 60005 |
| 60505 | `mega:dms:tracking` | 配送跟踪 | 0 | 0 | 60005 |
| 60506 | `mega:dms:config` | 配送配置 | 0 | 0 | 60005 |
| 60507 | `mega:dms:settlement` | 结算收款 | 0 | 0 | 60005 |
| 61506 | `mega:dms:api-monitor` | API监控 | 0 | 0 | 60005 |
| 60601 | `mega:fin:receipt` | 收款 | 0 | 0 | 60006 |
| 60602 | `mega:fin:payment` | 付款 | 0 | 0 | 60006 |
| 60603 | `mega:fin:income-expense` | 收入支出 | 0 | 0 | 60006 |
| 60604 | `mega:fin:accounting` | 账务处理 | 0 | 0 | 60006 |
| 60605 | `mega:fin:ledger` | 账簿 | 0 | 0 | 60006 |
| 60606 | `mega:fin:report` | 财务报表 | 0 | 0 | 60006 |
| 60607 | `mega:fin:asset` | 资产管理 | 0 | 0 | 60006 |
| 60608 | `mega:fin:budget` | 预算管理 | 0 | 0 | 60006 |
| 60609 | `mega:fin:expense` | 费用管理 | 0 | 0 | 60006 |
| 60610 | `mega:fin:invoice` | 发票管理 | 0 | 0 | 60006 |
| 60101 | `mega:crm:visit` | 外勤拜访 | 0 | 0 | 60007 |
| 60701 | `mega:crm:customer` | 客户管理 | 0 | 0 | 60007 |
| 60702 | `mega:crm:lead` | 线索管理 | 0 | 0 | 60007 |
| 60703 | `mega:crm:opportunity` | 商机管理 | 0 | 0 | 60007 |
| 60704 | `mega:crm:quotation` | 报价管理 | 0 | 0 | 60007 |
| 60705 | `mega:crm:contract` | 合同管理 | 0 | 0 | 60007 |
| 60707 | `mega:crm:report` | CRM报表 | 0 | 0 | 60007 |
| 60801 | `mega:mkt:member` | 会员中心 | 0 | 0 | 60008 |
| 60802 | `mega:mkt:activity` | 营销活动 | 0 | 0 | 60008 |
| 60803 | `mega:mkt:mall` | 商城营销 | 0 | 0 | 60008 |
| 60804 | `mega:mkt:promotion` | 营销推广 | 0 | 0 | 60008 |
| 61001 | `mega:ana:doc-center` | 综合单据 | 0 | 0 | 60010 |
| 61002 | `mega:ana:ps-analytics` | 采销分析 | 0 | 0 | 60010 |
| 61003 | `mega:ana:wh-analytics` | 仓配分析 | 0 | 0 | 60010 |
| 61004 | `mega:ana:commission` | 提成分析 | 0 | 0 | 60010 |
| 61005 | `mega:ana:fin-analytics` | 财务分析 | 0 | 0 | 60010 |
| 61006 | `mega:ana:mkt-analytics` | 营销分析 | 0 | 0 | 60010 |
| 61101 | `mega:md:product` | 商品管理 | 0 | 0 | 60011 |
| 61102 | `mega:md:partner` | 往来单位 | 0 | 0 | 60011 |
| 61103 | `mega:md:warehouse` | 仓库管理 | 0 | 0 | 60011 |
| 61104 | `mega:md:delivery` | 配送管理 | 0 | 0 | 60011 |
| 61106 | `mega:md:fin-account` | 财务账户 | 0 | 0 | 60011 |
| 61107 | `mega:md:payment-config` | 支付管理 | 0 | 0 | 60011 |
| 61201 | `mega:set:sys-config` | 系统配置 | 0 | 0 | 60012 |
| 61202 | `mega:set:data-entry` | 数据录入 | 0 | 0 | 60012 |
| 61203 | `mega:set:account` | 账套操作 | 0 | 0 | 60012 |
| 61204 | `mega:set:fin-config` | 财务设置 | 0 | 0 | 60012 |
| 61205 | `mega:set:printing` | 打印管理 | 0 | 0 | 60012 |
| 61206 | `mega:set:workflow` | 工作流 | 0 | 0 | 60012 |
| 61207 | `mega:set:approval` | 审批 | 0 | 0 | 60012 |
| 61208 | `mega:set:agreement` | 协议契约 | 0 | 0 | 60012 |
| 61401 | `mega:hr:employee` | 员工管理 | 0 | 0 | 60014 |
| 61402 | `mega:hr:attendance` | 考勤管理 | 0 | 0 | 60014 |
| 61403 | `mega:hr:salary` | 薪资管理 | 0 | 0 | 60014 |
| 61404 | `mega:hr:organization` | 组织管理 | 0 | 0 | 60014 |
| 61405 | `mega:hr:staff` | 职员管理 | 0 | 0 | 60014 |
| 61406 | `mega:hr:recruitment` | 招聘管理 | 0 | 0 | 60014 |
| 61502 | `mega:trade:mall-order` | 商城订单 | 0 | 0 | 60015 |
| 61508 | `mega:trade:payment` | 支付结算 | 0 | 0 | 60015 |
| 61509 | `mega:trade:mall-biz` | 商城管理 | 0 | 0 | 60015 |
| 61510 | `mega:trade:mall-config` | 商城设置 | 0 | 0 | 60015 |
| 61511 | `mega:trade:external-platform` | 外部平台 | 0 | 0 | 60015 |
| 70010 | `sales:order` | 销售订单 | 1 | 0 | 60102 |
| 70011 | `sales:return-apply` | 销售退货申请 | 1 | 0 | 60102 |
| 70012 | `sales:pre-order` | 预订货单 | 1 | 0 | 60102 |
| 70020 | `sales:retail` | 零售单 | 1 | 0 | 60103 |
| 70021 | `sales:outbound` | 销售出库单 | 1 | 0 | 60103 |
| 70022 | `sales:return-doc` | 销售退货单 | 1 | 0 | 60103 |
| 70023 | `sales:exchange` | 销售换货单 | 1 | 0 | 60103 |
| 70030 | `sales:doc-query` | 销售单据查询 | 1 | 0 | 60104 |
| 70031 | `sales:detail-query` | 销售明细查询 | 1 | 0 | 60104 |
| 70032 | `sales:price-track` | 销售价格跟踪 | 1 | 0 | 60104 |
| 80050 | `sales:order-center` | 订单处理中心 | 1 | 0 | 60105 |
| 5001 | `erp:stock-out` | 其他出库单 | 1 | 0 | 60301 |
| 5002 | `erp:stock-in` | 其他入库单 | 1 | 0 | 60301 |
| 5011 | `erp:stock-transfer` | 调拨单 | 1 | 0 | 60301 |
| 5003 | `erp:stocktake` | 盘点单 | 1 | 0 | 60302 |
| 5008 | `erp:stock-cost-adjust` | 成本调价单 | 1 | 0 | 60302 |
| 5009 | `erp:stock-damage` | 报损单 | 1 | 0 | 60302 |
| 5010 | `erp:stock-overflow` | 报溢单 | 1 | 0 | 60302 |
| 5014 | `erp:stock-bom` | 生产模板 | 1 | 0 | 60303 |
| 5015 | `erp:stock-assemble` | 组装单 | 1 | 0 | 60303 |
| 5016 | `erp:stock-split` | 拆分单 | 1 | 0 | 60303 |
| 5013 | `erp:stock-alert-config` | 预警设置 | 1 | 0 | 60304 |
| 5017 | `erp:alert-query` | 预警查询 | 1 | 0 | 60304 |
| 80010 | `wh:borrow-in` | 借进单 | 1 | 0 | 60305 |
| 80011 | `wh:borrow-out` | 借出单 | 1 | 0 | 60305 |
| 80018 | `wh:borrow-query` | 借进借出查询 | 1 | 0 | 60305 |
| 80012 | `wh:receiving-order` | 收货单 | 1 | 0 | 60312 |
| 80013 | `wh:putaway-order` | 上架单 | 1 | 0 | 60312 |
| 80014 | `wh:picking-order` | 拣货单 | 1 | 0 | 60312 |
| 80015 | `wh:shipping-order` | 发货单 | 1 | 0 | 60312 |
| 80016 | `wh:move-order` | 移库单 | 1 | 0 | 60312 |
| 70150 | `dispatch:query` | 配送查询 | 1 | 0 | 60401 |
| 80760 | `dispatch:dispatch-order` | 配送单 | 1 | 0 | 60401 |
| 70155 | `dispatch:logistics-ship` | 物流发货 | 1 | 0 | 60402 |
| 70156 | `dispatch:ship-query` | 发货查询 | 1 | 0 | 60402 |
| 70162 | `dispatch:freight-reconcile` | 物流运费对账 | 1 | 0 | 60402 |
| 70160 | `dispatch:return-receive` | 物流退货收货 | 1 | 0 | 60403 |
| 70161 | `dispatch:purchase-receive` | 采购订货收货 | 1 | 0 | 60403 |
| 80152 | `invoice` | 发票 | 1 | 0 | 60610 |
| 80300 | `mkt:member-manage` | 会员管理 | 1 | 0 | 60801 |
| 80301 | `mkt:points-exchange` | 积分兑换 | 1 | 0 | 60801 |
| 80302 | `mkt:member-config` | 会员设置 | 1 | 0 | 60801 |
| 80303 | `mkt:auto-campaign` | 营销自动化 | 1 | 0 | 60801 |
| 80304 | `mkt:stored-card` | 储值卡 | 1 | 0 | 60801 |
| 81004 | `member:points-history` | 积分流水 | 1 | 0 | 60801 |
| 80310 | `mkt:sms-send` | 发短信 | 1 | 0 | 60802 |
| 80311 | `mkt:coupon` | 优惠券 | 1 | 0 | 60802 |
| 80312 | `mkt:product-promo` | 商品促销 | 1 | 0 | 60802 |
| 80313 | `mkt:order-promo` | 整单促销 | 1 | 0 | 60802 |
| 80314 | `mkt:special-price` | 特价 | 1 | 0 | 60802 |
| 80315 | `mkt:package-deal` | 套餐 | 1 | 0 | 60802 |
| 80320 | `mkt:mall-group` | 商城拼团 | 1 | 0 | 60803 |
| 80321 | `mkt:mall-flash` | 商城秒杀 | 1 | 0 | 60803 |
| 80322 | `mkt:mall-presale` | 商城预售 | 1 | 0 | 60803 |
| 80323 | `mkt:mall-popup` | 商城弹窗广告 | 1 | 0 | 60803 |
| 80324 | `mkt:add-on-deal` | 加价购 | 1 | 0 | 60803 |
| 80325 | `mkt:hot-keywords` | 热门搜索词推荐 | 1 | 0 | 60803 |
| 80330 | `mkt:promote-create` | 我要推广 | 1 | 0 | 60804 |
| 80331 | `mkt:promote-history` | 推广历史查询 | 1 | 0 | 60804 |
| 80401 | `ana:pending-approval` | 待审批单据 | 1 | 0 | 61001 |
| 80402 | `ana:draft` | 业务草稿 | 1 | 0 | 61001 |
| 80403 | `ana:business-history` | 经营历程 | 1 | 0 | 61001 |
| 80411 | `ana:sales-perf` | 销售业绩 | 1 | 0 | 61002 |
| 80413 | `ana:sales-analysis` | 销售分析 | 1 | 0 | 61002 |
| 80414 | `ana:sales-fulfillment` | 销售履约分析 | 1 | 0 | 61002 |
| 80415 | `ana:sales-debt` | 销售欠款分析 | 1 | 0 | 61002 |
| 80416 | `ana:sales-expense` | 销售费用分析 | 1 | 0 | 61002 |
| 80417 | `ana:customer-active` | 客户活跃分析 | 1 | 0 | 61002 |
| 80418 | `ana:promotion-analysis` | 推广分析 | 1 | 0 | 61002 |
| 80419 | `ana:pre-order-query` | 预订货查询 | 1 | 0 | 61002 |
| 80431 | `ana:check-stock` | 查库存 | 1 | 0 | 61003 |
| 80432 | `ana:check-batch` | 查批次 | 1 | 0 | 61003 |
| 80433 | `ana:inventory-analysis` | 进销存分析 | 1 | 0 | 61003 |
| 80434 | `ana:stock-detail` | 库存明细 | 1 | 0 | 61003 |
| 80441 | `ana:staff-commission` | 业务员提成 | 1 | 0 | 61004 |
| 80442 | `ana:collection-stats` | 回款统计 | 1 | 0 | 61004 |
| 80443 | `ana:commission-center` | 业绩提成中心 | 1 | 0 | 61004 |
| 80451 | `ana:business-analysis` | 经营分析 | 1 | 0 | 61005 |
| 80453 | `ana:check-fund` | 查资金 | 1 | 0 | 61005 |
| 80454 | `ana:check-expense` | 查费用 | 1 | 0 | 61005 |
| 80455 | `ana:invoice-stats` | 发票统计 | 1 | 0 | 61005 |
| 80457 | `ana:check-receivable` | 查应收 | 1 | 0 | 61005 |
| 80458 | `ana:check-payable` | 查应付 | 1 | 0 | 61005 |
| 80459 | `ana:ar-balance-sheet` | 往来余额表 | 1 | 0 | 61005 |
| 80471 | `ana:mkt-activity-analysis` | 营销活动分析 | 1 | 0 | 61006 |
| 80472 | `ana:mkt-promote-analysis` | 营销推广分析 | 1 | 0 | 61006 |
| 80474 | `ana:trade-analysis` | 交易分析 | 1 | 0 | 61006 |
| 80475 | `ana:mall-customer-list` | 商城客户列表 | 1 | 0 | 61006 |
| 801 | `workflow-definition` | 流程定义 | 1 | 0 | 61206 |
| 802 | `workflow-instance` | 流程实例 | 1 | 0 | 61207 |
| 803 | `my-task` | 我的待办 | 1 | 0 | 61207 |
| 804 | `my-done` | 我的已办 | 1 | 0 | 61207 |
| 81016 | `agreement` | 协议列表 | 1 | 0 | 61208 |
| 60901 | `mega:mall:order` | 订单处理 | 0 | 0 | 61502 |

## 5. 各租户加门后的影响预测（过滤④ + 空目录剪枝）

### 租户 1（已开通 14 个模块：`agreement`, `analytics`, `crm`, `dms`, `finance`, `hr`, `marketing`, `master-data`, `purchase`, `sale`, `settings`, `system`, `trade`, `warehouse`）

**clientType=tenant-admin**：树节点 369 → 369，其中因模块门/剪枝消失 0 条

（无变化）

**clientType=system-admin**：树节点 43 → 43，其中因模块门/剪枝消失 0 条

（无变化）

### 租户 2（已开通 13 个模块：`agreement`, `analytics`, `crm`, `dms`, `finance`, `hr`, `marketing`, `master-data`, `purchase`, `sale`, `settings`, `trade`, `warehouse`）

**clientType=tenant-admin**：树节点 369 → 369，其中因模块门/剪枝消失 0 条

（无变化）

**clientType=system-admin**：树节点 43 → 3，其中因模块门/剪枝消失 40 条

| id | menu_code | 名称 | type | 消失原因 |
| --- | --- | --- | --- | --- |
| 61301 | `mega:sys:tenant` | 租户管理 | 0 | 父目录被剪枝（自身本可通过） |
| 62001 | `system:tenant:list` | 租户列表 | 1 | 模块未开通（system） |
| 62002 | `system:tenant:approve` | 租户审批 | 1 | 模块未开通（system） |
| 62003 | `system:tenant:package` | 租户套餐 | 1 | 模块未开通（system） |
| 62004 | `system:tenant:module-auth` | 模块授权 | 1 | 模块未开通（system） |
| 62005 | `system:tenant:quota` | 配额管理 | 1 | 模块未开通（system） |
| 61302 | `mega:sys:module` | 模块管理 | 0 | 父目录被剪枝（自身本可通过） |
| 62101 | `system:module:list` | 模块列表 | 1 | 模块未开通（system） |
| 62102 | `system:module:version` | 模块版本 | 1 | 模块未开通（system） |
| 62103 | `system:module:release` | 模块发布 | 1 | 模块未开通（system） |
| 62104 | `system:module:usage` | 使用统计 | 1 | 模块未开通（system） |
| 61303 | `mega:sys:monitor` | 系统监控 | 0 | 父目录被剪枝（自身本可通过） |
| 62201 | `system:monitor:health` | 服务状态 | 1 | 模块未开通（system） |
| 62202 | `system:monitor:performance` | 性能监控 | 1 | 模块未开通（system） |
| 62203 | `system:monitor:api` | 接口监控 | 1 | 模块未开通（system） |
| 62204 | `system:monitor:log` | 系统日志 | 1 | 模块未开通（system） |
| 62205 | `system:monitor:audit` | 操作审计 | 1 | 模块未开通（system） |
| 62206 | `system:monitor:cache` | 缓存管理 | 1 | 模块未开通（system） |
| 61304 | `mega:sys:data` | 数据管理 | 0 | 父目录被剪枝（自身本可通过） |
| 62301 | `system:data:connection` | 连接管理 | 1 | 模块未开通（system） |
| 62302 | `system:data:slow-query` | 慢查询 | 1 | 模块未开通（system） |
| 62303 | `system:data:backup` | 备份管理 | 1 | 模块未开通（system） |
| 62304 | `system:data:sync` | 同步任务 | 1 | 模块未开通（system） |
| 62305 | `system:data:cleanup` | 清理规则 | 1 | 模块未开通（system） |
| 61305 | `mega:sys:devtools` | 开发工具 | 0 | 父目录被剪枝（自身本可通过） |
| 62402 | `system:dev:template` | 模板管理 | 1 | 模块未开通（system） |
| 62403 | `system:dev:api-doc` | API文档 | 1 | 模块未开通（system） |
| 62404 | `system:dev:api-test` | API测试 | 1 | 模块未开通（system） |
| 62405 | `system:dev:scheduler` | 定时任务 | 1 | 模块未开通（system） |
| 61306 | `mega:sys:platform` | 平台设置 | 0 | 父目录被剪枝（自身本可通过） |
| 62501 | `system:platform:params` | 平台参数 | 1 | 模块未开通（system） |
| 62502 | `system:platform:mail` | 邮件配置 | 1 | 模块未开通（system） |
| 62503 | `system:platform:sms` | 短信配置 | 1 | 模块未开通（system） |
| 62504 | `system:platform:storage` | 存储配置 | 1 | 模块未开通（system） |
| 62505 | `system:platform:security` | 安全策略 | 1 | 模块未开通（system） |
| 61307 | `mega:sys:admin` | 系统管理 | 0 | 父目录被剪枝（自身本可通过） |
| 6130702 | `system:dict` | 数据字典 | 1 | 模块未开通（system） |
| 6130703 | `system:config` | 系统配置 | 1 | 模块未开通（system） |
| 6130704 | `system:permission` | 权限配置 | 1 | 模块未开通（system） |
| 62507 | `agreement:platform:term-option` | 条款字典维护 | 1 | 模块未开通（system） |
