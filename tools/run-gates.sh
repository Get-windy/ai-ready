#!/usr/bin/env bash
#
# 统一门禁入口 —— 把「防新增债」的检查串成一条命令，任一失败即非 0 退出。
#
# ## 为什么需要它
#
# 本仓的门禁脚本此前散落各处、且**都没接进 CI**；而 CI workflow 的触发条件是
# GitHub 上 push（本仓只推 gitee、不推 github）⇒ workflow 长期是"死"的。
# 所以"接了 CI"并不等于"门禁会跑"。本脚本是**可立即生效的本地入口**，
# CI 恢复后也只需在 job 里调它一行，避免两处维护同一份清单。
#
# ## 用法
#
#   bash tools/run-gates.sh            # 静态段必跑；DB 段有库才跑
#   bash tools/run-gates.sh --static   # 只跑不依赖 DB/构建产物的段
#
# 退出码：0 = 全通过（含"按条件跳过"）；1 = 有门禁失败。CI 与 pre-push 可直接用。
#
set -uo pipefail
cd "$(dirname "$0")/.."

# 本地 Windows Git Bash 用 python；CI（ubuntu）只有 python3。
# 先探测可用性再定：某些 Windows 环境里 python3 是"商店别名"（存在但执行失败）。
PY=""
for cand in python python3; do
  if command -v "$cand" >/dev/null 2>&1 && "$cand" -c "pass" >/dev/null 2>&1; then PY="$cand"; break; fi
done
[ -n "$PY" ] || { echo "找不到可用的 python 解释器（试过 python / python3）" >&2; exit 2; }

STATIC_ONLY=0
[ "${1:-}" = "--static" ] && STATIC_ONLY=1

FAIL=0
pass=0; failn=0; skip=0

step() { # step <名称> <命令...>
  local name="$1"; shift
  printf '\n== %s\n' "$name"
  if "$@"; then pass=$((pass+1)); printf '   ✅ PASS\n'
  else failn=$((failn+1)); FAIL=1; printf '   ❌ FAIL\n'
  fi
}
skipstep() { printf '\n== %s\n   ⏭ 跳过：%s\n' "$1" "$2"; skip=$((skip+1)); }

echo "==================== 门禁 (tools/run-gates.sh) ===================="

# ── 静态段：不依赖数据库；check-stale-classes 额外需要已构建的 exec jar ──
JAR=$(ls -t backend/core/api/core-api/target/core-api-*-exec.jar 2>/dev/null | head -1 || true)
if [ -n "$JAR" ]; then
  step "残类扫描（ECJ 残缺类 / 嵌套 fat jar）" "$PY" tools/check-stale-classes.py
else
  skipstep "残类扫描（ECJ 残缺类）" "未找到 core-api exec jar（先构建一次）"
fi
step "erp_stock 写入口（必经通知清单）" "$PY" tools/audit-erp-stock-write-paths.py --check
step "erp_stock 旁路直写" "$PY" tools/audit-stock-write-bypass.py --check
step "分页请求参数口径（棘轮）" "$PY" tools/audit-pagination-params.py --check

# ── DB 依赖段：无库自动跳过并告警（CI 有 postgres 时由 smoke-test job 跑） ──
if [ "$STATIC_ONLY" = "1" ]; then
  skipstep "DB 依赖门禁" "--static 指定跳过"
elif "$PY" tools/dbq.py "SELECT 1" >/dev/null 2>&1; then
  step "权限码对账（注解 vs sys_permission）" "$PY" tools/audit-permission-codes.py --check --no-json
  step "权限/菜单模块归属" "$PY" tools/audit-module-ownership.py --check
  step "无 tenant_id 表忽略清单（棘轮）" node tools/audit-tenant-ignore-list.cjs
else
  skipstep "DB 依赖门禁（权限码/模块归属/tenant 清单）" "无数据库连接"
fi

echo
echo "==================== 结果：通过 $pass / 失败 $failn / 跳过 $skip ===================="
exit $FAIL
