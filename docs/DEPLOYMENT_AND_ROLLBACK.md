# 部署与回滚手册

> 适用版本：0.4.1 起。部署形态为 `docker-compose.yml`
> （postgres + redis + minio + rabbitmq + backend + frontend + sync-engine）。
> 2026-09-30 首次编写，配合「生产就绪」改造（端口统一 5655、profile 锁定 prod、密钥外置、上传目录挂卷）。

---

## 1. 上线前必须准备的环境变量

`docker-compose.yml` 用 `${VAR:?}` 语法强制校验，缺失会直接报错退出。

| 变量 | 必填 | 说明 |
|---|---|---|
| `DB_PASSWORD` | 是 | PostgreSQL 口令，同时供 backend 与 sync-engine 使用。**不要用 postgres / 123456** |
| `WMS_ERP_SHARED_TOKEN` | 是 | WMS 与 ERP 之间的服务间调用令牌，必须是强随机串（`docker-compose.yml` 用 `${VAR:?}` 强制校验，缺失直接启动失败） |
| `MINIO_ROOT_USER` | 是 | 对象存储用户名（同时作为 backend 的 `STORAGE_S3_ACCESS_KEY_ID`） |
| `MINIO_ROOT_PASSWORD` | 是 | 对象存储口令，至少 8 位（同时作为 `STORAGE_S3_SECRET_ACCESS_KEY`） |
| `RABBITMQ_PASSWORD` | 是 | RabbitMQ 口令（远程打印任务派发使用） |
| `CORS_ALLOWED_ORIGINS` | 否 | 仅当前端独立域名部署时需要（逗号分隔）。前端与后端同源时留空 |
| `STORAGE_TYPE` | 否 | 默认 `minio`；单实例无对象存储时可设 `local` 回退到 `uploads-data` 卷 |
| `STORAGE_LOCAL_BASE_PATH` | 否 | 默认 `/app/uploads`（已挂 uploads-data 卷） |
| `APP_INIT_ADMIN_PASSWORD` | 否 | **仅空库首次建表时**使用。prod 下不配则后端拒绝启动，不会再回落 `admin123` |
| `DB_POOL_MAX_SIZE` | 否 | 默认 20。多实例部署时按 `PG max_connections ÷ 实例数` 下调 |

其余可选凭据（按需）：`AMAP_API_KEY`、`SMS_*`、`SOCIAL_LOGIN_*`、`DMS_CHANNEL_ENCRYPT_KEY`、
`MAIL_PASSWORD`（供应商门户邮件）。

启动：

```bash
DB_PASSWORD='<强口令>' \
WMS_ERP_SHARED_TOKEN='<强随机串>' \
MINIO_ROOT_USER='<用户名>' \
MINIO_ROOT_PASSWORD='<≥8位强口令>' \
RABBITMQ_PASSWORD='<强口令>' \
docker compose up -d --build
```

## 2. 首次部署

1. 准备 `.env` 或直接导出上述环境变量（`.env` 不要提交进版本库）。
2. `docker compose up -d --build`。
3. Flyway 会在 backend 启动时自动执行 `backend/core/api/core-api/src/main/resources/db/migration` 下的迁移。
4. 等待健康检查通过：
   - `docker compose ps` —— backend 应为 healthy（探针打 `http://localhost:5655/actuator/health`）
   - frontend 可直接访问 `http://<host>/`
5. **立即用 admin 登录并改密**（初始口令见上表；若用内置默认值，改密是强制性的）。
6. 在「敏感信息保护」里按岗位配置字段可见性 —— 手机号/身份证/银行账号等字段**默认已脱敏**，
   需要看见完整值的角色要显式授权。

## 3. 常规发布

> **唯一入口是 `scripts/deploy.sh`**（2026-12-08 架构拍板）。
> 它负责本地构建 → 推送 ACR → 服务器拉取重启，并按顺序等待 backend 健康后再重启 frontend。
> 不要在服务器上手工 `git pull && docker compose build` —— 那会绕过镜像版本与健康检查顺序。

