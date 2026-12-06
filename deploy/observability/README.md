# 同步告警：怎么真正收到通知

本目录是同步链路（`sync-engine`）的监控与告警配置。**默认全部关闭**：不启用 profile
时 Prometheus / Alertmanager 不参与编排，生产成本为零；启用但没配 webhook 时，告警
只留在 Alertmanager UI 里，没人会看见。

两条独立的告警通道，**都要配**，它们互补而不是重复：

| 通道 | 实现 | 能发现 | 局限 |
|---|---|---|---|
| ① 引擎自查 | `backend/sync-engine/core/alerts.py`，每 `SYNC_ALERT_CHECK_INTERVAL_MINUTES`（默认 15）分钟扫一轮，命中直接推 webhook | 零记录（连续 N 轮 success 但 `records_synced=0`）、增量水位停滞超 `SYNC_ALERT_STALL_MINUTES`（默认 180 分钟）、凭据失效（口令解密失败 / 登录失败 / 认证失败）、`status='dead'` 的死信出现或增长 | 依赖引擎进程活着；只覆盖上述四类业务性异常 |
| ② Prometheus | `prometheus.yml` 抓 `sync-engine:9800/metrics`，`sync-alerts.yml` 评估 | 死信积压、最老 running 作业卡死、某类单据超 2 小时没成功、**引擎进程挂了**（`up==0`）、引擎连不上库（`sync_observability_db_up==0`） | 需要额外起两个容器 |

引擎自查推的是「带单据类型、错误样例的明细」，Prometheus 推的是「进程死了也能报」
和「正在恶化的趋势」。两边可能对同一次故障各报一条，这是**刻意的冗余**，不要为了
去重关掉其中一边。

---

## 一、配置告警 webhook（必做）

在部署机的 `.env`（与 `docker-compose.yml` 同级）里加一行：

```bash
# 企业微信机器人：群设置 → 群机器人 → 添加 → 复制 Webhook 地址
SYNC_ALERT_WEBHOOK=https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=xxxxxxxx

# 或者钉钉机器人（安全设置建议选「自定义关键词」，关键词里带上「同步」）
# SYNC_ALERT_WEBHOOK=https://oapi.dingtalk.com/robot/send?access_token=xxxxxxxx
```

`docker-compose.yml` 已把它透传进 `sync-engine` 容器（`${SYNC_ALERT_WEBHOOK:-}`），
改完执行：

```bash
docker compose up -d sync-engine
```

生效验证：

```bash
# 1) 容器里能看到这个变量
docker compose exec sync-engine printenv SYNC_ALERT_WEBHOOK

# 2) 触发一次自查日志最直观（15 分钟一轮，可在 .env 里临时把
#    SYNC_ALERT_CHECK_INTERVAL_MINUTES 改成 1 加速验证，验完改回去）
docker compose logs --tail=200 sync-engine | grep '同步异常告警'
```

相关可调项（都有默认值，一般不用改）：

| 变量 | 默认 | 说明 |
|---|---|---|
| `SYNC_ALERT_WEBHOOK` | 空 | 本通道地址；留空时**回退** `DEAD_LETTER_ALERT_WEBHOOK` |
| `DEAD_LETTER_ALERT_WEBHOOK` | 空 | 老通道，只报「死信转 dead」；两个都空时告警只写日志 |
| `SYNC_ALERT_ZERO_RUNS` | 3 | 连续几轮成功但零记录才算异常（取 1 会因源端当天无单据而误报） |
| `SYNC_ALERT_STALL_MINUTES` | 180 | 增量水位停滞 SLA，比默认 cron（30 分钟一轮）宽 6 倍 |
| `SYNC_ALERT_CHECK_INTERVAL_MINUTES` | 15 | 自查扫描间隔 |
| `SYNC_ALERT_DEDUP_MINUTES` | 60 | 同一 `(事件, 标识)` 的去重窗口；另有跨进程去重标记落在 `/tmp/ai-ready-sync-alerts/` |

> `DEAD_LETTER_ALERT_WEBHOOK` 目前**没有**在 `docker-compose.yml` 里透传，设了也不
> 生效。要么统一用 `SYNC_ALERT_WEBHOOK`，要么单独给它加一行环境变量。

webhook 的 payload 同时带企业微信/钉钉文本格式（`msgtype: text`）与通用字段
（`source` / `type` / `title` / `detail`），换成自建接收端也能直接读。

---

## 二、启用 Prometheus + Alertmanager（要做看板/进程级告警时）

两步都要做：**起容器**，并且**把 Alertmanager 的 webhook 填上**。

### 1. 起容器

```bash
docker compose --profile observability up -d prometheus alertmanager
docker compose ps prometheus alertmanager     # 两个都要是 running
```

- Prometheus：`http://127.0.0.1:9090`（只绑回环，远程看请走 SSH 隧道
  `ssh -L 9090:127.0.0.1:9090 user@host`）
- Alertmanager：`http://127.0.0.1:9093`

### 2. 填 Alertmanager 的 webhook（`alertmanager.yml`）

`alertmanager.yml` 的默认 receiver **刻意是空的**（`webhook_configs` 整段被注释），
所以即使 Prometheus 已经触发告警，也不会有人收到。取消注释并填地址：

```yaml
receivers:
  - name: 'default'
    webhook_configs:
      # 与 SYNC_ALERT_WEBHOOK 用同一个机器人最简单
      - url: 'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=xxxxxxxx'
        send_resolved: true     # 恢复时也推一条，否则群里只看到「挂了」看不到「好了」
```

