#!/bin/sh
# Docker健康检查脚本
#
# 运行镜像是 nginx:alpine：**没有 curl、没有 net-tools（netstat）**，
# 但自带 busybox 的 wget/pgrep。原脚本用 netstat + curl + /favicon.ico
# （dist 里根本没有 favicon），导致容器启动后永远 unhealthy。
#
# 【2026-12-04 实测】alpine 的 pgrep 是 busybox 精简版，**不支持 -x 选项**，
# `pgrep -x nginx` 恒失败 ⇒ 容器永远 unhealthy（进程其实一直在跑）。
# 进程存活改由下面的 /health 与 / 探测隐式验证：能响应就说明 nginx 正常。
# 只用 busybox 自带的命令。

set -e

# 检查Nginx配置语法
if ! nginx -t > /dev/null 2>&1; then
    echo "Nginx配置语法错误"
    exit 1
fi

# 检查健康检查端点（同时覆盖 80 端口监听与静态服务可用性）
if ! wget -q -O /dev/null --timeout=2 http://127.0.0.1/health; then
    echo "健康检查端点访问失败"
    exit 1
fi

# 检查 SPA 入口页能否正常返回
if ! wget -q -O /dev/null --timeout=2 http://127.0.0.1/; then
    echo "静态文件服务异常"
    exit 1
fi

# 所有检查通过
echo "健康检查通过"
exit 0
