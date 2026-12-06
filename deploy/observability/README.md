# 外链同步可观测性与告警

本目录的规则文件由可选的 `observability` profile 使用。默认不启动，
不影响业务；不启用时，同步异常只会写引擎日志。

## 1. 启用 Prometheus / Alertmanager

在服务器 `/opt/ai-ready`：

```bash
docker compose --profile observability up -d prometheus alertmanager
```

已接好的内容（见 `docker-compose.yml` 与 `prometheus.yml`）：

- Prometheus 抓取 `sync-engine:9800/metrics`（job 名 `sync-engine`）；
- 加载 `alert-rules.yml` 与 `sync-alerts.yml`；
- Alertmanager 监听 `:9093`（仅回环，远程查看请走 SSH 隧道）。

## 2. 配置同步告警 webhook

编辑服务器 `/opt/ai-ready/.env`：

```dotenv
# 企业微信 / 钉钉群机器人地址；留空则只写引擎日志
SYNC_ALERT_WEBHOOK=https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=...
# 可选阈值
SYNC_ALERT_ZERO_RUNS=3
SYNC_ALERT_STALL_MINUTES=180
SYNC_ALERT_CHECK_INTERVAL_MINUTES=15
```

重启引擎让环境变量生效：

```bash
docker compose up -d --no-deps sync-engine
```

## 3. 告警覆盖范围

引擎自检（`core/alerts.py`，内置 webhook，15 分钟一次）：

- 连续 N 轮成功但同步 0 条；
- `sync_watermark` 超过 SLA 未推进；
- 近 30 分钟出现「口令解密失败 / 登录失败 / 认证失败」；
- 死信 `dead` 数量增长。

Prometheus 规则（`sync-alerts.yml`）：

- `sync_dead_letters{status="dead"} > 0`；
- `sync_oldest_running_minutes > 60`；
- `sync_last_success_age_seconds > 7200`；
- `up{job="sync-engine"} == 0`；
- `sync_observability_db_up == 0`。

## 4. 验证

```bash
# 引擎指标可抓取
curl -s http://127.0.0.1:9800/metrics | head

# Prometheus 目标状态
open http://127.0.0.1:9090/targets   # 或 SSH 隧道后访问
```

未配置 `SYNC_ALERT_WEBHOOK` 时，引擎只打印 WARNING/ERROR 日志，
Prometheus 规则仍会评估并在 Alertmanager 中产生告警（取决于 Alertmanager 路由配置）。

## 5. 已知限制

- 告警 webhook 采用企业微信/钉钉通用的 `{"msgtype":"text",...}` 负载；
  其它平台需在 `core/alerts.py` 的 `send_alert` 适配。
- 跨进程去重依赖临时目录标记文件，清理 `/tmp` 后同一告警可能再发一次。
