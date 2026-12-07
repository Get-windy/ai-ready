#!/usr/bin/env bash
# 生产端安装：控制代理 + socat 回环桥接 + compose override。
#
# 在仓库根执行（或把 deploy/onprem 整个目录传到服务器后执行）：
#   bash deploy/onprem/install-production.sh
#
# 做的事（全部幂等）：
#   1. 安装 socat；生成/沿用 SYNC_ENGINE_CONTROL_TOKEN（写入 /opt/ai-ready/.env）
#   2. 把 supervisor.py 装到 /opt/ai-ready/control/
#   3. 安装 docker-compose.override.yml（backend 双执行端配置 + sync-engine restart:no）
#   4. 安装并启动三个 systemd 服务：
#        ai-ready-engine-control        生产 sync-engine 控制代理（172.17.0.1:9802）
#        ai-ready-onprem-api-relay      172.17.0.1:9800 -> 127.0.0.1:9810
#        ai-ready-onprem-control-relay  172.17.0.1:9801 -> 127.0.0.1:9811
set -euo pipefail

REMOTE_DIR="${REMOTE_DIR:-/opt/ai-ready}"
CONTROL_DIR="$REMOTE_DIR/control"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ENV_FILE="$REMOTE_DIR/.env"
OVERRIDE="$REMOTE_DIR/docker-compose.override.yml"

if [ ! -f "$ENV_FILE" ]; then
  echo "缺少 $ENV_FILE" >&2
  exit 1
fi
if ! command -v python3 >/dev/null 2>&1; then
  echo "缺少 python3（控制代理需要）" >&2
  exit 1
fi
if ! command -v socat >/dev/null 2>&1; then
  echo "==> 安装 socat"
  apt-get update -y
  apt-get install -y socat
fi

mkdir -p "$CONTROL_DIR"
install -m 0755 "$SCRIPT_DIR/supervisor.py" "$CONTROL_DIR/supervisor.py"

# ── 1. control token ──
if ! grep -q '^SYNC_ENGINE_CONTROL_TOKEN=' "$ENV_FILE"; then
  TOKEN=$(python3 -c 'import secrets; print(secrets.token_urlsafe(48))')
  printf '\nSYNC_ENGINE_CONTROL_TOKEN=%s\n' "$TOKEN" >> "$ENV_FILE"
  echo "==> 已生成 SYNC_ENGINE_CONTROL_TOKEN 并写入 $ENV_FILE"
else
  echo "==> SYNC_ENGINE_CONTROL_TOKEN 已存在，沿用"
fi
TOKEN=$(grep '^SYNC_ENGINE_CONTROL_TOKEN=' "$ENV_FILE" | head -1 | cut -d= -f2-)
if [ -z "$TOKEN" ]; then
  echo "SYNC_ENGINE_CONTROL_TOKEN 为空" >&2
  exit 1
fi
# 只把控制代理需要的 token 放进独立 env 文件，避免 systemd 去解析整份 .env
umask 077
printf 'ONPREM_CONTROL_TOKEN=%s\n' "$TOKEN" > "$CONTROL_DIR/control.env"

# ── 2. compose override（保留旧文件备份）──
if [ -f "$OVERRIDE" ]; then
  cp -a "$OVERRIDE" "$OVERRIDE.bak.$(date +%Y%m%d%H%M%S)"
fi
cp "$SCRIPT_DIR/docker-compose.override.yml" "$OVERRIDE"

# ── 3. systemd：生产控制代理 ──
cat > /etc/systemd/system/ai-ready-engine-control.service <<EOF
[Unit]
Description=AI-Ready production sync-engine control agent
After=docker.service
Requires=docker.service

[Service]
Type=simple
Environment=ONPREM_SERVICE=ai-ready-sync-engine
Environment=ONPREM_COMPOSE_SERVICE=sync-engine
Environment=ONPREM_COMPOSE_ENV=$ENV_FILE
Environment=ONPREM_COMPOSE_CWD=$REMOTE_DIR
Environment=ONPREM_CONTROL_HOST=172.17.0.1
Environment=ONPREM_CONTROL_PORT=9802
EnvironmentFile=$CONTROL_DIR/control.env
ExecStart=/usr/bin/python3 $CONTROL_DIR/supervisor.py
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

# ── 4. systemd：本地端回环桥接 ──
cat > /etc/systemd/system/ai-ready-onprem-api-relay.service <<'EOF'
[Unit]
Description=AI-Ready onprem sync-engine API relay (172.17.0.1:9800 -> 127.0.0.1:9810)
After=network.target

[Service]
ExecStart=/usr/bin/socat TCP-LISTEN:9800,bind=172.17.0.1,reuseaddr,fork TCP:127.0.0.1:9810
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

cat > /etc/systemd/system/ai-ready-onprem-control-relay.service <<'EOF'
[Unit]
Description=AI-Ready onprem control relay (172.17.0.1:9801 -> 127.0.0.1:9811)
After=network.target

[Service]
ExecStart=/usr/bin/socat TCP-LISTEN:9801,bind=172.17.0.1,reuseaddr,fork TCP:127.0.0.1:9811
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now ai-ready-engine-control ai-ready-onprem-api-relay ai-ready-onprem-control-relay
systemctl --no-pager --full status ai-ready-engine-control | head -12

echo
echo "==> 安装完成。下一步让 backend 吃到 override："
echo "    cd $REMOTE_DIR && docker compose up -d --no-build --no-deps backend"
