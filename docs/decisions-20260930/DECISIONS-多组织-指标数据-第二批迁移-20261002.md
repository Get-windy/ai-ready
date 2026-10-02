# 拍板：多组织占位 · 指标数据清理 · 第二批迁移上线（#25 / #26 / 584–590）

- **日期**：2026-10-02
- **来源**：同事就《交付复检报告-20261001.md》的 D-1、D-3 提出的三条待批准事项（`tools/backups/erp_business_metric-snapshot-20261002.csv.gz` 已备；本机无 psql/pg_dump；devdb 已应用 584–590 而共享库未应用）
- **性质**：决策书（本文件不含代码改动）
- **证据基线**：本文所有"现状"均为 2026-10-02 在当前工作区读码/读配置所得，命令见 §5

---

## ⚠️ 2026-10-02 口径变更（读正文前先看这段）

本文写作时按"**生产/共享库谨慎口径**"给处置（先体检、分批上、可延后）。
**用户随后拍板改为"开发阶段口径"**：数据有问题就**改采集/同步的根因代码并把数据重写**，**不把技术债留给未来**（不做占位、不延后、不绕过、不伪造）。

因此：
- 本文 **§2（指标数据）** 的"TRUNCATE + 重采、保留快照对照"改为 → **删掉随机数时代数据 + 用真实来源重算 + 加口径标记 + 删掉为不存在功能服务的列**；
- 本文 **§3（584–590）** 的"分批/先体检再上"改为 → **迁移内直接做数据修复（合并重复、删演示数据、口径返工）**，见 T3；
- 本文 **§1（多组织）** 的结论不变（**不做 nullable 占位列**），但理由补一条：占位列本身就是"技术债"，与本次口径直接冲突。

**现行处置以 [整改指令-第二批-开发阶段口径-20261002.md](../../整改指令-第二批-开发阶段口径-20261002.md) 为准**；本文保留作背景与证据（尤其是 §3.1 的迁移清单与 Flyway 顺序约束）。

---

## 0. 摘要（先看这个）

| # | 议题 | 裁决 | 一句话理由 |
|---|---|---|---|
| **A** | #25 多组织：是否跨 200+ 表预留 `org_id` | **不批准**（撤回我复检报告 D-1 中的"列占位"建议） | 占位列在本仓的历史命运是**假字段**（`reserved_quantity` 零读写、`Invoice.exchangeRate` 只复制不折算、`AuditLog.beforeData` 零调用）；且它**不能省掉未来的重建**——本轮刚加的唯一索引 `uk_erp_stock_tenant_product_warehouse` 一旦引入组织维度就必须重建；改做"Scope 收口 + 影响清单落档" |
| **B** | #26 删除 305 万行假指标 | **批准清理，但改法**：`erp_business_metric` 是**纯派生缓存**（唯一写者是采集器）⇒ 用 **TRUNCATE + 重采**，不要逐行删 305 万行 | 逐行删会带来 305 万行膨胀与长锁，且要跑 610 轮（现成 `max-rows-per-run=5000`）；纯派生表直接清空重采更快更干净。**前置**：全库可恢复备份 + 下线指标从采集/种子里彻底移除 |
| **C** | devdb 已应用的 584–590 是否上共享库 | **不整批上**。按三类分开：可先上 3 条、须先体检 2 条、须先定口径 1 条、须注明近似 1 条 | 584（商品编码唯一）与 587（支付流水唯一）会**撞既有脏数据**导致迁移失败；589 的 `tenant_id DEFAULT 1` 与"服务端不猜租户"原则冲突，可能把多租户在途审批**串到租户 1** |

---

## 1. 议题 A：#25 多组织是否跨 200+ 表预留 org_id

### 1.1 裁决

**不批准"跨 200+ 表预留 `org_id`"**。同事对"这是推测性大改"的判断成立；我复检报告 D-1 里"预留 nullable org_id 列"这条**撤回**。

### 1.2 理由（四条，均可复现）

