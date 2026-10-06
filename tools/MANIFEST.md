# tools/ 目录清单（自动生成，勿手改）

> 生成器：`tools/gen-tools-manifest.py`；被跟踪文件 **529** 个，合计约 11.7 MB。

判定用**两个独立指标**（单看「零引用」会把验收脚本 100% 误判为可删）：

- **代码引用**：被 `.sh/.py/.cjs/.vue/.yml/...` 提及 —— 改了代码会不会漏改脚本；
- **运行痕迹**：有同名产物 / `tools/backups/` 有产物 / 被 `docs/**/*.md` 点名 —— 还有没有人在用。

**只有「零引用 + 零痕迹」才是真候选**；即便入列，也只是候选，删除仍需逐个判定。

## 一、按用途分类

| 分类 | 文件数 | 例子 |
|---|---|---|
| 验收/回归 | 180 | `e2e-accounting-subject.cjs`, `e2e-analytics.cjs`, `e2e-api-monitor.cjs` |
| 审计 | 87 | `audit-analytics-contract.py`, `audit-api-usage.py`, `audit-authz-coverage.py` |
| 其它工具 | 67 | `ad-e2e.cjs`, `analyze-fallback-menu-gap.py`, `apply_sql_migration.py` |
| 对标抓取(ql361) | 57 | `ql361-accounting-subject-probe-tree.cjs`, `ql361-accounting-subject-probe.cjs`, `ql361-api-harvest.py` |
| 运维SQL | 42 | `cleanup-partner-e2e-attachments.sql`, `e2e-accounting-subject-user.sql`, `e2e-dispatch-order-user.sql` |
| 探针/诊断 | 23 | `diag-analytics-purchase-analysis.cjs`, `probe-barcode3.cjs`, `probe-barcode6.cjs` |
| 快照/产物(json) | 21 | `analyze-fallback-menu-gap.json`, `audit-api-usage.json`, `audit-bill-button-gating.json` |
| 数据/迁移一次性 | 19 | `fix-header-only-vouchers.py`, `fix-image-columns.py`, `fix-sales-config-data.py` |
| 门禁/入口 | 15 | `build-backend.sh`, `check-amount-consistency.py`, `check-api-mapping-conflicts.py` |
| 生成器 | 13 | `classify-orphan-pages.py`, `classify-zombie-permissions.py`, `gen-document-template.py` |
| 说明文档 | 5 | `MANIFEST.md`, `README.md`, `audit-duplicate-tables-diff.md` |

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

## 三、真候选（零引用 + 零痕迹）

共 **110** 个。按分类归并：

### 对标抓取(ql361)（37）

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
- `tools/ql361-print-template-convert.py`
- `tools/ql361-print-template-probe.cjs`
- `tools/ql361-product-crawl.cjs`
- `tools/ql361-product-price-crawl3.cjs`
- `tools/ql361-product-price-crawl5.cjs`
- `tools/ql361-settings-probe.cjs`
- `tools/ql361-slider-debug.cjs`
- `tools/ql361-statusfilter-probe.py`
- `tools/ql361-supplier-crawl.cjs`
- `tools/ql361-sync-probe.py`
- `tools/ql361-tab-probe.cjs`
- `tools/ql361-template-grab.cjs`
- `tools/ql361-warehouse-capture.cjs`

### 其它工具（22）

- `tools/archive-runtime-logs.sh`
- `tools/capture-logistics-ui.cjs`
- `tools/clean-tenant-sync-data.py`
- `tools/erp-page-audit.py`
- `tools/erp-ui-login-probe.cjs`
- `tools/erp-ui-verify.cjs`
- `tools/erp_driver.py`
- `tools/field_labels.py`
- `tools/flyway-apply-file.py`
- `tools/freeze-resultset-columns.py`
- `tools/generate_missing_ddl.py`
- `tools/refresh-unposted-status.py`
- `tools/resync-bills.py`
- `tools/seed_barcode.py`
- `tools/smoke-md-grade-ui.cjs`
- `tools/sync-basic-info-extra.py`
- `tools/sync-partycategory-run.py`
- `tools/system-peek.py`
- `tools/tenant-data-audit.py`
- `tools/test-sync-one-bill.py`
- `tools/tm-clearance-check.mjs`
- `tools/tm-clearance-names.txt`

