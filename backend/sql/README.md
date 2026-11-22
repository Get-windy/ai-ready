# 数据库结构初始化

> 2026-11-21 校正：本目录历史上的一套 `00_init_all.sql / 01_core_base.sql /
> 02_init_data.sql / 03_erp_modules.sql / 04_crm_modules.sql` 已不存在，
> 对应的 `init_database.ps1` 也已删除。**不要再按旧文档手工建表。**

## 唯一可信来源：Flyway

数据库结构由 Flyway 在应用启动时自动执行：

```
backend/core/api/core-api/src/main/resources/db/migration/
```

- 新库：启动一次应用即可自动建表 + 写入基础种子数据。
- 已有库：不要手工执行 DDL，新增变更请追加一个新的 `V<版本>__<描述>.sql`。
- 本地 H2 应急 profile 关闭了 Flyway（`application-local.yml`），仅用于冒烟，
  不代表生产结构。

## 开发库连接（application-dev.yml 默认值）

| 项 | 值 |
|---|---|
| 主机 | `localhost` |
| 端口 | `5432` |
| 数据库 | `devdb` |
| 用户名 | `devuser` |
| 密码 | 由 `DB_PASSWORD` 环境变量提供（默认值仅存在于 dev profile） |

启动：

```bash
cd backend
mvn -DskipTests package
java -jar core/api/core-api/target/*-exec.jar --spring.profiles.active=dev
```

## 本目录剩余文件

| 文件 | 用途 |
|---|---|
| `V20260717001__extend_sale_exchange_tables.sql` | 历史一次性脚本，保留供追溯；新环境由 Flyway 建表，无需执行 |
| `check_duplicate_products.sql` | 只读排查 SQL（重复商品） |
| `api_inventory.md` | 接口盘点文档 |

> 生产库初始化/升级请阅读 `docs/DEPLOYMENT_AND_ROLLBACK.md`。
