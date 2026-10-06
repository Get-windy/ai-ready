# tools/ 目录清单（自动生成，勿手改）

> 生成器：`tools/gen-tools-manifest.py`；被跟踪文件 **524** 个，合计约 11.6 MB。

清单给的是**事实**：分类、引用情况、快照体积。`零引用` 只是「一次性脚本/快照」的**候选**，
不等于可删 —— 验收脚本常常只人工运行、不被任何文件引用。删除前逐个判定。

## 一、按用途分类

| 分类 | 文件数 | 例子 |
|---|---|---|
| 验收/回归 | 180 | `e2e-accounting-subject.cjs`, `e2e-analytics.cjs`, `e2e-api-monitor.cjs` |
| 审计 | 86 | `audit-analytics-contract.py`, `audit-api-usage.py`, `audit-authz-coverage.py` |
| 其它工具 | 66 | `ad-e2e.cjs`, `analyze-fallback-menu-gap.py`, `apply_sql_migration.py` |
| 对标抓取(ql361) | 57 | `ql361-accounting-subject-probe-tree.cjs`, `ql361-accounting-subject-probe.cjs`, `ql361-api-harvest.py` |
| 运维SQL | 42 | `cleanup-partner-e2e-attachments.sql`, `e2e-accounting-subject-user.sql`, `e2e-dispatch-order-user.sql` |
| 探针/诊断 | 23 | `diag-analytics-purchase-analysis.cjs`, `probe-barcode3.cjs`, `probe-barcode6.cjs` |
| 快照/产物(json) | 21 | `analyze-fallback-menu-gap.json`, `audit-api-usage.json`, `audit-bill-button-gating.json` |
| 数据/迁移一次性 | 19 | `fix-header-only-vouchers.py`, `fix-image-columns.py`, `fix-sales-config-data.py` |
| 门禁/入口 | 14 | `build-backend.sh`, `check-amount-consistency.py`, `check-api-mapping-conflicts.py` |
| 生成器 | 12 | `classify-orphan-pages.py`, `classify-zombie-permissions.py`, `gen-document-template.py` |
| 说明文档 | 4 | `README.md`, `audit-duplicate-tables-diff.md`, `system-audit-backend-report.md` |

## 二、快照/产物（*.json）

| 文件 | 大小 |
|---|---|
| `tools/system-contract.json` | 2550 KB |
| `tools/audit-duplicate-tables.json` | 1089 KB |
| `tools/system-backend.json` | 607 KB |
| `tools/audit-permission-codes.json` | 524 KB |
| `tools/schema-snapshot.json` | 429 KB |
| `tools/system-db.json` | 285 KB |
| `tools/audit-api-usage.json` | 217 KB |
| `tools/audit-bill-button-gating.json` | 169 KB |
| `tools/audit-orphan-pages.json` | 66 KB |
| `tools/audit-duplicate-apis.json` | 48 KB |
| `tools/system-assembly.json` | 35 KB |
| `tools/system-menu.json` | 27 KB |
| `tools/audit-wms-permission-consumers.json` | 23 KB |
| `tools/system-spec.json` | 21 KB |
| `tools/zombie-permissions.json` | 21 KB |
| `tools/system-fe-perm.json` | 9 KB |
| `tools/analyze-fallback-menu-gap.json` | 6 KB |
| `tools/audit-duplicate-code.json` | 3 KB |
| `tools/classify-orphan-pages.json` | 3 KB |
| `tools/audit-duplicate-pages.json` | 2 KB |
| `tools/audit-selection-binding.json` | 1 KB |

## 三、零引用清单（一次性脚本/快照候选）

共 113 个；按分类归并：

### 对标抓取(ql361)（35）

- `tools/ql361-api-harvest.py`
- `tools/ql361-aux-probe2.cjs`
- `tools/ql361-aux-unitgroup-probe3.cjs`
- `tools/ql361-baseinfo-probe.py`
- `tools/ql361-basic-probe2.py`
- `tools/ql361-bill-status-probe.py`
- `tools/ql361-captcha-get.cjs`
- `tools/ql361-captcha-probe2.cjs`
- `tools/ql361-cat-gap-debug.py`
- `tools/ql361-goods-probe.py`
- `tools/ql361-goodsprice-capture.cjs`
- `tools/ql361-handson-grab.cjs`
- `tools/ql361-image-crawl.cjs`
- `tools/ql361-image-probe2.cjs`
- `tools/ql361-incremental-window-probe.py`
- `tools/ql361-login.cjs`
- `tools/ql361-menu-capture.cjs`
- `tools/ql361-menu-probe.cjs`
- `tools/ql361-menu-tree.cjs`
- `tools/ql361-metadata-probe.py`
- `tools/ql361-nav-probe.cjs`
- `tools/ql361-partycategory-tree-probe.py`
- `tools/ql361-period-capture.cjs`
- `tools/ql361-price-capture.cjs`
- `tools/ql361-print-template-probe.cjs`
- `tools/ql361-product-crawl.cjs`
- `tools/ql361-product-price-crawl3.cjs`
- `tools/ql361-product-price-crawl5.cjs`
- `tools/ql361-slider-debug.cjs`
- `tools/ql361-statusfilter-probe.py`
- `tools/ql361-supplier-crawl.cjs`
- `tools/ql361-sync-probe.py`
- `tools/ql361-tab-probe.cjs`
- `tools/ql361-template-grab.cjs`
- `tools/ql361-warehouse-capture.cjs`

