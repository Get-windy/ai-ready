# 报告索引（docs/reports/）

> 2026-10-06 文档收敛：原先散在仓库根目录的 24 份审计/方案报告统一移入 `docs/reports/`，
> 根目录只保留两份面向 AI 开发的规范文档（`AGENTS.md`、`AI_DEVELOPER_RULES.md`）。
> 移动只改路径、不改文件名，故历史记录中以**文件名**引用它们的地方仍然有效。

## 一、主文档 / 主清单（持续更新，读之前先看这里）

| 文件 | 主题 | 日期 |
|---|---|---|
| `MASTER_TODO_20260920.md` | 数据链路断点主待办清单（13 模块编号体系 + 拍板项 + 可直接动手项） | 2026-09-20 |
| `PERMISSION_MODEL_RESEARCH_20260927.md` | 权限系统 Odoo 六层模型改造主文档（§8 落地、§9 部门数据隔离） | 2026-09-27 |

## 二、有未完项 / 仍在推进

| 文件 | 主题 | 现状 |
|---|---|---|
| `BILL_STATE_ACTION_AUDIT_20260930.md` | 单据「状态 × 按钮可用性」全栈审计 | 列表页 P0+P1 已落地；服务端能力集仅 2 个单据（销售出库/采购入库），待铺开 |
| `CLEANUP_EXECUTION_20260930.md` | 清理执行记录（承接下方 RECHECK） | 三项待裁决：Feature Flag 未接线 / 统一「按身份删」语义 / 打印 v1 整链退役 |
| `CLEANUP_RECHECK_20260930.md` | 上一轮清理的复检 | 结论已由 EXECUTION 承接 |
| `FINANCE_PERMISSION_PLAN_20260927.md` | 财务权限归层方案 | 计划 |
| `CI-SMOKE-TRIAGE-20261006.md` | 可 CI 的冒烟/回归集分诊（139 个 e2e 脚本为何进不了 CI） | 结论：需先做可移植化 + CI 测试账号 |
| `module-map-and-tenant-ignore-audit-20261006.md` | 模块映射 7 项红定性 + 忽略清单 10 张表三分类 + 4 页状态按钮处置 | 含待批准的修数 SQL（前缀表脏行） |

## 三、历史归档（结论多已落地或已被取代）

### 模块全栈审计

| 文件 | 模块 |
|---|---|
| `PURCHASE_AUDIT_REPORT_20260922.md` | 采购 |
| `SALES_MODULE_AUDIT_20260922.md` | 销售 |
| `ANALYTICS_MODULE_AUDIT_20260923.md` | 分析 |
| `CRM_MODULE_AUDIT_20260923.md` | CRM |
| `DMS_MODULE_AUDIT_20260923.md` | 配送（DMS） |
| `FINANCE_MODULE_AUDIT_20260923.md` | 财务 |
| `HR_MODULE_AUDIT_20260923.md` | 人力资源 |
| `STORAGE_MODULE_AUDIT_20260923.md` | 仓储 |
| `TRADE_MODULE_AUDIT_20260923.md` | 交易 |
| `MARKETING_MODULE_AUDIT_20260924.md` | 营销 |
| `MD_MODULE_AUDIT_20260924.md` | 资料（主数据） |
| `SETTINGS_MODULE_AUDIT_20260924.md` | 设置 |
| `SYSTEM_MODULE_AUDIT_20260924.md` | 系统（平台控制台） |

### 清理 / 去重专项

| 文件 | 主题 |
|---|---|
| `CLEANUP_SCOPE_20260919.md` | 清理范围界定 |
| `CLEANUP_DECISIONS_20260919.md` | 清理裁定 |
| `CLEANUP_AUDIT_REPORT.md` | 清理审计总报告 |
| `FUNCTION_DUPLICATE_AUDIT.md` | 功能重复审计 |
| `TABLE_DUPLICATE_AUDIT.md` | 表重复审计 |

## 四、相关目录

- `docs/audit-20260930/` — 2026-09-30 专项审计（含修复进度）
- `docs/decisions-20260930/` — 同期裁定记录
- `docs/old/` — 更早期的规划/设计/差距分析
- `docs/archive/` — 零散归档件

> 新增报告请**直接放 `docs/reports/`**，不要再堆到根目录；归档一份就在这里挂一行。
