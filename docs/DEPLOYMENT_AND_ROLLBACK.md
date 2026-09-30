# 部署与回滚手册

> 适用版本：0.3.36 起。部署形态为 `docker-compose.yml`（postgres + backend + frontend + sync-engine）。
> 2026-09-30 首次编写，配合「生产就绪」改造（端口统一 5655、profile 锁定 prod、密钥外置、上传目录挂卷）。

---

## 1. 上线前必须准备的环境变量

`docker-compose.yml` 用 `${VAR:?}` 语法强制校验，缺失会直接报错退出。

| 变量 | 必填 | 说明 |
|---|---|---|
| `DB_PASSWORD` | 是 | PostgreSQL 口令，同时供 backend 与 sync-engine 使用。**不要用 postgres / 123456** |
| `CORS_ALLOWED_ORIGINS` | 否 | 仅当前端独立域名部署时需要（逗号分隔）。前端与后端同源时留空 |
| `STORAGE_LOCAL_BASE_PATH` | 否 | 默认 `/app/uploads`（已挂 uploads-data 卷） |
| `APP_INIT_ADMIN_PASSWORD` | 否 | **仅空库首次建表时**使用。不配则用内置 `admin123` |
| `DB_POOL_MAX_SIZE` | 否 | 默认 20。多实例部署时按 `PG max_connections ÷ 实例数` 下调 |

其余可选凭据（按需）：`AMAP_API_KEY`、`SMS_*`、`SOCIAL_LOGIN_*`、`DMS_CHANNEL_ENCRYPT_KEY`、
`MAIL_PASSWORD`（供应商门户邮件）。

启动：

```bash
DB_PASSWORD='<强口令>' docker compose up -d --build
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

```bash
git pull
docker compose build backend frontend
docker compose up -d backend frontend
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

## 6. CI 与 CD

`.github/workflows/ci-optimized.yml` 覆盖：卫生检查 → 变更检测 → 静态检查 → 单测 → 构建 →
镜像构建 → Trivy 扫描 → 冒烟测试。

**CD 不在 CI 内自动执行**，由 `.github/workflows/deploy.yml` 手动触发（`workflow_dispatch`），
需要仓库配置以下 Secrets：

- `DEPLOY_HOST`：目标服务器地址
- `DEPLOY_USER`：SSH 用户
- `DEPLOY_SSH_KEY`：SSH 私钥
- `DEPLOY_PATH`：仓库在服务器上的路径

触发前请在本地跑通 §2/§3 的步骤，手动部署仍是默认路径 —— 自动部署只是省去 SSH 往返。
