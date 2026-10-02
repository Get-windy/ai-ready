# 数据库迁移规范

> 2026-09-30 编写。对应「生产就绪」清单里的「种子混入正式迁移」「checksum 不可变」两项。
> 迁移目录：`backend/core/api/core-api/src/main/resources/db/migration`（当前 550+ 个文件）。

---

## 1. 三条硬规则

### 规则一：已发布的迁移不得修改

Flyway 会记录每个迁移文件的 checksum。**改动一个已经执行过的迁移文件**，会导致所有已经
跑过它的环境启动失败：

```
Migration checksum mismatch for migration version 11.529.0
```

需要修补时，**新写一个迁移**，不要回头改旧的。文件名描述里写清是修补即可。

### 规则二：新迁移必须幂等

Flyway 正常流程不会重放已执行的迁移，但下面几种情况会：

- 重建库 / 新环境初始化
- 手工重放某个迁移
- `flyway repair` 之后重启

因此所有 INSERT 都要带幂等保护：

```sql
-- 推荐：无唯一约束时是 no-op，有冲突则跳过，最通用
INSERT INTO sys_menu (...) VALUES (...) ON CONFLICT DO NOTHING;

-- 需要「存在则更新」时指定冲突键
INSERT INTO sys_config (code, value) VALUES ('x', '1')
ON CONFLICT (code) DO UPDATE SET value = EXCLUDED.value;

-- 条件插入也可以，但不如 ON CONFLICT 直观
INSERT INTO t (...)
SELECT ... WHERE NOT EXISTS (SELECT 1 FROM t WHERE ...);
```

自查：

```bash
python backend/scripts/check-migration-idempotency.py
python backend/scripts/check-migration-idempotency.py --changed   # 只看本次改动
python backend/scripts/check-migration-idempotency.py --strict    # 有违规则退出 1（可挂 CI）
```

> ⚠️ **现状说明**：历史上有 90+ 个迁移、300+ 条 INSERT 没有幂等保护（早期没有约束）。
> 这些**保持原样** —— 修改它们会让所有现有环境的 checksum 全部失效，为了一个在正常
> Flyway 流程下不会发生的问题付出这个代价不划算。规则二从新增迁移开始严格执行。

### 规则三：DDL 与种子数据分开

同一个迁移文件里既有建表又有种子 INSERT 时，重放会连带 DDL 一起走，排查困难。
新迁移尽量拆成 `V*.0__Create_X.sql` 与 `V*.1__Seed_X.sql` 两个文件。

（历史文件里这类混写很多，同样不再回改。）

### 规则四：**迁移里禁止 `CREATE INDEX CONCURRENTLY`**（2026-10-02 定）

三条路都试过，**都走不通**（有具体 Flyway 报错，不是推测）：

1. 同一个迁移文件里普通 DDL 与 CIC 混用 → Flyway **解析期**就拒绝（CIC 不能在事务块里）；
2. `-- flyway:mixed=true` → 该开关**不被识别**，无效；
3. 单独拆一个迁移文件只放 CIC → Flyway 持 advisory lock 跑迁移，CIC 要等所有事务结束，
   **与本迁移自身的事务自我死锁 → 卡死**。

因此：

- **迁移内不放 CIC**；`V11.586.0` 那种普通 `CREATE INDEX` 保留，但它**只适用于中小表**；
- **大表索引走独立的部署步骤**（见 `DEPLOYMENT_AND_ROLLBACK.md` §7），包含
  `CREATE INDEX CONCURRENTLY` → 失败后 `DROP INDEX CONCURRENTLY` 复查 → 查 `pg_index`
  确认 `indisvalid = true` 才算成功。

### 规则五：每个迁移自带「体检 + 改 + 自检 + 删除清单」（2026-10-02 定）

模板见 `V11.593.0`（去伪造指标）、`V11.594.0`（多币种残留）、`V11.596.0`（第二指标值存储）。
四段结构：

1. **体检**：`DO $$ ... RAISE NOTICE` 报出被操作对象的当前状态（存在性 / 行数 / 非空值）。
   只报告、**不中断**，让人从启动日志就能看到"迁移前是什么样"。
2. **改**：DDL/DML 本体。跨环境安全要求 `ALTER TABLE IF EXISTS` + `DROP COLUMN IF EXISTS`
   **两处都写**（前者保护表不存在，后者保护列不存在，保护范围不同）。