1. **占位列在本仓的历史命运就是"假字段"。** 本仓审计反复记录同一形态：`BatchNumber.reserved_quantity` 有列零读写、`Invoice/InvoiceApplication/PaymentRecord.exchangeRate` 只被复制传递不参与折算、`AuditLog.beforeData` 字段存在而 `setBeforeData` 全仓零调用、`WorkflowEngineImpl.approveMode` 只写上下文不实现会签。⇒ 先加列后接逻辑，结果是新增 200+ 个"看起来有"的字段，与第一版报告反复点名的假象同源。
2. **占位不能省掉未来的重建工作。** 反例就在本轮：`V11.583.0` 刚建的 `uk_erp_stock_tenant_product_warehouse(tenant_id, product_id, warehouse_id) WHERE deleted = 0`，一旦引入组织维度**必须**重建为含 `org_id` 的键——占位列丝毫没有减轻这次重建；同理，所有唯一约束、报表口径、数据权限规则、科目/账簿隔离都要重做。**边际收益≈0，边际成本≠0。**
3. **可空占位列会制造"隔离了"的错觉，且本轮刚踩过同类坑。** PG 中 NULL 互不相等 ⇒ 可空 `org_id` 不参与唯一约束。本轮 `V11.583.0` 的部分唯一索引正是被 `tenant_id` 为 NULL 的行绕过（复检 R5）。加一个可空 `org_id` 只会再造一次同类失效。
4. **当下真正不牢的是"租户维度的机制"，不是"组织维度的列"。** 运行日志里 **61 条 `column "tenant_*" does not exist`** 与多张表缺 `tenant_id` 列，说明连单租户的隔离机制都还有漏点（复检 §4.1）。先修这个，比铺 200+ 列有价值得多。

### 1.3 替代动作（不新增表列，成本可控）

| 动作 | 内容 | 为什么不是推测性改动 |
|---|---|---|
| A1 Scope 收口 | 全仓禁止绕过 `MyBatisPlusConfig` 租户拦截的裸 SQL / 缺 `tenant_id` 表；把"当前账套"固定为一个服务端 Scope（现即 tenant），补齐 61 条坏 SQL 涉及的表 | 这是**在修已发生的缺陷**，不是为将来加能力 |
| A2 报表参数化 | 账簿/报表查询从"隐式租户"改为显式接受 Scope 参数（报表本来就要改） | 报表口径收敛，单租户下行为不变 |
| A3 影响清单落档 | 写一份《多组织改造影响清单》：需要加维度的表、要重建的唯一键/索引、报表、权限规则、科目与账簿、迁移策略与工作量估算 | 把未来成本**固定成清单**，将来按清单执行而非临时评估 |

**触发条件（满足其一即启动多组织）**：① 出现连锁/集团客户；② 单个租户要求"内外两套账"或"多品牌独立核算"；③ 需要对外出具按组织的分部报表。
**届时的执行姿势**：按 A3 清单一次性做（含唯一键重建），**不要**在此之前的任何时点铺占位列。

---

## 2. 议题 B：#26 假指标数据清理

### 2.1 数字更正

我复检报告里"约 13 万行"是**错的**（来源是我引用的域审计口径，未经核实）。**实际待清理约 305 万行**。已在 `docs/交付复检报告-20261001.md` 中更正，并把"我引用了未核实数字"记入该报告的自我批评。

### 2.2 裁决

**批准清理；但改为"清空纯派生缓存 + 重新采集"，不要逐行删 305 万行。**

依据：`erp_business_metric` 的**唯一写入方是采集器**——全仓 grep 只有 `MetricCollectorServiceImpl:578 businessMetricMapper.batchInsertOrUpdate(...)`（`MonitorBusinessMetricMapper`），读方只有看板/趋势/分页；没有任何业务事务、账务或审计以该表为准（表在 `V9.34.0` 作为通用指标表批量建档）。⇒ 它是**纯派生缓存**，清空后重采即可，不存在"删掉历史就丢证据"的问题。