### 验收/回归（22）

- `tools/e2e-dispatch-order-sourcedoc.cjs`
- `tools/e2e-md-location-all-warehouse.cjs`
- `tools/e2e-party-grade-api.cjs`
- `tools/e2e-system-cleanup-params.cjs`
- `tools/e2e-table-pagination-expand.cjs`
- `tools/verify-composite-role.py`
- `tools/verify-config-tenant.cjs`
- `tools/verify-customer-grade-consolidation.py`
- `tools/verify-menu-derivation.cjs`
- `tools/verify-outbound-readonly.cjs`
- `tools/verify-outbound-state-matrix.py`
- `tools/verify-preset-role-protection.cjs`
- `tools/verify-price-sensitive-panel.cjs`
- `tools/verify-purchase-contract.cjs`
- `tools/verify-sale-shipment-e2e.cjs`
- `tools/verify-saleorder-pick-dispatch-e2e.cjs`
- `tools/verify-sync-resolver-parties.py`
- `tools/verify-tenant-hardening.cjs`
- `tools/verify-tenant-readable-perms.py`
- `tools/verify-tenant-role-init.cjs`
- `tools/verify-tenant-sync.py`
- `tools/verify-workflow-tabs.cjs`

### 数据/迁移一次性（8）

- `tools/fix-sync-party-fk.py`
- `tools/grant-tenant-admin-permissions.py`
- `tools/migrate-document-print.py`
- `tools/migrate-preauthorize-to-sacheck.py`
- `tools/patch-dms-overlay.py`
- `tools/seed-md-image-demo.cjs`
- `tools/seed-mock-unified-code.cjs`
- `tools/seed-resultset-template.py`

### 探针/诊断（6）

- `tools/probe-barcode7.cjs`
- `tools/probe-barcode8.cjs`
- `tools/probe-bill-detail-header.py`
- `tools/probe-sidebar-collapsed.cjs`
- `tools/probe-ui-auth2.cjs`
- `tools/probe-unit-dom.cjs`

### 审计（5）

- `tools/audit-menu-module-gate.py`
- `tools/audit-sales-module.py`
- `tools/audit-sync-columns.py`
- `tools/audit-sync-nulls.py`
- `tools/audit-table-expand.cjs`

### 生成器（4）

- `tools/gen-document-template.py`
- `tools/gen-frontend-permission-seed.py`
- `tools/gen-tools-manifest.py`
- `tools/make-test-xlsx.py`

### 门禁/入口（3）

- `tools/check-amount-consistency.py`
- `tools/check-supplier-ghost-rows.cjs`
- `tools/run-master-sync.py`

### 运维SQL（3）

- `tools/e2e-partner-user.sql`
- `tools/e2e-product-supplement-user.sql`
- `tools/e2e-warehouse-plan-user.sql`

## 四、零代码引用但**有运行痕迹**（不是候选，别删）

共 **241** 个 —— 没有代码引用，但有产物或被报告点名，
说明仍有人人工在跑：