3. **删除/变更清单**：落 `biz_migration_log`（`WHERE NOT EXISTS` 幂等），写清**判据**与回滚依据。
4. **自检**：`DO $$ ... RAISE EXCEPTION` 断言**不变量**。

⚠️ **自检里不要写"跨表行数相等"这类快照断言** —— 两次迁移之间业务数据还会增长，
快照断言会让迁移**恒失败**（2026-09-26 实踩）。应断言不变量（列已删、子表不悬空、
每行都有租户/来源标记），行数类信息用 `RAISE NOTICE` 报出即可。

### 规则六：清空 / 重写业务数据必须按「作业」做，不能是随手一次的脚本（2026-10-02 定）

背景：2026-10-02 有一次「清空全部业务数据以便重新同步」（206 张表 / 65 万行）。
这类操作**最容易出两类事**：清多了（连配置一起清，或清了还要用的号段）、
清少了（留下与新口径冲突的脏行）。故定以下四条：

1. **dry-run 先行**：先跑一遍只输出「将删除的表 + 每表行数」，人工确认后再真删。
   输出存 `backups/purge-<日期>.log`，与本文档同目录留档。
2. **表白名单，不写黑名单**：明确"清哪些"（业务表），并**显式列出保留项** ——
   `sys_*`（菜单/权限/角色/用户/租户/字典/配置）、`flyway_schema_history`、
   号段表 `biz_number_sequence`、同步**配置**（`sync_data_source` / `sync_field_mapping`）
   以及名字含 config/dict/template/setting 的配置表。
3. **可回滚**：动手前 `pg_dump -Fc` 全库备份，并在文档里写清还原命令
   （`pg_restore --clean --if-exists`）+ 备份文件的**校验方式**。
4. **清了要重建的东西要写下来**：号段（`biz_number_sequence`）保留了，但它的 `current_seq`
   可能落后于"被清掉的那些单号"；重导前要确认发号器能自愈（本仓 `BizNumberSequenceMapper#seedMissingSequence`）
   或重跑对齐迁移（如 `V11.605.0`）。**不许**让"重导后单号撞车"成为第一次真实使用时才发现的惊喜。

## 2. 版本号

格式：`V{主}.{次}.{修订}__{中文或英文描述}.sql`

- 版本号必须**全局单调递增**，不要复用已删除文件的版本号
- 生产环境 `spring.flyway.out-of-order` 为 `false`（见 `application-prod.yml`）：
  版本号比当前低的新迁移会**被拒绝执行**
- 提交前确认没有撞号：

```bash
ls backend/core/api/core-api/src/main/resources/db/migration | sort -V | tail -5
```

历史上发生过撞号（`V11.522.0` 与已有版本冲突导致后端起不来），已修，但值得警惕。

## 3. 回滚

**项目没有 undo 迁移**（目录下没有 `U__` 脚本），所以「回滚代码」不等于「回滚数据」。

- 只加列/加表 → 回滚代码即可，新结构留在库里无害
- 改了数据（回填、迁移历史值）→ 回滚前先从备份恢复受影响表，或手工执行反向 SQL
- 拿不准就先备份：

```bash
docker compose exec postgres pg_dump -U postgres ai-ready > backup_$(date +%F_%H%M).sql
```

## 4. checksum 漂移的处理

如果启动报 `Migration checksum mismatch`：

1. 先确认差异来源 —— 是「某个迁移文件被改过」还是「环境本身漂移」
2. 确认无害后重置校验和：

```bash
# 容器内执行
docker compose exec backend sh -c 'java -jar app.jar --spring.flyway.repair=true'  # 不推荐：会顺带启动应用
# 更稳的做法是用 flyway CLI
flyway -url=jdbc:postgresql://localhost:5432/ai-ready -user=postgres -password=*** repair
```

**不要**在生产开启 `spring.flyway.repair-on-migrate`（dev 环境有该配置）——
它会在每次启动时静默吞掉校验和差异，把「迁移被改过」这种本该发现的问题掩盖掉。

## 5. 上线时的检查清单

- [ ] 新库首次部署：Flyway 会从 V1 起按序执行全部迁移，确认无中途失败
- [ ] 迁移执行时间可接受（大表加列/加索引会锁表，评估停机窗口）
- [ ] `flyway_schema_history` 里没有 `success = false` 的记录
- [ ] 部署后核对关键种子数据（菜单、权限、默认角色）是否齐全