### 其它工具（20）

- `tools/analyze-fallback-menu-gap.py`
- `tools/capture-logistics-ui.cjs`
- `tools/clean-tenant-sync-data.py`
- `tools/credentials.py`
- `tools/erp-page-audit.py`
- `tools/erp-ui-login-probe.cjs`
- `tools/erp-ui-verify.cjs`
- `tools/erp_driver.py`
- `tools/field_labels.py`
- `tools/flyway-apply-file.py`
- `tools/generate_missing_ddl.py`
- `tools/refresh-unposted-status.py`
- `tools/seed_barcode.py`
- `tools/smoke-md-grade-ui.cjs`
- `tools/sync-basic-info-extra.py`
- `tools/sync-partycategory-run.py`
- `tools/tenant-data-audit.py`
- `tools/test-sync-one-bill.py`
- `tools/tm-clearance-check.mjs`
- `tools/tm-clearance-names.txt`

### 验收/回归（20）

- `tools/e2e-md-location-all-warehouse.cjs`
- `tools/e2e-party-grade-api.cjs`
- `tools/e2e-system-cleanup-params.cjs`
- `tools/e2e-table-pagination-expand.cjs`
- `tools/verify-composite-role.py`
- `tools/verify-customer-grade-consolidation.py`
- `tools/verify-menu-derivation.cjs`
- `tools/verify-outbound-readonly.cjs`
- `tools/verify-outbound-state-matrix.py`
- `tools/verify-preset-role-protection.cjs`
- `tools/verify-price-sensitive-panel.cjs`
- `tools/verify-sale-shipment-e2e.cjs`
- `tools/verify-saleorder-pick-dispatch-e2e.cjs`
- `tools/verify-sync-mapping-page.cjs`
- `tools/verify-sync-mapping.py`
- `tools/verify-sync-resolver-parties.py`
- `tools/verify-tenant-readable-perms.py`
- `tools/verify-tenant-role-init.cjs`
- `tools/verify-tenant-sync.py`
- `tools/verify-workflow-tabs.cjs`

### 探针/诊断（13）

- `tools/probe-barcode3.cjs`
- `tools/probe-barcode6.cjs`
- `tools/probe-barcode7.cjs`
- `tools/probe-barcode8.cjs`
- `tools/probe-logistics-form3.cjs`
- `tools/probe-logistics-moremenu.cjs`
- `tools/probe-logistics-rowmore-menu.cjs`
- `tools/probe-logistics-tplcfg.cjs`
- `tools/probe-logistics.cjs`
- `tools/probe-product.cjs`
- `tools/probe-sidebar-collapsed.cjs`
- `tools/probe-ui-auth2.cjs`
- `tools/probe-unit-dom.cjs`

### 审计（7）

- `tools/audit-entity-column-types.py`
- `tools/audit-sync-columns.py`
- `tools/audit-sync-nulls.py`
- `tools/audit-table-expand.cjs`
- `tools/audit-tenant-permission-gap-fe.py`
- `tools/audit-tenant-permission-gap.py`
- `tools/audit-wms-permission-consumers.py`

### 运维SQL（6）

- `tools/cleanup-partner-e2e-attachments.sql`
- `tools/e2e-md-other-income-user.sql`
- `tools/e2e-partner-user.sql`
- `tools/e2e-payment-channel-user.sql`
- `tools/e2e-product-supplement-user.sql`
- `tools/e2e-warehouse-plan-user.sql`

### 数据/迁移一次性（6）

- `tools/fix-sync-party-fk.py`
- `tools/grant-tenant-admin-permissions.py`
- `tools/migrate-preauthorize-to-sacheck.py`
- `tools/patch-dms-overlay.py`
- `tools/seed-md-image-demo.cjs`
- `tools/seed-resultset-template.py`

### 门禁/入口（3）

- `tools/check-amount-consistency.py`
- `tools/check-supplier-ghost-rows.cjs`
- `tools/run-master-sync.py`

### 生成器（3）

- `tools/gen-document-template.py`
- `tools/gen-frontend-permission-seed.py`
- `tools/make-test-xlsx.py`