改完让它生效（compose 里没有给 Alertmanager 开 `--web.enable-lifecycle`，`/-/reload`
不会生效，只能重启容器，约 2 秒）：

```bash
docker compose --profile observability restart alertmanager
docker compose logs --tail=20 alertmanager     # 出现 "Completed loading of configuration file" 即成功
```

> 注意：Alertmanager 的 webhook 是**通用 JSON**（`{receiver, status, alerts:[...]}`），
> 不是企业微信/钉钉的原生格式。企业微信/钉钉机器人收到后**不会**渲染成消息，通常
> 直接报 400。要真正推到这两个平台，二选一：
> - 让 `prometheus` 侧接一个转换器（如 `prometheus-webhook-dingtalk` /
>   `wechat-webhook-adapter`），把 `url` 指向转换器；
> - 或者把 `url` 指向自建的告警网关，由它转成 `msgtype: text` 再转发。
>
> 如果只需要「引擎级」告警（死信、卡死、水位、凭据），且不想为此加转换器，可以只用
> 第一节的引擎自查通道 —— 它原生就是企业微信/钉钉格式。

### 3. 确认抓取目标与规则确实加载了

Prometheus 启动状态下逐项核对：

```bash
# a) sync-engine 抓取项是否 UP（值 1 = 正常，0 = 抓不到）
#    若为 0：看 docker compose logs sync-engine，或容器内 curl 一次
docker compose exec prometheus \
  wget -qO- 'http://localhost:9090/api/v1/targets?state=active' | grep -o '"job":"sync-engine".\{0,160\}'

docker compose exec sync-engine python -c "import urllib.request;print(urllib.request.urlopen('http://localhost:9800/metrics',timeout=5).read(400).decode())"
```

浏览器里更省事：`http://127.0.0.1:9090/targets` → 找 `sync-engine` 一行，Health 必须是 **UP**；
`http://127.0.0.1:9090/rules` → 必须能看到 `sync-alerts` 分组下的 5 条规则
（`SyncDeadLetterBacklog` / `SyncJobStuck` / `SyncBillTypeStale` / `SyncEngineDown` /
`SyncObservabilityDbDown`）。

```bash
# b) 规则文件是否被加载（返回 5 条即正常）
docker compose exec prometheus \
  wget -qO- http://localhost:9090/api/v1/rules | grep -c '"name":"Sync'
```

规则是通过 `prometheus.yml` 的 `rule_files` 挂进来的（容器内路径
`/etc/prometheus/sync-alerts.yml`，由 compose 只读挂载本目录同名文件），
所以**不用改 prometheus.yml**；改了规则内容只需重启 prometheus（`docker compose
--profile observability restart prometheus`），规则由它启动时从挂载文件读取。

```bash
# c) 顺手查一次指标值，确认 /metrics 里有数据（值为 1 表示抓取正常）
docker compose exec prometheus \
  wget -qO- 'http://localhost:9090/api/v1/query?query=up%7Bjob%3D%22sync-engine%22%7D'
```

### 4. 常见误区

- **`/metrics` 是免认证的**，但端口只在回环（`127.0.0.1:9800`）。Prometheus 走容器网络
  访问 `sync-engine:9800`，不需要改端口映射；也不要为了抓指标把它暴露到公网。
- `sync_last_success_age_seconds{config_id,bill_type}` 有**标签基数上限**
  （`METRICS_MAX_SERIES`=50），租户多了会有序列被截断，属于预期行为，不是抓取故障。
- 抓不到就是抓不到：`SyncEngineDown` 在 `up==0` 持续 3 分钟后触发，是判断「引擎是否
  活着」的唯一信号，别屏蔽它。

---

## 三、什么都不配时会发生什么

| 配置状态 | 实际行为 |
|---|---|
| 未启用 observability profile（默认） | 没有 Prometheus / Alertmanager 容器，`sync-alerts.yml` 不会被执行；只有引擎自查在工作 |
| 启用 profile，但 webhook 都为空 | 引擎自查按 `WARNING` 级别写日志（`docker compose logs sync-engine` 可见），**不发任何消息**；Prometheus 正常采集，告警进入 Alertmanager 但因 receiver 无 webhook 而仅停留在 UI（9093），`repeat_interval` 到期也不会外发 |
| 只配 `SYNC_ALERT_WEBHOOK` | 四类自查异常可达；Prometheus 侧的 5 条规则即使触发也无人收到 |
| 配置齐全 | 两条通道都生效；同一次故障可能收到 2 条（一条带明细、一条进程级），预期如此 |

一句话：**不配 = 只有日志**。日志会写，但没人盯日志 —— 同步静默失败正是这么发生的，
所以上线前务必至少把第一节的 `SYNC_ALERT_WEBHOOK` 配上。

---

## 附：本目录文件

| 文件 | 作用 | 谁挂载 |
|---|---|---|
| `prometheus.yml` | 抓取 `backend:5655/actuator/prometheus`、`sync-engine:9800/metrics`；加载两个规则文件；指向 `alertmanager:9093` | `docker-compose.yml` → `/etc/prometheus/prometheus.yml` |
| `alert-rules.yml` | Java 后端可用性 / 5xx / 连接池 / JVM / 流量规则 | 同上 → `/etc/prometheus/alert-rules.yml` |
| `sync-alerts.yml` | 同步链路 5 条规则（见上文） | 同上 → `/etc/prometheus/sync-alerts.yml` |
| `alertmanager.yml` | 路由与 receiver；**webhook 默认未配置** | 同上 → `/etc/alertmanager/alertmanager.yml` |

更多后端指标与日志说明见 `docs/OBSERVABILITY.md`。
