#!/usr/bin/env bash
# ============================================================
# AI-Ready 生产回滚脚本（docker compose 镜像回滚）
#
# 背景（审计 C3）：旧脚本通篇依赖 kubectl（14 处），而本项目**没有任何 k8s 清单** ——
# 生产部署走的是「SSH 到目标机 → git checkout <ref> → docker compose build/up」
# （见 .github/workflows/deploy.yml），旧脚本在本项目里根本无法执行，等于没有回滚。
#
# 本脚本按 docker-compose.yml 已约定的「镜像标签」机制实现回滚：
#   · 三个自建镜像都带 IMAGE_TAG（如 ai-ready-backend:0.3.41 / ai-ready-frontend:0.3.41）；
#   · 回滚 = 用**已存在的本地镜像**重新起容器，**不重新构建**：
#         IMAGE_TAG=<旧版本> docker compose up -d --no-build backend frontend sync-engine
#
# ⚠️ 镜像回滚**不回滚数据库**。Flyway 迁移不可逆 —— 回滚前请确认目标版本与当前
#    schema 兼容；如需还原数据，先用 scripts/pre-migrate-backup.sh 留档 / 从备份恢复。
#
# 用法：
#   bash rollback.sh <IMAGE_TAG> [--yes]   # 回滚到指定镜像标签（--yes 跳过确认）
#   bash rollback.sh --list                # 列出本机可用的镜像标签（供选择）
#   bash rollback.sh                       # 不带参数：列出可用标签并给出示例
#
# 前置：与部署相同，compose 需要 DB_PASSWORD / WMS_ERP_SHARED_TOKEN（缺失时会直接报错）。
# ============================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/../../.." && pwd)"
cd "${ROOT_DIR}"

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

log_info()  { echo -e "${GREEN}[INFO]${NC} $1"; }
log_warn()  { echo -e "${YELLOW}[WARN]${NC} $1"; }
log_error() { echo -e "${RED}[ERROR]${NC} $1"; }

# 与 docker-compose.yml 对齐：参与版本回滚的服务与它们的主镜像
APP_SERVICES=(backend frontend sync-engine)
BACKEND_IMAGE="ai-ready-backend"
BACKEND_HEALTH_URL="http://localhost:5655/actuator/health"

usage() {
    sed -n '2,23p' "$0" | sed 's/^# \{0,1\}//'
}

require_docker() {
    if ! command -v docker &>/dev/null; then
        log_error "未检测到 docker"
        exit 1
    fi
    if ! docker compose version &>/dev/null; then
        log_error "未检测到 docker compose（需要 compose v2）"
        exit 1
    fi
}

# 列出本机可用于回滚的后端镜像标签（排除 latest）
list_tags() {
    local tags
    tags="$(docker images "${BACKEND_IMAGE}" --format '{{.Tag}}\t{{.CreatedSince}}' | grep -v $'^latest\t' || true)"
    if [[ -z "${tags}" ]]; then
        log_warn "本机没有 ${BACKEND_IMAGE} 的任何带版本标签的镜像。"
        log_warn "回滚只能使用【已存在】的镜像；若镜像已被清理，需先用 IMAGE_TAG=<版本> docker compose build 重建。"
        return 0
    fi
    echo "本机可回滚的版本（${BACKEND_IMAGE}）:"
    echo "  标签            创建于"
    echo "----------------------------------------"
    echo "${tags}" | sed 's/\t/      /'
    echo "----------------------------------------"
}

# 校验目标标签的三张镜像都在本地
require_images() {
    local tag="$1" missing="" img
    for img in ai-ready-backend ai-ready-frontend ai-ready-sync-engine; do
        if ! docker image inspect "${img}:${tag}" &>/dev/null; then
            missing="${missing} ${img}:${tag}"
        fi
    done
    if [[ -n "${missing}" ]]; then
        log_error "以下镜像在本地不存在，无法回滚：${missing}"
        log_error "回滚只能用已存在的镜像。请先用该版本重新构建：IMAGE_TAG=${tag} docker compose build"
        return 1
    fi
    return 0
}

