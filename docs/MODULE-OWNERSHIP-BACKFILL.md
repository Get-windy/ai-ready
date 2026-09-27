# 模块归属回填推导（只读产物，供复核）

口径见脚本 docstring。**推不出来的不猜**，一律进待人工判定。

## 0. 模块注册表

| module_code | 名称 | status |
| --- | --- | --- |
| `agreement` | 协议 | 1 |
| `analytics` | 分析 | 1 |
| `crm` | 客户服务 | 1 |
| `dms` | 配送 | 1 |
| `finance` | 财务管理 | 1 |
| `hr` | 人力资源 | 1 |
| `marketing` | 营销管理 | 0 |
| `master-data` | 资料 | 1 |
| `purchase` | 采购管理 | 1 |
| `sale` | 销售管理 | 1 |
| `settings` | 设置 | 1 |
| `system` | 系统 | 1 |
| `trade` | 交易 | 1 |
| `warehouse` | 仓储管理 | 1 |

## 1. 权限码（sys_permission，共 1850 条）

### 1.1 推导分布

| module_code | 条数 |
| --- | --- |
| `finance` | 289 |
| `warehouse` | 250 |
| `master-data` | 227 |
| `settings` | 221 |
| `system` | 220 |
| `dms` | 117 |
| `marketing` | 105 |
| `sale` | 103 |
| `purchase` | 92 |
| `crm` | 80 |
| `trade` | 72 |
| `hr` | 42 |
| `agreement` | 23 |
| **（推不出）** | **9** |

### 1.2 待人工判定（9 条）

| permission_code | 建议归属 | 依据（需人工补） |
| --- | --- | --- |
| `erp:fixed-asset:asset:depreciate` |  |  |
| `erp:fixed-asset:depreciation:calculate` |  |  |
| `erp:fixed-asset:purchase:accept` |  |  |
| `erp:fixed-asset:report:query` |  |  |
| `erp:partner:toggle-status` |  |  |
| `order:center:batchexport` |  |  |
| `user:manage` |  |  |
| `role:manage` |  |  |
| `permission:manage` |  |  |

## 2. 菜单（sys_menu，共 413 条）

### 2.1 推导分布

| module_code | 条数 |
| --- | --- |
| `finance` | 54 |
| `system` | 43 |
| `settings` | 41 |
| `warehouse` | 40 |
| `analytics` | 37 |
| `master-data` | 36 |
| `dms` | 34 |
| `trade` | 26 |
| `marketing` | 25 |
| `crm` | 24 |
| `purchase` | 17 |
| `sale` | 16 |
| `hr` | 14 |
| `agreement` | 3 |
| `base` | 3 |
| **（推不出）** | **0** |

### 2.2 依据来源分布（可核验推导是否健康）

- ① 前缀命中：210 条
- ④ 父链继承：102 条
- ③ mega 分组语义：97 条
- ② 平台通用（base）：3 条
- 其它：1 条

### 2.3 mega 分组节点核验（人工复核这张表即可覆盖大半判定）

