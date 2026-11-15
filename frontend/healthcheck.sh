#!/bin/sh
# Docker健康检查脚本
#
# 运行镜像是 nginx:alpine：**没有 curl、没有 net-tools（netstat）**，
# 但自带 busybox 的 wget/pgrep。原脚本用 netstat + curl + /favicon.ico
# （dist 里根本没有 favicon），导致容器启动后永远 unhealthy。
# 这里只用 busybox 自带的命令，并以 /health 同时验证「端口在听 + 服务能响应」。

set -e

# 检查Nginx进程是否运行
if ! pgrep -x "nginx" > /dev/null; then
    echo "Nginx进程未运行"
    exit 1
fi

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