# 校验 compose 所需环境变量（与部署口径一致，缺失即失败而非静默）
require_env() {
    local missing=""
    [[ -z "${DB_PASSWORD:-}" ]]          && missing="${missing} DB_PASSWORD"
    [[ -z "${WMS_ERP_SHARED_TOKEN:-}" ]] && missing="${missing} WMS_ERP_SHARED_TOKEN"
    if [[ -n "${missing}" ]]; then
        log_error "缺少环境变量：${missing}"
        log_error "docker compose 会重新求值这些变量（compose 用 :? 语法强制要求），请先 export 再执行。"
        return 1
    fi
    return 0
}

# 健康检查：复用 deploy.yml 的探针（backend 容器内取 actuator/health）
health_check() {
    local waited=0 body=""
    log_info "等待后端就绪（${BACKEND_HEALTH_URL}，超时 120s）..."
    while [[ ${waited} -lt 120 ]]; do
        body="$(docker compose exec -T backend wget -qO- "${BACKEND_HEALTH_URL}" 2>/dev/null \
                || docker compose exec -T backend curl -fsS "${BACKEND_HEALTH_URL}" 2>/dev/null \
                || true)"
        if [[ "${body}" == *'"status":"UP"'* ]]; then
            log_info "后端健康检查通过"
            return 0
        fi
        sleep 5
        waited=$((waited + 5))
    done
    log_error "健康检查未通过（120s 内未见到 status: UP）"
    log_error "最近日志：docker compose logs --tail=80 backend"
    return 1
}

main() {
    case "${1:-}" in
        -h|--help)
            usage; exit 0 ;;
    esac

    require_docker

    case "${1:-}" in
        --list)
            list_tags; exit 0 ;;
        "")
            list_tags
            echo
            log_info "用法示例：bash rollback.sh <IMAGE_TAG>   # 例如 bash rollback.sh 0.3.49"
            exit 0 ;;
    esac

    local target tag auto_yes=false
    target="$1"
    [[ "${2:-}" == "--yes" || "${2:-}" == "-y" ]] && auto_yes=true

    # 去掉可能误传的镜像前缀，只取 tag
    tag="${target##*:}"

    echo "============================================"
    echo "  AI-Ready 生产回滚 — $(date '+%Y-%m-%d %H:%M:%S')"
    echo "  目标镜像标签: ${tag}"
    echo "  仓库根目录:   ${ROOT_DIR}"
    echo "============================================"

    require_images "${tag}" || exit 1
    require_env || exit 1

    local current=""
    current="$(docker inspect --format '{{ index .Config.Image }}' ai-ready-backend 2>/dev/null || true)"
    if [[ -n "${current}" ]]; then
        log_info "当前 backend 镜像: ${current}"
    else
        log_warn "未检测到正在运行的 ai-ready-backend 容器（将直接以目标版本启动）"
    fi

    if [[ "${auto_yes}" != "true" ]]; then
        log_warn "⚠️ 镜像回滚不会回滚数据库；请确认已评估迁移影响。"
        read -r -p "确认回滚到 ${tag}? (y/N): " confirm
        if [[ "${confirm}" != "y" && "${confirm}" != "Y" ]]; then
            log_info "已取消"
            exit 0
        fi
    fi

    log_info "以 IMAGE_TAG=${tag} 重启服务（--no-build，只用已有镜像）..."
    IMAGE_TAG="${tag}" docker compose up -d --no-build "${APP_SERVICES[@]}"
    docker compose ps

    if health_check; then
        log_info "回滚完成：当前运行 ${tag}"
        [[ -n "${current}" ]] && log_info "如需退回刚才的版本：bash rollback.sh ${current##*:}"
        exit 0
    else
        log_error "回滚后服务未就绪。可回到原版本："
        [[ -n "${current}" ]] && log_error "  IMAGE_TAG=${current##*:} docker compose up -d --no-build backend frontend sync-engine"
        exit 1
    fi
}

main "$@"
