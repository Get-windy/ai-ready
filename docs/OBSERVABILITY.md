# 可观测性：指标、告警与日志

> 2026-09-30 编写。对应「生产就绪」清单里的「无日志集中采集」「无告警规则」两项。
> 配置目录：`deploy/observability/`。

---

## 1. 指标（Prometheus）

后端已通过 Actuator 暴露 Prometheus 指标（`application.yml` 的 `management.endpoints.web.exposure.include`
含 `prometheus`，依赖在 `core-base/pom.xml`），端点：

```
http://backend:5655/actuator/prometheus
```

启用采集与告警：

```bash
docker compose --profile observability up -d prometheus alertmanager
```

- Prometheus UI：`http://127.0.0.1:9090`（只绑回环，远程访问请走 SSH 隧道）
- Alertmanager UI：`http://127.0.0.1:9093`

`prometheus.yml` 每 15 秒抓一次 `backend:5655`。部署多实例时，在 `scrape_configs` 的
`targets` 里补上各实例地址即可。

## 2. 告警规则

`alert-rules.yml` 内置 8 条规则，按「可用性 / 错误 / 资源 / 流量」分组：

| 告警 | 触发条件 | 级别 |
|---|---|---|
| BackendDown | 抓取失败持续 2 分钟 | critical |
| BackendRestartedFrequently | 15 分钟内进程启动时间回退 > 2 次 | warning |
| HighHttp5xxRate | 5xx 占比 > 5% 持续 5 分钟 | critical |
| SlowRequests | 某接口 P95 > 3s 持续 10 分钟 | warning |
| DbConnectionPoolSaturated | Hikari 等待连接数 > 5 持续 3 分钟 | critical |
| JvmHeapUsageHigh | 堆使用率 > 90% 持续 10 分钟 | warning |
| JvmGcPauseHigh | 5 分钟内 GC 停顿占比 > 50% | warning |
| NoTrafficAnomaly | 15 分钟零请求 | warning |

> **上线前必做**：`alertmanager.yml` 的默认 receiver **刻意没有配置 webhook**，
> 告警只会留在 Alertmanager UI（9093）。要真正通知到人，请取消 `webhook_configs`
> 的注释并填入企业微信/钉钉机器人地址。

## 3. 日志

### 现状

后端 logback 在 `prod` profile 下有两种输出：

- **stdout**：结构化 JSON（`StructuredLogConverter`），被 Docker 的 json-file 驱动自动收集
- **文件**：`${LOG_PATH}/app/` 下的 `ai-ready.log` / `-error.log` / `-audit.log` / `-slow-query.log`，
  按天+大小轮转（100MB/文件，保留 30 天，总量上限 10GB）；
  `${LOG_PATH}/structured/app.jsonl` 另存 WARN 及以上的结构化日志

由于日志落在**容器内**，容器重建即丢失，因此生产必须依赖 stdout 采集，不要只看容器内文件。

### 临时查看

```bash
docker compose logs -f --tail=200 backend
docker compose logs backend | grep '"level":"ERROR"'
```

### 集中采集（可选）

如需检索与长期留存，接入 Loki：

```yaml
# 追加到 docker-compose.yml
  loki:
    image: grafana/loki:3.1.1
    profiles: ["observability"]
    ports: ["127.0.0.1:3100:3100"]
    restart: unless-stopped

  promtail:
    image: grafana/promtail:3.1.1
    profiles: ["observability"]
    volumes:
      - /var/lib/docker/containers:/var/lib/docker/containers:ro
      - /var/run/docker.sock:/var/run/docker.sock
    command: -config.file=/etc/promtail/config.yml
    restart: unless-stopped
```

promtail 默认按容器名打标签，可用 `{container_name="ai-ready-backend"} |= "ERROR"` 检索。

**注意**：stdout 里含业务数据，接第三方日志平台前需确认数据出境与留存合规。

## 4. 日志级别确认

`logback-spring.xml` 里 `cn.aiedge` 的级别**只在 `prod` profile 下由 `application-prod.yml`
统一控制**（`cn.aiedge: INFO`）。2026-09-30 前那两行无条件的 `cn.aiedge=DEBUG` 已移除
—— 否则生产会把 SQL 与参数全部打进日志。

排查问题时如需临时开 DEBUG，改 `application-prod.yml` 的 `logging.level.cn.aiedge` 后重启，
**不要**改 logback 的默认级别（那会重新变成全环境生效）。