```bash
./scripts/deploy.sh                    # 版本取 backend/pom.xml 的 revision，全量
./scripts/deploy.sh 0.6.44 frontend    # 只发布某个服务
```

要点：

- **先跑迁移再切流量**：backend 启动时才执行 Flyway。若迁移耗时长，发布窗口要相应留出。
- **迁移必须向后兼容**：新版本发布时，旧版本代码可能仍在处理在途请求。加列/加表安全，
  删列/改名/收紧约束要先发一版兼容代码，再在下一版清理。
- **不要在已发布的迁移上直接改内容**：Flyway 校验 checksum，改动会导致启动失败
  （报 `Migration checksum mismatch`）。需要修补时新增一个迁移，或对已漂移的环境执行
  `flyway repair`（见 §5）。

## 4. 回滚

```bash
# 1) 回到上一个镜像版本（用上一个 commit 重新构建）
git checkout <上一个 tag>
docker compose build backend frontend
docker compose up -d backend frontend
```

**数据库回滚是难点**：项目没有 undo 迁移（`db/migration` 下没有 `U__` 脚本），
所以「代码回滚」不等于「数据回滚」。执行前先判断：

- 本次发布**只加了列/表** → 直接回滚代码即可，新增结构留在库里无害。
- 本次发布**改了数据**（回填、迁移了历史值）→ 回滚代码前，先从备份恢复受影响表，
  或手工执行反向 SQL。
- 不确定时，**先 `pg_dump` 备份再回滚**：

```bash
docker compose exec postgres pg_dump -U postgres ai-ready > backup_$(date +%F_%H%M).sql
```

## 5. 已知运维事项

| 事项 | 处理方式 |
|---|---|
| 迁移 checksum 不匹配 | 先确认差异是「同一迁移被改动」还是「环境漂移」，确认后 `flyway repair` 重置校验和 |
| 上传文件丢失 | 确认 `uploads-data` 卷是否挂载；多实例部署时该卷应使用共享存储或改对象存储 |
| 前端 404 / 接口 502 | 检查 backend 是否 healthy、端口是否 5655（历史上 Dockerfile 曾写 8080 导致长期不健康） |
| 数据库连接耗尽 | 通过 `DB_POOL_MAX_SIZE` 下调；观察 Hikari 的 leak-detection 日志 |
| 定时任务重复执行 | 多实例部署时，`@Scheduled` 任务需要有分布式锁（见后续改造项） |
| 前端构建偶发失败：`[vite:esbuild-transpile] remove …\Temp\esbuild-…: Access is denied.` | **不是编译失败**：vite 收尾时 `stop()` esbuild 服务，而该服务删自己的临时文件被系统拒绝（杀软扫描 / 句柄残留 / 多进程并行共用同一临时路径）。<br>① **先看产物**：`dist/` 里 `index.html` + 引用的 chunk 往往已经齐了（本次实测 1260 个文件、引用全部命中）⇒ 可直接部署，exit 1 只是打断脚本链路。<br>② 清残留：`rm -f "$TEMP"/esbuild-*`。<br>③ 用**单 app + 仓库内临时目录**构建：`pnpm run build:pc`（= `node scripts/build-app.mjs pc-admin`，把 TEMP/TMP/TMPDIR 钉在 `frontend/.build-tmp/`）—— 已实测 `✓ built in 4m 39s` 无该报错；其他端 `pnpm run build:app -- <app目录名>`。<br>④ 全量构建用串行 `pnpm run build`（`build:all` 含 `--workspace-concurrency=1`）。<br>⑤ 仍复现则加杀软排除（**需管理员**）：`Add-MpPreference -ExclusionPath "$env:TEMP"`，或排除仓库与 `node_modules`。 |

## 6. CI 与 CD

> ⚠️ **现状（2026-11-21）**：仓库的推送远端是 Gitee（`origin`），而 workflow 只在
> GitHub 上触发。除临时向 `github` remote 推送外，`.github/workflows/*` **不会自动执行**。
> 本地真正的门禁是 `.githooks/pre-push`（需每人执行一次
> `git config core.hooksPath .githooks`），它只跑静态检查，**不含**单测、checkstyle、
> schema drift 与前端 typecheck。不要因为看到本节的 workflow 就以为这些检查已经生效。