| 文件 | 痕迹 |
|---|---|
| `tools/acceptance/ad-e2e.cjs` | `docs×2` |
| `tools/analyze-fallback-menu-gap.py` | `analyze-fallback-menu-gap.json` |
| `tools/audit-analytics-contract.py` | `docs×4` |
| `tools/audit-authz-coverage.py` | `docs×4` |
| `tools/audit-backend-status-guard.py` | `docs×5` |
| `tools/audit-bill-button-gating.py` | `audit-bill-button-gating.json`, `docs×4` |
| `tools/audit-bill-date-columns.py` | `docs×3` |
| `tools/audit-bill-detail-coverage.py` | `docs×2` |
| `tools/audit-crud-endpoint-state-guard.py` | `docs×1` |
| `tools/audit-dms-api-wiring.py` | `docs×2` |
| `tools/audit-dms-backend.py` | `docs×1` |
| `tools/audit-dms-deadcode.py` | `docs×1` |
| `tools/audit-dms-frontend.py` | `docs×1` |
| `tools/audit-dms-menu-runtime.cjs` | `docs×1` |
| `tools/audit-dms-menu.py` | `audit-dms-menu-runtime.cjs`, `docs×3` |
| `tools/audit-dms-recheck.py` | `docs×2` |
| `tools/audit-dms-tenant-flow.cjs` | `docs×1` |
| `tools/audit-dual-entry-menu.py` | `docs×1` |
| `tools/audit-duplicate-apis.py` | `audit-duplicate-apis.json`, `docs×1` |
| `tools/audit-duplicate-code.py` | `audit-duplicate-code.json`, `docs×1` |
| `tools/audit-duplicate-pages.py` | `audit-duplicate-pages.json`, `docs×1` |
| `tools/audit-duplicate-tables-diff.py` | `audit-duplicate-tables-diff.md`, `docs×2` |
| `tools/audit-endpoint-hits.py` | `docs×3` |
| `tools/audit-field-mapping-coverage.py` | `docs×1` |
| `tools/audit-hr-api-wiring.py` | `docs×2` |
| `tools/audit-hr-db.py` | `docs×2` |
| `tools/audit-hr-deadcode.py` | `docs×3` |
| `tools/audit-hr-frontend-api.py` | `docs×2` |
| `tools/audit-hr-frontend.py` | `audit-hr-frontend-api.py`, `docs×1` |
| `tools/audit-hr-menu-visibility.cjs` | `docs×3` |
| `tools/audit-hr-menu.py` | `audit-hr-menu-visibility.cjs`, `docs×2` |
| `tools/audit-icons-vue.cjs` | `docs×4` |
| `tools/audit-image-columns.py` | `docs×2` |
| `tools/audit-marketing-runtime.cjs` | `docs×4` |
| `tools/audit-marketing-ui.cjs` | `docs×1` |
| `tools/audit-md-db.py` | `docs×3` |
| `tools/audit-md-menu.py` | `docs×5` |
| `tools/audit-md-probe.py` | `docs×1` |
| `tools/audit-md-refs.py` | `docs×1` |
| `tools/audit-storage-api-wiring.py` | `docs×1` |
| `tools/audit-storage-backend.py` | `docs×1` |
| `tools/audit-storage-deadcode.py` | `docs×1` |
| `tools/audit-storage-frontend.py` | `docs×1` |
| `tools/audit-storage-menu.py` | `docs×1` |
| `tools/audit-system-assembly.py` | `docs×3` |
| `tools/audit-system-backend.py` | `docs×4` |
| `tools/audit-system-contract.py` | `docs×3` |
| `tools/audit-system-db.py` | `docs×4` |
| `tools/audit-system-fe-perm.py` | `docs×3` |
| `tools/audit-system-menu.py` | `docs×3` |
| `tools/audit-system-spec.py` | `docs×2` |
| `tools/audit-tenant-context.cjs` | `docs×3` |
| `tools/audit-tenant-permission-gap-fe.py` | `docs×1` |
| `tools/audit-tenant-permission-gap.py` | `audit-tenant-permission-gap-fe.py` |
| `tools/audit-trade-deadcode.py` | `docs×4` |
| `tools/audit-trade-module.py` | `docs×4` |
| `tools/audit-unique-key-mapping.py` | `docs×1` |
| `tools/acceptance/bank-tree-shot.cjs` | `docs×1` |
| `tools/acceptance/budget-exec-check.cjs` | `docs×2` |
| `tools/acceptance/budget-exec-ui-check.cjs` | `docs×2` |
| `tools/check-api-mapping-conflicts.py` | `docs×1` |
| `tools/acceptance/check-entity-columns.cjs` | `docs×1` |
| `tools/check-menu-list-paths.py` | `docs×1` |
| `tools/check-print-wiring.py` | `docs×6` |
| `tools/classify-orphan-pages.py` | `classify-orphan-pages.json`, `docs×5` |
| `tools/classify-zombie-permissions.py` | `docs×5` |
| `tools/cleanup-partner-e2e-attachments.sql` | `docs×1` |
| `tools/copy-ql361-shots.cjs` | `docs×2` |
| `tools/credentials.py` | `credentials.cjs` |
| `tools/diag-analytics-purchase-analysis.cjs` | `docs×2` |
| `tools/e2e-barcode.cjs` | `docs×3` |
| `tools/e2e-billdetailtable-regression.cjs` | `docs×3` |
| `tools/e2e-budget-plan.cjs` | `docs×2` |
| `tools/e2e-cert-upload.cjs` | `docs×1` |
| `tools/e2e-customer-area.cjs` | `docs×1` |
| `tools/e2e-customer.cjs` | `e2e-customer-area.cjs`, `docs×1` |
| `tools/e2e-dms-channel.cjs` | `e2e-dms-channel-seed.sql`, `docs×2` |
| `tools/e2e-dms-config-params.cjs` | `e2e-dms-config-params-user.sql`, `docs×1` |
| `tools/e2e-dms-dashboard.cjs` | `e2e-dms-dashboard-seed.sql`, `e2e-dms-dashboard-user.sql`, `docs×1` |
| `tools/e2e-dms-dispatch-task.cjs` | `e2e-dms-dispatch-task-user.sql`, `docs×3` |
| `tools/e2e-dms-dispatch.cjs` | `e2e-dms-dispatch-task-user.sql`, `e2e-dms-dispatch-task.cjs`, `e2e-dms-dispatch-user.sql`, `docs×1` |
| `tools/e2e-dms-payment.cjs` | `docs×2` |
| `tools/e2e-dms-realtime-tracking.cjs` | `e2e-dms-realtime-tracking-user.sql`, `docs×1` |
| `tools/e2e-dms-rider.cjs` | `e2e-dms-rider-user.sql`, `docs×1` |
| `tools/e2e-dms-route-list.cjs` | `e2e-dms-route-list-collect.sql`, `e2e-dms-route-list-user.sql`, `docs×2` |
| `tools/e2e-dms-route.cjs` | `e2e-dms-route-list-collect.sql`, `e2e-dms-route-list-user.sql`, `e2e-dms-route-list.cjs`, `docs×2` |
| `tools/e2e-dms-settlement.cjs` | `docs×1` |
| `tools/e2e-dms-sign.cjs` | `e2e-dms-sign-user.sql`, `docs×1` |
| `tools/e2e-dms-tracking.cjs` | `e2e-dms-tracking-user.sql`, `docs×1` |
| `tools/e2e-dms-vehicle.cjs` | `e2e-dms-vehicle-user.sql`, `docs×1` |
| `tools/e2e-driver-my-route.cjs` | `docs×1` |
| `tools/e2e-driver-sign.cjs` | `e2e-driver-sign-user.sql`, `docs×3` |
| `tools/e2e-driver-verification.cjs` | `docs×1` |
| `tools/e2e-effective-permission.cjs` | `docs×2` |
| `tools/e2e-expense-stats.cjs` | `docs×3` |
| `tools/e2e-finance-audit.cjs` | `docs×2` |
| `tools/e2e-hr-staff.cjs` | `docs×4` |
| `tools/e2e-linked-account.cjs` | `docs×1` |
| `tools/e2e-logistics-import.py` | `docs×3` |
| `tools/e2e-logistics.cjs` | `e2e-logistics-import.py`, `e2e-logistics-ship-user.sql`, `e2e-logistics-ship.cjs`, `e2e-logistics-user.sql`, `docs×3` |
| `tools/e2e-md-location-ui.cjs` | `docs×1` |
| `tools/e2e-md-other-income-user.sql` | `docs×1` |
| `tools/e2e-md-other-income.cjs` | `e2e-md-other-income-user.sql` |
| `tools/e2e-md-route.cjs` | `e2e-md-route-user.sql`, `docs×1` |
| `tools/e2e-order-pool.cjs` | `docs×2` |
| `tools/e2e-payment-account.cjs` | `e2e-payment-account-user.sql` |
| `tools/e2e-payment-channel-user.sql` | `docs×1` |
| `tools/e2e-payment-channel.cjs` | `e2e-payment-channel-user.sql`, `docs×1` |
| `tools/e2e-product-form-ui.cjs` | `e2e-product-form-ui2.cjs`, `docs×1` |
| `tools/e2e-product-form-ui2.cjs` | `docs×1` |
| `tools/e2e-product-price-api.cjs` | `docs×1` |
| `tools/e2e-product-price-ui.cjs` | `docs×1` |
| `tools/e2e-product-tag.cjs` | `docs×1` |
| `tools/e2e-product-ui.cjs` | `docs×1` |
| `tools/e2e-product-unit.cjs` | `e2e-product-unitgroup-pick.cjs`, `docs×1` |
| `tools/e2e-product-user.sql` | `docs×1` |
| `tools/e2e-product.cjs` | `e2e-product-form-ui.cjs`, `e2e-product-form-ui2.cjs`, `e2e-product-price-api.cjs`, `e2e-product-price-ui.cjs`, `docs×1` |
| `tools/e2e-profit-report-menu.cjs` | `docs×1` |
| `tools/e2e-profit-report.cjs` | `e2e-profit-report-menu.cjs`, `docs×1` |
| `tools/e2e-purchase-receive.cjs` | `e2e-purchase-receive-user.sql`, `docs×1` |
| `tools/e2e-sale-logistics.cjs` | `docs×1` |
| `tools/e2e-sale-order.cjs` | `docs×1` |
| `tools/e2e-sale-pre-order-print.cjs` | `docs×1` |
| `tools/e2e-scheduler-job.cjs` | `e2e-scheduler-job-user.sql`, `docs×1` |
| `tools/e2e-settings-user.sql` | `docs×4` |
| `tools/e2e-settings.cjs` | `e2e-settings-user.sql`, `docs×74` |
| `tools/e2e-ship-query.cjs` | `e2e-ship-query-user.sql`, `docs×1` |
| `tools/e2e-system-fixes.cjs` | `docs×1` |
| `tools/e2e-system.cjs` | `e2e-system-cleanup-params.cjs`, `e2e-system-fixes.cjs`, `docs×84` |
| `tools/e2e-vehicle-maintenance.cjs` | `e2e-vehicle-maintenance-user.sql`, `docs×2` |
| `tools/e2e-warehouse-plan-api.cjs` | `docs×2` |
| `tools/e2e-warehouse-plan-extra.cjs` | `docs×1` |
| `tools/e2e-warehouse-plan-ui-extra.cjs` | `docs×1` |
| `tools/erp-api.py` | `docs×4` |
| `tools/erp-ui-probe.cjs` | `docs×1` |
| `tools/erp-ui-shot.cjs` | `docs×1` |
| `tools/fix-header-only-vouchers.py` | `docs×2` |
| `tools/fix-image-columns.py` | `docs×1` |
| `tools/fix-sales-config-data.py` | `docs×1` |
| `tools/acceptance/fixture-doc-query.cjs` | `docs×2` |
| `tools/gen-dual-entry-paths.py` | `docs×1` |
| `tools/grant-dms-permissions.py` | `docs×1` |
| `tools/grant-md-permissions.py` | `docs×1` |
| `tools/patch-jar-resource.py` | `docs×3` |
| `tools/plan-permission-code-fix.py` | `docs×1` |
| `tools/probe-barcode3.cjs` | `docs×1` |
| `tools/probe-barcode6.cjs` | `docs×1` |
| `tools/probe-logistics-form3.cjs` | `docs×1` |
| `tools/probe-logistics-moremenu.cjs` | `docs×1` |
| `tools/probe-logistics-rowmore-menu.cjs` | `docs×1` |
| `tools/probe-logistics-tplcfg.cjs` | `docs×1` |
| `tools/probe-logistics.cjs` | `probe-logistics-form3.cjs`, `probe-logistics-moremenu.cjs`, `probe-logistics-rowmore-menu.cjs`, `probe-logistics-tplcfg.cjs` |
| `tools/probe-mall-c-crud.cjs` | `docs×1` |
| `tools/probe-mall-c.cjs` | `probe-mall-c-crud.cjs`, `docs×2` |
| `tools/probe-mall-public.cjs` | `docs×1` |
| `tools/probe-payment-channels.cjs` | `docs×1` |
| `tools/probe-product-aux-endpoints.cjs` | `docs×2` |
| `tools/probe-product.cjs` | `probe-product-aux-endpoints.cjs` |
| `tools/probe-profit-report.cjs` | `docs×1` |
| `tools/probe-trade-audit.cjs` | `docs×4` |
| `tools/probe-trade-f050607.cjs` | `docs×1` |
| `tools/ql361-accounting-subject-probe-tree.cjs` | `docs×2` |
| `tools/ql361-accounting-subject-probe.cjs` | `ql361-accounting-subject-probe-tree.cjs`, `docs×1` |
| `tools/ql361-expense-doc-form-probe.cjs` | `docs×1` |
| `tools/ql361-expense-type-probe.cjs` | `ql361-expense-type-probe2.cjs`, `docs×1` |
| `tools/ql361-expense-type-probe2.cjs` | `docs×1` |
| `tools/ql361-mall-crawl.cjs` | `docs×34` |
| `tools/ql361-sale-outbound-lock-probe.cjs` | `docs×2` |
| `tools/refs-of-codes.py` | `docs×1` |
| `tools/refsurface.cjs` | `refsurface.csv`, `docs×2` |
| `tools/regress-md-pages.cjs` | `docs×1` |
| `tools/acceptance/retail-gold-form-check.cjs` | `docs×3` |
| `tools/acceptance/retail-gold-ui-check.cjs` | `docs×3` |
| `tools/smoke-dms-pages.cjs` | `docs×2` |
| `tools/swap-nested-jar.py` | `docs×1` |
| `tools/system-audit-backend-report.md` | `docs×1` |
| `tools/system-audit-frontend-report.md` | `docs×1` |
| `tools/acceptance/trial-balance-check.cjs` | `docs×2` |
| `tools/acceptance/trial-balance-ui-check.cjs` | `docs×2` |
| `tools/acceptance/ui-check-sale-outbound.cjs` | `docs×3` |
| `tools/verify-accounting-failure-rollback.cjs` | `docs×1` |
| `tools/verify-alert-slowquery.cjs` | `docs×1` |
| `tools/verify-analytics-fixes.cjs` | `docs×1` |
| `tools/verify-authz-batch1.cjs` | `docs×1` |
| `tools/verify-authz-batch2.cjs` | `docs×1` |
| `tools/verify-authz-batch45.cjs` | `docs×5` |
| `tools/acceptance/verify-bank-account.cjs` | `docs×2` |
| `tools/verify-budget-ledger-protection.cjs` | `docs×1` |
| `tools/verify-cost-adjust-backfill.py` | `docs×1` |
| `tools/verify-credit-term.cjs` | `docs×5` |
| `tools/acceptance/verify-doc-query-ui.cjs` | `docs×2` |
| `tools/acceptance/verify-doc-query.cjs` | `docs×2` |
| `tools/verify-effective-permission.py` | `docs×1` |
| `tools/verify-finance-dashboard-links.cjs` | `docs×2` |
| `tools/verify-finance-hardcode-fix.cjs` | `docs×1` |
| `tools/verify-finance-metrics-real.cjs` | `docs×1` |
| `tools/verify-finance-tenant-fix.cjs` | `docs×1` |
| `tools/verify-hr-permissions.cjs` | `docs×2` |
| `tools/verify-image-columns.cjs` | `docs×2` |
| `tools/verify-import-real.cjs` | `docs×1` |
| `tools/verify-l0b-wms-open-empty-ledger.py` | `docs×1` |
| `tools/verify-l3-dashboard.py` | `docs×1` |
| `tools/verify-mall-c-ui-auth.cjs` | `docs×1` |
| `tools/verify-mall-guest.cjs` | `docs×1` |
| `tools/acceptance/verify-md-customer.cjs` | `docs×4` |
| `tools/verify-menu-module-gate.cjs` | `docs×1` |
| `tools/verify-metrics-reproducible.py` | `docs×1` |
| `tools/verify-module-assign.cjs` | `docs×1` |
| `tools/verify-party-dual-write.cjs` | `docs×3` |
| `tools/verify-payment-callback.cjs` | `docs×2` |
| `tools/verify-permission-changes.cjs` | `docs×1` |
| `tools/verify-points-ledger.cjs` | `docs×1` |
| `tools/verify-post-to-ledger-idempotent.cjs` | `docs×1` |
| `tools/acceptance/verify-preorder-ui.cjs` | `docs×3` |
| `tools/verify-receipt-backfill.py` | `docs×1` |
| `tools/acceptance/verify-retail-gold.cjs` | `docs×3` |
| `tools/verify-role-copy.py` | `docs×1` |
| `tools/acceptance/verify-sale-exchange-ui.cjs` | `docs×3` |
| `tools/acceptance/verify-sale-exchange-ui2.cjs` | `docs×2` |
| `tools/acceptance/verify-sale-exchange.cjs` | `docs×3` |
| `tools/acceptance/verify-sale-outbound.cjs` | `docs×3` |
| `tools/acceptance/verify-sale-preorder.cjs` | `docs×3` |
| `tools/acceptance/verify-sale-price-track.cjs` | `docs×3` |
| `tools/verify-sale-pur-breaks.cjs` | `docs×1` |
| `tools/acceptance/verify-sale-return-apply-ui.cjs` | `docs×3` |
| `tools/acceptance/verify-sale-return-apply.cjs` | `docs×4` |
| `tools/acceptance/verify-sale-return-doc.cjs` | `docs×3` |
| `tools/acceptance/verify-sales-detail-query-ui.cjs` | `docs×3` |
| `tools/acceptance/verify-sales-detail-query.cjs` | `docs×3` |
| `tools/verify-sales-pages.cjs` | `docs×1` |
| `tools/verify-storage-fixes.cjs` | `docs×1` |
| `tools/acceptance/verify-supplier.cjs` | `docs×2` |
| `tools/verify-sync-completeness.py` | `docs×7` |
| `tools/verify-sync-mapping-page.cjs` | `docs×1` |
| `tools/verify-sync-mapping.py` | `verify-sync-mapping-page.cjs` |
| `tools/verify-system-tenancy.cjs` | `docs×3` |
| `tools/verify-t2-stock-adjustment.py` | `docs×1` |
| `tools/verify-t4r-receipt-verify.py` | `docs×1` |
| `tools/verify-tenant-admin-role.py` | `docs×2` |
| `tools/verify-voucher-reverse.cjs` | `docs×1` |
| `tools/verify-warehouse-sync.cjs` | `docs×1` |