### 2.3 前置条件（三条，缺一不可）

1. **全库可恢复备份，而不是只有这张表的 CSV。** 现有 `tools/backups/erp_business_metric-snapshot-20261002.csv.gz`（30 MB）保留作对照，但 TRUNCATE 不可回滚，必须有全库备份。
   **不需要开发者本机装 psql/pg_dump**：应用自带 `BackupServiceImpl`（真实 `pg_dump -Fc` / `pg_restore --clean --if-exists`，含幂等闸门与 `restore_status` 留痕，见 §5 命令），只需在**运行环境**上配好 `app.data-maintenance.backup.pg-bin-dir` 指向该服务器上的 PostgreSQL 客户端 bin（或把 pg_dump 加进该服务器的 PATH），然后在数据维护页跑一次备份 + 一次**恢复演练**。
2. **确认无报表/审计以该表为准**（我核查：无；若你有我不知道的看板依赖，请先列出）。
3. **把下线指标从采集与种子里彻底移除**（`sales_target_completion` 等无数据源的指标），否则重采回来又是假的。

### 2.4 执行顺序（建议）

1. 备份（应用侧 pg_dump）→ 校验备份文件非空、可 `pg_restore --list`；
2. 在**非生产**库先做一次 TRUNCATE + 重采，核对看板数值与真实业务库一致；
3. 生产窗口内：`TRUNCATE erp_business_metric`（或 `DELETE` 全表 + `ALTER SEQUENCE ... RESTART`，二选一，表小、无并发写风险）→ 手动触发一次采集 → 抽查 3–5 个指标的数值与来源表一致；
4. 记录操作人与时间，归档备份路径。

**若评审坚持"分批删"**：用现成的数据清理机制（白名单 + `batch-size=1000` + `max-rows-per-run=5000`），但需接受 **约 610 轮 + 表膨胀 + 需要 VACUUM**，收益不如 TRUNCATE。

---

## 3. 议题 C：584–590 是否上共享库

### 3.1 现状（读码事实）

7 个迁移**文件已存在但未入库**（`git status` 全部为 `??` 未跟踪），已在 devdb 应用。内容对应我报告里的 7 项 P0：

| 迁移 | 内容 | 对应 P0 |
|---|---|---|
| V11.584.0 | `uk_erp_product_tenant_code` 唯一索引 | E1 编码唯一性 |
| V11.585.0 | 新表 `biz_party_merge_log`（合并留痕） | E2 合并可回滚 |
| V11.586.0 | 慢查询索引（`biz_party`、`erp_product_category`） | §4.3 慢接口 |
| V11.587.0 | `uk_payment_record_channel_trade` 唯一索引 | A6 支付幂等 |
| V11.588.0 | `wms_receipt_detail.unit_cost` 加列 | A2/D-5 成本闭环 |
| V11.589.0 | `workflow_instance/task` 回填 `tenant_id` + `SET DEFAULT 1` + 自检 | B1/D-2 租户隔离 |
| V11.590.0 | 三张单据明细加 `conversion_rate` + 按主数据回填 | A7 换算快照 |

**Flyway 口径差异（关键约束）**：`application.yml` 位置 `classpath:db/migration`、`baseline-on-migrate: true`；`application-dev.yml` 为 `out-of-order: true` + `repair-on-migrate: true`；**`application-prod.yml` 为 `out-of-order: false`**（"生产禁止乱序迁移"）。

### 3.2 裁决：不整批上，按四类处理