`.github/workflows/ci-optimized.yml` 覆盖：卫生检查 → 变更检测 → 静态检查 → 单测 → 构建 →
镜像构建 → Trivy 扫描 → 冒烟测试。

**CD 不在 CI 内自动执行**，由 `.github/workflows/deploy.yml` 手动触发（`workflow_dispatch`），
需要仓库配置以下 Secrets：

- `DEPLOY_HOST`：目标服务器地址
- `DEPLOY_USER`：SSH 用户
- `DEPLOY_SSH_KEY`：SSH 私钥
- `DEPLOY_PATH`：仓库在服务器上的路径

触发前请在本地跑通 §2/§3 的步骤，手动部署仍是默认路径 —— 自动部署只是省去 SSH 往返。

## 7. 大表索引：作为独立运维步骤执行（2026-10-02 定）

**迁移里不能放 `CREATE INDEX CONCURRENTLY`**（原因与三次实测见 `MIGRATION_GUIDE.md` 规则四）。
大表（百万行以上，或会被写入阻塞的业务表）建索引按下面的步骤在**部署窗口内单独执行**：

```sql
-- 1) 建（不能包在事务里，逐条执行）
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_xxx ON big_table (col);

-- 2) 校验：必须 indisvalid = true 才算成功（CIC 失败会留下 INVALID 索引，占空间且拖慢写入）
SELECT c.relname AS index_name, i.indisvalid, i.indisready
  FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
 WHERE c.relname = 'idx_xxx';

-- 3) 失败（indisvalid = false 或语句报错）时的复查与清理
DROP INDEX CONCURRENTLY IF EXISTS idx_xxx;
-- 然后回到 1) 重试；确认不存在残留：
SELECT count(*) FROM pg_class WHERE relname = 'idx_xxx';
```

纪律：

- CIC **不能**与其它 DDL 同事务；用 psql 直接逐条执行，别包 `BEGIN`。
- CIC 期间会多一次全表扫描且期间**不能**有长事务持有该表快照，否则会一直等待；
  先查 `pg_stat_activity` 里有没有长事务/`idle in transaction`。
- 索引名与迁移里 `V11.586.0` 那种普通 `CREATE INDEX` 保持同一命名，避免重复建。
- 建完把「执行时间 / `indisvalid` / 索引大小」记进发布记录。

## 8. 验收运行必须留产物与校验和（2026-10-02 定）

**"启动过、接口 200" 不算验收证据** —— 必须能回答"跑的是哪个产物、它对应哪份源码"。

每次验收/冒烟运行，归档以下四样：

| 项 | 内容 | 用途 |
|---|---|---|
| ① 产物 | jar 的**绝对路径** + `sha256sum` 值 | 证明跑的是哪个二进制 |
| ② 启动日志头 | 含 `Starting AiReadyApplication vX.Y.Z` 与 `using Java ...` 的那几行 | 证明产物版本与 JVM |
| ③ 关键请求 | 逐步的状态码（含业务流：采购入库→销售出库→毛利→收款核销） | 证明功能真跑通 |
| ④ 库表前后值 | 关键表的迁移/写入前后取值 | 证明数据真落库 |

硬规则：

- 产物**必须**是 `mvn clean package`（或 CI 出的镜像）的产物；
- **`tools/patch-jar-resource.py` 打的补丁包只能用于排障，不得作为验收证据** ——
  它是把工作区资源塞进已构建 jar 的快捷方式，无法证明"当前源码的干净构建"能跑起来；
- 归档目录建议 `tools/logs/`（已有 `run-*.log` 的先例），与 `tools/backups/` 的库备份一并留存。

## 9. 外链同步「本地补齐（repair）」使用纪律（2026-10-19 定）

### 9.1 它做什么、危险点在哪

`repair` 用 `sync_records` 里保存的源端原始 JSON + **当前最新映射**重算状态，
把业务表 `status` 改成「源端状态对应的值」。**加闸门前**的判定条件只有一条：

