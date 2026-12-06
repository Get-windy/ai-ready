#!/usr/bin/env bash
# 一键部署：本地构建 → push 阿里云 ACR → 服务器 pull + 重启
#
# 前提（各做一次即可）：
#   1. 本地已 `docker login registry.cn-hangzhou.aliyuncs.com`（用户已做）
#   2. 服务器已 `docker login registry.cn-hangzhou.aliyuncs.com`（拉私有镜像需要）
#
# 用法：
#   ./scripts/deploy.sh                 # 版本取 backend/pom.xml 的 revision
#   ./scripts/deploy.sh 0.4.6                        # 指定版本
#   ./scripts/deploy.sh 0.4.6 frontend               # 只部署某一个服务
#   ./scripts/deploy.sh 0.4.6 backend sync-engine    # 一次部署多个（可传多个服务名）
#
# 说明：ACR 与 ECS 同地域（杭州），服务器 pull 走阿里云内网，快且不计公网流量。

set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${1:-$(grep -o '<revision>[^<]*' backend/pom.xml | sed 's/<revision>//')}"
# 第 2 个参数起都是服务名（可传多个）；一个都不传 = 全量。
# 之前只取 $2，`deploy.sh 0.6.19 backend sync-engine` 会静默只部署 backend。
ONLY_SVCS=("${@:2}")

# 个人版 ACR：公网域名用于本地 push，VPC 域名用于服务器拉取（同地域内网、免公网流量）
REG_PUBLIC="crpi-8g954babi0edzbz2.cn-hangzhou.personal.cr.aliyuncs.com/aiready"
REG_VPC="crpi-8g954babi0edzbz2-vpc.cn-hangzhou.personal.cr.aliyuncs.com/aiready"
PREFIX="ai-ready"
SSH_PORT="${SSH_PORT:-2222}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/ai-ready-ed25519}"
SERVER="${SERVER:-root@120.27.207.158}"
REMOTE_DIR="${REMOTE_DIR:-/opt/ai-ready}"

if [ ${#ONLY_SVCS[@]} -gt 0 ]; then
  SERVICES=("${ONLY_SVCS[@]}")
else
  SERVICES=(backend frontend sync-engine)
fi

# 构建期占位变量：真实口令不参与构建，只为让 docker compose 解析通过
export IMAGE_TAG="$VERSION"
export NPM_REGISTRY="${NPM_REGISTRY:-https://registry.npmmirror.com}"
export MAVEN_MIRROR_URL="${MAVEN_MIRROR_URL:-https://maven.aliyun.com/repository/public}"
export PIP_INDEX_URL="${PIP_INDEX_URL:-https://mirrors.aliyun.com/pypi/simple/}"
export PIP_TRUSTED_HOST="${PIP_TRUSTED_HOST:-mirrors.aliyun.com}"
export DB_PASSWORD="${DB_PASSWORD:-buildonly}"
export WMS_ERP_SHARED_TOKEN="${WMS_ERP_SHARED_TOKEN:-buildonly}"
export RABBITMQ_PASSWORD="${RABBITMQ_PASSWORD:-buildonly}"
export MINIO_ROOT_USER="${MINIO_ROOT_USER:-buildonly}"
export MINIO_ROOT_PASSWORD="${MINIO_ROOT_PASSWORD:-buildonly123}"
# 仅用于让 compose 解析通过；真实密钥由服务器 .env 注入（backend 与 sync-engine 必须一致）
export SYNC_CRED_KEY="${SYNC_CRED_KEY:-AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=}"
# 空库初始管理员口令固定为 admin123（见 DatabaseInitializer），不再通过环境变量注入

echo "==> 部署版本 $VERSION，服务: ${SERVICES[*]}"

echo "==> [1/3] 构建镜像"
docker compose build "${SERVICES[@]}"

echo "==> [2/3] 推送到 ACR"
for s in "${SERVICES[@]}"; do
  src="$PREFIX-$s:$VERSION"
  dst="$REG_PUBLIC/$PREFIX-$s:$VERSION"
  docker tag "$src" "$dst"
  docker push "$dst"
done

# 只部署单个服务时**不要动它的依赖**：compose 原本会因 IMAGE_TAG 变化
# 把 backend 一起重建（frontend depends_on backend），后端重启 90 秒期间
# nginx 全部 /api 返回 502（2026-12-06 实报：前端发版把后端带重启了）。
DEPS_FLAG=""
[ ${#ONLY_SVCS[@]} -gt 0 ] && DEPS_FLAG="--no-deps"

echo "==> [3/3] 服务器拉取并重启"
ssh -p "$SSH_PORT" -i "$SSH_KEY" "$SERVER" "bash -s" <<REMOTE
set -e
cd '$REMOTE_DIR'
for s in ${SERVICES[*]}; do
  docker pull '$REG_VPC/$PREFIX-'\$s':$VERSION'
  docker tag  '$REG_VPC/$PREFIX-'\$s':$VERSION' '$PREFIX-'\$s':$VERSION'
done
IMAGE_TAG=$VERSION docker compose up -d --no-build $DEPS_FLAG ${SERVICES[*]}
# backend 重建后容器 IP 会变，而 frontend 的 nginx 在启动时缓存了上游地址：
# 不重启前端会出现「后端 healthy、所有 /api 返回 502」（2026-12-06 实报）。
# 必须先等后端真正常（Flyway + Spring 约 100s），否则重启后的 nginx 仍指向
# 一个还没监听 5655 的容器，窗口期依旧是 502。
if [[ " ${SERVICES[*]} " == *" backend "* ]]; then
  echo "==> 等待 backend 健康后再重启 frontend"
  # ⚠️ heredoc 未加引号：$i/$st/$(...) 必须转义，否则会在**本地**展开
  #（本地 set -u 会直接报 st: unbound variable，远端一行都执行不到）。
  for i in \$(seq 1 60); do
    st=\$(docker inspect -f '{{.State.Health.Status}}' '$PREFIX-backend' 2>/dev/null || echo missing)
    [ "\$st" = "healthy" ] && break
    sleep 3
  done
  docker restart '$PREFIX-frontend' >/dev/null 2>&1 || true
fi
docker compose ps
REMOTE

echo "==> 完成：$VERSION"
