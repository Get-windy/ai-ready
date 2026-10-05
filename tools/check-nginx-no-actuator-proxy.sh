#!/usr/bin/env bash
#
# 负向不变量（待办 #37 裁定③）：frontend 的 nginx 配置**不得**反代 /actuator。
#
# 为什么是"负向"：
#   backend 只 `expose: 5655`（docker-compose.yml），不映射宿主机端口，公网唯一入口是
#   frontend 的 nginx:80。监控端点 /actuator/prometheus 由 Prometheus 在 compose 网络内
#   直连 backend:5655 抓取（deploy/observability/prometheus.yml），全程不经 nginx。
#   因此当前的安全性**完全依赖"没有人往 nginx 加 /actuator 的转发规则"** ——
#   这是一个没有代码引用、没人会主动维护的隐式约束，必须用检查钉住。
#
#   一旦 nginx 转发 /actuator，JVM / 连接池 / 环境变量 / 配置等敏感信息即暴露到公网，
#   且该路径没有任何鉴权。
#
# 若将来确需对外暴露监控：必须**同时**补鉴权（Basic Auth / mTLS / 令牌），
# 不能只加一条裸转发；届时请同步更新本脚本（把守卫改为"必须伴随 auth_basic"）。
#
# 用法：bash tools/check-nginx-no-actuator-proxy.sh
# CI ：.github/workflows/ci-optimized.yml 的 repo-hygiene 作业
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

SCAN_DIR="frontend"
violations=0

while IFS= read -r file; do
    # 逐行状态机（避免依赖 PCRE）：
    #   注释行跳过 → 出现 actuator 的行开始"嫌疑区间" → 区间内出现 proxy_pass 即违规
    #   → 遇到行首的 } 关闭区间。
    if awk '
        /^[[:space:]]*#/ { next }
        /actuator/       { suspect = 1 }
        suspect && /proxy_pass/ { print FILENAME ":" FNR; found = 1 }
        /^[[:space:]]*}/ { suspect = 0 }
        END { exit(found ? 0 : 1) }
    ' "$file" >/dev/null 2>&1; then
        echo "❌ 违规：$file 把 /actuator 反代到后端（存在 proxy_pass）"
        violations=$((violations + 1))
    fi
done < <(find "$SCAN_DIR" -type f \
            \( -name '*.conf' -o -name '*.conf.example' -o -name 'Dockerfile*' \) \
            -not -path '*/node_modules/*' | sort)

if [ "$violations" -gt 0 ]; then
    cat <<'EOF'

nginx 不得转发 /actuator —— 原因见本脚本头部注释。
监控采集走 compose 网络内的 backend:5655，不需要公网入口。
若确需对外暴露，请先补鉴权，再更新本检查。
EOF
    exit 1
fi

echo "✅ nginx 配置未转发 /actuator（负向不变量成立）"
