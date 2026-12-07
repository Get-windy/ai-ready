#!/usr/bin/env bash
# 生产端：安装 172.17.0.1:7890 -> 127.0.0.1:7890 的回环桥接（socat）。
#
# 前置：本地 start-proxy.ps1 已启动（本地 CONNECT 代理 + SSH 反向隧道）。
# 在服务器执行：
#   bash install-proxy-production.sh
#
# 本脚本只做两件事：
#   1. 清理已废弃的双模式 systemd 服务；
#   2. 安装/覆盖 ai-ready-onprem-proxy-relay.service。
# 不改 /opt/ai-ready/docker-compose.override.yml，也不重启 sync-engine
# —— 引擎是否走本代理由数据库里的 relay 开关控制，集成阶段单独处理。
set -euo pipefail

SERVICE=ai-ready-onprem-proxy-relay
SOCAT_BIN="$(command -v socat || echo /usr/bin/socat)"

if ! command -v socat >/dev/null 2>&1; then
  echo "==> 安装 socat"
  apt-get update -y
  DEBIAN_FRONTEND=noninteractive apt-get install -y socat
  SOCAT_BIN="$(command -v socat)"
fi

# ── 1. 停掉已废弃的双模式试验服务 ──
echo "==> 清理已废弃的服务"
systemctl disable --now ai-ready-engine-control ai-ready-onprem-api-relay ai-ready-onprem-control-relay 2>/dev/null || true

# ── 2. 7890 回环桥接：Docker 容器 -> 生产 host -> SSH 反向隧道 -> 本地代理 ──
echo "==> 写入 /etc/systemd/system/${SERVICE}.service"
cat > "/etc/systemd/system/${SERVICE}.service" <<EOF
[Unit]
Description=AI-Ready onprem proxy relay (172.17.0.1:7890 -> 127.0.0.1:7890)
After=network.target

[Service]
ExecStart=${SOCAT_BIN} TCP-LISTEN:7890,bind=172.17.0.1,reuseaddr,fork TCP:127.0.0.1:7890
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now "${SERVICE}"
systemctl --no-pager --full status "${SERVICE}" | head -n 12 || true

# ── 3. 下一步提示 ──
cat <<'TIP'

==> 已完成。下一步（先在本机执行 start-proxy.ps1，确认隧道起来后）：
    # 端口在监听（应通）
    nc -z 172.17.0.1 7890 && echo "port open"
    # 不是普通 HTTP 代理：curl 不应拿到 HTTP 响应（CONNECT 代理只认 CONNECT 方法）
    curl -s -m 5 http://172.17.0.1:7890 && echo "有 HTTP 响应（异常）" || echo "无 HTTP 响应（正常）"
    # 端到端：经代理 CONNECT 到 ql361
    curl -s -o /dev/null -w '%{http_code}\n' -x http://172.17.0.1:7890 https://www.ql361.com/ --max-time 10

    sync-engine 是否使用该代理由数据库 relay 开关控制，本脚本未做改动。
TIP
