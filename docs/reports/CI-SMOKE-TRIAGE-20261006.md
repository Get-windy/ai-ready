# 可 CI 的冒烟/回归集分诊（2026-10-06）

> 背景：交接待办「E2E 回归网：挑选可 CI 的 smoke 集并建 job」。
> 结论先说：**仓库里 139 个 `tools/e2e-*.cjs` / `tools/verify-*.cjs` 里，没有一个能直接进 CI**；
> 能进 CI 的是 `run-gates.sh` 里那批「不依赖浏览器/外部网络/真实凭据/本机绝对路径」的门禁。
> 本文记录判据、实测数字与后续使能项，避免下次又从头翻一遍。

## 一、CI-able 的判据（全部满足才算）

1. **不依赖浏览器**（`playwright`）——CI 不构建前端、不装浏览器；
2. **不依赖外部网络**（`ql361` 等）；
3. **不需要真实凭据**——凭据经 `tools/credentials.cjs` 外置在 `.secrets.local.json`（不入库），CI 里没有；
4. **不依赖本机绝对路径**——如 `C:/Program Files/PostgreSQL/.../psql.exe`、
   `C:/Users/Administrator/.m2/...` 这类只在开发机成立的路径；
5. **退出码可作为门禁**（失败非 0，且前置断言不是脆弱的数据计数）；
6. 依赖的资源 CI 里有：postgres（Flyway 建库）、redis、已启动的后端（smoke-test job 已具备）。

## 二、139 个 e2e/verify 脚本的实测分诊

| 依赖 | 命中文件数 | 结论 |
|---|---|---|
| 含 `playwright`（真浏览器） | 84 | ❌ 需前端构建 + 浏览器 |
| 含 `ql361`（外部系统） | 16 | ❌ 外网 + 真实账号 |
| 需登录/凭据（`erp-api`/`erp-login`/`credentials`/token） | 52（HTTP-only 中的绝大多数） | ❌ 无凭据 |
| 引用 `localhost` | 128 | 多数要活实例 |
| 接受 `process.argv` 参数（可改目标） | 17 | 且**全部**含浏览器 ⇒ 仍不可 CI |

**「无浏览器 + 无外部 + 无登录」的只有 3 个**，但逐一看实现后，**它们都卡在判据 ④（本机绝对路径）**：

| 脚本 | 本地实测 | 卡点 |
|---|---|---|
| `tools/verify-finance-metrics-real.cjs` | 5 通过 / 0 失败，exit 0 | ❌ 硬编码 `C:/Program Files/PostgreSQL/18/bin/psql.exe` + 明文口令 ⇒ Linux CI 必挂 |
| `tools/verify-points-ledger.cjs` | 6 通过 / 0 失败，exit 0 | ❌ 经 `tools/sql.cjs`，而后者硬编码 `C:/Users/Administrator/.m2/...postgresql-42.7.11.jar` ⇒ Linux CI 必挂 |
| `tools/verify-module-mapping.cjs` | **38 通过 / 7 失败，exit 1** | ❌ 当前是红的，且断言过时，见下节 |

> ⚠️ 教训：**本地能跑 ≠ CI 能跑**。只看"无 playwright/无登录"就把它们当 CI 候选会误判 ——
> 必须再查判据 ④（本机路径）。本轮差点据此把两个脚本接进 `run-gates.sh`，复核后已撤回。

### 已确认真实 CI 可移植的（`run-gates.sh` 现有门禁）

`audit-permission-codes.py` / `audit-module-ownership.py` / `audit-tenant-ignore-list.cjs`：
经 `tools/dbq.py`（纯 python3 + psycopg2，DSN `localhost:5432/devdb/devuser`，与 CI 服务库一致）取数，
无浏览器、无外部、无本机绝对路径 ⇒ 本地与 CI 同一份清单。**「CI 冒烟集」当前就等于 `run-gates.sh` +
既有的 `backend/scripts/smoke-test.sh`，而 smoke-test job 已把它们接好。**

## 三、`verify-module-mapping` 的 7 个失败（需人工裁定，别放宽断言）

1. 模块目录期望 14 条、实际 16 条（脚本写死于 2026-09-22，之后新增了模块）；
2. 2 条在役权限码**归属不到模块**：`erp:partner:toggle-status`、`order:center:batchexport`
   （`audit-module-ownership.py` 是绿的——它查 `module_code` 列，本脚本查**前缀映射**，口径不同，故不矛盾，但都是事实）；
3. 6 条「同长前缀指向不同模块」的歧义码（`system:dataimport:*`）；
4. `analytics` 已映射到 4 个码（脚本按当时的"已知缺口"断言必须为 0；其注释自己写了"补码族后本行会红，届时更新脚本"）；
5. 系统租户(1) 拥有 15 个模块（期望 14）；
6. / 7. 业务租户(2) 拥有 0 个模块（期望 13 / 至少含「设置」）。

> ⚠️ 第 6/7 条可能是**真缺口**（租户 2 的模块开通记录丢了），也可能只是该租户已被清理。
> **不要**为了让脚本变绿直接改期望值——先把 2/3/6/7 逐条判定是「脚本过时」还是「真问题」，
> 再决定改脚本还是改数据。

## 四、使能项（按性价比排序）

1. **可移植化（解锁面最大）**：把工具脚本里硬编码的本机路径/口令改为环境变量 + 默认值
   （`psql` 走 `PATH`、JDBC jar 走 `PG_JDBC_JAR` 或自动定位 `~/.m2`）。
   这一步做完，上面 2 个 DB 对账脚本即可直接进 `run-gates.sh`。
   ⚠️ `tools/sql.cjs` 被多个脚本共用，改它要全量回归。
2. **CI 专用测试账号**：52 个「HTTP-only 但需登录」的脚本要进 CI，前提是种子迁移建一个测试号、
   口令来自 CI secret（**不要**用真实 `admin` 口令）。做完后不依赖特定数据的子集可批量进 smoke-test job。
3. **浏览器 E2E**（84 个）：单独走夜间/手动 job（需前端构建 + `playwright install`），不适合每次 push。
4. **参数化**：目前仅 17/139 接受 `process.argv`；至少让目标地址/凭据走环境变量。
5. 新增「数据不变量」脚本时，把 `run-gates.sh` 的 DB 段当挂载点（本地与 CI 同一份清单）。
