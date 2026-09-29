# 生产级上线差距清单（2026-09-29）

> 调研方式：只读扫描代码库实际状态，每条结论附证据。分支 `localization`，版本约 0.3.34。
> 结论：**当前状态不具备上生产条件**，P0 项涉及默认口令后门、生产跑 dev 配置、CORS 通配、存储型 XSS、脱敏失效。

## P0 阻塞上线

1. **admin 口令每次启动被重置**
   `backend/core/base/core-base/.../config/DatabaseInitializer.java:50-52` 在表已存在时调用 `:1302-1308`（`UPDATE sys_user SET password=BCrypt("admin123")`），种子数据 `:1394` 同口令。
   影响：公网弱口令后门，重启即复原，等于永不生效的改密。

2. **生产镜像实跑 dev + DEBUG**
   `Dockerfile:58` ENTRYPOINT 与 `docker-compose.yml` backend `environment` 均未设 `SPRING_PROFILES_ACTIVE`，回落到 `backend/core/api/core-api/src/main/resources/application.yml:12` 的 `profiles.active: dev`；`logback-spring.xml:160-161` 无条件 `cn.aiedge=DEBUG`。
   连带 dev 的 Flyway `application-dev.yml:50-53` `out-of-order:true`、调试台 `application.yml:78` `api-test.enabled:true` 全部带进生产。

3. **CORS 通配 + 携带凭证**
   `backend/core/api/core-api/.../common/config/CorsConfig.java:24` `addAllowedOriginPattern("*")` 且 `:33` `setAllowCredentials(true)`。
   影响：任意站点可持用户凭证调用 API。

4. **SVG 存储型 XSS**
   `.../common/file/FileUploadController.java:57,71` 放行 svg 且以 `image/svg+xml` 回显；`backend/core/base/core-base/.../SaTokenConfig.java:57,146` 将 `/api/file/view/**` 列为免鉴权。

5. **脱敏 fail-open**
   `erp/erp-partner/.../entity/Party.java:41-86`、`hr/hr-base/.../HrEmployee.java:76-89` 标注 `@DataMask` 却未给 `type()`；`DataMaskSerializer.java:133,140` 默认 `NONE` 原样返回。
   影响：手机号 / 身份证 / 银行卡开箱即明文。

6. **Swagger 生产公开**
   `SaTokenConfig.java:110-113,199-202` 排除 `/doc.html`、`/v3/api-docs/**`；仅 13 行的 `application-prod.yml` 未做任何覆盖。

## P1 上线前必须

7. **健康检查端口不一致**：`application.yml:3` 监听 5655，`Dockerfile` HEALTHCHECK 探测 `:8080`（EXPOSE 8080），compose 未设 `SERVER_PORT` → 容器恒 unhealthy。
8. **口令/密钥外置不彻底**：`application-prod.yml:9` `${DB_PASSWORD:}` 空默认；`docker-compose.yml:11,33,52` `${DB_PASSWORD:-postgres}`，`:13/:29` 暴露 5432/8080；模块内硬编码密钥见 `erp/erp-purchase/src/main/resources/application.yml:107`、`erp/erp-supplier-portal/.../application.yml:229`、`dms/src/main/resources/dms-application.yml:70`。
9. **数据权限未落地**：`@DataPermission` 业务代码 0 引用（仅 config 与测试），且只实现 beforeQuery，UPDATE/DELETE 不受行级约束；`MyBatisPlusConfig.java:31-226` 忽略 60+ 张表。
10. **事务中远程调用 + 30% 缺 rollbackFor**：`erp/erp-sales/.../SaleLogisticsService.java:499` 事务内 `:518` `postForObject`；1558 处 `@Transactional` 中 474 处未配 `rollbackFor`。
11. **告警与发布断链**：`monitor/controller/AlertManagementController.java:209-246` 测试渠道只打日志返回 true；`.github/workflows/ci-optimized.yml:406-407` 自承无部署步骤。
12. **质量门禁形同虚设**：`ci-optimized.yml:143` lint `continue-on-error: true`；`backend/pom.xml` 无 spotless/checkstyle/pmd；前端无 typecheck 脚本与 eslint 配置。
13. **种子混入正式迁移**：`db/migration/` 含 70+ 个 `Seed_*/Init_*`；210 个含 INSERT 的迁移中 121 个无 `ON CONFLICT`，重放即重复插入。
14. **sync-engine 无死信/告警**：`backend/sync-engine/.../pipeline.py:425` 仅分页重试，无 dead-letter、无失败告警。

## P2 可后置

15. N+1：`erp/erp-stock/.../StockTransferServiceImpl.java:408-409`（同型 5 处）、`SaleOutboundController.java:461-462`。
16. 深分页/全表导出：`FinanceAuxiliaryBalanceServiceImpl.java:42,99` 允许 pageSize=10000；`SaleOrderServiceImpl.java:1149-1160` exportList 无 limit。
17. 热点无缓存：`core-api/.../CacheConfig.java:79-91` 仅 user/role/permission/session/captcha，商品/库存/客户无缓存与穿透防护。
18. 限流默认关：`core-base/.../ratelimit/RateLimitInterceptor.java:26` `matchIfMissing=false`。
19. `sys_oper_log` 无索引（`V5.0.0__Consolidate_DDL_And_Seed_Data.sql:231`）；Nginx 无 TLS（`frontend/nginx.conf`）；无链路追踪。

## 已具备

- 日志轮转 `logback-spring.xml:53-64`
- Actuator + Prometheus `application.yml:193-200`、`core-base/pom.xml:41,44`
- 全局异常兜底 `GlobalExceptionHandler.java:42,250,261`
- BCrypt + 验证码 + 失败锁定 `AuthController.java:186-201`
- Flyway 无重复版本号
- 根 Dockerfile 多阶段、非 root `Dockerfile:2-57`
- CI 跑测/构建/推镜像 `ci-optimized.yml:148-375`
- 前端分包与懒加载 `frontend/apps/pc-admin/vite.config.ts:215-270`

## 最短路径（只做 3 件事）

1. 删除启动时重置 admin 密码的逻辑；CORS 改为环境变量驱动的白名单。
2. 镜像强制 `SPRING_PROFILES_ACTIVE=prod`，并确保 prod 关闭调试台、Swagger、DEBUG 日志。
3. 修 HEALTHCHECK 端口为 5655；DB 口令与各模块密钥全部改环境变量注入并去掉弱默认值。