```sql
UPDATE ... SET status = v.status
 WHERE ... AND t.status IS DISTINCT FROM v.status
```

即：**只要本地 status 与源端映射值不同就改，不判断本地是否已经审核/审批/作废，
也不判断这个差异是不是业务人员有意改的。** 这正是危险点（闸门见 §9.2）。

因此：

- **上线前**：本地状态本来就是源端的镜像，没人动过 ⇒ 零风险，可以跑。
- **上线后**：凭证等单据开始本地审核、驳回、作废、异常处理后，本地 status 已经
  承载业务结果；此时再跑 repair，**会把本地审核结果改回源系统状态**，且不报错、
  不留业务痕迹。这是不可接受的。

### 9.2 代码闸门（2026-10-19 已落地）

`sync_records` 新增 `mapped_status`：每次同步时记录「按映射写入业务表的 status」。
repair 现在按下面的规则判断：

| 业务表当前 status | repair 行为 |
|---|---|
| 等于 `mapped_status` | 允许回写（同步后没人动过） |
| 不等于 `mapped_status` | **跳过**，计入 `protectedLocalChanges`（本地审核/审批改过） |
| 老数据 `mapped_status IS NULL` | 默认**跳过**，计入 `skippedUnverified` |

只有上线前的一次性存量补齐，才允许显式开启 `allow_unverified`：

```bash
python tools/repair-sync-status.py --dry-run --allow-unverified 905
python tools/repair-sync-status.py --allow-unverified 905
```

接口对应 `{"allow_unverified": true}`。**上线后不要使用该参数**。
前端「更新」/「更新全部」自动调用的 repair **始终使用安全模式**（不开启该参数）。

注意：升级前已存在的 `sync_records` 没有基线，因此「更新/更新全部」**不会**回写这批
老数据（安全模式直接跳过）。上线前如确实需要补存量，先跑一次带
`--allow-unverified` 的 CLI；上线后禁止再用。

边界：本闸门只保护 repair。正常同步的 UPSERT 仍会按源端值更新 status
（增量只拉变更行；`force` 全量会覆盖全部）——上线后跑全量同步同样要谨慎。

### 9.3 纪律（硬规则）

1. **上线后，repair 不许随便跑。** 包括：
   - 命令行 `python tools/repair-sync-status.py`；
   - 接口 `POST /api/sync/repair`；
   - **前端「更新」/「更新全部」**——这两个按钮会**先自动跑 repair**，再增量拉新
     （`backend/sync-engine/api_server.py:489-497`、`531-547`）。它们走安全模式，
     闸门会跳过本地改过的行，但**仍属于 repair 操作**；老数据/边界情况仍需
     按本节管理，不能因为“有闸门”就随手点。
2. 上线后如需 repair，必须同时满足：
   - 有**书面申请**，写明租户、配置、单据类型、预计影响行数、业务原因；
   - 已确认该单据类型**没有被本地审核/审批结果覆盖**，或已获得业务负责人确认可覆盖；
   - 执行前完成 `pg_dump` 备份（至少包含受影响业务表）；
   - **必须 `--dry-run` 先看影响面**，并与业务方核对 `updated` 行数；
   - **必须指定单据类型**（如 `905`），禁止不带参数跑全部类型；
   - 在业务低峰执行，执行后抽样核对状态。
3. 只要本地已有审核数据，**默认不做 repair**。修映射应该向前生效（新同步的数据
   用新映射），历史数据如需纠正，应走单独的、可审计的数据修复流程，而不是全量回写。
4. 上线前最后一次 repair 的**执行时间、单据类型、`updated` 行数**要记入发布记录；
   上线后以此为界，后续任何 repair 都按第 2 条审批。

### 9.4 误跑后的处置

1. 立即停止后续「更新/更新全部」操作。
2. 用备份恢复受影响业务表的 `status`；没有备份时，按审核记录/操作日志逐单核对恢复。
3. 记录受影响的租户、单据类型和建议的业务复核范围。
4. 复盘确认 `protectedLocalChanges` 是否符合预期；若仍有人用 `allow_unverified`
   绕过闸门，按事故处理并收回操作权限。