| id | menu_code | 名称 | client | parent | type | 判定模块 | 依据 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 60001 | `mega:sale` | 销售 | tenant-admin | 0 | 0 | sale | mega 分组 `mega:sale` → sale |
| 60002 | `mega:purchase` | 采购 | tenant-admin | 0 | 0 | purchase | mega 分组 `mega:purchase` → purchase |
| 60003 | `mega:warehouse` | 仓储 | tenant-admin | 0 | 0 | warehouse | mega 分组 `mega:warehouse` → warehouse |
| 60005 | `mega:delivery` | 配送 | tenant-admin | 0 | 0 | dms | mega 分组 `mega:delivery` → dms |
| 60006 | `mega:finance` | 财务 | tenant-admin | 0 | 0 | finance | mega 分组 `mega:finance` → finance |
| 60007 | `mega:crm` | CRM | tenant-admin | 0 | 0 | crm | mega 分组 `mega:crm` → crm |
| 60008 | `mega:marketing` | 营销 | tenant-admin | 0 | 0 | marketing | mega 分组 `mega:marketing` → marketing |
| 60010 | `mega:analytics` | 分析 | tenant-admin | 0 | 0 | analytics | mega 分组 `mega:analytics` → analytics |
| 60011 | `mega:master-data` | 资料 | tenant-admin | 0 | 0 | master-data | mega 分组 `mega:master-data` → master-data |
| 60012 | `mega:settings` | 设置 | tenant-admin | 0 | 0 | settings | mega 分组 `mega:settings` → settings |
| 60013 | `mega:system` | 系统 | system-admin | 0 | 0 | system | mega 分组 `mega:system` → system |
| 60014 | `mega:hr` | 人力资源 | tenant-admin | 0 | 0 | hr | mega 分组 `mega:hr` → hr |
| 60015 | `mega:trade` | 交易 | tenant-admin | 0 | 0 | trade | mega 分组 `mega:trade` → trade |
| 60101 | `mega:crm:visit` | 外勤拜访 | tenant-admin | 60007 | 0 | crm | mega 分组 `mega:crm` → crm |
| 60102 | `mega:sale:order` | 订货业务 | tenant-admin | 60001 | 0 | sale | mega 分组 `mega:sale:order` → sale |
| 60103 | `mega:sale:transact` | 销售业务 | tenant-admin | 60001 | 0 | sale | mega 分组 `mega:sale:transact` → sale |
| 60104 | `mega:sale:query` | 销售查询 | tenant-admin | 60001 | 0 | sale | mega 分组 `mega:sale:query` → sale |
| 60105 | `mega:sale:order-center` | 订单中心 | tenant-admin | 60001 | 0 | sale | mega 分组 `mega:sale` → sale |
| 60201 | `mega:purchase:prepare` | 采购准备 | tenant-admin | 60002 | 0 | purchase | mega 分组 `mega:purchase:prepare` → purchase |
| 60202 | `mega:purchase:biz` | 采购业务 | tenant-admin | 60002 | 0 | purchase | mega 分组 `mega:purchase:biz` → purchase |
| 60203 | `mega:purchase:query` | 采购查询 | tenant-admin | 60002 | 0 | purchase | mega 分组 `mega:purchase:query` → purchase |
| 60301 | `mega:wh:other-io` | 其他出入库 | tenant-admin | 60003 | 0 | warehouse | mega 分组 `mega:wh` → warehouse |
| 60302 | `mega:wh:stocktake` | 盘点 | tenant-admin | 60003 | 0 | warehouse | mega 分组 `mega:wh` → warehouse |
| 60303 | `mega:wh:production` | 生产 | tenant-admin | 60003 | 0 | warehouse | mega 分组 `mega:wh` → warehouse |
| 60304 | `mega:wh:alert` | 库存预警 | tenant-admin | 60003 | 0 | warehouse | mega 分组 `mega:wh` → warehouse |
| 60305 | `mega:wh:lend` | 借进借出 | tenant-admin | 60003 | 0 | warehouse | mega 分组 `mega:wh` → warehouse |
| 60311 | `mega:wh:quality` | 质量管理 | tenant-admin | 60003 | 0 | warehouse | mega 分组 `mega:wh` → warehouse |
| 60312 | `mega:wh:inventory-work` | 库内作业 | tenant-admin | 60003 | 0 | warehouse | mega 分组 `mega:wh` → warehouse |
| 60401 | `mega:dr:dispatch` | 配送业务 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dr` → dms |
| 60402 | `mega:dr:ship` | 物流配送 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dr` → dms |
| 60403 | `mega:wh:receive` | 收货业务 | tenant-admin | 60005 | 0 | warehouse | mega 分组 `mega:wh` → warehouse |
| 60501 | `mega:dms:route` | 配送路线 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dms` → dms |
| 60502 | `mega:dms:people-vehicle` | 人车管理 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dms` → dms |
| 60504 | `mega:dms:dispatch` | 调度管理 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dms` → dms |
| 60505 | `mega:dms:tracking` | 配送跟踪 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dms` → dms |
| 60506 | `mega:dms:config` | 配送配置 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dms` → dms |
| 60507 | `mega:dms:settlement` | 结算收款 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dms` → dms |
| 60601 | `mega:fin:receipt` | 收款 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60602 | `mega:fin:payment` | 付款 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60603 | `mega:fin:income-expense` | 收入支出 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60604 | `mega:fin:accounting` | 账务处理 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60605 | `mega:fin:ledger` | 账簿 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60606 | `mega:fin:report` | 财务报表 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60607 | `mega:fin:asset` | 资产管理 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60608 | `mega:fin:budget` | 预算管理 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60609 | `mega:fin:expense` | 费用管理 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60610 | `mega:fin:invoice` | 发票管理 | tenant-admin | 60006 | 0 | finance | mega 分组 `mega:fin` → finance |
| 60701 | `mega:crm:customer` | 客户管理 | tenant-admin | 60007 | 0 | crm | mega 分组 `mega:crm` → crm |
| 60702 | `mega:crm:lead` | 线索管理 | tenant-admin | 60007 | 0 | crm | mega 分组 `mega:crm` → crm |
| 60703 | `mega:crm:opportunity` | 商机管理 | tenant-admin | 60007 | 0 | crm | mega 分组 `mega:crm` → crm |
| 60704 | `mega:crm:quotation` | 报价管理 | tenant-admin | 60007 | 0 | crm | mega 分组 `mega:crm` → crm |
| 60705 | `mega:crm:contract` | 合同管理 | tenant-admin | 60007 | 0 | crm | mega 分组 `mega:crm` → crm |
| 60707 | `mega:crm:report` | CRM报表 | tenant-admin | 60007 | 0 | crm | mega 分组 `mega:crm` → crm |
| 60801 | `mega:mkt:member` | 会员中心 | tenant-admin | 60008 | 0 | marketing | mega 分组 `mega:mkt` → marketing |
| 60802 | `mega:mkt:activity` | 营销活动 | tenant-admin | 60008 | 0 | marketing | mega 分组 `mega:mkt` → marketing |
| 60803 | `mega:mkt:mall` | 商城营销 | tenant-admin | 60008 | 0 | marketing | mega 分组 `mega:mkt` → marketing |
| 60804 | `mega:mkt:promotion` | 营销推广 | tenant-admin | 60008 | 0 | marketing | mega 分组 `mega:mkt` → marketing |
| 60901 | `mega:mall:order` | 订单处理 | tenant-admin | 61502 | 0 | trade | mega 分组 `mega:mall` → trade |
| 61001 | `mega:ana:doc-center` | 综合单据 | tenant-admin | 60010 | 0 | analytics | mega 分组 `mega:ana` → analytics |
| 61002 | `mega:ana:ps-analytics` | 采销分析 | tenant-admin | 60010 | 0 | analytics | mega 分组 `mega:ana` → analytics |
| 61003 | `mega:ana:wh-analytics` | 仓配分析 | tenant-admin | 60010 | 0 | analytics | mega 分组 `mega:ana` → analytics |
| 61004 | `mega:ana:commission` | 提成分析 | tenant-admin | 60010 | 0 | analytics | mega 分组 `mega:ana` → analytics |
| 61005 | `mega:ana:fin-analytics` | 财务分析 | tenant-admin | 60010 | 0 | analytics | mega 分组 `mega:ana` → analytics |
| 61006 | `mega:ana:mkt-analytics` | 营销分析 | tenant-admin | 60010 | 0 | analytics | mega 分组 `mega:ana` → analytics |
| 61101 | `mega:md:product` | 商品管理 | tenant-admin | 60011 | 0 | master-data | mega 分组 `mega:md` → master-data |
| 61102 | `mega:md:partner` | 往来单位 | tenant-admin | 60011 | 0 | master-data | mega 分组 `mega:md` → master-data |
| 61103 | `mega:md:warehouse` | 仓库管理 | tenant-admin | 60011 | 0 | master-data | mega 分组 `mega:md` → master-data |
| 61104 | `mega:md:delivery` | 配送管理 | tenant-admin | 60011 | 0 | master-data | mega 分组 `mega:md` → master-data |
| 61106 | `mega:md:fin-account` | 财务账户 | tenant-admin | 60011 | 0 | master-data | mega 分组 `mega:md` → master-data |
| 61107 | `mega:md:payment-config` | 支付管理 | tenant-admin | 60011 | 0 | master-data | mega 分组 `mega:md` → master-data |
| 61201 | `mega:set:sys-config` | 系统配置 | tenant-admin | 60012 | 0 | settings | mega 分组 `mega:set` → settings |
| 61202 | `mega:set:data-entry` | 数据录入 | tenant-admin | 60012 | 0 | settings | mega 分组 `mega:set` → settings |
| 61203 | `mega:set:account` | 账套操作 | tenant-admin | 60012 | 0 | settings | mega 分组 `mega:set` → settings |
| 61204 | `mega:set:fin-config` | 财务设置 | tenant-admin | 60012 | 0 | settings | mega 分组 `mega:set` → settings |
| 61205 | `mega:set:printing` | 打印管理 | tenant-admin | 60012 | 0 | settings | mega 分组 `mega:set` → settings |
| 61206 | `mega:set:workflow` | 工作流 | tenant-admin | 60012 | 0 | settings | mega 分组 `mega:set` → settings |
| 61207 | `mega:set:approval` | 审批 | tenant-admin | 60012 | 0 | settings | mega 分组 `mega:set` → settings |
| 61208 | `mega:set:agreement` | 协议契约 | tenant-admin | 60012 | 0 | agreement | 分组名即 agreement 模块（协议），不应继承 settings |
| 61301 | `mega:sys:tenant` | 租户管理 | system-admin | 60013 | 0 | system | mega 分组 `mega:sys` → system |
| 61302 | `mega:sys:module` | 模块管理 | system-admin | 60013 | 0 | system | mega 分组 `mega:sys` → system |
| 61303 | `mega:sys:monitor` | 系统监控 | system-admin | 60013 | 0 | system | mega 分组 `mega:sys` → system |
| 61304 | `mega:sys:data` | 数据管理 | system-admin | 60013 | 0 | system | mega 分组 `mega:sys` → system |
| 61305 | `mega:sys:devtools` | 开发工具 | system-admin | 60013 | 0 | system | mega 分组 `mega:sys` → system |
| 61306 | `mega:sys:platform` | 平台设置 | system-admin | 60013 | 0 | system | mega 分组 `mega:sys` → system |
| 61307 | `mega:sys:admin` | 系统管理 | system-admin | 60013 | 0 | system | mega 分组 `mega:sys` → system |
| 61308 | `mega:sys:agreement` | 协议契约 | system-admin | 60013 | 0 | system | 平台侧协议条款维护，属平台模块 |
| 61401 | `mega:hr:employee` | 员工管理 | tenant-admin | 60014 | 0 | hr | mega 分组 `mega:hr` → hr |
| 61402 | `mega:hr:attendance` | 考勤管理 | tenant-admin | 60014 | 0 | hr | mega 分组 `mega:hr` → hr |
| 61403 | `mega:hr:salary` | 薪资管理 | tenant-admin | 60014 | 0 | hr | mega 分组 `mega:hr` → hr |
| 61404 | `mega:hr:organization` | 组织管理 | tenant-admin | 60014 | 0 | hr | mega 分组 `mega:hr` → hr |
| 61405 | `mega:hr:staff` | 职员管理 | tenant-admin | 60014 | 0 | hr | mega 分组 `mega:hr` → hr |
| 61406 | `mega:hr:recruitment` | 招聘管理 | tenant-admin | 60014 | 0 | hr | mega 分组 `mega:hr` → hr |
| 61502 | `mega:trade:mall-order` | 商城订单 | tenant-admin | 60015 | 0 | trade | mega 分组 `mega:trade` → trade |
| 61506 | `mega:dms:api-monitor` | API监控 | tenant-admin | 60005 | 0 | dms | mega 分组 `mega:dms` → dms |
| 61508 | `mega:trade:payment` | 支付结算 | tenant-admin | 60015 | 0 | trade | mega 分组 `mega:trade` → trade |
| 61509 | `mega:trade:mall-biz` | 商城管理 | tenant-admin | 60015 | 0 | trade | mega 分组 `mega:trade` → trade |
| 61510 | `mega:trade:mall-config` | 商城设置 | tenant-admin | 60015 | 0 | trade | mega 分组 `mega:trade` → trade |
| 61511 | `mega:trade:external-platform` | 外部平台 | tenant-admin | 60015 | 0 | trade | mega 分组 `mega:trade` → trade |

## 3. 回填后的模块门覆盖面

- 权限码：1841/1850 有归属
- 菜单码：413/413 有归属
- 归属 `base`（不参与模块门）：3 条