| 类别 | 迁移 | 处理 |
|---|---|---|
| **可先上（低风险）** | 585、588 | 新表 / 加可空列，无数据依赖 |
| **需窗口但可控** | 586 | 建索引会锁表；大表用 `CREATE INDEX CONCURRENTLY`（注意：CONCURRENTLY 不能在事务里，Flyway 迁移需单独处理），或选低峰窗口 |
| **必须先体检数据** | **584、587** | 二者是"唯一约束撞脏数据"：**先在共享库跑重复检测**（见 §3.3-1/2），有重复就先出清理/合并方案——否则 `CREATE UNIQUE INDEX` 直接失败，**应用启动即中断**（Flyway 默认 fail-fast） |
| **必须先定口径** | **589** | ① `tenant_id DEFAULT 1` 与"服务端不猜租户"原则冲突（复检 B 组 P10 批评的正是这种回落）；② 回填依据要说清是"从 `workflow_definition` 推导"还是"一律置 1"——**若共享库有多个租户的在途实例/待办，一律置 1 就是跨租户串数据**；③ 请先给出共享库 `workflow_instance/task` 的租户分布（≥2 个租户有在途数据 ⇒ 必须按可推导的租户回填，不可默认 1） |
| **可上但须注明数据不精确** | 590 | 回填用的是"**当前**主数据换算率"，不是"下单时"换算率 ⇒ 历史单据得到的是**近似快照**。必须在该迁移注释与报表口径里写明"590 之前的历史单据换算率为近似值"（否则会被当成权威历史） |

### 3.3 上共享库前的三条硬门（缺一不可）

1. **数据体检先跑**（只读，可先在共享库执行）：
   - 商品编码重复：`SELECT tenant_id, product_code, count(*) FROM erp_product WHERE deleted = 0 GROUP BY 1,2 HAVING count(*) > 1;`（**同时确认 584 的索引是否带 `WHERE deleted = 0`**——不带则已删商品会占位导致误判冲突）
   - 支付流水重复：`SELECT channel, trade_no, count(*) FROM payment_record GROUP BY 1,2 HAVING count(*) > 1;`（这正是 A6"回调重复入账"留下的脏数据）
   - 工作流租户分布：`SELECT tenant_id, count(*) FROM workflow_instance GROUP BY 1;` 同 `workflow_task`
2. **全库可恢复备份**（应用侧 `BackupServiceImpl`，见 §2.3-1），并把 `restore_status` 演练结果留档；
3. **窗口 + 顺序核对**：先用 `SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;` 对比 devdb 与共享库的 max version 与顺序——**prod 是 `out-of-order: false`**，若 devdb 里这些迁移是乱序应用的，必须先解决版本号问题（例如把版本号提到共享库 max 之上），否则生产会拒绝启动。另：`repair-on-migrate: true` **只在 dev**，它的作用正是静默改写校验和——**不要**把 dev 的 history 当基准。

### 3.4 一条纪律要求

这 7 个文件目前**全部未 `git add`**（未跟踪）。按本仓自己的发布纪律，未入库的迁移不应发布到共享库——**先提交**（并保证版本号在 prod 口径下单调递增），再走 §3.3 的门。

---

## 4. 需同步更正我的复检报告（两处）

1. **数字**：假指标行数 **13 万 → 约 305 万**（§2.1）。
2. **D-1 建议**：撤回"跨 200+ 表预留 `org_id`"，改为本文 §1.3 的"Scope 收口 + 报表参数化 + 影响清单落档"。

---

## 5. 证据索引（可复现）

```bash
# A. 第二批迁移清单与内容
ls backend/core/api/core-api/src/main/resources/db/migration | grep -E 'V11\.(58[4-9]|590)'
git status --short -- backend/core/api/core-api/src/main/resources/db/migration   # 全部 ?? 未跟踪

# B. 备份不依赖本机 psql（应用侧 pg_dump/pg_restore）
grep -n "pg_dump\|pg-bin-dir\|pg_restore" backend/core/api/core-api/src/main/java/cn/aiedge/datasource/service/impl/BackupServiceImpl.java

# C. Flyway 顺序口径（prod 禁乱序）
grep -n "out-of-order\|repair-on-migrate\|locations" backend/core/api/core-api/src/main/resources/application*.yml

# D. 指标表是纯派生缓存（唯一写入方＝采集器）
grep -rn "batchInsertOrUpdate" backend/erp/erp-observability/src/main/java
grep -rn "INSERT INTO erp_business_metric" backend   # 应无命中
```
